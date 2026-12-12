package fr.paul.telecommande.enfant

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import fr.paul.telecommande.shared.BoxRules
import fr.paul.telecommande.shared.ClockGuard
import fr.paul.telecommande.shared.ContractWizard
import fr.paul.telecommande.shared.FamilyHub
import fr.paul.telecommande.shared.FamilyMember
import fr.paul.telecommande.shared.PinThrottle
import fr.paul.telecommande.shared.Profile
import fr.paul.telecommande.shared.ProfileSwitch
import fr.paul.telecommande.shared.RulesEngine
import fr.paul.telecommande.shared.RulesSync
import fr.paul.telecommande.shared.UsageContext
import fr.paul.telecommande.shared.Verdict
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Cœur de l'appli enfant. Activé par le parent dans Paramètres > Accessibilité, il :
 *  - repère l'appli au premier plan (changements de fenêtre, sans en lire le contenu) ;
 *  - mesure le temps par appli et applique le contrat du parent (temps du jour, limites, horaires, extinction du soir) ;
 *  - affiche l'écran « Temps écoulé », la demande de temps et le pavé du code parent ;
 *  - protège les Paramètres et la désinstallation par le code parent ;
 *  - répond aux téléphones des parents appairés (serveur local chiffré), comme l'appli de la TV.
 * Appeler, les SMS, le réveil et les urgences ne sont jamais bloqués (voir [SystemApps]).
 */
class EnfantService : AccessibilityService(), EnfantServer.Host {
    lateinit var overlays: EnfantOverlays
        private set
    private lateinit var store: EnfantStore
    private lateinit var log: UsageLog
    private lateinit var server: EnfantServer
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var current: String? = null
    private var sessionId = -1L
    private var sessionPkg: String? = null
    private var settingsUnlockedUntil = 0L
    private var settingsUnlockedWall = 0L
    private var lastBlockPkg: String? = null
    private val warned = HashSet<String>()
    private var warnedDay = 0L
    private val labels = HashMap<String, String>()
    private var exempt: Set<String> = emptySet()
    /** Appels, SMS, réveil : jamais recouverts (voir [SystemApps.comms]). */
    private var comms: Set<String> = emptySet()
    private var lastActive: Boolean? = null

    private val tick = object : Runnable {
        override fun run() { watchClock(); verifyForeground(); evaluate(); maybeOfferUpdate(); heartbeat(); familyTick(); liveTick(); historyTick(); main.postDelayed(this, 4_000) }
    }

    // ---------- Famille : TV et autres appareils des enfants, temps et contrat partagés sur le Wi-Fi ----------

    lateinit var family: FamilyHub
        private set
    /** Échanges avec les autres appareils : jamais sur le fil principal, un seul à la fois. */
    private val familyExec = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "famille").apply { isDaemon = true } }
    /** Règles changées par un téléphone ou reprises d'un autre appareil : une seule écriture à la fois. */
    private val rulesLock = Any()

    private val familyPort = object : FamilyHub.Port {
        override fun identity() = store.identity()
        override fun load(key: String) = store.family(key)
        override fun save(key: String, value: String) = store.setFamily(key, value)
        override fun now() = nowMs()
        override fun ownUsage(now: Long): Map<String, Long> {
            val day = Stats.startOfDay(now)
            return store.rules().profiles.associate { p -> p.id to log.totals(day, now, p.id).filterKeys { it !in exempt }.values.sum() }
        }
        override fun rules() = store.rules()
        override fun updateRules(from: String, transform: (BoxRules) -> BoxRules?) {
            val r = synchronized(rulesLock) {
                val cur = store.rules()
                val next = transform(cur) ?: return
                next.version = RulesSync.nextVersion(cur.version, System.currentTimeMillis())
                store.saveRules(next)
                next
            }
            EnfantLog.log("FAMILLE", "Contrat ou horaires plus récents repris de $from (règles v${r.version})")
            server.push(JSONObject().put("event", "rules").put("version", r.version).put("by", from))
            main.post { lastBlockPkg = null; evaluate(); maybeShowContract(profileOf(r)) }
        }
        override fun countersChanged() { main.post { evaluate() } }
        override fun log(msg: String) = EnfantLog.log("FAMILLE", msg)
    }

    // ---------- Historique sur le téléphone parent (fiche du 29/11/2026) ----------

    private val ledger by lazy { fr.paul.telecommande.shared.HistoryLedger(store.family(K_LEDGER)) }
    @Volatile private var lastPurge = 0L

    /** Séances depuis le curseur du téléphone, la séance en cours à part (elle s'allonge encore). */
    private fun history(after: Long, phoneFp: String): JSONObject {
        val page = fr.paul.telecommande.shared.HistoryLedger.PAGE
        val list = log.after(after.coerceAtLeast(0), page + 1, sessionId).filter { it.pkg !in exempt }
        val open = sessionId.takeIf { it >= 0 }?.let { log.byId(it) }
        return JSONObject().put("ok", true)
            .put("sessions", JSONArray().apply { list.take(page).forEach { put(it.copy(label = label(it.pkg)).toJson()) } })
            .put("more", list.size > page)
            .put("open", open?.takeIf { it.pkg !in exempt }?.let { it.copy(label = label(it.pkg)).toJson() } ?: JSONObject.NULL)
            .put("lost", ledger.lost)
            .put("acked", ledger.acked(phoneFp))
            .put("since", log.first() ?: JSONObject.NULL)
    }

    private fun historyAck(phoneFp: String, upto: Long) {
        ledger.ack(phoneFp, upto, nowMs())
        store.setFamily(K_LEDGER, ledger.toJson())
    }

    /** Toutes les heures : séances reçues par tous les téléphones depuis 24 h (ou vieilles de 7 jours) effacées. */
    private fun historyTick() {
        val t = SystemClock.elapsedRealtime()
        if (t - lastPurge < 3_600_000L) return
        lastPurge = t
        Thread { runCatching { purgeHistory() } }.apply { isDaemon = true }.start()
    }

    @Synchronized
    private fun purgeHistory() {
        val now = nowMs()
        lastPurge = SystemClock.elapsedRealtime()
        val phones = store.phones().keys
        ledger.keepOnly(phones)
        val safe = ledger.safeId(phones, now)
        val (gone, lost) = fr.paul.telecommande.shared.HistoryReport.purgeable(log.endedBefore(fr.paul.telecommande.shared.HistoryReport.startOfDay(now)), safe, now)
        if (gone.isEmpty()) return
        lost.maxOfOrNull { it.end }?.let { ledger.noteLost(it) }
        log.deleteIds(gone.map { it.id })
        store.setFamily(K_LEDGER, ledger.toJson())
        EnfantLog.log("HISTORIQUE", "${gone.size} séance(s) effacée(s) : reçues par le téléphone" + if (lost.isNotEmpty()) " (${lost.size} jamais reçue(s), plus de 7 jours)" else "")
    }

    /** Historique de l'enfant demandé au téléphone du parent (réponse « history_reply »), ou null s'il ne répond pas. */
    private val historyWaiting = java.util.concurrent.ConcurrentHashMap<String, (JSONObject?) -> Unit>()

    fun askHistory(profile: String, from: Long, to: Long, onResult: (JSONObject?) -> Unit) {
        if (!::server.isInitialized || server.subscriberCount() == 0) { main.post { onResult(null) }; return }
        val rid = java.util.UUID.randomUUID().toString().take(12)
        historyWaiting[rid] = onResult
        server.push(JSONObject().put("event", "history_request").put("rid", rid).put("profile", profile).put("from", from).put("to", to))
        main.postDelayed({ historyWaiting.remove(rid)?.invoke(null) }, 8_000)
    }

    private fun historyReply(req: JSONObject) {
        val cb = historyWaiting.remove(req.optString("rid")) ?: return
        main.post { cb(req.optJSONObject("report")) }
    }

    // ---------- Le temps d'écran en direct : événement « minutes » poussé au téléphone du parent ----------

    private val live = fr.paul.telecommande.shared.LiveFeed()
    private var liveSubs = 0

    /** Chaque minute d'utilisation, et tout de suite quand l'enfant, l'appli ou les règles changent (rien sans téléphone abonné). */
    private fun liveTick() {
        if (!::server.isInitialized || !::store.isInitialized) return
        val subs = server.subscriberCount()
        if (subs > liveSubs) live.soon()   // un téléphone vient de s'abonner : il reçoit l'état tout de suite
        liveSubs = subs
        if (subs == 0) return
        val now = nowMs()
        val all = store.rules()
        val p = profileOf(all)
        val counting = sessionPkg != null
        if (!live.due(now, "${p?.id ?: ""}|${sessionPkg ?: ""}|${all.version}", counting)) return
        runCatching { server.push(fr.paul.telecommande.shared.LiveFeed.event(now, p, sessionPkg, sessionPkg?.let { label(it) }, counting, profileUsage(now))) }
    }

    /** Échange avec les autres appareils : chaque minute quand l'enfant se sert de l'appareil, tout de suite après un changement. */
    private fun familyTick() {
        if (!::family.isInitialized) return
        val active = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive &&
            !(getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
        runCatching { familyExec.execute { runCatching { family.maybeSync(active) } } }
    }

    override fun isFamily(fp: String) = ::family.isInitialized && family.isMember(fp)
    override fun familySync(req: JSONObject, fp: String, ip: String?): JSONObject = family.handle(req, fp, ip)
    private val verifyLater = Runnable { verifyForeground() }
    private fun verifySoon() { main.removeCallbacks(verifyLater); main.postDelayed(verifyLater, 250) }

    // ---------- Heure de confiance (l'enfant change l'heure de l'appareil) ----------

    private val clock = ClockGuard()
    @Volatile private var clockJumps = 0
    @Volatile private var lastClockJump = ""
    private fun nowMs(): Long = clock.now(System.currentTimeMillis())
    private fun autoTime(): Boolean = runCatching { Settings.Global.getInt(contentResolver, Settings.Global.AUTO_TIME, 1) == 1 }.getOrDefault(true)

    private fun watchClock() {
        if (!::store.isInitialized) return
        val j = clock.observe(System.currentTimeMillis(), SystemClock.elapsedRealtime(), autoTime()) ?: return
        store.setClockOffset(clock.offsetMs)
        if (!j.manual) { EnfantLog.log("HORLOGE", "Mise à l'heure par le réseau (${j.deltaMs / 60_000} min), plus de correction"); return }
        clockJumps++
        val sens = if (j.deltaMs > 0) "avancée" else "reculée"
        lastClockJump = "$sens de ${RulesEngine.fmt(kotlin.math.abs(j.deltaMs))}"
        addDiag("clock", "L'heure de l'appareil a été $lastClockJump. La protection garde la vraie heure (extinction du soir et temps du jour inchangés).")
    }

    // ---------- Protection coupée (accessibilité désactivée, appli arrêtée) ----------

    private var lastBeat = 0L
    private fun heartbeat() {
        val e = SystemClock.elapsedRealtime()
        if (e - lastBeat < 20_000 || !::store.isInitialized) return
        lastBeat = e; store.setAliveAt(nowMs())
    }

    private fun reportGap() {
        val last = store.aliveAt(); val now = nowMs()
        store.setAliveAt(now)
        val gap = now - last
        if (last <= 0L || gap < 60_000L || gap > 30L * 24 * 3600_000) return
        if (SystemClock.elapsedRealtime() < gap) return   // l'appareil a redémarré pendant la coupure : déjà signalé (« reboot »)
        val depuis = java.text.SimpleDateFormat("HH:mm", java.util.Locale.FRANCE).format(java.util.Date(last))
        addDiag("protection", "La protection de l'appareil était coupée depuis $depuis (${RulesEngine.fmt(gap)}). Elle est de nouveau active.")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        main.removeCallbacks(tick)
        runCatching {
            if (::store.isInitialized) { store.setAliveAt(nowMs()); store.setGuardRunning(false) }
            if (::server.isInitialized) {
                addDiag("protection_off", "La protection a été désactivée sur l'appareil (accessibilité coupée dans les Paramètres). " +
                    "Le contrat ne s'applique plus jusqu'à sa réactivation.")
                server.flush(1_500)
            }
        }
        return super.onUnbind(intent)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        EnfantLog.init(this)
        EnfantUi.init(this)
        instance = this
        overlays = EnfantOverlays(this)
        overlays.onPinRequest = { id, title -> if (::server.isInitialized) server.push(JSONObject().put("event", "pin_request").put("id", id).put("title", title)) }
        overlays.onPinClosed = { id -> if (::server.isInitialized) server.push(JSONObject().put("event", "pin_closed").put("id", id)) }
        val t0 = SystemClock.elapsedRealtime()
        store = EnfantStore.get(this)
        store.setGuardRunning(true)
        clock.offsetMs = store.clockOffset()
        clock.observe(System.currentTimeMillis(), SystemClock.elapsedRealtime(), autoTime())
        store.setClockOffset(clock.offsetMs)
        log = UsageLog.get(this)
        family = FamilyHub(familyPort)
        comms = SystemApps.comms(this)
        exempt = SystemApps.exempt(this, comms)
        if (::server.isInitialized) server.stop()   // service reconnecté sans être détruit : pas de second serveur
        server = EnfantServer(this, this).also { it.start() }
        runCatching { unregisterReceiver(screenReceiver) }
        registerReceiver(screenReceiver, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) })
        if (SystemClock.elapsedRealtime() < 10 * 60_000L) addDiag("reboot", "L'appareil a redémarré")
        reportGap()
        Thread {
            runCatching {
                val meta = getSharedPreferences(EnfantStore.META, MODE_PRIVATE)
                if (!meta.getBoolean("imported", false)) { log.importHistory(this, exempt); meta.edit().putBoolean("imported", true).apply() }
                purgeHistory()
            }
            val startTxt = "Démarrage : ${store.startupInfo}, ${store.phones().size} téléphone(s) de parent appairé(s)"
            main.post { addDiag("start", startTxt) }
        }.start()
        EnfantLog.log("SERVICE", "Protection prête en ${SystemClock.elapsedRealtime() - t0} ms · ${exempt.size} applis toujours permises")
        main.removeCallbacks(tick)
        main.post(tick)
        main.postDelayed({ verifyForeground() }, 800)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        runCatching { familyExec.shutdown() }
        runCatching { unregisterReceiver(screenReceiver) }
        main.removeCallbacksAndMessages(null)
        if (sessionId >= 0 && ::log.isInitialized) log.extend(sessionId, nowMs())
        if (::server.isInitialized) server.stop()
        if (::overlays.isInitialized) overlays.hideAll()
        super.onDestroy()
    }

    // ---------- Appli au premier plan ----------

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) { verifySoon(); return }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        // Nos propres fenêtres (temps écoulé, pavé…) ne changent pas l'appli « à l'écran » ; nos écrans (« Mon contrat ») oui
        if (pkg == packageName && event.className?.toString()?.endsWith("Activity") != true) return
        if (pkg in SystemApps.TRANSIENT || isIme(pkg)) return
        foreground(pkg)
    }

    /** Filet de sécurité : l'appli réellement au premier plan, relue toutes les 4 s et quand les fenêtres changent. */
    private fun verifyForeground() {
        relockIfLeftSettings()
        var top = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull() ?: return
        // Notre écran de blocage est la fenêtre active : l'appli ouverte dessous (appel, SMS…) se lit dans la liste des
        // fenêtres. Sur Android 6, l'appli Téléphone ouverte pendant le couvre-feu restait cachée sous l'écran « C'est
        // l'heure de dormir » : Android n'avait rien signalé d'autre (veille de nuit du 30/11/2026).
        if (top == packageName) top = appWindowBelow() ?: return
        if (top == current || top == packageName || top in SystemApps.TRANSIENT || isIme(top)) return
        EnfantLog.log("APPLI", "Premier plan relu : ${label(top)} (Android n'a rien signalé)")
        foreground(top)
    }

    /**
     * Appli d'une fenêtre d'application à l'écran, sous nos propres fenêtres (null s'il n'y en a pas).
     * La plus haute d'abord (couche), et une appli d'appel, de SMS ou de réveil passe toujours avant : sur Android 6,
     * la liste n'est pas dans l'ordre de l'écran et l'accueil, en premier, cachait l'appli Téléphone ouverte pendant
     * le couvre-feu (veille de nuit du 09/12/2026). En secours, les statistiques d'Android (si l'accès est accordé).
     */
    private fun appWindowBelow(): String? {
        val apps = runCatching {
            windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedByDescending { it.layer }
                .mapNotNull { w -> runCatching { w.root?.packageName?.toString() }.getOrNull() }
                .filter { it != packageName && it !in SystemApps.TRANSIENT && !isIme(it) }
        }.getOrDefault(emptyList())
        return apps.firstOrNull { it in comms } ?: recentComms() ?: apps.firstOrNull()
    }

    /** Une appli d'appel, de SMS ou de réveil passée au premier plan ces 10 dernières secondes (statistiques d'Android). */
    private fun recentComms(): String? = runCatching {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as android.app.usage.UsageStatsManager
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(now - 10_000, now + 1_000)
        val e = android.app.usage.UsageEvents.Event()
        var last: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            @Suppress("DEPRECATION") val fg = e.eventType == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND
            val p = e.packageName
            if (fg && p != null && p != packageName && p !in SystemApps.TRANSIENT && !isIme(p)) last = p
        }
        last?.takeIf { it in comms }
    }.getOrNull()

    private fun foreground(pkg: String) {
        if (pkg == current) { relockIfLeftSettings(); return }
        current = pkg
        // Paramètres déverrouillés par le code parent : ils se reverrouillent dès qu'on en sort
        if (settingsUnlockedUntil > 0L && !SystemApps.isSettings(pkg) && !SystemApps.isInstaller(pkg)) {
            settingsUnlockedUntil = 0L; settingsUnlockedWall = 0L
            EnfantLog.log("CODE", "Paramètres quittés (${label(pkg)}) : de nouveau protégés")
        }
        // Le pavé des Paramètres ne survit pas aux Paramètres : une autre appli au premier plan le referme
        if (pkg != packageName && !SystemApps.isSettings(pkg) && !SystemApps.isInstaller(pkg))
            overlays.closePinIfTitled(setOf("Paramètres protégés", "Installer ou supprimer une appli"))
        EnfantLog.log("APPLI", "${label(pkg)} ($pkg)")
        lastBlockPkg = null
        if (::server.isInitialized && pkg != packageName) server.push(JSONObject().put("event", "app").put("pkg", pkg).put("label", label(pkg)))
        evaluate()
    }

    /**
     * Paramètres déverrouillés mais une autre appli est passée devant sans qu'Android le signale : les statistiques
     * d'utilisation le disent (si l'accès est accordé). Les Paramètres sont alors reverrouillés (appris sur la TV, Box 1.4.68).
     */
    private fun relockIfLeftSettings() {
        if (settingsUnlockedUntil <= 0L || settingsUnlockedWall <= 0L || current?.let { SystemApps.isSettings(it) } != true) return
        val other = runCatching {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as android.app.usage.UsageStatsManager
            val events = usm.queryEvents(settingsUnlockedWall, System.currentTimeMillis() + 1_000)
            val e = android.app.usage.UsageEvents.Event()
            var found: String? = null
            while (found == null && events.hasNextEvent()) {
                events.getNextEvent(e)
                @Suppress("DEPRECATION") val fg = e.eventType == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND
                val p = e.packageName
                if (fg && p != null && p != packageName && p !in SystemApps.TRANSIENT && !SystemApps.isSettings(p) && !SystemApps.isInstaller(p)) found = p
            }
            found
        }.getOrNull() ?: return
        settingsUnlockedUntil = 0L; settingsUnlockedWall = 0L
        EnfantLog.log("CODE", "Paramètres quittés (${label(other)} passé devant, vu dans les statistiques d'Android) : de nouveau protégés")
        evaluate()
    }

    // ---------- Profil : téléphone d'un enfant, ou tablette partagée ----------

    /**
     * L'enfant qui utilise l'appareil : celui choisi, sinon celui fixé par le parent (« toujours Léo »), sinon le seul
     * profil de l'appareil (le téléphone d'un enfant). Plusieurs profils sans choix fixé : tablette partagée.
     */
    private fun profileOf(rules: BoxRules): Profile? =
        store.activeProfile()?.let { id -> rules.profiles.firstOrNull { it.id == id } }
            ?: rules.startProfile()
            ?: rules.profiles.singleOrNull()

    /** Tablette partagée : on demande « Qui utilise la tablette ? » à chaque déverrouillage. */
    private fun shared(rules: BoxRules) = rules.profiles.size > 1 && rules.startProfile() == null

    private fun pickProfile(p: Profile) {
        val rules = store.rules()
        val last = store.lastProfile()?.let { id -> rules.profiles.firstOrNull { it.id == id } }
        val apply = {
            store.setActiveProfile(p.id); lastBlockPkg = null
            EnfantLog.log("PROFIL", "${p.name} choisi sur l'appareil" + if (p.unlimited) " (sans limite)" else "")
            overlays.showBanner("Bonne séance, ${p.name} ${p.emoji}")
            main.postDelayed({ maybeShowContract(store.rules().profiles.firstOrNull { it.id == p.id }) }, 2_000)
            server.push(JSONObject().put("event", "profile").put("id", p.id).put("name", p.name).put("emoji", p.emoji))
            main.post { evaluate() }
        }
        if (ProfileSwitch.needsPin(last, p, store.hasPin()))
            overlays.showPinPad(if (p.unlimited) "Profil ${p.name}" else "Changer de profil : ${p.name}", ::pinError, onSuccess = { apply() }, onCancel = { main.post { evaluate() } })
        else apply()
    }

    /** « Changer d'utilisateur » depuis l'appli (tablette partagée). */
    fun askWhoUses() = main.post {
        val rules = store.rules()
        if (rules.profiles.size < 2 || overlays.whoVisible) return@post
        val last = rules.profiles.firstOrNull { it.id == (store.activeProfile() ?: store.lastProfile()) }
        overlays.showWhoUses(rules.profiles, { p -> whoInfo(rules, p) }, { ProfileSwitch.needsPin(last, it, store.hasPin()) },
            cancelable = store.activeProfile() != null) { pickProfile(it) }
    }

    private fun whoInfo(all: BoxRules, p: Profile): String? {
        if (p.unlimited) return null
        val left = runCatching { leftFor(all, p, nowMs()) }.getOrNull() ?: return null
        return if (left <= 0) "Temps écoulé pour aujourd'hui" else "Encore ${RulesEngine.fmt(left)} aujourd'hui"
    }

    /** Le contrat que le parent a choisi de montrer à l'enfant : une fois par version du contrat. */
    private fun maybeShowContract(p: Profile?, force: Boolean = false) {
        if (p == null || p.unlimited) return
        val k = p.contract
        if (!force && (k == null || !k.showChild || k.paused)) return
        val sig = ContractWizard.signature(p)
        if (!force && store.contractSeen(p.id) == sig) return
        overlays.showContract(p.name, childLines(store.rules(), p),
            onOk = { store.setContractSeen(p.id, sig); server.push(JSONObject().put("event", "contract_seen").put("name", p.name)) },
            onQuestion = { store.setContractSeen(p.id, sig); server.push(JSONObject().put("event", "contract_question").put("name", p.name)) })
    }

    /** Le contrat en phrases simples, pour un téléphone ou une tablette (titre, précision). */
    private fun childLines(rules: BoxRules, p: Profile): List<Pair<String, String>> {
        val r = rules.forProfile(p, 0)
        val week = r.dailyTotalMin
        val weekend = rules.forProfile(p, 5).dailyTotalMin
        val out = mutableListOf<Pair<String, String>>()
        if (week > 0) out += if (weekend == week || weekend == 0) "${RulesEngine.fmt(week * 60_000L)} d'écran par jour" to "Tu es prévenu 5 minutes avant la fin"
            else "${RulesEngine.fmt(week * 60_000L)} d'écran les jours d'école" to "${RulesEngine.fmt(weekend * 60_000L)} le samedi et le dimanche"
        if (r.bedtimeEnabled && r.bedtimeStart != r.bedtimeEnd) out += "Écran éteint à ${RulesEngine.hhmm(r.bedtimeStart)}" to "Jusqu'à ${RulesEngine.hhmm(r.bedtimeEnd)} le lendemain"
        r.apps.filterValues { it.blocked }.keys.take(4).forEach { out += "${label(it)} n'est pas autorisée" to "" }
        r.apps.filterValues { !it.blocked && it.limitMin > 0 }.entries.take(4).forEach { (k, v) -> out += "${label(k)} : ${RulesEngine.fmt(v.limitMin * 60_000L)} par jour" to "" }
        if ((p.contract?.softness ?: 0) > 0) out += "Des bonus sont possibles" to "Ce sont tes parents qui décident"
        out += "Toujours possible" to "Appeler, envoyer un SMS, le réveil"
        return out
    }

    // ---------- Mesure + application des règles ----------

    @Synchronized
    private fun evaluate() {
        if (!::store.isInitialized) return
        val now = nowMs()
        val interactive = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        val locked = runCatching { (getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked }.getOrDefault(false)
        val pkg = if (interactive && !locked) current else null
        val allRules = store.rules()
        val profile = profileOf(allRules)

        // Journal : l'écran d'accueil, les applis toujours permises et les Paramètres ne comptent pas
        val counted = pkg?.takeIf { it !in exempt && !SystemApps.isSettings(it) && !SystemApps.isInstaller(it) && !(overlays.blockVisible && lastBlockPkg == it) }
        if (counted != sessionPkg) {
            if (sessionId >= 0) log.extend(sessionId, now)
            sessionId = if (counted != null) log.open(counted, now, profile?.id ?: "") else -1L
            sessionPkg = counted
        } else if (sessionId >= 0) log.extend(sessionId, now)

        // Un appel sonne, l'enfant appelle, écrit un SMS ou coupe son réveil : rien ne le recouvre, même au couvre-feu
        if (inCall() || (pkg != null && pkg in comms)) {
            if (overlays.blockVisible || overlays.whoVisible || overlays.pinVisible) EnfantLog.log("APPEL", "Fenêtres de protection retirées : ${pkg?.let { label(it) } ?: "appel en cours"}")
            overlays.yieldToCalls(); lastBlockPkg = null
            return
        }

        // Tablette partagée : « Qui utilise la tablette ? » dès le déverrouillage
        if (pkg != null && allRules.enabled && profile == null && shared(allRules)) {
            if (!overlays.whoVisible && !overlays.pinVisible) {
                pauseMedia(); overlays.hideTimer()
                val last = allRules.profiles.firstOrNull { it.id == store.lastProfile() }
                overlays.showWhoUses(allRules.profiles, { p -> whoInfo(allRules, p) }, { ProfileSwitch.needsPin(last, it, store.hasPin()) }, cancelable = false) { pickProfile(it) }
            }
            return
        }
        if (pkg == null) { overlays.hideTimer(); return }
        if (!allRules.enabled) { overlays.hideTimer(); return }
        val rules = allRules.forProfile(profile)
        if (!rules.enabled) { overlays.hideTimer(); return }

        val activeNow = RulesEngine.rulesActive(rules, Stats.minuteOfDay(now), Stats.dayOfWeek(now))
        if (lastActive != null && lastActive != activeNow) {
            val msg = if (activeNow) "Les règles recommencent" else "Temps libre : plus de limites " +
                (if (rules.activeFrom != rules.activeTo) "jusqu'à ${RulesEngine.hhmm(rules.activeFrom)}" else "aujourd'hui")
            overlays.showBanner(msg)
            server.push(JSONObject().put("event", "rules_state").put("active", activeNow).put("message", msg))
        }
        lastActive = activeNow

        if (isProtected(pkg)) { protectSettings(rules, now, pkg); return }
        if (SystemApps.isInstaller(pkg) || pkg in exempt) { overlays.hideTimer(); return }

        val day = Stats.startOfDay(now)
        if (day != warnedDay) { warned.clear(); warnedDay = day; store.purge(day) }
        val ctx = usage(pkg, now, allRules, profile)
        val left = RulesEngine.remaining(rules, rules.apps[pkg], ctx)
        if (rules.showTimer && left != null && left in 1 until 15 * 60_000L) overlays.showTimer("Encore ${RulesEngine.fmt(left)}", urgent = left <= 5 * 60_000L)
        else overlays.hideTimer()

        when (val v = RulesEngine.evaluate(rules, label(pkg), rules.apps[pkg], ctx)) {
            is Verdict.Block -> block(pkg, v, rules)
            is Verdict.Warn -> { val bucket = if (v.remainingMs <= 60_000) "1" else "5"; if (warned.add("$pkg|$bucket")) overlays.showBanner(v.message.replace(" de TV", " d'écran")) }
            Verdict.Allowed -> Unit
        }
    }

    /** Un appel téléphonique sonne ou est en cours (mode audio du téléphone, lisible sans aucune autorisation). */
    private fun inCall(): Boolean = runCatching {
        val m = (getSystemService(Context.AUDIO_SERVICE) as AudioManager).mode
        m == AudioManager.MODE_RINGTONE || m == AudioManager.MODE_IN_CALL || (Build.VERSION.SDK_INT >= 30 && m == AudioManager.MODE_CALL_SCREENING)
    }.getOrDefault(false)

    private fun usage(pkg: String, now: Long, allRules: BoxRules, profile: Profile?): UsageContext {
        val day = Stats.startOfDay(now)
        val totals = log.totals(day, now, if (allRules.profiles.isEmpty()) null else profile?.id ?: "").filterKeys { it !in exempt }
        // Temps et bonus du même enfant sur ses autres appareils (TV, autre tablette…) : un seul temps d'écran par jour
        val fam = family.others(profile?.id, now)
        return UsageContext(
            minuteOfDay = Stats.minuteOfDay(now), dayOfWeek = Stats.dayOfWeek(now),
            usedMs = totals[pkg] ?: 0L, totalMs = totals.values.sum() + fam[0],
            bonusMs = store.bonusMs(day, pkg), totalBonusMs = store.bonusMs(day, "*") + fam[1],
            scheduleOverride = store.overrideUntil(pkg) > now, bedtimeOverride = store.overrideUntil("*") > now
        )
    }

    /** Accorde [ms] sur [pkg] en levant toutes les règles qui bloquent (une seule autorisation suffit, comme sur la TV). */
    private fun grant(pkg: String, ms: Long, fallback: String, by: String = "code parent") {
        val now = nowMs()
        val allRules = store.rules()
        val profile = profileOf(allRules)
        val rules = allRules.forProfile(profile)
        val g = RulesEngine.grants(rules, label(pkg), rules.apps[pkg], usage(pkg, now, allRules, profile), ms)
            .ifEmpty { if (fallback == Verdict.KIND_BLOCKED) emptyMap() else mapOf(fallback to ms) }
        for ((k, amount) in g) when (k) {
            Verdict.KIND_TOTAL -> { store.addBonus(Stats.startOfDay(now), "*", amount); profile?.let { family.addBonus(it.id, amount); live.soon() } }
            Verdict.KIND_SCHEDULE -> store.setOverride(pkg, now + amount)
            Verdict.KIND_BEDTIME -> store.setOverride("*", now + amount)
            else -> store.addBonus(Stats.startOfDay(now), pkg, amount)
        }
        // Les demandes en attente pour ce qui vient d'être levé sont réglées (sinon la notification restait chez le parent)
        val reqs = store.requests()
        val closed = reqs.filter { r -> r.optString("status") == "pending" &&
            (r.optString("pkg") == pkg || r.optString("kind") in setOf(Verdict.KIND_TOTAL, Verdict.KIND_BEDTIME).intersect(g.keys)) }
        if (closed.isNotEmpty()) {
            closed.forEach { it.put("status", "accepted").put("by", by).put("minutes", (ms / 60_000L).toInt()) }
            store.saveRequests(reqs)
            closed.forEach { server.push(JSONObject(it.toString()).put("event", "request_update")) }
        }
        if (g.size > 1 || g.values.any { it > ms }) addDiag("grant", "Autorisation pour ${label(pkg)} : " + g.entries.joinToString(" + ") { "${it.key} ${RulesEngine.fmt(it.value)}" })
    }

    private fun block(pkg: String, v: Verdict.Block, rules: BoxRules) {
        pauseMedia()
        if (overlays.pinVisible) return   // le parent est en train de valider : on ne recouvre pas le pavé
        val again = lastBlockPkg == pkg && overlays.blockVisible
        act(GLOBAL_ACTION_HOME, "${label(pkg)} bloquée : ${v.title}", log = !again)
        if (again) return
        EnfantLog.log("BLOCAGE", "${label(pkg)} : ${v.title} · ${v.reason}")
        lastBlockPkg = pkg
        val title = v.title.replace("Temps de TV terminé", "C'est fini pour aujourd'hui")
        val reason = v.reason.replace("La TV est disponible", "L'écran est disponible")
        val pending = store.requests().any { it.optString("pkg") == pkg && it.optString("status") == "pending" && it.optString("kind") == v.kind }
        val parent: (() -> Unit)? = if (store.hasPin() && v.kind != Verdict.KIND_BLOCKED) ({ parentUnlock(pkg, v) }) else null
        val call: (() -> Unit)? = if (SystemApps.canCall(this)) ({ overlays.hideBlock(); SystemApps.openDialer(this) }) else null
        val canRequest = v.canRequest && store.phones().isNotEmpty()
        fun show(p: Boolean): Unit = overlays.showBlock(title, reason, canRequest, rules.requestMinutes, p, parent, call, onDone = { act(GLOBAL_ACTION_HOME, "J'ai compris", log = false) }) {
            requestTime(pkg, v.kind, rules.requestMinutes)
            show(true)
        }
        show(pending)
    }

    /** Code parent tapé sur l'appareil : 30 minutes de plus, puis retour direct dans l'appli. */
    private fun parentUnlock(pkg: String, v: Verdict.Block) {
        overlays.hideBlock()
        overlays.showPinPad("Continuer (+30 min)", ::pinError,
            onSuccess = {
                grant(pkg, 30 * 60_000L, v.kind)
                lastBlockPkg = null
                overlays.showBanner("Code parent accepté : +30 min sur ${label(pkg)}")
                server.push(JSONObject().put("event", "parent_unlock").put("pkg", pkg).put("label", label(pkg)).put("minutes", 30).put("at", nowMs()))
                launch(pkg)
            },
            onCancel = { lastBlockPkg = null; main.post { evaluate() } })
    }

    /** Code parent : null si bon, sinon le message (essais restants, pause en cours). Jamais les chiffres dans le journal. */
    private fun pinError(pin: String): String? {
        val r = store.tryPin(pin)
        if (r == PinThrottle.Result.Ok) return null
        if (r is PinThrottle.Result.Locked && r.fails > 0) addDiag("pin", "${r.fails} codes parent faux sur l'appareil : pause de ${RulesEngine.fmt(r.ms)}")
        if (r is PinThrottle.Result.Wrong) addDiag("pin", "Code parent faux tapé sur l'appareil · encore ${r.triesLeft} essai(s) avant une pause")
        return PinThrottle.message(r)
    }

    @Volatile private var selfUpdateUntil = 0L
    fun allowSelfUpdate() { selfUpdateUntil = nowMs() + 3 * 60_000L }

    private fun isProtected(pkg: String) = SystemApps.isSettings(pkg) || (SystemApps.isInstaller(pkg) && nowMs() > selfUpdateUntil)

    private fun protectSettings(rules: BoxRules, now: Long, pkg: String) {
        overlays.hideTimer()
        if (!rules.protectSettings || !store.hasPin() || now < settingsUnlockedUntil || overlays.pinVisible) return
        val title = if (SystemApps.isInstaller(pkg)) "Installer ou supprimer une appli" else "Paramètres protégés"
        overlays.showPinPad(title, ::pinError,
            onSuccess = { settingsUnlockedUntil = nowMs() + 5 * 60_000; settingsUnlockedWall = System.currentTimeMillis() },
            onCancel = { act(GLOBAL_ACTION_BACK, "$title : code parent annulé"); act(GLOBAL_ACTION_HOME, "$title : code parent annulé") })
    }

    // ---------- Demandes de temps ----------

    private fun requestTime(pkg: String, kind: String, minutes: Int) {
        val req = JSONObject().put("id", UUID.randomUUID().toString()).put("pkg", pkg).put("label", label(pkg))
            .put("kind", kind).put("minutes", minutes).put("at", nowMs()).put("status", "pending")
            .put("profileName", profileOf(store.rules())?.name ?: "")
        store.saveRequests(store.requests().filterNot { it.optString("pkg") == pkg && it.optString("status") == "pending" } + req)
        EnfantLog.log("DEMANDE", "${label(pkg)} : $minutes min demandées ($kind)")
        server.push(JSONObject(req.toString()).put("event", "request"))
    }

    /**
     * « Demander du temps » depuis l'écran « Mon contrat » : du temps d'écran en plus pour la journée.
     * Renvoie le message à afficher. Une seule demande à la fois.
     */
    fun requestFromHome(): String {
        if (!::store.isInitialized) return "La protection n'est pas encore active."
        if (store.phones().isEmpty()) return "Aucun téléphone de parent n'est appairé : la demande ne peut pas partir."
        if (store.requests().any { it.optString("status") == "pending" && it.optString("pkg") == packageName })
            return "Ta demande est déjà partie : tes parents vont répondre."
        requestTime(packageName, Verdict.KIND_TOTAL, store.rules().requestMinutes)
        return "Demande envoyée à tes parents."
    }

    private fun respond(id: String, accept: Boolean, minutes: Int, by: String): JSONObject {
        val r0 = store.requests().firstOrNull { it.optString("id") == id } ?: return err("Demande introuvable")
        if (r0.optString("status") != "pending") return err("Demande déjà traitée")
        val pkg = r0.optString("pkg")
        if (accept) grant(pkg, minutes.coerceIn(1, 240) * 60_000L, r0.optString("kind"), by)
        val list = store.requests()
        val r = list.firstOrNull { it.optString("id") == id } ?: r0
        r.put("status", if (accept) "accepted" else "refused").put("by", by).put("minutes", minutes)
        store.saveRequests(list)
        lastBlockPkg = null
        server.push(JSONObject(r.toString()).put("event", "request_update"))
        if (accept && pkg != packageName) {
            // L'appli est rouverte PENDANT que l'écran de blocage est encore affiché : Android 13 et plus refusent
            // l'ouverture d'une appli par un service sans fenêtre visible (l'enfant restait sur l'accueil, veille de
            // nuit du 30/11/2026, Android 13 et 17). L'écran se retire ensuite, et on réessaie une fois si besoin.
            main.post { launch(pkg) }
            main.postDelayed({
                overlays.hideBlock()
                overlays.showBanner("Demande acceptée : +$minutes min")
                if (current != pkg) launch(pkg)
            }, 700)
        } else {
            overlays.hideBlock()
            overlays.showBanner(if (accept) "Demande acceptée : +$minutes min" else "Demande refusée")
        }
        return JSONObject().put("ok", true)
    }

    // ---------- Écran allumé / éteint ----------

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    EnfantLog.log("ÉCRAN", "Écran éteint · ${current?.let { label(it) } ?: "?"} au premier plan")
                    overlays.hideTimer()
                    if (shared(store.rules())) store.setActiveProfile(null)   // tablette partagée : on redemandera qui l'utilise
                    main.post { evaluate() }
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    // Déverrouillé : le temps passé sur la TV et les autres appareils est relu avant tout
                    if (i.action == Intent.ACTION_USER_PRESENT && ::family.isInitialized) { family.soon(); familyTick() }
                    main.post { evaluate() }
                }
            }
        }
    }

    // ---------- Mise à jour automatique ----------

    private val updater by lazy { fr.paul.telecommande.shared.Updater(this, "enfant") }
    private var lastUpdateCheck = 0L
    @Volatile private var pendingUpdate = false
    private var lastOffer = 0L

    /** Vérifie 4 fois par jour au plus ; propose la mise à jour sur l'écran d'accueil, jamais par-dessus une appli. */
    private fun maybeOfferUpdate() {
        val now = nowMs()
        if (now - lastUpdateCheck > 6 * 3600_000L) {
            lastUpdateCheck = now
            kotlin.concurrent.thread { pendingUpdate = runCatching { updater.check() != null }.getOrDefault(false) }
        }
        if (!pendingUpdate || now - lastOffer < 12 * 3600_000L) return
        val home = runCatching { packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName }.getOrNull()
        if (current != null && current == home && !overlays.blockVisible && !overlays.pinVisible) {
            lastOffer = now
            EnfantLog.log("MISE À JOUR", "Nouvelle version proposée à l'écran (écran d'accueil)")
            runCatching { startActivity(Intent(this, UpdateActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    // ---------- Outils ----------

    private fun act(action: Int, reason: String, log: Boolean = true): Boolean {
        if (log) EnfantLog.log("ACTION", "Envoie « ${when (action) { GLOBAL_ACTION_HOME -> "Accueil"; GLOBAL_ACTION_BACK -> "Retour"; else -> "action $action" }} » · $reason")
        return performGlobalAction(action)
    }

    private fun pauseMedia() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (!am.isMusicActive) return
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        EnfantLog.log("ACTION", "Pause envoyée à ${current?.let { label(it) } ?: "l'appli à l'écran"}")
    }

    private fun launch(pkg: String) {
        packageManager.getLaunchIntentForPackage(pkg)?.let { runCatching { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }

    private fun isIme(pkg: String): Boolean = runCatching {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).enabledInputMethodList.any { it.packageName == pkg }
    }.getOrDefault(false)

    fun label(pkg: String): String = labels.getOrPut(pkg) {
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
    }

    private fun addDiag(kind: String, text: String) {
        val e = JSONObject().put("kind", kind).put("text", text).put("at", nowMs()).put("app", current ?: "")
        EnfantLog.log("DÉCISION", "[$kind] $text")
        if (::store.isInitialized) store.addDiag(e)
        if (::server.isInitialized) server.push(JSONObject(e.toString()).put("event", "diag"))
    }

    private fun err(m: String) = JSONObject().put("ok", false).put("error", m)

    // ---------- Pour l'écran « Mon contrat » ----------

    /** Ce que voit l'enfant : son prénom, le temps qui reste, les règles du jour. Null tant que rien n'est réglé. */
    fun childSummary(): JSONObject? {
        if (!::store.isInitialized) return null
        val all = store.rules()
        val p = profileOf(all)
        val now = nowMs()
        val rules = all.forProfile(p)
        val o = JSONObject().put("name", p?.name ?: "").put("emoji", p?.emoji ?: "").put("id", p?.id ?: "").put("phones", store.phones().size)
            .put("enabled", all.enabled && rules.enabled).put("shared", shared(all))
        if (!o.getBoolean("enabled")) return o
        val day = Stats.startOfDay(now)
        // Temps du jour tous écrans confondus (TV et autres appareils de l'enfant compris)
        val fam = family.others(p?.id, now)
        val used = log.totals(day, now, if (all.profiles.isEmpty()) null else p?.id ?: "").filterKeys { it !in exempt }.values.sum() + fam[0]
        val left = leftFor(all, p, now)
        o.put("usedMs", used).put("leftMs", left ?: -1L).put("limitMs", if (rules.dailyTotalMin > 0) rules.dailyTotalMin * 60_000L + store.bonusMs(day, "*") + fam[1] else -1L)
        o.put("lines", JSONArray().apply { p?.let { childLines(all, it) }?.forEach { (t, s) -> put(JSONObject().put("title", t).put("sub", s)) } })
        o.put("pending", store.requests().any { it.optString("status") == "pending" && it.optString("pkg") == packageName })
        return o
    }

    /** « Lire mon contrat » depuis l'écran de l'appli. */
    fun showContractNow() = main.post { maybeShowContract(profileOf(store.rules()), force = true) }

    // ---------- Commandes des téléphones des parents ----------

    override fun showPairingCode(code: String, durationMs: Long) { overlays.showPairingCode(code, durationMs) }
    override fun hidePairingCode() { overlays.hidePairingCode() }
    override fun pendingPin(): Pair<String, String>? = overlays.pendingPin

    override fun approvePairing(onOk: () -> Unit, onCancel: () -> Unit) {
        addDiag("pair", "Un nouveau téléphone demande à être appairé")
        overlays.showPinPad("Appairer un nouveau téléphone ?", ::pinError, onSuccess = onOk, onCancel = onCancel)
    }

    override fun command(cmd: String, req: JSONObject, phoneName: String, phoneFp: String): JSONObject {
        if (cmd !in QUIET_COMMANDS) EnfantLog.log("TÉLÉPHONE", "$phoneName → $cmd")
        return when (cmd) {
            "status" -> status()
            "usage" -> usageReport(req.optLong("from"), req.optLong("to", nowMs()), req.optString("profile").take(64).ifBlank { null })
            "history" -> history(req.optLong("after"), phoneFp)
            "history_ack" -> { historyAck(phoneFp, req.optLong("upto")); JSONObject().put("ok", true) }
            "history_reply" -> { historyReply(req); JSONObject().put("ok", true) }
            "apps" -> JSONObject().put("ok", true).put("apps", JSONArray().apply {
                val icons = req.optBoolean("icons")
                SystemApps.launchable(this@EnfantService, exempt).map { it to label(it) }.sortedBy { it.second.lowercase() }
                    .forEach { (p, l) -> put(JSONObject().put("pkg", p).put("label", l).apply { if (icons) iconB64(p)?.let { put("icon", it) } }) }
            })
            "message" -> {
                overlays.showMessage(req.optString("emoji", "📣"), req.optString("title"), req.optString("text")) {
                    server.push(JSONObject().put("event", "message_seen").put("title", req.optString("title")).put("at", nowMs()))
                }
                JSONObject().put("ok", true)
            }
            "set_profile" -> {
                val id = req.optString("id").ifBlank { null }
                EnfantLog.log("PROFIL", (store.rules().profiles.firstOrNull { it.id == id }?.name ?: "aucun") + " choisi depuis $phoneName")
                store.setActiveProfile(id); lastBlockPkg = null
                if (id != null) overlays.hideWho()   // choisi depuis le téléphone du parent : « Qui utilise la tablette ? » se referme
                main.post { evaluate() }
                JSONObject().put("ok", true)
            }
            "diag" -> JSONObject().put("ok", true).put("events", JSONArray(store.diag()))
            "box_log" -> JSONObject().put("ok", true).put("log", EnfantLog.tail(req.optInt("max", 800_000).coerceIn(10_000, 1_500_000)))
                .put("state", stateLine()).put("diag", JSONArray(store.diag())).put("learn", JSONArray())
            "get_rules" -> JSONObject().put("ok", true).put("rules", store.rules().toJson()).put("hasPin", store.hasPin())
                .put("myPin", store.phonePins().containsKey(phoneFp))
            "set_rules" -> setRules(req, phoneName, phoneFp)
            "set_pin" -> {
                if (store.setPhonePin(phoneFp, req.optString("pinHash"))) EnfantLog.log("RÈGLES", "Code parent de $phoneName enregistré")
                JSONObject().put("ok", true).put("pins", store.phonePins().size)
            }
            "pin_pending" -> JSONObject().put("ok", true).apply {
                overlays.pendingPin?.let { (id, title) -> put("pin", id); put("title", title); overlays.pinPadState()?.let { put("pad", it) } }
            }
            "pin_approve" -> {
                val ok = overlays.approvePin(req.optString("id"), req.optString("title"))
                if (ok) store.pinThrottle.clear()   // le parent s'est identifié sur son téléphone : la pause ne vise que l'enfant
                addDiag("pin", (if (ok) "Code parent validé depuis le téléphone" else "Validation du téléphone refusée") + " ($phoneName) : ${overlays.lastApproveInfo}")
                if (!ok) overlays.pinRefusedElsewhere("", "Validation du téléphone refusée : la demande a changé. Revalidez sur le téléphone ou tapez le code ici.")
                JSONObject().put("ok", ok).apply { if (!ok) put("error", "Demande annulée ou expirée sur l'appareil") }
            }
            "pin_failed" -> {
                val shown = overlays.pinRefusedElsewhere(req.optString("id").take(64), "Code refusé sur le téléphone du parent. Réessayez sur le téléphone ou tapez le code ici.")
                addDiag("pin", "Code parent faux tapé sur le téléphone ($phoneName)" + if (shown) " · affiché sur l'appareil" else "")
                JSONObject().put("ok", true).put("shown", shown)
            }
            "bonus" -> {
                val now = nowMs()
                val pkg = req.optString("pkg", "*").ifBlank { "*" }
                val minutes = req.optInt("minutes").coerceIn(1, 240)
                store.addBonus(Stats.startOfDay(now), pkg, minutes * 60_000L)
                if (pkg == "*") profileOf(store.rules())?.let { family.addBonus(it.id, minutes * 60_000L); live.soon() }   // aussi sur ses autres appareils
                val shown = lastBlockPkg ?: current
                if (pkg == "*" && shown != null) {
                    val all = store.rules(); val p = profileOf(all); val rules = all.forProfile(p)
                    // …et la limite propre de l'appli à l'écran s'allonge d'autant, atteinte ou pas (le bonus vaut pour elle)
                    RulesEngine.appShareOfBonus(rules, label(shown), rules.apps[shown], usage(shown, now, all, p), minutes * 60_000L)
                        ?.let { store.addBonus(Stats.startOfDay(now), shown, it) }
                }
                overlays.hideBlock(); lastBlockPkg = null
                val reason = req.optString("reason"); val who = profileOf(store.rules())?.name
                if (reason.isNotBlank()) overlays.showReward("Bravo${if (who != null) " $who" else ""} ! +$minutes min", reason)
                else overlays.showBanner("Bonus : +$minutes min" + if (pkg == "*") "" else " sur ${label(pkg)}")
                JSONObject().put("ok", true)
            }
            "set_family" -> {
                family.setMembers(FamilyMember.listFrom(req.optJSONArray("members")))
                familyTick()
                JSONObject().put("ok", true).put("members", family.members().size)
            }
            "requests" -> JSONObject().put("ok", true).put("requests", JSONArray(store.requests()))
            "respond" -> respond(req.optString("rid"), req.optBoolean("accept"), req.optInt("minutes", 15), phoneName)
            "unpair" -> { store.removePhone(phoneFp); JSONObject().put("ok", true) }
            "update_channel" -> { fr.paul.telecommande.shared.Updater.setTrial(this, req.optBoolean("essai")); JSONObject().put("ok", true) }
            // Fonctions de la TV (programmes, reprise, lecteur) : rien à faire sur un téléphone, réponses vides
            "programs" -> JSONObject().put("ok", true).put("programs", JSONArray())
            "prog_report" -> JSONObject().put("ok", true).put("apps", JSONArray())
                .put("perms", JSONObject().put("media", false).put("guide", false).put("guideAvailable", false))
            "prog_diag_result" -> JSONObject().put("ok", true).put("until", 0).put("lines", JSONArray())
            "continue_watching" -> JSONObject().put("ok", true).put("items", JSONArray())
            else -> err("Commande inconnue")
        }
    }

    private fun setRules(req: JSONObject, phoneName: String, phoneFp: String): JSONObject {
        val incoming = BoxRules.fromJson(req.optJSONObject("rules"))
        val stored = store.rules()
        if (incoming.pinHash.isNotBlank()) store.setPhonePin(phoneFp, incoming.pinHash)
        incoming.pinHash = ""
        val base = if (req.has("base")) req.optLong("base") else null
        if (RulesSync.isConflict(stored.version, base)) {
            EnfantLog.log("RÈGLES", "Changement de $phoneName refusé : copie dépassée ($base < ${stored.version})")
            return JSONObject().put("ok", true).put("conflict", true).put("rules", store.rules().toJson()).put("version", stored.version)
        }
        synchronized(rulesLock) {
            incoming.version = RulesSync.nextVersion(store.rules().version, incoming.version)
            store.saveRules(incoming)
        }
        family.soon()   // le nouveau contrat part tout de suite vers la TV et les autres appareils
        lastBlockPkg = null
        main.post { evaluate(); maybeShowContract(profileOf(incoming)) }
        EnfantLog.log("RÈGLES", "Règles v${incoming.version} reçues de $phoneName (${incoming.profiles.size} profil(s), " + if (incoming.enabled) "actives)" else "désactivées)")
        server.push(JSONObject().put("event", "rules").put("version", incoming.version).put("by", phoneName))
        return JSONObject().put("ok", true).put("version", incoming.version)
    }

    private fun status(): JSONObject {
        val now = nowMs()
        val day = Stats.startOfDay(now)
        val totals = log.totals(day, now).filterKeys { it !in exempt }
        val pkg = current?.takeIf { it != packageName }
        val all = store.rules()
        return JSONObject().put("ok", true).put("kind", EnfantServer.KIND)
            // Le téléphone du parent nomme l'appareil tout seul : « Tablette de Léo » ou « Téléphone de Léo »
            .put("form", if (resources.configuration.smallestScreenWidthDp >= 600) "tablette" else "telephone")
            .put("errorsCaught", EnfantLog.rattrapees)
            .put("clock", JSONObject().put("offsetMs", clock.offsetMs).put("jumps", clockJumps).put("last", lastClockJump).put("auto", autoTime()))
            .put("pkg", pkg ?: "").put("label", pkg?.let { label(it) } ?: "")
            .put("interactive", (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive)
            .put("todayTotal", totals.values.sum())
            .put("today", JSONObject(totals as Map<*, *>))
            .put("labels", JSONObject(totals.keys.associateWith { label(it) } as Map<*, *>))
            .put("media", JSONObject.NULL)
            .put("pending", JSONArray(store.requests().filter { it.optString("status") == "pending" }))
            .put("perms", JSONObject().put("media", false).put("encrypted", store.encrypted).put("usage", usageAccess()))
            .put("rulesVersion", all.version)
            .put("profile", profileOf(all)?.toJson() ?: JSONObject.NULL)
            .put("profileUsage", profileUsage(now))
            .put("family", familyState())
            .put("overlays", overlays.state())
    }

    private fun usageAccess(): Boolean = runCatching {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName) == android.app.AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    private fun leftFor(all: BoxRules, p: Profile?, now: Long): Long? {
        if (!all.enabled) return null
        val r = all.forProfile(p)
        if (!r.enabled) return null
        return RulesEngine.remaining(r, null, usage("", now, all, p))
    }

    private fun profileUsage(now: Long): JSONObject {
        val all = store.rules()
        val day = Stats.startOfDay(now)
        val o = JSONObject()
        o.put("*", JSONObject().put("ms", log.totals(day, now).filterKeys { it !in exempt }.values.sum())
            .put("left", if (all.profiles.isEmpty()) leftFor(all, null, now) ?: -1L else -1L))
        all.profiles.forEach { p ->
            val fam = family.others(p.id, now)
            o.put(p.id, JSONObject().put("ms", log.totals(day, now, p.id).filterKeys { it !in exempt }.values.sum()).put("left", leftFor(all, p, now) ?: -1L)
                // Temps du même enfant sur ses autres appareils (compris dans « left »)
                .put("family", fam[0]).put("familyBonus", fam[1])
                .put("familyDetail", JSONObject().apply { family.detail(p.id, now).forEach { (n, ms) -> put(n, ms) } }))
        }
        return o
    }

    /** Autres appareils de la famille et dernier échange avec chacun (pour le téléphone du parent). */
    private fun familyState(): JSONObject = JSONObject().put("members", JSONArray().apply {
        family.members().forEach { m -> put(JSONObject().put("name", m.name).put("fp", m.fp).put("last", family.lastOk(m.fp)).put("out", family.lastOut(m.fp)).put("error", family.lastError(m.fp))) }
    })

    private fun usageReport(from: Long, to: Long, profile: String?): JSONObject {
        val sessions = log.sessions(from, to).filter { it.pkg !in exempt && (profile == null || it.profile == profile) }
        val totals = Stats.totals(sessions, from, to)
        val days = ((to - from) / (24 * 3600_000L)).toInt().coerceIn(1, 31)
        val daily = JSONArray()
        var d = Stats.startOfDay(from)
        while (d < to) { val e = Stats.addDays(d, 1); daily.put(Stats.totals(sessions, d, minOf(e, to)).values.sum()); d = e }
        return JSONObject().put("ok", true)
            .put("byApp", JSONObject(totals as Map<*, *>))
            .put("labels", JSONObject(totals.keys.associateWith { label(it) } as Map<*, *>))
            .put("hourly", JSONArray(Stats.hourly(sessions, Stats.startOfDay(from), days).toList()))
            .put("daily", daily)
            .put("since", log.first() ?: JSONObject.NULL)
            .put("sessions", JSONArray().apply {
                sessions.takeLast(MAX_SESSIONS).forEach { s ->
                    val a = maxOf(s.start, from); val b = minOf(s.end, to)
                    if (b > a) put(JSONArray().put(s.pkg).put(a).put(b))
                }
            })
            .put("profile", profile ?: "")
    }

    private fun stateLine(): String = runCatching {
        val rules = store.rules(); val p = profileOf(rules)
        val v = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
        "Appli enfant $v · à l'écran : ${current?.let { label(it) } ?: "?"} · profil : ${p?.name ?: "aucun"} · " +
            "contrat ${if (rules.enabled) "actif" else "désactivé"} (${rules.profiles.size} profils) · ${store.phones().size} téléphone(s) de parent · fils ${Thread.activeCount()}"
    }.getOrDefault("état ?")

    private fun iconB64(pkg: String): String? = runCatching {
        val dr = packageManager.getApplicationIcon(pkg)
        val bmp = android.graphics.Bitmap.createBitmap(192, 192, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp); dr.setBounds(0, 0, 192, 192); dr.draw(c)
        val out = java.io.ByteArrayOutputStream(); bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
    }.getOrNull()

    companion object {
        const val MAX_SESSIONS = 3000
        @Volatile var instance: EnfantService? = null
            private set

        /** Commandes de lecture : pas notées une par une dans le journal. */
        private const val K_LEDGER = "history_ledger"
        val QUIET_COMMANDS = setOf("status", "usage", "history", "history_ack", "history_reply", "apps", "diag", "box_log", "get_rules", "pin_pending", "requests", "programs", "prog_report")

        fun enabled(ctx: Context): Boolean =
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)?.contains(ctx.packageName + "/") == true

    }
}
