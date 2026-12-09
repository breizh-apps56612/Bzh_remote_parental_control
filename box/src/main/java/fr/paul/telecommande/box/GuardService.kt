package fr.paul.telecommande.box

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import fr.paul.telecommande.shared.BoxRules
import fr.paul.telecommande.shared.FamilyHub
import fr.paul.telecommande.shared.FamilyMember
import fr.paul.telecommande.shared.EpisodeEnd
import fr.paul.telecommande.shared.GraceKey
import fr.paul.telecommande.shared.ProtectedApps
import fr.paul.telecommande.shared.RulesEngine
import fr.paul.telecommande.shared.UsageContext
import fr.paul.telecommande.shared.Verdict
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Cœur de l'appli Box. Service au premier plan, SANS accessibilité (Play Protect bloque l'installation hors Play Store
 * des applis qui la demandent). Deux autorisations : « Accès aux données d'utilisation » et « Afficher par-dessus
 * d'autres applis ». Il :
 *  - repère l'appli au premier plan (statistiques d'utilisation d'Android, relues chaque seconde) ;
 *  - mesure le temps par appli et applique les règles du parent (limites, horaires, couvre-feu) ;
 *  - affiche le compte à rebours, l'écran « Temps écoulé » et la demande de temps ;
 *  - protège les Paramètres de la box par le code parent ;
 *  - répond aux téléphones appairés (serveur local chiffré).
 */
class GuardService : android.app.Service() {

    // ---------- Sans accessibilité : ce que l'ancien service lisait à l'écran n'existe plus ----------
    // Lecture de l'écran (classification, « épisode suivant », saisie de texte), gestes et touches de la télécommande :
    // indisponibles. Les fonctions qui s'en servaient tombent d'elles-mêmes sur « rien trouvé ».
    private val windows: List<android.view.accessibility.AccessibilityWindowInfo> get() = emptyList()
    private val rootInActiveWindow: android.view.accessibility.AccessibilityNodeInfo? get() = null
    private var serviceInfo: android.accessibilityservice.AccessibilityServiceInfo? = null
    @Suppress("UNUSED_PARAMETER") private fun findFocus(focus: Int): android.view.accessibility.AccessibilityNodeInfo? = null
    @Suppress("UNUSED_PARAMETER") private fun dispatchGesture(g: Any, a: Any?, b: Any?): Boolean = false

    /** Seule action système encore possible : revenir à l'accueil (l'autorisation de superposition permet d'ouvrir une activité). */
    private fun performGlobalAction(action: Int): Boolean = when (action) {
        GLOBAL_ACTION_HOME -> runCatching {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
        }.getOrDefault(false)
        else -> false
    }

    override fun onBind(intent: Intent?): android.os.IBinder? = null

    @Volatile private var started = false

    override fun onCreate() {
        super.onCreate()
        goForeground()
        if (!Permissions.ready(this)) {
            BoxLog.init(this)
            BoxLog.log("SERVICE", "Autorisations manquantes (données d'utilisation : ${Permissions.usage(this)}, superposition : ${Permissions.overlay(this)}) : protection non démarrée")
            runCatching { BoxStore.get(this).let { if (it.guardRunning()) { it.setGuardRunning(false) } } }
            stopSelf(); return
        }
        started = true
        onServiceConnected()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        return START_STICKY
    }

    /** Notification obligatoire d'un service au premier plan (Android 8+) : discrète, sans son. */
    private fun goForeground() = runCatching {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val b = if (android.os.Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(android.app.NotificationChannel("protection", "Protection", android.app.NotificationManager.IMPORTANCE_MIN))
            android.app.Notification.Builder(this, "protection")
        } else @Suppress("DEPRECATION") android.app.Notification.Builder(this)
        val n = b.setSmallIcon(R.drawable.ic_launcher).setContentTitle(getString(R.string.app_name)).setContentText("Protection active")
            .setOngoing(true).build()
        if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(1, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
    }

    // ---------- Appli au premier plan : statistiques d'utilisation, relues chaque seconde ----------

    private var usageCursor = 0L
    private val pollForeground = object : Runnable {
        override fun run() {
            runCatching { readUsageEvents() }
            if (!Permissions.ready(this@GuardService)) { permissionsLost(); return }
            main.postDelayed(this, 1_000)
        }
    }

    /** Dernière appli passée au premier plan depuis la lecture précédente (événements « reprise d'activité » d'Android). */
    private fun readUsageEvents() {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as android.app.usage.UsageStatsManager
        val now = System.currentTimeMillis()
        val from = if (usageCursor == 0L) now - 10 * 60_000L else usageCursor - 2_000
        val events = usm.queryEvents(from, now + 1_000)
        val e = android.app.usage.UsageEvents.Event()
        var lastPkg: String? = null; var lastCls: String? = null; var lastAt = 0L
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            @Suppress("DEPRECATION")
            if (e.eventType == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND && e.timeStamp >= lastAt) {
                lastPkg = e.packageName; lastCls = e.className; lastAt = e.timeStamp
            }
        }
        usageCursor = now
        val pkg = lastPkg ?: return
        if (lastAt <= lastForegroundAt) return
        lastForegroundAt = lastAt
        if (pkg == packageName) { if (lastCls?.endsWith("Activity") == true) { ownActivityOnTop = true; hideBadge() }; return }
        if (pkg in TRANSIENT || isIme(pkg)) return
        ownActivityOnTop = false
        lastInteraction = nowMs()
        foreground(pkg, lastCls)
    }
    private var lastForegroundAt = 0L

    /** Autorisation retirée dans les Paramètres : le parent est prévenu, comme quand l'accessibilité était coupée. */
    private fun permissionsLost() {
        main.removeCallbacks(tick)
        runCatching {
            if (::store.isInitialized) { store.setAliveAt(nowMs()); store.setGuardRunning(false) }
            if (::server.isInitialized) {
                addDiag("protection_off", "La protection a été désactivée sur la TV (autorisation retirée dans les Paramètres). " +
                    "Le contrôle parental ne s'applique plus jusqu'à sa réactivation.")
                server.flush(1_500)
            }
        }
        stopSelf()
    }

    lateinit var overlays: Overlays
        private set
    private lateinit var store: BoxStore
    private lateinit var log: UsageLog
    private lateinit var server: Server
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var current: String? = null
    private var sessionId = -1L
    private var sessionPkg: String? = null
    /** Profil de la session en cours : un changement de profil dans la même appli ouvre une nouvelle session. */
    private var sessionProfile = ""
    private var settingsUnlockedUntil = 0L
    /** Heure murale du déverrouillage des Paramètres (repère des statistiques d'utilisation d'Android). */
    private var settingsUnlockedWall = 0L
    private var lastBlockPkg: String? = null
    private val warned = HashSet<String>()
    private var warnedDay = 0L
    private val labels = HashMap<String, String>()
    private var exempt: Set<String> = emptySet()

    private val tick = object : Runnable {
        override fun run() { watchClock(); verifyForeground(); evaluate(); maybeOfferUpdate(); heartbeat(); familyTick(); liveTick(); historyTick(); main.postDelayed(this, 4_000) }
    }

    // ---------- Famille : téléphones et tablettes des enfants, temps et contrat partagés sur le Wi-Fi ----------

    private lateinit var family: FamilyHub
    /** Échanges avec les appareils des enfants : jamais sur le fil principal, un seul à la fois. */
    private val familyExec = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "famille").apply { isDaemon = true } }
    /** Règles changées par un téléphone ou reprises d'un appareil d'enfant : une seule écriture à la fois. */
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
                next.version = fr.paul.telecommande.shared.RulesSync.nextVersion(cur.version, System.currentTimeMillis())
                store.saveRules(next)
                next
            }
            BoxLog.log("FAMILLE", "Contrat ou horaires plus récents repris de $from (règles v${r.version})")
            server.push(JSONObject().put("event", "rules").put("version", r.version).put("by", from))
            main.post { lastBlockPkg = null; evaluate(); maybeShowContract(activeProfile(r)) }
        }
        override fun countersChanged() { main.post { evaluate() } }
        override fun log(msg: String) = BoxLog.log("FAMILLE", msg)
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
        BoxLog.log("HISTORIQUE", "${gone.size} séance(s) effacée(s) : reçues par le téléphone" + if (lost.isNotEmpty()) " (${lost.size} jamais reçue(s), plus de 7 jours)" else "")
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
        val p = all.profiles.firstOrNull { it.id == sessionProfile }
        val counting = sessionPkg != null
        if (!live.due(now, "$sessionProfile|${sessionPkg ?: ""}|${all.version}", counting)) return
        runCatching { server.push(fr.paul.telecommande.shared.LiveFeed.event(now, p, sessionPkg, sessionPkg?.let { label(it) }, counting, profileUsage(now))) }
    }

    /** Échange avec les appareils des enfants : chaque minute TV allumée, tout de suite après un changement. */
    private fun familyTick() {
        if (!::family.isInitialized) return
        val active = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        runCatching { familyExec.execute { runCatching { family.maybeSync(active) } } }
    }

    fun isFamily(fp: String) = ::family.isInitialized && family.isMember(fp)
    fun familySync(req: JSONObject, fp: String, ip: String?): JSONObject = family.handle(req, fp, ip)

    /**
     * Filet de sécurité : l'appli réellement au premier plan est relue toutes les 4 s. Sur Android TV 8, le retour à
     * l'accueil par la touche Accueil n'envoie parfois aucun événement : la Box croyait les Paramètres encore ouverts
     * (ils restaient déverrouillés après le code parent) et comptait encore le temps de la dernière appli.
     * Vu au banc « Tous les Android » (Android TV 8.0 et 8.1) : relue toutes les 4 s (Box 1.4.67), et tout de suite quand
     * les fenêtres changent ou que le focus passe dans une autre appli (Box 1.4.68 : 4 s laissaient le temps de rouvrir).
     */
    private val verifyLater = Runnable { verifyForeground() }

    /**
     * Paramètres déverrouillés et toujours « à l'écran » pour la Box, alors qu'une autre appli (l'accueil…) est passée
     * au premier plan entre-temps : Android l'a noté dans les statistiques d'utilisation, même quand il n'a envoyé aucun
     * événement d'accessibilité (Android TV 8, banc « Tous les Android »). Les Paramètres sont alors reverrouillés.
     */
    private fun relockIfLeftSettings() {
        if (settingsUnlockedUntil <= 0L || settingsUnlockedWall <= 0L || current?.let { ProtectedApps.isSettings(it) } != true) return
        val autre = runCatching {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as android.app.usage.UsageStatsManager
            val events = usm.queryEvents(settingsUnlockedWall, System.currentTimeMillis() + 1_000)
            val e = android.app.usage.UsageEvents.Event()
            var trouve: String? = null
            while (trouve == null && events.hasNextEvent()) {
                events.getNextEvent(e)
                @Suppress("DEPRECATION") val premierPlan = e.eventType == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND
                val p = e.packageName
                if (premierPlan && p != null && p != packageName && p !in TRANSIENT && !ProtectedApps.isSettings(p) && !ProtectedApps.isInstaller(p)) trouve = p
            }
            trouve
        }.getOrNull() ?: return
        settingsUnlockedUntil = 0L; settingsUnlockedWall = 0L
        BoxLog.log("CODE", "Paramètres quittés (${label(autre)} passé au premier plan, vu dans les statistiques d'Android) : de nouveau protégés")
        evaluate()
    }
    /** Bon code parent : Paramètres libres 5 min au plus, tant qu'ils restent à l'écran (surveillés chaque seconde). */
    private fun unlockSettings() {
        settingsUnlockedUntil = nowMs() + 5 * 60_000; settingsUnlockedWall = System.currentTimeMillis()
        settingsMisses = 0
        main.removeCallbacks(settingsWatch); main.postDelayed(settingsWatch, 1_000)
    }

    private var settingsMisses = 0
    private val settingsWatch = object : Runnable {
        override fun run() {
            if (settingsUnlockedUntil <= 0L) return
            relockIfSettingsGone()
            if (settingsUnlockedUntil > 0L) main.postDelayed(this, 1_000)
        }
    }

    /**
     * Paramètres déverrouillés, mais plus aucune de leurs fenêtres à l'écran (deux lectures de suite, une seconde
     * d'écart) : ils se reverrouillent. Android TV 8.0 et 8.1 ne signalent le retour à l'accueil ni par un événement,
     * ni par la touche Accueil, ni dans les statistiques : les Paramètres rouverts restaient libres (veille du 09/12/2026).
     * La liste des fenêtres, elle, dit ce qui est vraiment à l'écran.
     */
    private fun relockIfSettingsGone() {
        if (settingsUnlockedUntil <= 0L || (::overlays.isInitialized && overlays.pinVisible)) { settingsMisses = 0; return }
        val ws = runCatching { windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION } }.getOrNull()
        if (ws.isNullOrEmpty()) return   // rien de lisible : on ne conclut pas
        val pkgs = ws.mapNotNull { w -> runCatching { w.root?.packageName?.toString() }.getOrNull() }
            .ifEmpty { listOfNotNull(runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()) }
        if (pkgs.isEmpty()) return   // fenêtres illisibles : on ne conclut pas
        if (pkgs.any { ProtectedApps.isSettings(it) || ProtectedApps.isInstaller(it) || it == packageName }) { settingsMisses = 0; return }
        if (++settingsMisses < 2) return
        settingsUnlockedUntil = 0L; settingsUnlockedWall = 0L; settingsMisses = 0
        val vu = pkgs.firstOrNull()?.let { label(it) } ?: "une autre fenêtre"
        BoxLog.log("CODE", "Paramètres plus à l'écran ($vu) : de nouveau protégés")
        // Les Paramètres ne sont plus « l'appli à l'écran » : rouverts, ils redemandent le code (sans pavé sur l'accueil)
        val autre = pkgs.firstOrNull { it !in TRANSIENT && !isIme(it) }
        if (autre != null) foreground(autre, null) else current = null
    }

    /** Premier plan relu juste après un changement de fenêtres (250 ms, les fenêtres ont fini de bouger). */
    private fun verifySoon() { main.removeCallbacks(verifyLater); main.postDelayed(verifyLater, 250) }

    private fun verifyForeground() {
        relockIfLeftSettings()
        val top = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull() ?: return
        if (top == current || top == packageName || top in TRANSIENT || isIme(top)) return
        BoxLog.log("APPLI", "Premier plan relu : ${label(top)} (Android n'a rien signalé)")
        foreground(top, null)
    }

    // ---------- Heure de confiance (l'enfant change l'heure de la TV) ----------

    private val clock = fr.paul.telecommande.shared.ClockGuard()
    @Volatile private var clockJumps = 0
    @Volatile private var lastClockJump = ""
    /** Heure utilisée partout par la protection : l'heure de la TV, corrigée si quelqu'un l'a changée à la main. */
    private fun nowMs(): Long = clock.now(System.currentTimeMillis())
    private fun autoTime(): Boolean = runCatching {
        android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.AUTO_TIME, 1) == 1 }.getOrDefault(true)

    private fun watchClock() {
        if (!::store.isInitialized) return
        val wall = System.currentTimeMillis()
        val j = clock.observe(wall, SystemClock.elapsedRealtime(), autoTime()) ?: return
        store.setClockOffset(clock.offsetMs)
        if (!j.manual) { BoxLog.log("HORLOGE", "Mise à l'heure par le réseau (${j.deltaMs / 60_000} min), plus de correction"); return }
        clockJumps++
        val sens = if (j.deltaMs > 0) "avancée" else "reculée"
        val ecart = RulesEngine.fmt(kotlin.math.abs(j.deltaMs))
        lastClockJump = "$sens de $ecart"
        addDiag("clock", "L'heure de la TV a été $sens de $ecart. La protection garde la vraie heure (couvre-feu et temps du jour inchangés).")
    }

    // ---------- Protection coupée (accessibilité désactivée, appli arrêtée) ----------

    private var lastBeat = 0L
    private fun heartbeat() {
        val e = SystemClock.elapsedRealtime()
        if (e - lastBeat < 20_000 || !::store.isInitialized) return
        lastBeat = e; store.setAliveAt(nowMs())
    }

    /** Au retour de la protection : si elle a été coupée sans redémarrage de la box, on prévient le parent. */
    private fun reportGap() {
        val last = store.aliveAt()
        val now = nowMs()
        store.setAliveAt(now)
        val gap = now - last
        if (last <= 0L || gap < 60_000L || gap > 30L * 24 * 3600_000) return
        if (SystemClock.elapsedRealtime() < gap) return   // la box a redémarré pendant la coupure : déjà signalé (« reboot »)
        val depuis = java.text.SimpleDateFormat("HH:mm", java.util.Locale.FRANCE).format(java.util.Date(last))
        addDiag("protection", "La protection de la TV était coupée depuis $depuis (${RulesEngine.fmt(gap)}). Elle est de nouveau active.")
    }

    /** Android coupe le service : l'accessibilité vient d'être désactivée dans les Paramètres de la TV. */
    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (!started) return super.onUnbind(intent)
        // Android garde parfois le service en vie après l'avoir délié : on arrête la mesure tout de suite,
        // sinon le battement de cœur continuait et la coupure n'était pas signalée au retour.
        main.removeCallbacks(tick)
        runCatching {
            if (::store.isInitialized) { store.setAliveAt(nowMs()); store.setGuardRunning(false) }
            if (::server.isInitialized) {
                addDiag("protection_off", "La protection a été désactivée sur la TV (accessibilité coupée dans les Paramètres). " +
                    "Le contrôle parental ne s'applique plus jusqu'à sa réactivation.")
                server.flush(1_500)
            }
        }
        return super.onUnbind(intent)
    }

    private fun onServiceConnected() {
        BoxLog.init(this)
        // Ancienne version : la TV se déclarait lecteur d'écran (exploration tactile) et certaines applis parlaient.
        // On redemande explicitement la configuration sans ce mode, pour qu'Android le coupe.
        main.postDelayed({ BoxLog.log("SERVICE", "Exploration tactile : " + runCatching {
            if ((getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled) "encore active" else "coupée" }.getOrDefault("?")) }, 3_000)
        BoxLog.log("SERVICE", "Contrôle parental actif (sans accessibilité : données d'utilisation + superposition) · " +
            runCatching { val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
                "exploration ${if (am.isTouchExplorationEnabled) "oui" else "non"}, touches ${if ((serviceInfo?.flags ?: 0) and android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS != 0) "oui" else "non"}" }.getOrDefault("?"))
        instance = this
        overlays = Overlays(this)
        overlays.onPinRequest = { id, title -> if (::server.isInitialized) server.push(JSONObject().put("event", "pin_request").put("id", id).put("title", title)) }
        overlays.onPinClosed = { id -> if (::server.isInitialized) server.push(JSONObject().put("event", "pin_closed").put("id", id)) }
        val t0 = SystemClock.elapsedRealtime()
        store = BoxStore.get(this)
        store.setGuardRunning(true)
        clock.offsetMs = store.clockOffset()
        clock.observe(System.currentTimeMillis(), SystemClock.elapsedRealtime(), autoTime())
        store.setClockOffset(clock.offsetMs)   // heure du réseau revenue pendant l'arrêt : plus de correction
        val tStore = SystemClock.elapsedRealtime() - t0
        // Démarrage de la box : on redemande « Qui regarde ? »
        if (store.isNewBoot(nowMs() - SystemClock.elapsedRealtime())) store.setActiveProfile(null)
        // Diagnostics du démarrage (identité, écrans des Paramètres…) sur un fil à part : ils parcourent les applis
        // installées et pouvaient retarder de près d'une minute la remise en route de la protection après un plantage.
        Thread({ runCatching {
            val meta = getSharedPreferences("box_meta", Context.MODE_PRIVATE)
            val fp = fr.paul.telecommande.shared.BoxProtocol.fingerprint(store.identity().second)
            val before = meta.getString("fp", null)
            if (before != null && before != fp) main.post { addDiag("identity", "Identité de la box changée (${store.startupInfo}) : réappairage du téléphone nécessaire") }
            meta.edit().putString("fp", fp).apply()
            val startTxt = "Démarrage : ${store.startupInfo}, ${store.phones().size} téléphone(s) appairé(s)"; main.post { addDiag("start", startTxt) }
            meta.getString("accessibilityOpen", null)?.let { v -> main.post { addDiag("setup", "Bouton Activer : écran ouvert = $v") } }
            meta.all.filterKeys { it.startsWith("special_") }.forEach { (k, v) -> BoxLog.log("CONFIG", "${k.removePrefix("special_")} : écran ouvert = $v") }
            meta.all.filterKeys { it.startsWith("special_") }.forEach { (k, v) -> main.post { addDiag("setup", "${k.removePrefix("special_")} : écran ouvert = $v") } }
            // Écrans d'accès spéciaux présents dans les Paramètres de la box (pour savoir si Free les a retirés ou seulement cachés)
            runCatching {
                val pm = packageManager
                val found = listOf("com.android.tv.settings", "com.android.settings", "com.android.tv.settings.freebox").flatMap { pkg ->
                    runCatching { pm.getPackageInfo(pkg, android.content.pm.PackageManager.GET_ACTIVITIES).activities?.toList() }.getOrNull().orEmpty()
                        .filter { a -> listOf("otification", "sage", "pecial").any { a.name.contains(it, true) } }
                        .map { a -> a.name.substringAfterLast('.') + if (a.exported) "" else " (fermé)" }
                }
                val std = listOf("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS", android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS)
                    .joinToString { act -> act.substringAfterLast('.') + "=" + (android.content.Intent(act).resolveActivity(pm)?.className?.substringAfterLast('.') ?: "absent") }
                val txt = "Accès spéciaux : $std ; écrans trouvés : ${found.distinct().joinToString().ifEmpty { "aucun" }}"
                main.post { addDiag("setup", txt) }
            }
        } }, "box-diag-start").start()
        // Fin d'épisode en cours avant un redémarrage / une mise à jour : on reprend la même échéance (pas de temps en plus)
        store.graceState().let { (until, gp) ->
            if (until > nowMs()) { graceUntil = until; gracePkg = gp; watchContent(true) } else if (until != 0L) { store.setGraceState(0, null) }
            Unit
        }
        log = UsageLog.get(this)
        family = FamilyHub(familyPort)
        exempt = computeExempt()
        if (::server.isInitialized) server.stop()   // service reconnecté sans être détruit : pas de second serveur
        server = Server(this).also { it.start() }
        runCatching { unregisterReceiver(screenReceiver) }
        registerScreenReceiver()
        if (SystemClock.elapsedRealtime() < 10 * 60_000L) addDiag("reboot", "La box a redémarré")
        reportGap()
        Thread {
            runCatching { if (getSharedPreferences("box", MODE_PRIVATE).getBoolean("imported", false).not()) {
                log.importHistory(this, exempt + SETTINGS)
                getSharedPreferences("box", MODE_PRIVATE).edit().putBoolean("imported", true).apply()
            } }
            purgeHistory()
        }.start()
        BoxLog.log("SERVICE", "Protection prête en ${SystemClock.elapsedRealtime() - t0} ms (stockage chiffré : $tStore ms)")
        main.removeCallbacks(tick)
        main.post(tick)
        main.removeCallbacks(pollForeground)
        main.post(pollForeground)
    }

    // ---------- Mise à jour automatique ----------

    private val updater by lazy { fr.paul.telecommande.shared.Updater(this, "box") }
    private var lastUpdateCheck = 0L
    @Volatile private var pendingUpdate = false
    private var lastOffer = 0L

    /** Vérifie (4 fois par jour au plus) et propose la mise à jour seulement quand la TV est sur l'accueil. */
    private fun maybeOfferUpdate() {
        if (true) return   // recette sans Play Protect : pas d'installation par l'appli
        val now = nowMs()
        if (now - lastUpdateCheck > 6 * 3600_000L) {
            lastUpdateCheck = now
            kotlin.concurrent.thread { pendingUpdate = runCatching { updater.check() != null }.getOrDefault(false) }
        }
        if (!pendingUpdate || now - lastOffer < 12 * 3600_000L) return
        val home = runCatching {
            packageManager.resolveActivity(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        }.getOrNull()
        if (current != null && current == home && !overlays.blockVisible) {
            lastOffer = now
            BoxLog.log("MISE À JOUR", "Nouvelle version de l'appli Box proposée à l'écran (TV sur l'accueil)")
            runCatching { startActivity(android.content.Intent(this, UpdateActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    @Suppress("unused") private fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        // Fenêtres changées : premier plan relu tout de suite. Sur Android TV 8, l'accueil revenu par la touche Accueil
        // n'envoie aucun « changement d'écran » ; sans ça les Paramètres restaient déverrouillés (Box 1.4.68).
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) { verifySoon(); return }
        devRecord(event)
        guardOwnAppInfo(event)
        event.packageName?.toString()?.let { if (it in ProfileBadge.OQEE || it == homePkg()) scheduleBadge() }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED || event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT) {
            // Classification affichée quelques secondes (« 16+ · violence » au début d'une lecture) : on la garde 30 s
            if (progWatch && event.packageName?.toString() == current) harvest(event)
            if (event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT && event.packageName?.toString() == current)
                DETAILS_TITLE.find(event.text?.joinToString(" ").orEmpty())?.groupValues?.get(1)?.trim()?.let { chosenTitle[current!!] = it to nowMs() }
            if (event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT && event.packageName?.toString() == current)
                BoxLog.change("ANNONCE", "${label(current ?: "")} : « ${event.text?.joinToString(" ").orEmpty().take(200)} »")
            if (event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT) return
            // Pendant « finir l'épisode » : on guette l'écran « Épisode suivant »
            val now = nowMs()
            if (graceUntil > 0 && now - lastContentCheck > 1_500) { lastContentCheck = now; evaluate() }
            return
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastInteraction = nowMs()      // l'utilisateur se déplace avec la télécommande
            // Lecteur d'écran muet : ce que l'appli de films décrit de l'élément sélectionné (titre, « Lecture », « 7+ »…)
            val ePkg = event.packageName?.toString()
            // Le focus est passé dans une autre appli sans « changement d'écran » : premier plan relu
            if (ePkg != null && ePkg != current && ePkg != packageName && ePkg !in TRANSIENT) verifySoon()
            if (ePkg != null && ePkg == current && fr.paul.telecommande.shared.FilmApps.isFilmApp(ePkg) &&
                event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED) {
                harvest(event)
                val said = (event.text?.joinToString(" ").orEmpty() + " " + (event.contentDescription ?: "")).trim()
                if (said.isNotBlank()) { lastFocusLabel = said; lastFocusAt = nowMs() }
                BoxLog.change("VU", "${label(ePkg)} · ${AccessibilityEvent.eventTypeToString(event.eventType)} : " +
                    (if (said.isBlank()) "rien" else if (fr.paul.telecommande.shared.RatingReader.isPlayerCue(said) || fr.paul.telecommande.shared.PlayButtons.isPlay(said)) "« ${said.take(80)} »" else "${said.length} car. (masqué)"))
            }
            // Événement de nos propres écrans (assistant, pavé du code…) : jamais de lecture de l'élément source.
            // Cette lecture interroge la fenêtre… sur notre propre fil principal, déjà occupé ici : il attend la fin du délai
            // d'Android (plusieurs secondes) et l'écran ne répond plus (ANR vu sur Android 9 au banc, appuis au hasard).
            val own = event.packageName?.toString() == packageName
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED && !own) {
                val label = listOf(event.text?.joinToString(" ").orEmpty(), (event.contentDescription ?: "").toString(),
                    runCatching { event.source?.let { nodeLabel(it) } }.getOrNull().orEmpty()).filter { it.isNotBlank() }.joinToString(" | ")
                event.packageName?.toString()?.let { rememberChoice(it, label) }
                val pkg = event.packageName?.toString()
                val play = pkg != null && label.split(" | ").any { fr.paul.telecommande.shared.PlayButtons.isPlay(it) }
                if (pkg != null && pkg != packageName && runCatching { event.source?.isEditable }.getOrNull() != true)
                    BoxLog.log("CLIC", "${label(pkg)} : " + (if (play) "« ${label.take(120)} » → bouton Lecture reconnu" else "${label.length} car. (masqué : touches du clavier, titres…)"))
                if (play) main.post { playClicked(pkg!!) }
            }
            // Une zone de texte vient d'être sélectionnée : le téléphone peut ouvrir son clavier
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED && !own && runCatching { event.source?.isEditable }.getOrNull() == true) {
                val now = nowMs()
                if (now - lastFieldPush > 2_000) {
                    lastFieldPush = now
                    server.push(JSONObject().put("event", "field").put("pkg", event.packageName?.toString() ?: "")
                        .put("hint", if (android.os.Build.VERSION.SDK_INT >= 26) runCatching { event.source?.hintText?.toString() }.getOrNull() ?: "" else ""))
                }
            }
            return
        }
        lastInteraction = nowMs()
        detectCrash(event)
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString()
        if (pkg == packageName) { if (cls?.endsWith("Activity") == true) { ownActivityOnTop = true; hideBadge() } }
        else if (pkg !in TRANSIENT && !isIme(pkg)) ownActivityOnTop = false
        foreground(pkg, cls)
    }

    /** Nouvelle appli au premier plan : on la note, on prévient le téléphone et on applique les règles. */
    private fun foreground(pkg: String, className: String?) {
        if (pkg == packageName || pkg in TRANSIENT || isIme(pkg)) return
        if (pkg == current) { relockIfLeftSettings(); return }
        current?.let { exitReport(it, pkg) }
        current = pkg
        // Paramètres déverrouillés par le code parent : ils se reverrouillent dès qu'on en sort
        // (avant : 5 minutes de libre accès, même après être revenu à l'accueil — l'enfant pouvait en profiter)
        if (settingsUnlockedUntil > 0L && !ProtectedApps.isSettings(pkg) && !ProtectedApps.isInstaller(pkg)) {
            settingsUnlockedUntil = 0L; settingsUnlockedWall = 0L
            BoxLog.log("CODE", "Paramètres quittés (${label(pkg)}) : de nouveau protégés")
        }
        scheduleBadge(600)
        if (fr.paul.telecommande.shared.FilmApps.isFilmApp(pkg) && !progWatch) { progWatch = true; refreshEvents() }
        BoxLog.log("APPLI", "${label(pkg)} ($pkg)" + (className?.let { " · $it" } ?: ""))
        lastBlockPkg = null
        if (::server.isInitialized) server.push(JSONObject().put("event", "app").put("pkg", pkg).put("label", label(pkg)))
        evaluate()
    }

    /**
     * Après un démarrage du service (plantage, mise à jour, box à court de mémoire), Android ne renvoie aucun
     * changement de fenêtre tant que l'enfant reste dans la même appli : on lit nous-mêmes l'appli à l'écran,
     * sinon elle échapperait aux règles jusqu'à la prochaine navigation.
     */
    private fun readForeground(): String? = runCatching {
        val fromWindows = if (android.os.Build.VERSION.SDK_INT >= 21) windows.orEmpty()
            .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { if (it.isActive) 2 else if (it.isFocused) 1 else 0 }
            .firstNotNullOfOrNull { w -> runCatching { w.root?.packageName?.toString() }.getOrNull()?.takeIf { it != packageName } }
        else null
        fromWindows ?: rootInActiveWindow?.packageName?.toString()
    }.getOrNull()

    private fun catchUpForeground(attempt: Int = 0) {
        val pkg = readForeground()
        if (pkg != null && pkg != packageName && pkg !in TRANSIENT) {
            BoxLog.log("SERVICE", "Appli déjà à l'écran au démarrage : ${label(pkg)}")
            foreground(pkg, null)
        } else if (attempt < 5) {
            main.postDelayed({ catchUpForeground(attempt + 1) }, 1_500)
        }
    }


    // ---------- Outils de développement (appareil jumelé seulement) ----------

    private val devEvents = ArrayDeque<JSONObject>()

    /** Les 300 derniers événements d'accessibilité (texte des champs de mot de passe jamais gardé). */
    private fun devRecord(e: AccessibilityEvent) = runCatching {
        val pwd = e.isPassword
        val o = JSONObject().put("t", nowMs()).put("type", AccessibilityEvent.eventTypeToString(e.eventType))
            .put("pkg", e.packageName?.toString() ?: "").put("class", e.className?.toString()?.substringAfterLast('.') ?: "")
        if (!pwd) {
            e.text?.joinToString(" | ")?.takeIf { it.isNotBlank() }?.let { o.put("text", it.take(300)) }
            e.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { o.put("desc", it.take(300)) }
        }
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) o.put("changes", e.contentChangeTypes)
        synchronized(devEvents) { devEvents.addLast(o); while (devEvents.size > 300) devEvents.removeFirst() }
    }

    private fun devEventsSince(t: Long) = JSONArray().apply { synchronized(devEvents) { devEvents.filter { it.optLong("t") > t }.forEach { put(it) } } }

    /** Arbre complet de l'écran (toutes les fenêtres), pour comprendre ce qu'une appli montre à l'accessibilité. */
    private fun devScreen(max: Int): JSONObject {
        val out = JSONObject().put("ok", true).put("current", current ?: "")
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        out.put("touchExploration", am.isTouchExplorationEnabled).put("flags", serviceInfo?.flags ?: 0).put("feedback", serviceInfo?.feedbackType ?: 0)
        val wins = JSONArray(); var left = max
        val list = runCatching { windows }.getOrDefault(emptyList())
        for (w in list) {
            val wo = JSONObject().put("title", w.title?.toString() ?: "").put("type", w.type).put("layer", w.layer).put("active", w.isActive).put("focused", w.isFocused)
            val r = android.graphics.Rect(); w.getBoundsInScreen(r); wo.put("bounds", r.flattenToString())
            val nodes = JSONArray()
            w.root?.let { root ->
                wo.put("pkg", root.packageName?.toString() ?: "")
                val q = ArrayDeque<Pair<android.view.accessibility.AccessibilityNodeInfo, Int>>(); q.add(root to 0)
                while (q.isNotEmpty() && left > 0) {
                    val (n, d) = q.removeFirst(); left--
                    val b = android.graphics.Rect(); n.getBoundsInScreen(b)
                    val no = JSONObject().put("d", d).put("cls", n.className?.toString()?.substringAfterLast('.') ?: "").put("b", b.flattenToString())
                    n.viewIdResourceName?.let { no.put("id", it.substringAfterLast('/')) }
                    if (!n.isPassword) { n.text?.let { no.put("text", it.toString().take(200)) }; n.contentDescription?.let { no.put("desc", it.toString().take(200)) } }
                    if (n.isFocused) no.put("focused", true); if (n.isAccessibilityFocused) no.put("a11yFocus", true)
                    if (n.isClickable) no.put("click", true); if (!n.isVisibleToUser) no.put("hidden", true)
                    if (n.childCount > 0) no.put("children", n.childCount)
                    nodes.put(no)
                    for (i in 0 until n.childCount) n.getChild(i)?.let { q.add(it to d + 1) }
                }
            }
            wins.put(wo.put("nodes", nodes))
        }
        return out.put("windows", wins)
    }

    /** Sources possibles du titre et de la classification hors écran (diagnostic). */
    private fun devProbe(): JSONObject {
        val out = JSONObject().put("ok", true)
        fun q(name: String, uri: android.net.Uri) {
            out.put(name, runCatching {
                val arr = JSONArray()
                contentResolver.query(uri, null, null, null, null)?.use { c ->
                    arr.put(JSONObject().put("count", c.count).put("columns", c.columnNames.joinToString(",")))
                    var n = 0
                    while (c.moveToNext() && n++ < 8) {
                        val o = JSONObject()
                        for (col in listOf("package_name", "title", "episode_title", "content_rating", "genre", "type", "watch_next_type", "last_engagement_time_utc_millis", "intent_uri", "internal_provider_id"))
                            c.getColumnIndex(col).takeIf { it >= 0 }?.let { i -> runCatching { c.getString(i) }.getOrNull()?.let { o.put(col, it.take(160)) } }
                        arr.put(o)
                    }
                } ?: arr.put("null")
                arr
            }.getOrElse { JSONArray().put("${it.javaClass.simpleName}: ${it.message}") })
        }
        q("watchNext", android.media.tv.TvContract.WatchNextPrograms.CONTENT_URI)
        q("previewPrograms", android.media.tv.TvContract.PreviewPrograms.CONTENT_URI)
        q("channels", android.media.tv.TvContract.Channels.CONTENT_URI)
        out.put("sessions", runCatching {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as android.media.session.MediaSessionManager
            JSONArray(msm.getActiveSessions(android.content.ComponentName(this, MediaListener::class.java)).map {
                "${it.packageName} : ${it.metadata?.description?.title} / ${it.playbackState?.state}" })
        }.getOrElse { JSONArray().put("${it.javaClass.simpleName}: ${it.message}") })
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        out.put("a11yServices", JSONArray(am.installedAccessibilityServiceList.map { "${it.id} feedback=${it.feedbackType}" }))
        out.put("a11yEnabled", android.provider.Settings.Secure.getString(contentResolver, "enabled_accessibility_services") ?: "")
        out.put("ttsEngines", runCatching { JSONArray(packageManager.queryIntentServices(android.content.Intent("android.intent.action.TTS_SERVICE"), 0).map { it.serviceInfo.packageName }) }.getOrElse { JSONArray() })
        out.put("ttsDefault", android.provider.Settings.Secure.getString(contentResolver, "tts_default_synth") ?: "")
        for (k in listOf("adb_enabled", "development_settings_enabled", "adb_wifi_enabled"))
            out.put("global_$k", android.provider.Settings.Global.getString(contentResolver, k) ?: "")
        out.put("adbPorts", JSONArray(listOf(5555, 5037).map { port ->
            "$port=" + runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", port), 800) }; "ouvert" }.getOrElse { it.javaClass.simpleName } }))
        out.put("props", runCatching { JSONArray(listOf("service.adb.tcp.port", "persist.adb.tcp.port", "ro.debuggable", "ro.build.type", "ro.adb.secure").map { k ->
            "$k=" + (Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, k) as String) }) }.getOrElse { JSONArray() })
        out.put("devActivities", runCatching { JSONArray(packageManager.getPackageInfo("com.android.tv.settings", android.content.pm.PackageManager.GET_ACTIVITIES).activities
            .filter { it.exported && Regex("(?i)develop|special|notif|usage|access").containsMatchIn(it.name) }.map { it.name.substringAfterLast("settings.") }) }.getOrElse { JSONArray() })
        out.put("netflixProviders", runCatching { JSONArray(packageManager.getPackageInfo("com.netflix.ninja", android.content.pm.PackageManager.GET_PROVIDERS).providers?.map { "${it.authority} exported=${it.exported} read=${it.readPermission}" } ?: emptyList<String>()) }.getOrElse { JSONArray() })
        return out
    }

    /** Lignes d'une table du fournisseur TV (watch_next, preview_programs, channels) pour une appli, les plus récentes d'abord. */
    private fun devTvQuery(table: String, pkg: String, limit: Int): JSONObject {
        val uri = when (table) { "preview_programs" -> android.media.tv.TvContract.PreviewPrograms.CONTENT_URI
            "channels" -> android.media.tv.TvContract.Channels.CONTENT_URI else -> android.media.tv.TvContract.WatchNextPrograms.CONTENT_URI }
        val rows = JSONArray()
        return runCatching {
            // Le fournisseur TV refuse les filtres (« selection ») : on trie et on filtre ici
            val all = ArrayList<JSONObject>()
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val pi = c.getColumnIndex("package_name")
                while (c.moveToNext()) {
                    if (pkg.isNotBlank() && (pi < 0 || c.getString(pi) != pkg)) continue
                    val o = JSONObject()
                    for (i in 0 until c.columnCount) if (c.getType(i) != android.database.Cursor.FIELD_TYPE_NULL && c.getType(i) != android.database.Cursor.FIELD_TYPE_BLOB)
                        runCatching { c.getString(i) }.getOrNull()?.takeIf { it.isNotBlank() }?.let { o.put(c.getColumnName(i), it.take(200)) }
                    all += o
                }
            }
            all.sortedByDescending { it.optLong("last_engagement_time_utc_millis", it.optLong("_id")) }.take(limit).forEach { rows.put(it) }
            JSONObject().put("ok", true).put("rows", rows)
        }.getOrElse { err("${it.javaClass.simpleName}: ${it.message}") }
    }

    /** Action sur l'élément dont le texte contient [text] (clic, focus d'accessibilité…). */
    private fun devAction(text: String, action: String): JSONObject {
        val act = when (action) { "focus" -> android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
            "select" -> android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS else -> android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK }
        for (w in runCatching { windows }.getOrDefault(emptyList())) {
            val root = w.root ?: continue
            val hit = root.findAccessibilityNodeInfosByText(text).firstOrNull() ?: continue
            var n: android.view.accessibility.AccessibilityNodeInfo? = hit
            if (act == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) while (n != null && !n.isClickable) n = n.parent
            val ok = (n ?: hit).performAction(act)
            return JSONObject().put("ok", ok).put("node", ((n ?: hit).text ?: (n ?: hit).contentDescription ?: "").toString())
        }
        return err("Aucun élément ne contient « $text »")
    }

    private var lastFocusLabel = ""

    /** Texte d'un élément et de ses enfants (bouton dont le libellé « LECTURE » est dans un enfant, vignette « Classé 16+ »…). */
    private fun nodeLabel(n: android.view.accessibility.AccessibilityNodeInfo): String {
        val out = ArrayList<String>()
        runCatching { walk(n, 12) { t, _ -> t.toString().trim().takeIf { it.isNotEmpty() && it.length <= 200 }?.let { out += it } } }
        return out.distinct().joinToString(" | ").take(600)
    }

    /** Classification du programme choisi (vignette ou page de détail) : appliquée si la lecture démarre ensuite sans classification lisible. */
    private val chosenAge = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Long>>()
    private val chosenTitle = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    private fun rememberChoice(pkg: String, label: String) {
        if (!fr.paul.telecommande.shared.FilmApps.isFilmApp(pkg)) return
        fr.paul.telecommande.shared.RatingReader.read(listOf(label)).age?.let { chosenAge[pkg] = it to nowMs() }
        label.split(" | ").firstNotNullOfOrNull { TILE_TITLE.find(it)?.groupValues?.get(1)?.trim() }?.let { chosenTitle[pkg] = it to nowMs() }
    }
    /** Titre du programme choisi juste avant (vignette « 9-1-1: Lone Star, Classé 16+… », annonce « Détails de … »). */
    private fun recentTitle(pkg: String): String? = chosenTitle[pkg]?.takeIf { nowMs() - it.second < 5 * 60_000L }?.first
    private var lastFocusAt = 0L

    /**
     * Touche OK de la télécommande : jamais bloquée (on renvoie toujours false), seulement repérée. Si l'élément sélectionné
     * dans une appli de films est « Lecture », la classification est vérifiée avant la première image.
     */
    /** Un écran de l'appli Box (assistant, mise à jour) est au premier plan. */
    @Volatile private var ownActivityOnTop = false

    /**
     * Nos propres fenêtres sont à l'écran : aucune lecture de l'écran pendant une touche. onKeyEvent tourne sur notre fil
     * principal, qui doit aussi répondre pour nos fenêtres : lire leur contenu ici bloquait tout jusqu'au délai d'Android
     * (touche retenue 5 s puis ANR de l'assistant, vu au banc avec 1 500 appuis au hasard).
     */
    private fun ownWindowOnTop() = ownActivityOnTop || (::overlays.isInitialized &&
        (overlays.pinVisible || overlays.whoVisible || overlays.blockVisible || overlays.stillVisible))

    @Suppress("unused") private fun onKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_UP) logKey(event)
        // Touche Accueil alors que les Paramètres sont déverrouillés : on les reverrouille tout de suite. Android TV 7 et 8
        // ne signalent pas toujours le retour à l'accueil (ni événement, ni statistiques) : les Paramètres rouverts juste
        // après restaient libres (veille de nuit du 30/11/2026, Android TV 8.0 et 8.1).
        if (event.action == android.view.KeyEvent.ACTION_UP && event.keyCode == android.view.KeyEvent.KEYCODE_HOME && settingsUnlockedUntil > 0L) {
            settingsUnlockedUntil = 0L; settingsUnlockedWall = 0L
            BoxLog.log("CODE", "Touche Accueil : Paramètres de nouveau protégés")
        }
        if (ownWindowOnTop()) return false
        if (badgeEnd != null || swallowUpKey >= 0) badgeKey(event)?.let { return it }
        if (event.action != android.view.KeyEvent.ACTION_UP) return false
        val k = event.keyCode
        if (k != android.view.KeyEvent.KEYCODE_DPAD_CENTER && k != android.view.KeyEvent.KEYCODE_ENTER &&
            k != android.view.KeyEvent.KEYCODE_MEDIA_PLAY && k != android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) return false
        val pkg = current ?: return false
        if (!fr.paul.telecommande.shared.FilmApps.isFilmApp(pkg)) return false
        val focus = runCatching { findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)?.let { nodeLabel(it) } }.getOrNull().orEmpty()
        rememberChoice(pkg, focus)
        val sel = focus.ifBlank { lastFocusLabel.takeIf { nowMs() - lastFocusAt < 15_000 }.orEmpty() }
        val play = k == android.view.KeyEvent.KEYCODE_MEDIA_PLAY || sel.split(" | ").any { fr.paul.telecommande.shared.PlayButtons.isPlay(it) }
        BoxLog.log("TOUCHE", "${label(pkg)} : ${android.view.KeyEvent.keyCodeToString(k)} sur « ${sel.take(100)} »" + if (play) " → Lecture" else "")
        if (play) main.post { playClicked(pkg) }
        return false
    }

    override fun onDestroy() {
        if (!started) { super.onDestroy(); return }
        if (instance === this) instance = null
        runCatching { familyExec.shutdown() }
        runCatching { unregisterReceiver(screenReceiver) }
        main.removeCallbacksAndMessages(null)
        if (sessionId >= 0) log.extend(sessionId, nowMs())
        if (::server.isInitialized) server.stop()
        if (::overlays.isInitialized) overlays.hideAll()
        super.onDestroy()
    }

    // ---------- Mesure + application des règles ----------

    // ---------- Profil, fin d'épisode, toujours là ----------

    @Volatile private var lastInteraction = nowMs()
    private var lastFieldPush = 0L
    private var lastActive: Boolean? = null
    private var graceUntil = 0L
    private var gracePkg: String? = null
    private var silentSince = 0L
    private var lastContentCheck = 0L
    private var nextSeenSince = 0L
    /** Fin estimée de l'épisode pendant la grâce (0 = inconnue) et d'où elle vient (session multimédia, lecteur, guide). */
    private var graceEnd = 0L
    private var graceSource = ""
    /** Temps restant lu sur le lecteur de chaque appli (barre de progression), avec l'heure de lecture. */
    private val playerSeen = HashMap<String, Pair<Long, Long>>()
    private var lastPlayerRead = 0L

    /** Écoute des changements de contenu uniquement pendant la grâce (économie de ressources le reste du temps). */
    private fun watchContent(@Suppress("UNUSED_PARAMETER") on: Boolean) = refreshEvents()

    /** Changements de contenu et annonces : écoutés pendant la grâce, ou quand des règles de programmes / le test sont actifs. */
    private fun refreshEvents() = runCatching {
        val info = serviceInfo ?: return@runCatching
        val extra = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_ANNOUNCEMENT
        val on = graceUntil > 0 || progWatch
        val want = if (on) info.eventTypes or extra else info.eventTypes and extra.inv()
        if (want != info.eventTypes) { info.eventTypes = want; serviceInfo = info }
    }

    private fun endGrace() { nextSeenSince = 0; graceEnd = 0; graceSource = ""; if (graceUntil != 0L) { graceUntil = 0; store.setGraceState(0, null); watchContent(false) } }

    // Écran de fin d'épisode des applis (Netflix, YouTube, Prime Video, Disney+, myCANAL, france.tv…)
    private val nextWords = listOf("épisode suivant", "episode suivant", "prochain épisode", "prochain episode",
        "next episode", "up next", "à suivre", "a suivre", "lecture automatique", "autoplay", "regarder le générique",
        "watch credits", "lecture dans", "playing in", "suivant dans", "next in", "vidéo suivante", "next video")
    private val nextIds = listOf("postplay", "post_play", "next_episode", "nextepisode", "up_next", "upnext", "autonav", "autoplay", "binge", "end_card", "endcard")

    /** Renvoie le texte trouvé si l'écran « épisode suivant / à suivre » est affiché. */
    private fun nextEpisodeOnScreen(): String? = runCatching {
        val roots = (runCatching { windows.mapNotNull { it.root } }.getOrNull().orEmpty() + listOfNotNull(rootInActiveWindow))
        var seen = 0
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo, d: Int): String? {
            if (d > 30 || ++seen > 900) return null
            if (n.isVisibleToUser) {
                val t = ((n.text?.toString() ?: "") + " " + (n.contentDescription?.toString() ?: "")).lowercase()
                nextWords.firstOrNull { t.contains(it) }?.let { return t.trim().take(80) }
                val id = n.viewIdResourceName?.lowercase() ?: ""
                nextIds.firstOrNull { id.contains(it) }?.let { return id }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { c -> walk(c, d + 1)?.let { return it } }
            return null
        }
        roots.firstNotNullOfOrNull { walk(it, 0) }
    }.getOrNull()

    /**
     * Temps restant de l'épisode en cours dans [pkg] et sa source : session multimédia de l'appli, sinon durées affichées
     * par son lecteur (lues quand ses commandes sont à l'écran, puis décomptées), sinon heure de fin du guide des programmes.
     */
    private fun episodeLeft(pkg: String, now: Long): Pair<Long, String>? {
        runCatching { Media.remaining(this, pkg) }.getOrNull()?.let { return it.ms to "session multimédia" + (it.title?.let { t -> " « ${t.take(60)} »" } ?: "") }
        readPlayer(pkg, now)
        playerSeen[pkg]?.takeIf { now - it.second < 30 * 60_000L }?.let { (ms, at) -> return (ms - (now - at)).coerceAtLeast(0) to "lecteur à l'écran" }
        val title = runCatching { Media.nowPlaying(this) }.getOrNull()?.takeIf { it.optString("pkg") == pkg }?.optString("title")?.takeIf { it.isNotBlank() }
            ?: recentTitle(pkg)
        runCatching { TvGuide.find(this, title) }.getOrNull()?.takeIf { it.endMs > now && it.endMs - now <= EpisodeEnd.MAX_MS }
            ?.let { return (it.endMs - now) to "guide des programmes « ${it.title.take(60)} »" }
        return null
    }

    /** Lit les durées affichées autour de la barre de progression du lecteur de [pkg] (au plus toutes les 3 s). */
    private fun readPlayer(pkg: String, now: Long) {
        if (now - lastPlayerRead < 3_000) return
        lastPlayerRead = now
        runCatching {
            val roots = runCatching { windows.mapNotNull { it.root } }.getOrNull().orEmpty().ifEmpty { listOfNotNull(rootInActiveWindow) }
                .filter { it.packageName?.toString() == pkg }
            var seen = 0
            fun bar(n: android.view.accessibility.AccessibilityNodeInfo, d: Int): android.view.accessibility.AccessibilityNodeInfo? {
                if (d > 30 || ++seen > 900) return null
                val cls = n.className?.toString() ?: ""
                if (n.rangeInfo != null || cls.contains("SeekBar") || cls.contains("TimeBar")) return n
                for (i in 0 until n.childCount) n.getChild(i)?.let { c -> bar(c, d + 1)?.let { return it } }
                return null
            }
            val b = roots.firstNotNullOfOrNull { bar(it, 0) } ?: return@runCatching
            val texts = mutableListOf<String>()
            fun grab(n: android.view.accessibility.AccessibilityNodeInfo, d: Int) {
                if (d > 6 || texts.size > 40) return
                listOf(n.text, n.contentDescription).forEach { t -> t?.toString()?.takeIf { it.isNotBlank() }?.let { texts += it } }
                for (i in 0 until n.childCount) n.getChild(i)?.let { grab(it, d + 1) }
            }
            grab(b.parent?.parent ?: b.parent ?: b, 0)
            EpisodeEnd.fromPlayerTexts(texts)?.let { playerSeen[pkg] = it to now }
        }
    }

    private fun activeProfile(rules: BoxRules): fr.paul.telecommande.shared.Profile? =
        store.activeProfile()?.let { id -> rules.profiles.firstOrNull { it.id == id } }

    private fun audioPlaying() = runCatching {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.isMusicActive || (android.os.Build.VERSION.SDK_INT >= 26 && am.activePlaybackConfigurations.any { c ->
            // 2 = PLAYER_STATE_STARTED (lecture en cours) ; lu par réflexion, la valeur n'est pas publique avant Android 13
            runCatching { c.javaClass.getMethod("getPlayerState").invoke(c) as Int }.getOrDefault(2) == 2 })
    }.getOrDefault(false)

    private fun pickProfile(p: fr.paul.telecommande.shared.Profile) {
        val rules = store.rules()
        val last = store.lastProfile()?.let { id -> rules.profiles.firstOrNull { it.id == id } }
        val apply = {
            store.setActiveProfile(p.id); lastBlockPkg = null; lastInteraction = nowMs()
            BoxLog.log("PROFIL", "${p.name} choisi sur la TV" + if (p.unlimited) " (sans limite)" else "")
            overlays.showBanner("Bonne séance, ${p.name} ${p.emoji}")
            main.postDelayed({ maybeShowContract(store.rules().profiles.firstOrNull { it.id == p.id }) }, 2_500)
            scheduleBadge(200)
            server.push(JSONObject().put("event", "profile").put("id", p.id).put("name", p.name).put("emoji", p.emoji))
            main.post { evaluate() }
        }
        if (fr.paul.telecommande.shared.ProfileSwitch.needsPin(last, p, store.hasPin())) {
            val title = if (p.unlimited) "Profil ${p.name}" else "Changer de profil : ${p.name}"
            overlays.showPinPadEx(title, ::pinError, onSuccess = { apply() },
                onCancel = { main.post { evaluate() } })
        } else apply()
    }

    /**
     * Contrat parental que le parent a choisi de montrer à l'enfant : affiché une fois par version du contrat,
     * quand l'enfant commence à regarder (ou quand le contrat change pendant qu'il regarde). Le téléphone est prévenu.
     */
    private fun maybeShowContract(p: fr.paul.telecommande.shared.Profile?) {
        if (p == null || p.unlimited) return
        val k = p.contract ?: return
        if (!k.showChild || k.paused || store.activeProfile() != p.id) return
        val sig = fr.paul.telecommande.shared.ContractWizard.signature(p)
        if (store.contractSeen(p.id) == sig) return
        val lines = fr.paul.telecommande.shared.ContractWizard.childLines(store.rules(), p)
        overlays.showContract(p.name, lines,
            onOk = { store.setContractSeen(p.id, sig); if (::server.isInitialized) server.push(JSONObject().put("event", "contract_seen").put("name", p.name)) },
            onQuestion = { store.setContractSeen(p.id, sig); if (::server.isInitialized) server.push(JSONObject().put("event", "contract_question").put("name", p.name)) })
    }

    /** « Changer de profil » depuis l'appli Box de la TV : on réaffiche « Qui regarde ? ». */
    fun askWhoWatches() = main.post {
        val rules = store.rules()
        if (rules.profiles.isEmpty() || overlays.whoVisible) return@post
        val lastId = store.activeProfile() ?: store.lastProfile()
        val last = rules.profiles.firstOrNull { it.id == lastId }
        overlays.showWhoWatches(rules.profiles, lastId,
            { fr.paul.telecommande.shared.ProfileSwitch.needsPin(last, it, store.hasPin()) },
            info = { p -> whoInfo(rules, p, nowMs()) },
            cancelable = store.activeProfile() != null) { pickProfile(it) }
    }

    // ---------- Pastille de profil : accueil de toutes les box, et bandeau d'Oqee sur la Freebox ----------

    /** Dernier élément du bandeau Oqee (l'avatar), ou centre de la pastille sur un accueil, quand elle est affichée. */
    @Volatile private var badgeEnd: ProfileBadge.Node? = null
    /** true : pastille posée sur l'écran d'accueil de la box (pas dans le bandeau d'Oqee). */
    private var badgeHome = false
    private var badgeSelected = false
    private var swallowUpKey = -1
    private val badgeCheck = Runnable { updateBadge() }
    private val badgeIdle = Runnable { if (badgeSelected) { badgeSelected = false; updateBadge() } }
    private var homeCache: String? = null
    private var homeAt = 0L

    /** Appli d'accueil de la box (menu des applications), relue toutes les minutes. */
    private fun homePkg(): String? {
        val now = nowMs()
        if (now - homeAt > 60_000L) {
            homeAt = now
            homeCache = runCatching {
                packageManager.resolveActivity(android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
            }.getOrNull()?.takeIf { it != "android" && it != packageName }
        }
        return homeCache
    }

    private fun scheduleBadge(delayMs: Long = 350) {
        main.removeCallbacks(badgeCheck); main.postDelayed(badgeCheck, delayMs)
    }

    /** Affiche, déplace ou retire la pastille selon ce qui est à l'écran. */
    private fun updateBadge() {
        if (!ProfileBadge.ENABLED) { hideBadge(); return }   // pastille retirée (Box 1.4.66, demande de Paul)
        val rules = store.rules()
        val interactive = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        val home = homePkg()
        if (!interactive || (current !in ProfileBadge.OQEE && current != home) || rules.profiles.isEmpty() ||
            overlays.blockVisible || overlays.whoVisible || overlays.pinVisible) { hideBadge(); return }
        val d = resources.displayMetrics.density
        val size = (40 * d).toInt(); val gap = (26 * d).toInt()
        val nodes = runCatching { screenNodes() }.getOrNull() ?: run { hideBadge(); return }
        val end = if (current in ProfileBadge.OQEE) ProfileBadge.headerEnd(nodes, resources.displayMetrics.heightPixels) else null
        val spot = if (end != null) ProfileBadge.Spot(end.right + gap + size / 2, end.centerY)
            else if (current == home) ProfileBadge.homeSpot(nodes, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels, size, gap)
            else null
        if (spot == null) { hideBadge(); return }
        badgeHome = end == null
        badgeEnd = end ?: ProfileBadge.Node("", spot.x - size / 2, spot.y - size / 2, spot.x + size / 2, spot.y + size / 2, false)
        val p = activeProfile(rules)
        overlays.showProfileBadge(p?.emoji ?: "👤", p?.name ?: "Qui regarde ?", spot.x, spot.y, badgeSelected)
    }

    private fun hideBadge() {
        if (badgeEnd == null && !overlays.badgeVisible) return
        badgeEnd = null; badgeSelected = false; badgeHome = false
        overlays.hideProfileBadge()
    }

    /** Éléments visibles de l'appli au premier plan (texte + position), pour placer la pastille. */
    private fun screenNodes(): List<ProfileBadge.Node>? {
        val root = rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString()
        if (pkg !in ProfileBadge.OQEE && pkg != homePkg()) return null
        val nodes = ArrayList<ProfileBadge.Node>()
        val r = android.graphics.Rect()
        val stack = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        while (stack.isNotEmpty() && visited < 800) {
            val n = stack.removeLast(); visited++
            n.getBoundsInScreen(r)
            if (n.isVisibleToUser) nodes += ProfileBadge.Node((n.text ?: n.contentDescription)?.toString().orEmpty(),
                r.left, r.top, r.right, r.bottom, n.isFocusable || n.isClickable)
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
        return nodes
    }

    private fun focusRect(): IntArray? = runCatching {
        findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)?.let { f ->
            val r = android.graphics.Rect().also { f.getBoundsInScreen(it) }; intArrayOf(r.left, r.top, r.right, r.bottom)
        }
    }.getOrNull()

    private fun selectBadge(why: String) {
        badgeSelected = true; updateBadge()
        BoxLog.log("PROFIL", "Pastille sélectionnée ($why)")
        main.removeCallbacks(badgeIdle); main.postDelayed(badgeIdle, 10_000)
    }

    /**
     * Touches pendant que la pastille est affichée. Flèche droite sur l'avatar d'Oqee : la pastille est sélectionnée.
     * Pastille sélectionnée : OK ouvre « Qui regarde ? », gauche / haut / bas / retour la quittent.
     * Renvoie null pour laisser la touche à Oqee.
     */
    private fun badgeKey(event: android.view.KeyEvent): Boolean? {
        val k = event.keyCode
        if (event.action == android.view.KeyEvent.ACTION_UP) {
            if (k == swallowUpKey) { swallowUpKey = -1; return true }
            return null
        }
        if (event.action != android.view.KeyEvent.ACTION_DOWN) return null
        val end = badgeEnd ?: return null
        if (badgeSelected) {
            when (k) {
                android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER -> {
                    swallowUpKey = k; badgeSelected = false; hideBadge()
                    BoxLog.log("PROFIL", "Pastille de l'accueil : changement de profil")
                    askWhoWatches()
                    return true
                }
                android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_BACK,
                android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                    swallowUpKey = k; badgeSelected = false; updateBadge(); return true
                }
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {   // déjà au bout : la pastille reste sélectionnée 10 s de plus
                    swallowUpKey = k; main.removeCallbacks(badgeIdle); main.postDelayed(badgeIdle, 10_000); return true
                }
                else -> { badgeSelected = false; updateBadge(); return null }
            }
        }
        if (k != android.view.KeyEvent.KEYCODE_DPAD_RIGHT && k != android.view.KeyEvent.KEYCODE_DPAD_UP) return null
        val before = focusRect()
        if (!badgeHome && k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && before != null &&
            ProfileBadge.focusAtEnd(before[0], before[1], before[2], before[3], end)) {
            swallowUpKey = k; selectBadge("flèche droite depuis l'avatar d'Oqee"); return true
        }
        val screenH = resources.displayMetrics.heightPixels
        // Toutes les box : flèche droite sur le dernier élément de la ligne du haut (réglages, horloge…) → la pastille
        val lastTop = k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT && ProfileBadge.lastOfTopRow(before, runCatching { screenNodes() }.getOrNull().orEmpty(), screenH)
        if (before != null && (before[1] + before[3]) / 2 < screenH * 0.3)
            BoxLog.change("PASTILLE", "${android.view.KeyEvent.keyCodeToString(k)} · focus ${before.joinToString(",")} · bout de ligne : $lastTop")
        else if (before == null) BoxLog.change("PASTILLE", "${android.view.KeyEvent.keyCodeToString(k)} · aucun focus lisible")
        if (lastTop) {
            swallowUpKey = k; selectBadge("flèche droite au bout de la ligne du haut"); return true
        }
        // Flèche haut sans effet tout en haut de l'écran : la pastille aussi
        if (k == android.view.KeyEvent.KEYCODE_DPAD_UP) main.postDelayed({
            if (badgeEnd != null && !badgeSelected && ProfileBadge.reachesBadge(before, focusRect(), screenH))
                selectBadge("flèche haut tout en haut de l'accueil")
        }, 450)
        return null
    }

    private fun stillThereCheck(rules: BoxRules, now: Long, interactive: Boolean) {
        if (!interactive || rules.stillThereMin <= 0 || overlays.stillVisible) return
        if (now - lastInteraction < rules.stillThereMin * 60_000L) return
        overlays.showStillThere(60, onYes = { lastInteraction = nowMs() }, onTimeout = {
            pauseMedia()
            act(GLOBAL_ACTION_HOME, "personne devant la TV (« Tu es toujours là ? » sans réponse)")
            if (android.os.Build.VERSION.SDK_INT >= 28) act(GLOBAL_ACTION_LOCK_SCREEN, "mise en veille après « Tu es toujours là ? »")
            addDiag("sleep", "Personne devant la TV : mise en veille")
            lastInteraction = nowMs()
        })
    }

    @Synchronized
    private fun evaluate() {
        val now = nowMs()
        val interactive = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        val pkg = if (interactive) current else null
        val allRules = store.rules()
        var profile = activeProfile(allRules)
        // Pastille de profil : réapparaît après « Qui regarde ? » ou un écran de blocage
        if ((current in ProfileBadge.OQEE || current == homePkg() || badgeEnd != null) && !badgeSelected) scheduleBadge(500)
        // Profil par défaut choisi par le parent : appliqué d'office à l'allumage, sans « Qui regarde ? »
        if (interactive && allRules.enabled && profile == null && !overlays.whoVisible) allRules.startProfile()?.let { def ->
            store.setActiveProfile(def.id); lastBlockPkg = null; lastInteraction = now
            BoxLog.log("PROFIL", "${def.name} appliqué d'office à l'allumage (profil par défaut)")
            overlays.showBanner("${def.emoji} ${def.name} · changer : pastille en haut à droite de l'accueil")
            server.push(JSONObject().put("event", "profile").put("id", def.id).put("name", def.name).put("emoji", def.emoji))
            addDiag("profile", "Profil par défaut appliqué à l'allumage : ${def.name}")
            profile = def
        }

        // journal (l'accueil et les Paramètres ne comptent pas comme du temps d'écran)
        val counted = pkg?.takeIf { it !in exempt && !ProtectedApps.isSettings(it) && !ProtectedApps.isInstaller(it) &&
            !(overlays.blockVisible && lastBlockPkg == it) }
        // Nouvelle session quand l'appli OU le profil change (avant : Netflix gardé après « Qui regarde ? »
        // restait compté pour l'ancien profil, rien n'apparaissait dans l'Activité de l'enfant choisi)
        val profileId = profile?.id ?: ""
        if (counted != sessionPkg || (counted != null && profileId != sessionProfile)) {
            if (sessionId >= 0) log.extend(sessionId, now)
            sessionId = if (counted != null) log.open(counted, now, profileId) else -1L
            sessionPkg = counted
            sessionProfile = profileId
        } else if (sessionId >= 0) log.extend(sessionId, now)

        stillThereCheck(allRules, now, interactive)
        // « Qui regarde ? » dès l'allumage ou la sortie de veille, même sur l'écran d'accueil
        if (interactive && allRules.enabled && allRules.profiles.isNotEmpty() && profile == null) {
            if (!overlays.whoVisible && !overlays.pinVisible) {
                pauseMedia(); overlays.hideTimer()
                val lastId = store.lastProfile()
                val last = allRules.profiles.firstOrNull { it.id == lastId }
                overlays.showWhoWatches(allRules.profiles, lastId,
                    { fr.paul.telecommande.shared.ProfileSwitch.needsPin(last, it, store.hasPin()) },
                    info = { p -> whoInfo(allRules, p, now) },
                    footer = if (allRules.bedtimeEnabled && allRules.bedtimeStart != allRules.bedtimeEnd) "Extinction à ${RulesEngine.hhmm(allRules.bedtimeStart)}" else null) { pickProfile(it) }
            } else if (audioPlaying()) pauseMedia()   // pas de vidéo qui tourne derrière « Qui regarde ? »
            return
        }
        if (pkg == null) { overlays.hideTimer(); return }
        // Paramètres et installation : code parent dès qu'il existe, quels que soient les règles et le profil (Parents
        // compris). Sans accessibilité (TV 1.6.0), la TV ne lit plus l'écran : elle ne sait plus reconnaître la fiche de
        // l'appli TV (forcer l'arrêt, désinstaller) parmi les Paramètres, alors tous les Paramètres sont protégés.
        if (isProtected(pkg)) { protectSettings(now, pkg); return }
        // Test des programmes : aussi sans règles actives (profil Parents, contrôle désactivé) — il ne bloque rien
        // Lecture des programmes en arrière-plan, même sans règles (profil Parents…) : apprentissage et historique, sans blocage
        val diagOnly = { if (pkg !in exempt) programCheck(pkg, BoxRules(), null, Stats.startOfDay(now)) }
        if (!allRules.enabled) { overlays.hideTimer(); diagOnly(); return }
        val rules = allRules.forProfile(profile)
        if (!rules.enabled) { overlays.hideTimer(); diagOnly(); return }

        // Début / fin du temps libre : on le dit à l'écran et au téléphone
        val activeNow = RulesEngine.rulesActive(rules, Stats.minuteOfDay(now), Stats.dayOfWeek(now))
        if (lastActive != null && lastActive != activeNow) {
            val msg = if (activeNow) "Les règles de la TV recommencent" else "Temps libre : plus de limites " +
                (if (rules.activeFrom != rules.activeTo) "jusqu'à ${RulesEngine.hhmm(rules.activeFrom)}" else "aujourd'hui")
            overlays.showBanner(msg)
            server.push(JSONObject().put("event", "rules_state").put("active", activeNow).put("message", msg))
        }
        lastActive = activeNow

        if (ProtectedApps.isInstaller(pkg)) return
        // Contournement : l'écran de blocage est affiché mais une vidéo continue en fond (lecture en arrière-plan, image dans l'image…)
        if (overlays.blockVisible && audioPlaying()) { pauseMedia(); addDiagOnce("bypass", "Lecture en fond pendant un blocage : mise en pause") }
        if (pkg in exempt) { overlays.hideTimer(); return }

        val day = Stats.startOfDay(now)
        if (day != warnedDay) { warned.clear(); warnedDay = day; store.purge(day); endGrace() }
        val ctx = usage(pkg, now, allRules, profile)

        // Sablier discret : moins de 15 minutes restantes
        val left = RulesEngine.remaining(rules, rules.apps[pkg], ctx)
        // Derniers quarts d'heure : on retient la durée affichée par le lecteur dès que ses commandes apparaissent
        if (rules.graceMin > 0 && left != null && left < 15 * 60_000L && runCatching { Media.remaining(this, pkg) }.getOrNull() == null) readPlayer(pkg, now)
        if (rules.showTimer && left != null && left in 1 until 15 * 60_000L) {
            overlays.showTimer("Encore ${RulesEngine.fmt(left)}", urgent = left <= 5 * 60_000L)
        } else overlays.hideTimer()

        val verdict = RulesEngine.evaluate(rules, label(pkg), rules.apps[pkg], ctx)
        if (verdict !is Verdict.Block && programCheck(pkg, rules, profile, day)) return
        when (val v = verdict) {
            is Verdict.Block -> {
                // Fin d'épisode : une vidéo est en cours → on attend qu'elle se termine (silence) ou la grâce max
                val timeKind = v.kind == Verdict.KIND_APP || v.kind == Verdict.KIND_TOTAL
                val graceKey = GraceKey.of(day, profile?.id ?: "", pkg, v.kind)
                if (timeKind && rules.graceMin > 0) {
                    val playing = audioPlaying()
                    if (graceUntil == 0L && playing && store.claimGrace(graceKey)) {
                        graceUntil = now + rules.graceMin * 60_000L; gracePkg = pkg; silentSince = 0
                        store.setGraceState(graceUntil, pkg)
                        watchContent(true)
                        val ep = episodeLeft(pkg, now)
                        graceEnd = ep?.let { now + it.first } ?: 0L; graceSource = ep?.second ?: ""
                        val cut = EpisodeEnd.deadline(now, graceUntil, ep?.first)
                        overlays.showBanner(when {
                            EpisodeEnd.fits(now, graceUntil, ep?.first) -> "C'est le dernier épisode : la TV s'arrêtera à la fin, dans ${RulesEngine.fmt(cut - now)}"
                            ep != null -> "Temps écoulé : la TV s'arrêtera dans ${rules.graceMin} min, avant la fin de cet épisode"
                            else -> "C'est le dernier épisode : la TV s'arrêtera à la fin"
                        })
                        server.push(JSONObject().put("event", "grace").put("pkg", pkg).put("label", label(pkg)).put("until", cut)
                            .put("episodeEnd", graceEnd > 0))
                        addDiag("grace", "Temps écoulé sur ${label(pkg)} : fin d'épisode, " + (ep?.let { (ms, src) ->
                            "épisode fini dans ${RulesEngine.fmt(ms)} ($src), coupure dans ${RulesEngine.fmt(cut - now)}"
                        } ?: "durée inconnue, coupure au plus tard dans ${rules.graceMin} min"))
                        if (graceEnd > 0) main.postDelayed({ evaluate() }, cut - now + 500)
                        return
                    }
                    var endReached = false
                    if (graceUntil > 0 && gracePkg == pkg && now < graceUntil) {
                        episodeLeft(pkg, now)?.let { (ms, src) ->
                            val end = now + ms
                            // La fin recule de plus d'1 min 30 : l'épisode suivant a commencé (ou on est revenu en arrière)
                            if (graceEnd > 0 && end > graceEnd + 90_000L) { endReached = true; addDiag("grace", "Épisode suivant commencé ($src)") }
                            else { if (graceEnd == 0L) main.postDelayed({ evaluate() }, ms + EpisodeEnd.MARGIN_MS + 500); graceEnd = end; graceSource = src }
                        }
                        if (!endReached && graceEnd > 0 && now >= graceEnd + EpisodeEnd.MARGIN_MS) { endReached = true; addDiag("grace", "Fin de l'épisode atteinte ($graceSource)") }
                    }
                    if (!endReached && graceUntil > 0 && gracePkg == pkg && now < graceUntil) {
                        // Les applis enchaînent l'épisode suivant sans silence : on coupe dès l'écran de fin
                        // (les boutons « épisode suivant » des commandes du lecteur s'affichent aussi quand on appuie
                        //  sur la télécommande : on exige un écran stable 5 s, sans touche pressée)
                        val next = nextEpisodeOnScreen()?.takeIf { now - lastInteraction > 8_000 }
                        if (next != null) {
                            if (nextSeenSince == 0L) nextSeenSince = now
                            if (now - nextSeenSince < 5_000) { main.postDelayed({ evaluate() }, 2_500); return }
                            addDiag("grace", "Fin d'épisode repérée : $next")
                        } else {
                            nextSeenSince = 0
                            if (playing) { silentSince = 0; return }
                            if (silentSince == 0L) { silentSince = now; return }
                            if (now - silentSince < 8_000) return
                        }
                    } else if (graceUntil > 0 && now >= graceUntil) {
                        addDiag("grace", "Fin d'épisode non repérée (${rules.graceMin} min écoulées) : " +
                            (runCatching { rootInActiveWindow?.let { collectText(it, 0) } }.getOrNull() ?: "").replace(Regex("\\s+"), " ").take(200))
                    }
                    endGrace()
                }
                block(pkg, v, rules)
            }
            is Verdict.Warn -> {
                val bucket = if (v.remainingMs <= 60_000) "1" else "5"
                if (warned.add("$pkg|$bucket")) overlays.showBanner(v.message)
            }
            Verdict.Allowed -> { if (gracePkg == pkg) endGrace() }
        }
    }

    // ---------- Programmes : titres, chaînes, classification (7+, -12, violence…) ----------

    private var progKey: String? = null
    private var progId = -1L
    private var progRating: fr.paul.telecommande.shared.Rating? = null
    /** Classification vue pour chaque titre (Netflix ne l'affiche qu'au début de la lecture). */
    private val ratings = object : LinkedHashMap<String, fr.paul.telecommande.shared.Rating>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, fr.paul.telecommande.shared.Rating>?) = size > 200
    }

    @Volatile private var progWatch = false
    private var lastFullRead = 0L
    private var lastCueRead = 0L
    private var lastReadKey = ""
    private var progDiagUntil = 0L
    private var lastProgDiag = 0L
    private var lastProgDiagKey = ""
    private val recent = ArrayDeque<Pair<Long, String>>()     // textes vus par événements, 30 s
    private var lastHarvest = 0L
    private val RATING_ID = Regex("(?i)(rating|maturity|advisory|classif|certif|parental|age_?limit|agerating|pegi|csa)")

    private fun remember(t: CharSequence?) {
        val v = t?.toString()?.trim() ?: return
        if (v.isEmpty() || v.length > 200) return
        val now = nowMs()
        synchronized(recent) {
            while (recent.isNotEmpty() && now - recent.first().first > 30_000) recent.removeFirst()
            if (recent.none { it.second == v }) { recent.addLast(now to v); if (recent.size > 300) recent.removeFirst() }
        }
    }

    private fun harvest(e: AccessibilityEvent) {
        e.text?.forEach { remember(it) }
        remember(e.contentDescription)
        val now = nowMs()
        if (now - lastHarvest < 400) return
        lastHarvest = now
        runCatching { e.source?.let { walk(it, 120) { t, _ -> remember(t) } } }
    }

    private fun recentTexts(): List<String> = synchronized(recent) {
        val now = nowMs(); recent.filter { now - it.first < 30_000 }.map { it.second }
    }

    /** Parcourt un arbre de l'écran : [visit](texte, nom de l'élément). */
    private fun walk(root: android.view.accessibility.AccessibilityNodeInfo, max: Int, visit: (CharSequence, String?) -> Unit): Int {
        val q = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
        q.add(root); var seen = 0
        while (q.isNotEmpty() && seen < max) {
            val n = q.removeFirst(); seen++
            val id = runCatching { n.viewIdResourceName }.getOrNull()
            n.text?.let { visit(it, id) }
            n.contentDescription?.let { visit(it, id) }
            if (android.os.Build.VERSION.SDK_INT >= 26) n.hintText?.let { visit(it, id) }
            if (android.os.Build.VERSION.SDK_INT >= 28) { n.paneTitle?.let { visit(it, id) }; n.tooltipText?.let { visit(it, id) } }
            if (android.os.Build.VERSION.SDK_INT >= 30) n.stateDescription?.let { visit(it, id) }
            for (i in 0 until minOf(n.childCount, 60)) n.getChild(i)?.let { q.add(it) }
        }
        return seen
    }

    private class Screen(val texts: List<String>, val ratingIds: List<String>, val nodes: Int, val windows: Int)

    /** Tous les textes de toutes les fenêtres à l'écran (lecteur, incrustations), comme un lecteur d'écran. */
    private fun readScreen(pkg: String): Screen = runCatching {
        val out = ArrayList<String>(); val ids = ArrayList<String>()
        val roots = runCatching { windows.mapNotNull { it.root } }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(rootInActiveWindow) }
            .filter { it.packageName?.toString() == pkg || it.packageName == null }
        var nodes = 0
        for (r in roots) nodes += walk(r, 700 - nodes) { t, id ->
            val v = t.toString().trim()
            if (v.isEmpty() || v.length > 200) return@walk
            out += v
            // Badge de classification sans « + » (« 13 » dans un élément nommé maturity_rating) : on le lit comme « 13+ »
            if (id != null && RATING_ID.containsMatchIn(id)) { ids += id.substringAfterLast('/') + "=" + v.take(30); Regex("^(\\d{1,2})$").find(v)?.let { out += "${it.groupValues[1]}+" } }
        }
        Screen(out.distinct(), ids.distinct(), nodes, roots.size)
    }.getOrDefault(Screen(emptyList(), emptyList(), 0, 0))

    /**
     * Apprentissage en arrière-plan : pour chaque appli, d'où viennent le titre et la classification
     * (lecteur, écran, guide des programmes). Le téléphone le consulte dans « Santé de la TV ».
     */
    private var lastLearn = 0L
    private fun learn(pkg: String, title: String?, screen: Screen, meta: List<String>, guide: TvGuide.Program?, r: fr.paul.telecommande.shared.Rating) {
        val now = nowMs()
        if (now - lastLearn < 15_000) return
        lastLearn = now
        val prefs = getSharedPreferences("box_learn", MODE_PRIVATE)
        val o = runCatching { JSONObject(prefs.getString(pkg, "{}") ?: "{}") }.getOrDefault(JSONObject())
        fun inc(k: String) = o.put(k, o.optInt(k) + 1)
        inc("samples")
        if (title != null) inc("title")
        val cue = fr.paul.telecommande.shared.RatingReader.playerTexts(screen.texts) + fr.paul.telecommande.shared.RatingReader.playerTexts(recentTexts())
        if (cue.isNotEmpty()) { inc("playerCue"); o.put("lastCue", cue.take(3).joinToString(" · ").take(80)) }
        val fromScreen = fr.paul.telecommande.shared.RatingReader.read(if (title != null) screen.texts + recentTexts() else cue)
        val fromMeta = fr.paul.telecommande.shared.RatingReader.read(meta)
        if (fromScreen.age != null || fromScreen.contents.isNotEmpty()) inc("ratingScreen")
        if (fromMeta.age != null || fromMeta.contents.isNotEmpty()) inc("ratingMeta")
        if (guide != null) inc("guide")
        if (guide?.age != null) inc("ratingGuide")
        if (screen.ratingIds.isNotEmpty()) o.put("ratingIds", screen.ratingIds.take(3).joinToString("; "))
        if (r.age != null || r.contents.isNotEmpty()) o.put("lastRating", ratingLabel(r)).put("lastRatingTitle", title ?: "")
        o.put("label", label(pkg)).put("last", now).put("lastTitle", title ?: "")
        prefs.edit().putString(pkg, o.toString()).apply()
    }

    private fun learnReport(): JSONArray {
        val prefs = getSharedPreferences("box_learn", MODE_PRIVATE)
        return JSONArray(prefs.all.mapNotNull { (pkg, v) -> runCatching { JSONObject(v as String).put("pkg", pkg) }.getOrNull() }
            .sortedByDescending { it.optLong("last") })
    }

    /** Test des programmes (10 min, demandé depuis le téléphone) : ce que la TV arrive à lire, dans le journal du parent. */
    private fun progDiag(pkg: String, title: String?, sub: String?, screen: Screen, meta: List<String>, rating: fr.paul.telecommande.shared.Rating, guide: TvGuide.Program? = null) {
        val now = nowMs()
        val k = "$pkg|$title|${rating.age}|${rating.contents}"
        if (now - lastProgDiag < 15_000 && k == lastProgDiagKey) return
        lastProgDiag = now; lastProgDiagKey = k
        val ratingish = (screen.texts + recentTexts() + meta).filter { t ->
            val r = fr.paul.telecommande.shared.RatingReader.read(listOf(t)); r.age != null || r.contents.isNotEmpty()
        }.distinct().take(8)
        val text = "${label(pkg)} · titre : ${title ?: "—"}" + (sub?.let { " / $it" } ?: "") +
            " · classification : " + (if (rating.age != null || rating.contents.isNotEmpty()) ratingLabel(rating) else "non trouvée") +
            " · écran : ${screen.windows} fenêtre(s), ${screen.nodes} éléments, ${screen.texts.size} textes, ${recentTexts().size} textes passagers" +
            " · infos média : " + (Media.keys(this, pkg).joinToString(",").ifEmpty { if (Media.allowed(this)) "aucune" else "accès « titre en cours » non autorisé" }) +
            " · guide TV : " + (guide?.let { "trouvé (${it.channel}, ${it.ratings.joinToString(",").ifEmpty { "sans classification" }}${if (it.genres.isNotBlank()) ", " + it.genres else ""})" } ?: runCatching { TvGuide.summary(this) }.getOrDefault("erreur")) +
            (if (screen.ratingIds.isNotEmpty()) " · éléments classification : " + screen.ratingIds.take(5).joinToString("; ") else "") +
            (if (ratingish.isNotEmpty()) " · textes repérés : " + ratingish.joinToString(" | ") { it.take(60) } else "")
        server.push(JSONObject().put("event", "progdiag").put("text", text))
        // Gardé aussi sur la TV (40 dernières lignes) : le téléphone peut le récupérer même s'il était fermé
        val meta = getSharedPreferences("box_meta", MODE_PRIVATE)
        val arr = runCatching { JSONArray(meta.getString("progdiag", "[]")) }.getOrDefault(JSONArray())
        arr.put(JSONObject().put("at", now).put("text", text))
        val keep = JSONArray(); for (i in maxOf(0, arr.length() - 40) until arr.length()) keep.put(arr.get(i))
        meta.edit().putString("progdiag", keep.toString()).apply()
    }

    /** Bloque le programme en cours s'il est interdit pour ce profil. true = écran d'interdiction affiché. */
    private fun programCheck(pkg: String, rules: BoxRules, profile: fr.paul.telecommande.shared.Profile?, day: Long): Boolean {
        val now = nowMs()
        val media = runCatching { Media.nowPlaying(this) }.getOrNull()?.takeIf { it.optString("pkg") == pkg }
        var playing = media?.optBoolean("playing") == true || audioPlaying()
        // Sans « Titre en cours » ni son détecté : on regarde l'écran (toutes les 5 s) ; un texte de classification
        // de lecteur (« Classé 7+ », « Rated », « Déconseillé aux moins de… ») indique qu'un programme démarre.
        if (!playing && now - lastCueRead > 5_000) {
            lastCueRead = now
            val texts = readScreen(pkg).texts + recentTexts()
            if (fr.paul.telecommande.shared.FilmApps.isFilmApp(pkg))
                // Vie privée : le journal (partageable) ne garde jamais les textes de l'écran (titres, recherches tapées…),
                // seulement leur nombre et les mentions de classification utiles au diagnostic.
                BoxLog.change("ÉCRAN", "${label(pkg)} : ${texts.size} textes lisibles" + (if (texts.isEmpty()) " (l'appli ne montre rien à l'accessibilité)" else
                    texts.filter { fr.paul.telecommande.shared.RatingReader.isPlayerCue(it) }.take(3).let { cues -> if (cues.isEmpty()) " (contenu masqué)" else " (contenu masqué) · classification : " + cues.joinToString(" | ") { it.take(40) } }))
            if (texts.any { fr.paul.telecommande.shared.RatingReader.isPlayerCue(it) }) playing = true
        }
        val title = media?.optString("title")?.takeIf { it.isNotBlank() }
        val sub = media?.optString("subtitle")?.takeIf { it.isNotBlank() }
        val key = "$pkg|" + (title?.let { fr.paul.telecommande.shared.ProgramFilter.key(it) } ?: "")
        if (!playing && progId >= 0) { progKey = null; progId = -1L }        // pause : la séance d'historique se termine
        if (key != progKey) {
            progKey = key; keySince = now; progRating = if (title != null) ratings[key] else null
            if (onceKey != key) onceKey = null
            progId = if (title != null && playing) log.openProgram(pkg, title, sub ?: "", profile?.id ?: "", now) else -1L
        }
        // Règles de programmes en vigueur : mots interdits, âge (réglé ou celui de l'enfant), contenus, ou films sans classification
        val active = profile?.unlimited != true && (rules.blockedPrograms.isNotEmpty() || rules.maxAge > 0 || (profile?.programMaxAge() ?: 0) > 0 ||
            rules.blockedContents.isNotEmpty() || (rules.unknownPolicy != "allow" && fr.paul.telecommande.shared.FilmApps.isFilmApp(pkg)))
        val diag = now < progDiagUntil
        // Écoute des textes passagers dès qu'une lecture est en cours (apprentissage permanent, en arrière-plan)
        if (!progWatch) { progWatch = true; refreshEvents() }
        // La classification ne se lit que pendant une lecture (bande-annonce comprise) : pas sur l'accueil d'une appli
        // Sans règle de programmes : lecture complète de l'écran toutes les 10 s seulement (économie de la box)
        if (playing && (active || diag || now - lastFullRead > 10_000 || key != lastReadKey)) {
            lastFullRead = now; lastReadKey = key
            val screen = readScreen(pkg)
            val meta = Media.allText(this, pkg)
            // Guide des programmes : classification officielle et genre du programme qui porte ce titre
            val guide = runCatching { TvGuide.find(this, title) }.getOrNull()
            val guideTexts = guide?.let { g -> listOfNotNull(g.age?.let { if (it == 0) "Tous publics" else "$it+" }, g.genres.takeIf { it.isNotBlank() }) } ?: emptyList()
            // Titre connu (lecture confirmée) : tous les textes ; sinon seulement l'annonce du lecteur (« Classé 7+ … »)
            val shown = if (title != null) screen.texts + recentTexts()
                else fr.paul.telecommande.shared.RatingReader.playerTexts(screen.texts) + fr.paul.telecommande.shared.RatingReader.playerTexts(recentTexts())
            val r = fr.paul.telecommande.shared.RatingReader.read(shown + meta + guideTexts)
            if (diag) progDiag(pkg, title, sub, screen, meta, r, guide)
            learn(pkg, title, screen, meta, guide, r)
            if (r.age != null || r.contents.isNotEmpty()) {
                val old = progRating
                // Avec un titre connu, on garde la classification vue au début de la lecture ; sans titre, seulement l'écran actuel
                progRating = if (old != null && title != null) fr.paul.telecommande.shared.Rating(maxOf(old.age ?: 0, r.age ?: 0).takeIf { old.age != null || r.age != null }, old.contents + r.contents) else r
                if (title != null) progRating?.let { ratings[key] = it }
            } else if (title == null) progRating = null
        }
        // Lecture sans classification lisible : celle du programme choisi juste avant (vignette, page de détail), si récente
        if (playing && progRating?.age == null) chosenAge[pkg]?.takeIf { now - it.second < 5 * 60_000L }?.let { (a, _) ->
            progRating = fr.paul.telecommande.shared.Rating(a, progRating?.contents ?: emptySet())
        }
        var reason = if (active) fr.paul.telecommande.shared.ProgramRules.blockReason(rules, profile, title, sub, progRating) else null
        // Film ou série sans classification lisible après 10 s de lecture : demander au parent (ou bloquer), selon son réglage
        var unknown = false
        if (active && reason == null && title != null && playing && now - keySince > 10_000) {
            when (fr.paul.telecommande.shared.ProgramRules.unknownAction(rules, profile, pkg, title, progRating)) {
                "ask" -> { reason = "Classification introuvable : un parent doit d'abord valider."; unknown = true }
                "block" -> reason = "Classification introuvable : les films et séries non classés sont bloqués."
            }
        }
        val allowed = store.programAllowed(day, key) || onceKey == key
        BoxLog.change("PROGRAMME", "${label(pkg)} · " + (if (playing) "lecture" else "pas de lecture détectée") +
            " (son ${if (audioPlaying()) "oui" else "non"}, titre ${if (media != null) "« ${title ?: "?"} »" else "inconnu"})" +
            " · règles ${if (active) "actives (âge max ${profile?.programMaxAge() ?: rules.maxAge})" else "inactives"}" +
            " · classification ${progRating?.let { ratingLabel(it).ifBlank { "vide" } } ?: "non lue"}" +
            (reason?.let { " · ${if (allowed) "autorisé par le parent" else "à bloquer"} : $it" } ?: ""))
        if (progId >= 0 && playing) log.extendProgram(progId, now, progRating?.let { ratingLabel(it) }, reason != null && !allowed)
        if (reason == null || allowed) return false
        blockProgram(pkg, title ?: recentTitle(pkg), reason, day, key, profile, unknown)
        return true
    }

    private fun ratingLabel(r: fr.paul.telecommande.shared.Rating) =
        listOfNotNull(r.age?.let { if (it == 0) "Tous publics" else "$it+" }, r.contents.takeIf { it.isNotEmpty() }?.joinToString(", ") {
            fr.paul.telecommande.shared.RatingReader.CONTENT_LABELS[it]?.lowercase() ?: it }).joinToString(" · ")

    private var lastProgramBlock = ""
    private var keySince = 0L
    /** « Cette fois » : autorisé jusqu'au prochain programme. */
    @Volatile private var onceKey: String? = null

    private data class ProgReq(val id: String, val pkg: String, val key: String, val title: String?, val reason: String, val profile: String, val day: Long)
    private val progReqs = java.util.concurrent.ConcurrentHashMap<String, ProgReq>()
    private var pendingProgKey = ""

    private fun blockProgram(pkg: String, title: String?, reason: String, day: Long, key: String,
                             profile: fr.paul.telecommande.shared.Profile? = null, unknown: Boolean = false) {
        pauseMedia()
        if (overlays.pinVisible) return
        if (lastProgramBlock == key && overlays.blockVisible) return
        lastProgramBlock = key
        lastBlockPkg = pkg
        act(GLOBAL_ACTION_HOME, "programme bloqué sur ${label(pkg)}")
        val what = title ?: label(pkg)
        addDiag("program", "Programme bloqué sur ${label(pkg)} : $what. $reason")
        BoxLog.log("BLOCAGE", "${label(pkg)} : $what · $reason")
        val parent: (() -> Unit)? = if (store.hasPin()) ({
            overlays.hideBlock()
            overlays.showPinPadEx("Autoriser « ${what.take(40)} » aujourd'hui", ::pinError,
                onSuccess = {
                    store.allowProgram(day, key); lastProgramBlock = ""; lastBlockPkg = null
                    overlays.hideBlock(); overlays.showBanner("Programme autorisé pour aujourd'hui")
                    relaunch(pkg)
                },
                onCancel = { lastProgramBlock = ""; main.post { evaluate() } })
        }) else null
        val heading = if (unknown) "Classification inconnue" else "Programme non autorisé"
        val body = (if (title != null) "« ${title.take(60)} »\n" else "") + reason
        fun show(pending: Boolean): Unit = overlays.showBlock(heading, body, store.phones().isNotEmpty(), 0, pending, parent,
            icon = if (unknown) "❔" else "🚫", requestLabel = "Demander au parent") {
            // Demande au téléphone du parent : il choisit cette fois, aujourd'hui ou toujours
            val id = java.util.UUID.randomUUID().toString().take(12)
            progReqs[id] = ProgReq(id, pkg, key, title, reason, profile?.id ?: "", day)
            pendingProgKey = key
            val prof = store.rules().profiles.firstOrNull { it.id == profile?.id }
            server.push(JSONObject().put("event", "program_request").put("id", id).put("pkg", pkg).put("label", label(pkg))
                .put("title", title ?: "").put("reason", reason).put("unknown", unknown)
                .put("profile", profile?.id ?: "").put("profileName", prof?.let { "${it.emoji} ${it.name}" } ?: ""))
            addDiag("program", "Demande au parent : ${title ?: label(pkg)}")
            show(true)
        }
        show(pendingProgKey == key && progReqs.values.any { it.key == key })
    }

    private fun relaunch(pkg: String) {
        (packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: packageManager.getLaunchIntentForPackage(pkg))
            ?.let { runCatching { startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }

    /** Réponse du parent : "once", "today", "always" (la règle « toujours » arrive aussi par les règles du téléphone) ou "refuse". */
    private fun programRespond(id: String, scope: String): JSONObject {
        val r = progReqs.remove(id) ?: return err("Demande introuvable ou déjà traitée")
        if (pendingProgKey == r.key) pendingProgKey = ""
        lastProgramBlock = ""; lastBlockPkg = null
        overlays.hideBlock()
        when (scope) {
            "refuse" -> { overlays.showBanner("Demande refusée"); return JSONObject().put("ok", true) }
            "today" -> store.allowProgram(r.day, r.key)
            "always" -> { store.allowProgram(r.day, r.key); onceKey = r.key }
            else -> onceKey = r.key
        }
        overlays.showBanner(when (scope) { "today" -> "Autorisé pour aujourd'hui"; "always" -> "Autorisé pour toujours"; else -> "Autorisé cette fois" })
        relaunch(r.pkg)
        return JSONObject().put("ok", true)
    }

    // ---------- Clic sur « Lecture » : vérifié AVANT la première image ----------

    private fun playClicked(pkg: String) {
        if (pkg == packageName || pkg in exempt || !fr.paul.telecommande.shared.FilmApps.isFilmApp(pkg)) return
        val allRules = store.rules()
        if (!allRules.enabled) return
        val profile = activeProfile(allRules)
        val rules = allRules.forProfile(profile)
        if (!rules.enabled || profile?.unlimited == true) return
        val texts = readScreen(pkg).texts.ifEmpty { recentTexts() }
        // La classification de la page : la première trouvée (celle du titre choisi, pas des suggestions plus bas)
        val age = texts.asSequence().mapNotNull { fr.paul.telecommande.shared.RatingReader.read(listOf(it)).age }.firstOrNull()
        age?.let { chosenAge[pkg] = it to nowMs() }
        val r = fr.paul.telecommande.shared.Rating(age, fr.paul.telecommande.shared.RatingReader.read(texts).contents)
        val now = nowMs(); val day = Stats.startOfDay(now)
        val key = "$pkg|clic"
        if (store.programAllowed(day, key) || onceKey == key) return
        var reason = fr.paul.telecommande.shared.ProgramRules.blockReason(rules, profile, null, null, r)
        var unknown = false
        if (reason == null) when (fr.paul.telecommande.shared.ProgramRules.unknownAction(rules, profile, pkg, null, r)) {
            "ask" -> { reason = "Classification introuvable : un parent doit d'abord valider."; unknown = true }
            "block" -> reason = "Classification introuvable : les films et séries non classés sont bloqués."
        }
        BoxLog.log("LECTURE", "${label(pkg)} : clic sur Lecture · classification de la page = " + (age?.let { "$it+" } ?: "aucune") +
            (r.contents.takeIf { it.isNotEmpty() }?.let { " · contenus $it" } ?: "") + " · profil ${profile?.name ?: "aucun"} (âge max ${profile?.programMaxAge() ?: 0}) · " +
            (reason?.let { "BLOQUÉ : $it" } ?: "autorisé") + " · ${texts.size} textes (masqués)" +
            texts.filter { fr.paul.telecommande.shared.RatingReader.isPlayerCue(it) }.take(3).let { c -> if (c.isEmpty()) "" else " · classification : " + c.joinToString(" | ") { it.take(40) } })
        if (reason == null) return
        addDiag("program", "Lecture interceptée sur ${label(pkg)} (" + (age?.let { "$it+" } ?: "sans classification") + ")")
        blockProgram(pkg, recentTitle(pkg), reason, day, key, profile, unknown)
    }

    private fun usage(pkg: String, now: Long, allRules: BoxRules, profile: fr.paul.telecommande.shared.Profile?): UsageContext {
        val day = Stats.startOfDay(now)
        val totals = (if (allRules.profiles.isEmpty()) log.totals(day, now) else log.totals(day, now, profile?.id ?: "")).filterKeys { it !in exempt }
        // Temps et bonus du même enfant sur ses téléphones et tablettes : un seul temps d'écran par jour
        val fam = family.others(profile?.id, now)
        return UsageContext(
            minuteOfDay = Stats.minuteOfDay(now), dayOfWeek = Stats.dayOfWeek(now),
            usedMs = totals[pkg] ?: 0L, totalMs = totals.values.sum() + fam[0],
            bonusMs = store.bonusMs(day, pkg), totalBonusMs = store.bonusMs(day, "*") + fam[1],
            scheduleOverride = store.overrideUntil(pkg) > now, bedtimeOverride = store.overrideUntil("*") > now
        )
    }

    /**
     * Accorde [ms] sur [pkg] en levant TOUTES les règles qui bloquent (couvre-feu, horaires, temps total, temps de l'appli),
     * pour qu'une seule autorisation suffise. [fallback] : la règle de la demande, si plus rien ne bloque déjà.
     */
    private fun grant(pkg: String, ms: Long, fallback: String, by: String = "code parent") {
        val now = nowMs()
        val allRules = store.rules()
        val profile = activeProfile(allRules)
        val rules = allRules.forProfile(profile)
        val g = RulesEngine.grants(rules, label(pkg), rules.apps[pkg], usage(pkg, now, allRules, profile), ms)
            .ifEmpty { if (fallback == Verdict.KIND_BLOCKED) emptyMap() else mapOf(fallback to ms) }
        for ((k, amount) in g) when (k) {
            Verdict.KIND_TOTAL -> { store.addBonus(Stats.startOfDay(now), "*", amount); profile?.let { family.addBonus(it.id, amount); live.soon() } }
            Verdict.KIND_SCHEDULE -> store.setOverride(pkg, now + amount)
            Verdict.KIND_BEDTIME -> store.setOverride("*", now + amount)
            else -> store.addBonus(Stats.startOfDay(now), pkg, amount)
        }
        // Les demandes encore en attente pour ce qui vient d'être levé sont réglées : sinon la notification restait sur le
        // téléphone, et l'accepter plus tard redonnait du temps une deuxième fois.
        val lifted = g.keys
        val reqs = store.requests()
        val closed = reqs.filter { r ->
            r.optString("status") == "pending" &&
                (r.optString("pkg") == pkg || r.optString("kind") in setOf(Verdict.KIND_TOTAL, Verdict.KIND_BEDTIME).intersect(lifted))
        }
        if (closed.isNotEmpty()) {
            closed.forEach { it.put("status", "accepted").put("by", by).put("minutes", (ms / 60_000L).toInt()) }
            store.saveRequests(reqs)
            closed.forEach { server.push(JSONObject(it.toString()).put("event", "request_update")) }
        }
        if (g.size > 1 || g.values.any { it > ms })
            addDiag("grant", "Autorisation pour ${label(pkg)} : " + g.entries.joinToString(" + ") { "${it.key} ${RulesEngine.fmt(it.value)}" })
    }

    private fun block(pkg: String, v: Verdict.Block, rules: BoxRules) {
        pauseMedia()
        if (overlays.pinVisible) return   // le parent est en train de valider : on ne recouvre pas le pavé
        val again = lastBlockPkg == pkg && overlays.blockVisible   // déjà affiché : on renvoie l'accueil sans le re-noter
        act(GLOBAL_ACTION_HOME, "${label(pkg)} bloquée : ${v.title}", log = !again)
        if (again) return
        BoxLog.log("BLOCAGE", "${label(pkg)} : ${v.title} · ${v.reason}")
        lastBlockPkg = pkg
        val pending = store.requests().any { it.optString("pkg") == pkg && it.optString("status") == "pending" && it.optString("kind") == v.kind }
        // Le parent peut débloquer sur place avec son code (sauf appli totalement interdite)
        val parent: (() -> Unit)? = if (store.hasPin() && v.kind != Verdict.KIND_BLOCKED) ({ parentUnlock(pkg, v) }) else null
        overlays.showBlock(v.title, v.reason, v.canRequest, rules.requestMinutes, pending, parent) {
            requestTime(pkg, v.kind, rules.requestMinutes)
            overlays.showBlock(v.title, v.reason, true, rules.requestMinutes, true, parent) {}
        }
    }

    /** Code parent saisi sur la TV : 30 minutes de plus, puis retour direct dans l'appli. */
    private fun parentUnlock(pkg: String, v: Verdict.Block) {
        overlays.hideBlock()
        overlays.showPinPadEx("Continuer la lecture (+30 min)", ::pinError,
            onSuccess = {
                val now = nowMs()
                grant(pkg, 30 * 60_000L, v.kind)
                lastBlockPkg = null
                overlays.hideBlock()
                overlays.showBanner("Code parent accepté : +30 min sur ${label(pkg)}")
                server.push(JSONObject().put("event", "parent_unlock").put("pkg", pkg).put("label", label(pkg)).put("minutes", 30).put("at", now))
                (packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: packageManager.getLaunchIntentForPackage(pkg))?.let { runCatching { startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }
            },
            onCancel = { lastBlockPkg = null; main.post { evaluate() } })
    }

    /** Code parent saisi sur la TV : null si bon, sinon le message (essais restants, pause en cours). */
    private fun pinError(pin: String): String? {
        val r = store.tryPin(pin)
        if (r == fr.paul.telecommande.shared.PinThrottle.Result.Ok) return null
        if (r is fr.paul.telecommande.shared.PinThrottle.Result.Locked && r.fails > 0)
            addDiag("pin", "${r.fails} codes parent faux sur la TV : pause de ${RulesEngine.fmt(r.ms)}")
        // Jamais les chiffres tapés dans le journal : seulement le fait et les essais restants
        if (r is fr.paul.telecommande.shared.PinThrottle.Result.Wrong)
            addDiag("pin", "Code parent faux tapé sur la TV · encore ${r.triesLeft} essai(s) avant une pause")
        return fr.paul.telecommande.shared.PinThrottle.message(r)
    }

    private fun protectSettings(now: Long, pkg: String) {
        if (!store.hasPin() || now < settingsUnlockedUntil || overlays.pinVisible) return
        val title = if (ProtectedApps.isInstaller(pkg)) "Installer ou supprimer une appli" else "Paramètres protégés"
        overlays.showPinPadEx(title, ::pinError,
            onSuccess = { unlockSettings() },
            onCancel = { act(GLOBAL_ACTION_BACK, "$title : code parent annulé"); act(GLOBAL_ACTION_HOME, "$title : code parent annulé") })
    }

    private var lastOwnInfoCheck = 0L
    private val OWN_INFO_ACTIONS = listOf("Désinstaller", "Forcer l'arrêt", "Uninstall", "Force stop")

    /**
     * Fiche de l'appli TV (forcer l'arrêt, désinstaller) ou désinstallation, d'où qu'on l'ouvre (Paramètres, volet
     * « Applications » de l'accueil Free…) : code parent TOUJOURS, quel que soit le profil (Parents compris) et même
     * règles coupées, dès qu'un code existe. Sans ça, un enfant arrêtait ou supprimait la protection (vu le 29/11/2026
     * sur Freebox Player POP, Box 1.4.70). On reconnaît la fiche à son contenu : le nom du paquet, ou le nom de l'appli
     * avec « Désinstaller » / « Forcer l'arrêt ».
     */
    private fun guardOwnAppInfo(event: AccessibilityEvent) {
        val t = event.eventType
        if (t != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && t != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
        val p = event.packageName?.toString() ?: return
        val installer = ProtectedApps.isInstaller(p)
        if (!ProtectedApps.isSettings(p) && !installer) return
        if (ownInfoLocked(installer)) return
        // Lu tout de suite, puis relu un peu plus tard : à l'ouverture, l'arbre de la fiche est souvent encore vide, et
        // les événements suivants tombaient dans les 700 ms d'attente : la fiche restait ouverte sans code (Android 7, 11)
        val now = nowMs()
        if (now - lastOwnInfoCheck >= 700) { lastOwnInfoCheck = now; checkOwnAppInfo(p, installer, runCatching { event.source }.getOrNull()) }
        if (!ownInfoRecheck) {
            ownInfoRecheck = true
            main.postDelayed({ checkOwnAppInfo(p, installer, null) }, 400)
            main.postDelayed({ ownInfoRecheck = false; checkOwnAppInfo(p, installer, null) }, 1_200)
        }
    }

    @Volatile private var ownInfoRecheck = false

    private fun ownInfoLocked(installer: Boolean): Boolean {
        val now = nowMs()
        return !store.hasPin() || now < settingsUnlockedUntil || overlays.pinVisible || (installer && now < selfUpdateUntil)
    }

    private fun checkOwnAppInfo(p: String, installer: Boolean, source: AccessibilityNodeInfo?) {
        if (ownInfoLocked(installer)) return
        val nom = label(packageName)
        val racines = listOfNotNull(source, runCatching { rootInActiveWindow }.getOrNull())
        // Encore la bonne fenêtre ? (relecture : l'enfant a pu en sortir)
        if (source == null && racines.none { it.packageName?.toString() == p }) return
        val mine = racines.any { r ->
            runCatching {
                r.findAccessibilityNodeInfosByText(packageName).isNotEmpty() ||
                    (r.findAccessibilityNodeInfosByText(nom).isNotEmpty() &&
                        (installer || OWN_INFO_ACTIONS.any { r.findAccessibilityNodeInfosByText(it).isNotEmpty() }))
            }.getOrDefault(false)
        }
        if (!mine) return
        BoxLog.log("DÉCISION", "Fiche ou désinstallation de l'appli TV ouverte (${label(p)}) : code parent demandé, quel que soit le profil")
        addDiagOnce("own_info", "Quelqu'un a ouvert la fiche de l'appli TV (forcer l'arrêt, désinstaller)")
        overlays.showPinPadEx("Protéger l'appli TV", ::pinError,
            onSuccess = { unlockSettings() },
            onCancel = { act(GLOBAL_ACTION_BACK, "Appli TV protégée : code parent annulé"); act(GLOBAL_ACTION_HOME, "Appli TV protégée : code parent annulé") })
    }

    /** Nouveau téléphone à appairer : le parent valide avant que le code d'appairage s'affiche. */
    fun approvePairing(onOk: () -> Unit, onCancel: () -> Unit) {
        addDiag("pair", "Un nouveau téléphone demande à être appairé")
        overlays.showPinPadEx("Appairer un nouveau téléphone ?", ::pinError, onSuccess = onOk, onCancel = onCancel)
    }

    // ---------- Paramètres et installation d'applis : protégés par le code parent ----------

    @Volatile private var selfUpdateUntil = 0L

    /** Notre propre mise à jour passe par l'installeur d'Android : on ne la bloque pas (3 minutes). */
    fun allowSelfUpdate() { selfUpdateUntil = nowMs() + 3 * 60_000L }

    private fun isProtected(pkg: String): Boolean =
        ProtectedApps.isSettings(pkg) || (ProtectedApps.isInstaller(pkg) && nowMs() > selfUpdateUntil)

    /** Commandes du lecteur des réglages rapides du téléphone : avance / recul dans la vidéo, muet. */
    private fun mediaControl(action: String, by: Long): JSONObject = when (action) {
        "seek" -> {
            val done = runCatching { Media.seekBy(this, by) }.getOrNull()
            BoxLog.log("CONTROLE", "Avance/recul ${by}s : ${done ?: "aucune session pilotable"}")
            if (done != null) JSONObject().put("ok", true).put("done", done) else err("Aucune lecture pilotable")
        }
        "mute" -> {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val r = runCatching { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI) }
            BoxLog.log("CONTROLE", "Muet : ${r.fold({ "envoyé" }, { it.message ?: "erreur" })}")
            if (r.isSuccess) JSONObject().put("ok", true) else err("Muet impossible")
        }
        else -> err("Commande inconnue")
    }

    // ---------- Journal : qui a fait quoi (touches, actions de la Box, sorties d'applis, état de la TV) ----------

    @Volatile private var lastKeyAt = 0L
    @Volatile private var lastKeyName = ""
    @Volatile private var lastBoxActionAt = 0L
    @Volatile private var lastBoxAction = ""
    @Volatile private var lastPhoneCmdAt = 0L
    @Volatile private var lastPhoneCmd = ""
    @Volatile private var lastStateLog = 0L

    /** Action système faite par la Box elle-même (accueil, retour, veille), toujours notée avec sa raison. */
    private fun act(action: Int, reason: String, log: Boolean = true): Boolean {
        val name = when (action) { GLOBAL_ACTION_HOME -> "Accueil"; GLOBAL_ACTION_BACK -> "Retour"; GLOBAL_ACTION_RECENTS -> "Applis récentes"
            GLOBAL_ACTION_NOTIFICATIONS -> "Notifications"; else -> if (android.os.Build.VERSION.SDK_INT >= 28 && action == GLOBAL_ACTION_LOCK_SCREEN) "Veille" else "action $action" }
        lastBoxActionAt = nowMs(); lastBoxAction = "$name : $reason"
        if (log) BoxLog.log("ACTION", "La Box envoie « $name » · $reason")
        return performGlobalAction(action)
    }

    /** Touches de la vraie télécommande (et du téléphone). Les lettres et chiffres ne sont jamais notés. */
    private fun logKey(e: android.view.KeyEvent) {
        val k = e.keyCode
        if (e.isPrintingKey && k != android.view.KeyEvent.KEYCODE_SPACE) return
        val name = android.view.KeyEvent.keyCodeToString(k).removePrefix("KEYCODE_")
        lastKeyAt = nowMs(); lastKeyName = name
        val arrows = k == android.view.KeyEvent.KEYCODE_DPAD_UP || k == android.view.KeyEvent.KEYCODE_DPAD_DOWN ||
            k == android.view.KeyEvent.KEYCODE_DPAD_LEFT || k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT
        val src = runCatching { e.device?.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "?"
        val msg = "$name · ${current?.let { label(it) } ?: "?"} · source : $src"
        if (arrows) BoxLog.change("TOUCHE", msg) else BoxLog.log("TOUCHE", msg)
        val now = lastKeyAt
        if (now - lastStateLog > 15 * 60_000L) { lastStateLog = now; BoxLog.log("ÉTAT", stateLine()) }
    }

    /** Une appli quitte l'écran : on dit pourquoi (touche, Box, téléphone) ou que la cause est inconnue. */
    private fun exitReport(old: String, new: String) {
        if (old in exempt || old == packageName) return
        val now = nowMs()
        fun ago(t: Long) = if (t == 0L) "jamais" else "il y a ${(now - t) / 1000} s"
        val cause = when {
            now - lastBoxActionAt < 8_000 -> "par la Box : $lastBoxAction"
            now - lastKeyAt < 5_000 && lastKeyName in setOf("HOME", "BACK", "ESCAPE", "POWER", "TV_POWER", "SLEEP", "SETTINGS", "TV", "GUIDE", "MENU") ->
                "touche $lastKeyName de la télécommande"
            now - lastPhoneCmdAt < 5_000 -> "commande du téléphone : $lastPhoneCmd"
            now - lastKeyAt < 3_000 -> "juste après la touche $lastKeyName (dans l'appli)"
            else -> "SANS TOUCHE NI ACTION DE LA BOX (fermeture par l'appli elle-même ou par Android)"
        }
        val playing = runCatching { audioPlaying() }.getOrDefault(false)
        BoxLog.log("SORTIE", "${label(old)} → ${label(new)} · cause : $cause · dernière touche $lastKeyName ${ago(lastKeyAt)} · " +
            "dernière action Box ${ago(lastBoxActionAt)} · son en cours : ${if (playing) "oui" else "non"} · ${memLine()}")
    }

    private fun memLine(): String = runCatching {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val mine = runCatching { am.getProcessMemoryInfo(intArrayOf(android.os.Process.myPid()))[0].totalPss / 1024 }.getOrDefault(-1)
        "mémoire libre ${mi.availMem / 1_048_576} / ${mi.totalMem / 1_048_576} Mo (seuil ${mi.threshold / 1_048_576} Mo${if (mi.lowMemory) ", MÉMOIRE BASSE" else ""}) · appli Box $mine Mo"
    }.getOrDefault("mémoire ?")

    /** Photo de l'état de la TV, ajoutée au journal à l'allumage, toutes les 15 min d'usage et à chaque export. */
    private fun stateLine(): String = runCatching {
        val rules = store.rules()
        val p = activeProfile(rules)
        val v = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
        val up = SystemClock.elapsedRealtime() / 60_000
        "Box $v · à l'écran : ${current?.let { label(it) } ?: "?"} · profil : ${p?.name ?: "aucun"}${if (p?.unlimited == true) " (sans limite)" else ""} · " +
            "contrôle ${if (rules.enabled) "actif" else "désactivé"} (${rules.profiles.size} profils) · TV allumée depuis ${up / 60} h ${up % 60} min · " +
            "${memLine()} · fils ${Thread.activeCount()}"
    }.getOrDefault("état ?")

    private fun pauseMedia() {
        val playing = audioPlaying()
        if (playing) {
            val why = Throwable().stackTrace.getOrNull(1)?.methodName?.substringBefore('$').orEmpty()
            BoxLog.log("ACTION", "Pause envoyée à ${current?.let { label(it) } ?: "l'appli à l'écran"} ($why)")
            lastBoxActionAt = nowMs(); lastBoxAction = "pause ($why)"
        }
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
    }

    // ---------- Demandes de temps ----------

    private fun requestTime(pkg: String, kind: String, minutes: Int) {
        val req = JSONObject().put("id", UUID.randomUUID().toString()).put("pkg", pkg).put("label", label(pkg))
            .put("kind", kind).put("minutes", minutes).put("at", nowMs()).put("status", "pending")
        store.saveRequests(store.requests().filterNot { it.optString("pkg") == pkg && it.optString("status") == "pending" } + req)
        server.push(JSONObject(req.toString()).put("event", "request"))
    }

    private fun respond(id: String, accept: Boolean, minutes: Int, by: String): JSONObject {
        val r0 = store.requests().firstOrNull { it.optString("id") == id } ?: return err("Demande introuvable")
        if (r0.optString("status") != "pending") return err("Demande déjà traitée")
        val pkg = r0.optString("pkg")
        val ms = minutes.coerceIn(1, 240) * 60_000L
        if (accept) grant(pkg, ms, r0.optString("kind"), by)
        // relu après grant(), qui a pu régler d'autres demandes
        val list = store.requests()
        val r = list.firstOrNull { it.optString("id") == id } ?: r0
        r.put("status", if (accept) "accepted" else "refused").put("by", by).put("minutes", minutes)
        store.saveRequests(list)
        overlays.hideBlock()
        lastBlockPkg = null
        overlays.showBanner(if (accept) "Demande acceptée : +$minutes min sur ${r.optString("label")}" else "Demande refusée")
        server.push(JSONObject(r.toString()).put("event", "request_update"))
        return JSONObject().put("ok", true)
    }

    // ---------- Écran allumé / éteint : nouveau « Qui regarde ? » à chaque allumage ----------

    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    BoxLog.log("ÉCRAN", "TV en veille (écran éteint) · ${current?.let { label(it) } ?: "?"} à l'écran · profil remis à zéro")
                    store.setActiveProfile(null); overlays.hideTimer(); endGrace(); hideBadge()
                }
                Intent.ACTION_SCREEN_ON -> {
                    BoxLog.log("ÉCRAN", "TV allumée · ${stateLine()}")
                    // Le temps passé sur les téléphones et tablettes des enfants est relu tout de suite
                    if (::family.isInitialized) { family.soon(); familyTick() }
                    lastInteraction = nowMs(); main.post { evaluate() }
                }
            }
        }
    }

    private fun registerScreenReceiver() {
        val f = android.content.IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }
        registerReceiver(screenReceiver, f)
    }

    // ---------- Diagnostic ----------

    private val crashWords = listOf("s'est arrêté", "s'est arrêtée", "ne répond pas", "has stopped", "keeps stopping", "isn't responding", "s'arrête")

    private fun detectCrash(e: AccessibilityEvent) {
        val p = e.packageName?.toString() ?: return
        if (p != "android" && p != "com.android.systemui") return
        val txt = (e.text.joinToString(" ") + " " + (runCatching { e.source?.let { collectText(it, 0) } }.getOrNull() ?: "")).trim()
        if (crashWords.any { txt.contains(it, ignoreCase = true) }) addDiag("crash", txt.take(160))
    }

    private fun collectText(n: android.view.accessibility.AccessibilityNodeInfo, depth: Int): String {
        if (depth > 4) return ""
        val sb = StringBuilder(n.text?.toString() ?: "")
        for (i in 0 until minOf(n.childCount, 12)) n.getChild(i)?.let { sb.append(' ').append(collectText(it, depth + 1)) }
        return sb.toString()
    }

    private var lastOnce = 0L
    private fun addDiagOnce(kind: String, text: String) {
        val now = nowMs()
        if (now - lastOnce > 60_000) { lastOnce = now; addDiag(kind, text) }
    }

    private fun addDiag(kind: String, text: String) {
        val e = JSONObject().put("kind", kind).put("text", text).put("at", nowMs()).put("app", current ?: "")
        BoxLog.log("DÉCISION", "[$kind] $text")
        store.addDiag(e)
        if (::server.isInitialized) server.push(JSONObject(e.toString()).put("event", "diag"))
    }

    // ---------- Vraie souris (flèche dessinée + gestes) ----------

    private fun tapAt(x: Float, y: Float, long: Boolean = false): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 24) return false
        val path = android.graphics.Path().apply { moveTo(x, y) }
        val g = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, if (long) 700 else 60)).build()
        return dispatchGesture(g, null, null)
    }

    private fun swipe(x: Float, y: Float, dy: Float): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 24) return false
        val (_, h) = resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        val y2 = (y - dy).coerceIn(5f, h - 5f)
        val path = android.graphics.Path().apply { moveTo(x, y); lineTo(x, y2) }
        val g = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 220)).build()
        return dispatchGesture(g, null, null)
    }

    // ---------- Saisie de texte depuis le téléphone ----------

    private fun findEditable(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int = 0): android.view.accessibility.AccessibilityNodeInfo? {
        if (n == null || depth > 25) return null
        if (n.isEditable && n.isVisibleToUser) return n
        for (i in 0 until n.childCount) findEditable(n.getChild(i), depth + 1)?.let { return it }
        return null
    }

    private fun typeText(text: String, submit: Boolean): JSONObject {
        val root = rootInActiveWindow ?: return err("Aucune fenêtre active")
        val field = root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: findEditable(root) ?: return err("Aucun champ de saisie à l'écran : sélectionnez d'abord la zone de texte")
        field.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS)
        val args = android.os.Bundle().apply {
            putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = field.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        var submitted = false
        if (submit && android.os.Build.VERSION.SDK_INT >= 30) {
            submitted = field.performAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        lastInteraction = nowMs()
        return if (ok) JSONObject().put("ok", true).put("submitted", submitted).put("hint", if (android.os.Build.VERSION.SDK_INT >= 26) field.hintText?.toString() ?: "" else "")
        else err("Le champ a refusé le texte")
    }

    // ---------- Applis (avec icônes), lancement, ouverture de liens ----------

    private fun iconB64(pkg: String): String? = runCatching {
        val pm = packageManager
        val dr = runCatching { pm.getApplicationBanner(pkg) }.getOrNull() ?: pm.getApplicationIcon(pkg)
        // qualité « écran de téléphone » : bannière TV 320×180, icône 192×192
        val w = if (dr.intrinsicWidth > dr.intrinsicHeight * 1.3) 320 else 192
        val h = if (w == 320) 180 else 192
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp); dr.setBounds(0, 0, w, h); dr.draw(c)
        val out = java.io.ByteArrayOutputStream(); bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
    }.getOrNull()

    private fun launch(pkg: String): Boolean {
        val i = packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
    }

    // ---------- « Reprendre » : ce que les applis publient pour l'écran d'accueil ----------

    private data class Row(val id: String, val pkg: String, val title: String, val episode: String, val last: Long, val intentUri: String)

    /** Rangée « Reprendre » d'Android TV, plus les « Reprendre la lecture… » que Netflix met dans sa propre rangée. */
    private fun rows(): List<Row> {
        val out = ArrayList<Row>()
        fun read(uri: android.net.Uri, prefix: String, keep: (android.database.Cursor) -> Boolean) = runCatching {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                fun str(col: String) = c.getColumnIndex(col).takeIf { it >= 0 }?.let { i -> runCatching { c.getString(i) }.getOrNull() }.orEmpty()
                while (c.moveToNext()) {
                    if (!keep(c)) continue
                    val pkg = str("package_name"); val title = str("title"); val intent = str("intent_uri")
                    if (pkg.isBlank() || title.isBlank() || intent.isBlank() || pkg == packageName) continue
                    out += Row(prefix + str("_id"), pkg, title, str("episode_title"), str("last_engagement_time_utc_millis").toLongOrNull() ?: 0L, intent)
                }
            }
        }
        read(android.media.tv.TvContract.WatchNextPrograms.CONTENT_URI, "w") { true }
        read(android.media.tv.TvContract.PreviewPrograms.CONTENT_URI, "p") { c ->
            c.getColumnIndex("short_description").takeIf { it >= 0 }?.let { c.getString(it) }?.startsWith("Reprendre la lecture") == true
        }
        return out
    }

    private fun continueWatching(max: Int): List<JSONObject> {
        val launchable = tvApps().map { it.first }.toSet()
        return rows().filter { it.pkg in launchable }
            .sortedWith(compareByDescending<Row> { it.last }.thenByDescending { it.id })
            .distinctBy { it.pkg + "|" + it.title }.take(max.coerceIn(1, 50))
            .map { JSONObject().put("id", it.id).put("pkg", it.pkg).put("label", label(it.pkg)).put("title", it.title).put("episode", it.episode).put("last", it.last) }
    }

    /** Relance un programme de la rangée, par son identifiant (le lien vient de la box, pas du téléphone). */
    private fun openRow(id: String): Boolean {
        val row = rows().firstOrNull { it.id == id } ?: return false
        val intent = runCatching { Intent.parseUri(row.intentUri, Intent.URI_INTENT_SCHEME) }.getOrNull() ?: return false
        if (intent.component?.packageName.let { it != null && it != row.pkg }) return false
        if (intent.component == null) intent.setPackage(row.pkg)
        intent.selector = null
        BoxLog.log("REPRENDRE", "${label(row.pkg)} : ${row.title}")
        return runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
    }

    /** Recherche texte de la TV (Assistant Google), sans passer par la voix ; à défaut, YouTube. */
    private fun search(q: String): Boolean {
        val text = q.trim().take(200).ifBlank { return false }
        val tries = listOf(
            Intent("android.search.action.GLOBAL_SEARCH").putExtra(android.app.SearchManager.QUERY, text).setPackage("com.google.android.katniss"),
            Intent("android.search.action.GLOBAL_SEARCH").putExtra(android.app.SearchManager.QUERY, text),
            Intent(Intent.ACTION_SEARCH).putExtra(android.app.SearchManager.QUERY, text).setPackage("com.google.android.youtube.tv"),
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/results?search_query=" + android.net.Uri.encode(text))).setPackage("com.google.android.youtube.tv"))
        BoxLog.log("RECHERCHE", "« $text »")
        return tries.any { i -> runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false) }
    }

    private fun openUrl(url: String): Boolean {
        val uri = android.net.Uri.parse(url.trim())
        if (uri.scheme != "http" && uri.scheme != "https") return false
        val yt = Regex("""(?:youtube\.com/watch\?v=|youtu\.be/|youtube\.com/shorts/)([\w-]{6,})""").find(url)?.groupValues?.get(1)
        val tries = buildList {
            if (yt != null) {
                add(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/watch?v=$yt")).setPackage("com.google.android.youtube.tv"))
                add(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("vnd.youtube:$yt")))
            }
            add(Intent(Intent.ACTION_VIEW, uri))
        }
        return tries.any { i -> runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false) }
    }

    // ---------- Commandes des téléphones appairés ----------

    fun command(cmd: String, req: JSONObject, phoneName: String, phoneFp: String): JSONObject {
        if (cmd !in QUIET_COMMANDS) {
            lastPhoneCmdAt = nowMs(); lastPhoneCmd = "$cmd ($phoneName)"
            BoxLog.log("TÉLÉPHONE", "$phoneName → $cmd" + (req.optString("action").takeIf { it.isNotBlank() && cmd != "text" }?.let { " $it" } ?: "") +
                (req.optString("pkg").takeIf { it.isNotBlank() }?.let { " · ${label(it)}" } ?: ""))
        }
        return commandImpl(cmd, req, phoneName, phoneFp)
    }

    private fun commandImpl(cmd: String, req: JSONObject, phoneName: String, phoneFp: String): JSONObject = when (cmd) {
        "status" -> status()
        "media_control" -> mediaControl(req.optString("action"), req.optLong("by", 10))
        "usage" -> usage(req.optLong("from"), req.optLong("to", nowMs()), req.optString("profile").take(64).ifBlank { null })
        "history" -> history(req.optLong("after"), phoneFp)
        "history_ack" -> { historyAck(phoneFp, req.optLong("upto")); JSONObject().put("ok", true) }
        "history_reply" -> { historyReply(req); JSONObject().put("ok", true) }
        "apps" -> JSONObject().put("ok", true).put("apps", JSONArray().apply {
            val icons = req.optBoolean("icons")
            tvApps().forEach { (p, l) -> put(JSONObject().put("pkg", p).put("label", l).apply { if (icons) iconB64(p)?.let { put("icon", it) } }) }
        })
        "launch" -> if (launch(req.optString("pkg"))) JSONObject().put("ok", true) else err("Impossible d'ouvrir cette appli")
        "open_url" -> if (openUrl(req.optString("url"))) JSONObject().put("ok", true) else err("Lien non pris en charge")
        "search" -> if (search(req.optString("q"))) JSONObject().put("ok", true) else err("Recherche impossible sur cette box")
        "continue_watching" -> JSONObject().put("ok", true).put("items", JSONArray(continueWatching(req.optInt("max", 30))))
        "open_row" -> if (openRow(req.optString("id"))) JSONObject().put("ok", true) else err("Programme introuvable")
        "pointer" -> { overlays.movePointer(req.optDouble("dx").toFloat(), req.optDouble("dy").toFloat()); lastInteraction = nowMs(); JSONObject().put("ok", true) }
        "pointer_click" -> {
            overlays.pulsePointer(); lastInteraction = nowMs()
            if (tapAt(overlays.pointerX + 2, overlays.pointerY + 2, req.optBoolean("long"))) JSONObject().put("ok", true) else err("Clic impossible sur cette box")
        }
        "pointer_scroll" -> { swipe(overlays.pointerX, overlays.pointerY, req.optDouble("dy").toFloat()); JSONObject().put("ok", true) }
        "back" -> { act(GLOBAL_ACTION_BACK, "touche Retour envoyée par $phoneName"); JSONObject().put("ok", true) }
        "type_text" -> typeText(req.optString("text"), req.optBoolean("submit"))
        "message" -> {
            if (req.optBoolean("pause", true)) pauseMedia()
            overlays.showMessage(req.optString("emoji", "📣"), req.optString("title"), req.optString("text")) {
                server.push(JSONObject().put("event", "message_seen").put("title", req.optString("title")).put("at", nowMs()))
            }
            JSONObject().put("ok", true)
        }
        "set_profile" -> {
            val id = req.optString("id").ifBlank { null }
            BoxLog.log("PROFIL", (store.rules().profiles.firstOrNull { it.id == id }?.name ?: "aucun") + " choisi depuis $phoneName")
            store.setActiveProfile(id); lastBlockPkg = null; main.post { evaluate() }
            JSONObject().put("ok", true)
        }
        "diag" -> JSONObject().put("ok", true).put("events", JSONArray(store.diag()))
        "dev_screen" -> devScreen(req.optInt("max", 400).coerceIn(10, 1500))
        "dev_events" -> JSONObject().put("ok", true).put("now", nowMs()).put("events", devEventsSince(req.optLong("since")))
        "dev_probe" -> devProbe()
        "dev_tvquery" -> devTvQuery(req.optString("table", "watch_next"), req.optString("pkg"), req.optInt("limit", 10))
        "dev_kill" -> {
            // Ferme une appli en arrière-plan (ex. Netflix, pour qu'elle relise les réglages d'accessibilité au démarrage)
            val pkg = req.optString("pkg")
            if (pkg == current) act(GLOBAL_ACTION_HOME, "fermeture de ${label(pkg)} demandée par $phoneName")
            main.postDelayed({ runCatching { (getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).killBackgroundProcesses(pkg) } }, 1_500)
            BoxLog.log("DEV", "Fermeture de $pkg demandée")
            JSONObject().put("ok", true)
        }
        "dev_action" -> devAction(req.optString("text"), req.optString("action", "click"))
        "dev_global" -> JSONObject().put("ok", act(when (req.optString("action")) {
            "home" -> GLOBAL_ACTION_HOME; "recents" -> GLOBAL_ACTION_RECENTS; "notifications" -> GLOBAL_ACTION_NOTIFICATIONS; else -> GLOBAL_ACTION_BACK }, "outil de développement ($phoneName)"))
        "box_log" -> {
            BoxLog.log("TV", "Journal demandé par $phoneName · ${stateLine()}")
            JSONObject().put("ok", true).put("log", BoxLog.tail(req.optInt("max", 800_000).coerceIn(10_000, 1_500_000)))
                .put("state", stateLine()).put("diag", JSONArray(store.diag()))
                .put("learn", learnReport())
        }
        "get_rules" -> JSONObject().put("ok", true).put("rules", store.rules().toJson()).put("hasPin", store.hasPin())
            .put("myPin", store.phonePins().containsKey(phoneFp))
        "set_rules" -> {
            val incoming = BoxRules.fromJson(req.optJSONObject("rules"))
            val stored = store.rules()
            // Code parent : propre à chaque téléphone, gardé à part. Les règles partagées n'en contiennent pas.
            if (incoming.pinHash.isNotBlank()) store.setPhonePin(phoneFp, incoming.pinHash)
            incoming.pinHash = ""
            // Plusieurs téléphones : la TV garde la version de référence. Un téléphone qui a modifié
            // une copie dépassée (un autre téléphone est passé entre-temps) reçoit la version de la TV.
            val base = if (req.has("base")) req.optLong("base") else null
            if (fr.paul.telecommande.shared.RulesSync.isConflict(stored.version, base)) {
                BoxLog.log("RÈGLES", "Changement de $phoneName refusé : copie dépassée ($base < ${stored.version})")
                JSONObject().put("ok", true).put("conflict", true).put("rules", store.rules().toJson()).put("version", stored.version)
            } else {
                synchronized(rulesLock) {
                    incoming.version = fr.paul.telecommande.shared.RulesSync.nextVersion(store.rules().version, incoming.version)
                    store.saveRules(incoming)
                }
                family.soon()   // le nouveau contrat part tout de suite vers les téléphones et tablettes des enfants
                lastBlockPkg = null
                main.post { evaluate(); maybeShowContract(activeProfile(incoming)) }
                BoxLog.log("RÈGLES", "Règles v${incoming.version} reçues de $phoneName, partagées aux autres téléphones")
                server.push(JSONObject().put("event", "rules").put("version", incoming.version).put("by", phoneName))
                JSONObject().put("ok", true).put("version", incoming.version)
            }
        }
        "set_pin" -> {
            val changed = store.setPhonePin(phoneFp, req.optString("pinHash"))
            if (changed) BoxLog.log("RÈGLES", "Code parent de $phoneName enregistré (les autres parents gardent le leur)")
            JSONObject().put("ok", true).put("pins", store.phonePins().size)
        }
        "end_grace" -> {
            if (graceUntil > 0) { graceUntil = nowMs() - 1; graceEnd = 0; nextSeenSince = 0; silentSince = 0 }
            main.post { evaluate() }
            addDiag("grace", "Coupure demandée depuis le téléphone ($phoneName)")
            JSONObject().put("ok", true)
        }
        "pin_pending" -> {
            val p = overlays.pendingPin
            JSONObject().put("ok", true).apply {
                if (p != null) { put("pin", p.first); put("title", p.second); overlays.pinPadState()?.let { put("pad", it) } }
                // Demande de programme en attente (si le lien permanent avec le téléphone était coupé)
                progReqs.values.maxByOrNull { it.id }?.let { r ->
                    val prof = store.rules().profiles.firstOrNull { it.id == r.profile }
                    put("program", JSONObject().put("event", "program_request").put("id", r.id).put("pkg", r.pkg).put("label", label(r.pkg))
                        .put("title", r.title ?: "").put("reason", r.reason).put("unknown", r.reason.startsWith("Classification introuvable"))
                        .put("profile", r.profile).put("profileName", prof?.let { "${it.emoji} ${it.name}" } ?: ""))
                }
            }
        }
        "pin_approve" -> {
            val ok = overlays.approvePin(req.optString("id"), req.optString("title"))
            // Le parent a validé depuis son téléphone (empreinte ou code) : la pause des codes faux sur la TV ne vise que l'enfant
            if (ok) store.pinThrottle.clear()
            addDiag("pin", (if (ok) "Code parent validé depuis le téléphone" else "Validation du téléphone refusée") + " ($phoneName) : ${overlays.lastApproveInfo}")
            // Refus alors qu'un pavé est à l'écran : on le dit sur la TV au lieu de ne rien montrer
            if (!ok) overlays.pinRefusedElsewhere("", "Validation du téléphone refusée : la demande a changé. Revalidez sur le téléphone ou tapez le code ici.")
            JSONObject().put("ok", ok).apply { if (!ok) put("error", "Demande annulée ou expirée sur la TV") }
        }
        "pin_failed" -> {
            // Le parent a tapé un code faux sur son téléphone pour cette demande : la TV l'affiche
            val shown = overlays.pinRefusedElsewhere(req.optString("id").take(64),
                "Code refusé sur le téléphone du parent. Réessayez sur le téléphone ou tapez le code ici.")
            addDiag("pin", "Code parent faux tapé sur le téléphone ($phoneName)" + if (shown) " · affiché sur la TV" else " · aucun pavé à l'écran")
            JSONObject().put("ok", true).put("shown", shown)
        }
        "bonus" -> {
            val now = nowMs()
            val pkg = req.optString("pkg", "*").ifBlank { "*" }
            val minutes = req.optInt("minutes").coerceIn(1, 240)
            store.addBonus(Stats.startOfDay(now), pkg, minutes * 60_000L)
            if (pkg == "*") activeProfile(store.rules())?.let { family.addBonus(it.id, minutes * 60_000L); live.soon() }   // aussi sur ses autres appareils
            // Bonus sur le temps total : si l'appli à l'écran a aussi atteint sa propre limite, on la lève aussi
            // (sinon la TV restait bloquée malgré le bonus). Le couvre-feu et les horaires ne sont pas touchés.
            val shown = lastBlockPkg ?: current
            if (pkg == "*" && shown != null) {
                val allRules = store.rules(); val profile = activeProfile(allRules); val rules = allRules.forProfile(profile)
                // …et la limite propre de l'appli à l'écran s'allonge d'autant, atteinte ou pas (le bonus vaut pour elle)
                RulesEngine.appShareOfBonus(rules, label(shown), rules.apps[shown], usage(shown, now, allRules, profile), minutes * 60_000L)
                    ?.let { store.addBonus(Stats.startOfDay(now), shown, it) }
            }
            overlays.hideBlock(); lastBlockPkg = null
            val reason = req.optString("reason")
            val who = activeProfile(store.rules())?.name
            if (reason.isNotBlank()) overlays.showReward("Bravo${if (who != null) " $who" else ""} ! +$minutes min", reason)
            else overlays.showBanner("Bonus : +$minutes min" + if (pkg == "*") "" else " sur ${label(pkg)}")
            JSONObject().put("ok", true)
        }
        "prog_diag" -> {
            val min = req.optInt("minutes", 10).coerceIn(1, 30)
            progDiagUntil = nowMs() + min * 60_000L
            getSharedPreferences("box_meta", MODE_PRIVATE).edit().putString("progdiag", "[]").apply()
            addDiag("progdiag", "Test des programmes lancé pour $min min ($phoneName)")
            main.post { evaluate() }
            JSONObject().put("ok", true).put("until", progDiagUntil)
        }
        "program_respond" -> programRespond(req.optString("id"), req.optString("scope", "once"))
        "prog_report" -> JSONObject().put("ok", true).put("apps", learnReport())
            .put("perms", JSONObject().put("media", Media.allowed(this)).put("guide", TvGuide.allowed(this)).put("guideAvailable", TvGuide.available()))
        "prog_diag_result" -> JSONObject().put("ok", true).put("until", progDiagUntil)
            .put("lines", runCatching { JSONArray(getSharedPreferences("box_meta", MODE_PRIVATE).getString("progdiag", "[]")) }.getOrDefault(JSONArray()))
        "programs" -> {
            val days = req.optInt("days", 7).coerceIn(1, 30)
            val from = Stats.startOfDay(nowMs()) - (days - 1) * 86_400_000L
            val allRules = store.rules()
            JSONObject().put("ok", true).put("programs", JSONArray(log.programs(from).map { p ->
                JSONObject().put("pkg", p.pkg).put("label", label(p.pkg)).put("title", p.title).put("subtitle", p.subtitle)
                    .put("profile", allRules.profiles.firstOrNull { it.id == p.profile }?.let { "${it.emoji} ${it.name}" } ?: "")
                    .put("ms", p.ms).put("last", p.last).put("rating", p.rating).put("blocked", p.blocked)
            }))
        }
        "set_family" -> {
            family.setMembers(FamilyMember.listFrom(req.optJSONArray("members")))
            familyTick()
            JSONObject().put("ok", true).put("members", family.members().size)
        }
        "requests" -> JSONObject().put("ok", true).put("requests", JSONArray(store.requests().map { it }))
        "respond" -> respond(req.optString("rid"), req.optBoolean("accept"), req.optInt("minutes", 15), phoneName)
        "unpair" -> { store.removePhone(phoneFp); JSONObject().put("ok", true) }
        "update_channel" -> { fr.paul.telecommande.shared.Updater.setTrial(this, req.optBoolean("essai")); JSONObject().put("ok", true) }
        else -> err("Commande inconnue")
    }

    private fun status(): JSONObject {
        val now = nowMs()
        val day = Stats.startOfDay(now)
        val totals = log.totals(day, now).filterKeys { it !in exempt }
        val pkg = current
        return JSONObject().put("ok", true)
            .put("errorsCaught", BoxLog.rattrapees)   // erreurs rattrapées sans arrêter la protection
            .put("clock", JSONObject().put("offsetMs", clock.offsetMs).put("jumps", clockJumps).put("last", lastClockJump).put("auto", autoTime()))
            .put("pkg", pkg ?: "").put("label", pkg?.let { label(it) } ?: "")
            .put("interactive", (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive)
            .put("todayTotal", totals.values.sum())
            .put("today", JSONObject(totals as Map<*, *>))
            .put("labels", JSONObject(totals.keys.associateWith { label(it) } as Map<*, *>))
            .put("media", runCatching { Media.nowPlaying(this) }.getOrNull() ?: JSONObject.NULL)
            .put("pending", JSONArray(store.requests().filter { it.optString("status") == "pending" }))
            .put("perms", JSONObject().put("media", Media.allowed(this)).put("encrypted", store.encrypted))
            .put("rulesVersion", store.rules().version)
            .put("profile", activeProfile(store.rules())?.toJson() ?: JSONObject.NULL)
            .put("profileUsage", profileUsage(now))
            .put("family", familyState())
            .put("badge", JSONObject().put("visible", overlays.badgeVisible).put("selected", badgeSelected)
                .put("home", badgeHome).put("who", overlays.whoVisible).put("pin", overlays.pinVisible).put("homeApp", homePkg() ?: ""))
    }

    /** Temps restant d'un profil aujourd'hui (ms), ou null s'il n'a pas de limite. */
    private fun leftFor(all: BoxRules, p: fr.paul.telecommande.shared.Profile?, now: Long): Long? {
        if (!all.enabled) return null
        val r = all.forProfile(p)
        if (!r.enabled) return null
        return RulesEngine.remaining(r, null, usage("", now, all, p))
    }

    /** Temps du jour et temps restant de chaque profil (« * » : toute la TV), pour le tableau de bord du téléphone. */
    private fun profileUsage(now: Long): JSONObject {
        val all = store.rules()
        val day = Stats.startOfDay(now)
        val o = JSONObject()
        val tv = log.totals(day, now).filterKeys { it !in exempt }.values.sum()
        o.put("*", JSONObject().put("ms", tv).put("left", if (all.profiles.isEmpty()) leftFor(all, null, now) ?: -1L else -1L))
        all.profiles.forEach { p ->
            val ms = log.totals(day, now, p.id).filterKeys { it !in exempt }.values.sum()
            val fam = family.others(p.id, now)
            o.put(p.id, JSONObject().put("ms", ms).put("left", leftFor(all, p, now) ?: -1L)
                // Temps du même enfant sur ses téléphones et tablettes (compris dans « left »)
                .put("family", fam[0]).put("familyBonus", fam[1])
                .put("familyDetail", JSONObject().apply { family.detail(p.id, now).forEach { (n, v) -> put(n, v) } }))
        }
        return o
    }

    /** Appareils des enfants de la famille et dernier échange avec chacun (pour le téléphone du parent). */
    private fun familyState(): JSONObject = JSONObject().put("members", JSONArray().apply {
        family.members().forEach { m -> put(JSONObject().put("name", m.name).put("fp", m.fp).put("last", family.lastOk(m.fp))) }
    })

    /** Sous-titre d'une carte « Qui regarde ? » : temps restant (et s'il est presque écoulé). */
    private fun whoInfo(all: BoxRules, p: fr.paul.telecommande.shared.Profile, now: Long): Pair<String, Boolean>? {
        if (p.unlimited) return null
        val left = runCatching { leftFor(all, p, now) }.getOrNull() ?: return null
        return (if (left <= 0) "Temps écoulé" else "Encore ${RulesEngine.fmt(left)}") to (left < 10 * 60_000L)
    }

    /** Temps passé entre [from] et [to] : toute la TV, ou un seul profil « Qui regarde ? » si [profile] est donné. */
    private fun usage(from: Long, to: Long, profile: String? = null): JSONObject {
        val sessions = log.sessions(from, to).filter { it.pkg !in exempt && (profile == null || it.profile == profile) }
        val totals = Stats.totals(sessions, from, to).filterKeys { it !in exempt }
        val days = ((to - from) / (24 * 3600_000L)).toInt().coerceIn(1, 31)
        val daily = JSONArray()
        var d = Stats.startOfDay(from)
        while (d < to) { val e = Stats.addDays(d, 1); daily.put(Stats.totals(sessions, d, minOf(e, to)).filterKeys { it !in exempt }.values.sum()); d = e }
        return JSONObject().put("ok", true)
            .put("byApp", JSONObject(totals as Map<*, *>))
            .put("labels", JSONObject(totals.keys.associateWith { label(it) } as Map<*, *>))
            .put("hourly", JSONArray(Stats.hourly(sessions, Stats.startOfDay(from), days).toList()))
            .put("daily", daily)
            .put("since", log.first() ?: JSONObject.NULL)
            // Détail de chaque séance [appli, début, fin], bornée à la période : le téléphone en tire ses diagrammes précis
            .put("sessions", JSONArray().apply {
                sessions.takeLast(MAX_SESSIONS).forEach { s ->
                    val a = maxOf(s.start, from); val b = minOf(s.end, to)
                    if (b > a) put(JSONArray().put(s.pkg).put(a).put(b))
                }
            })
            // Renvoyé pour que le téléphone sache que la TV a bien filtré par profil (une ancienne appli TV l'ignore)
            .put("profile", profile ?: "")
    }

    private fun err(m: String) = JSONObject().put("ok", false).put("error", m)

    // ---------- Applis ----------

    fun label(pkg: String): String = labels.getOrPut(pkg) {
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
    }

    fun tvApps(): List<Pair<String, String>> {
        val pm = packageManager
        val pkgs = LinkedHashSet<String>()
        for (cat in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), 0).forEach { pkgs += it.activityInfo.packageName }
        }
        return pkgs.filter { it != packageName && it !in exempt && !ProtectedApps.isSettings(it) && !ProtectedApps.isInstaller(it) }.map { it to label(it) }.sortedBy { it.second.lowercase() }
    }

    private fun computeExempt(): Set<String> {
        val homes = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.packageName }
        // Économiseurs d'écran (Backdrop…) : la TV est allumée mais personne ne regarde, ce n'est pas du temps d'écran
        val dreams = runCatching { packageManager.queryIntentServices(Intent("android.service.dreams.DreamService"), 0).map { it.serviceInfo.packageName } }.getOrDefault(emptyList())
        return (homes + dreams + packageName + TRANSIENT + DREAMS).toSet()
    }

    private fun isIme(pkg: String): Boolean = runCatching {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).enabledInputMethodList.any { it.packageName == pkg }
    }.getOrDefault(false)

    companion object {
        /** Séances renvoyées au plus par « usage » (7 jours d'une TV très utilisée tiennent largement). */
        const val MAX_SESSIONS = 3000
        @Volatile var instance: GuardService? = null
            private set

        /** Commandes de lecture ou très fréquentes (souris) : pas notées une par une dans le journal. */
        private const val K_LEDGER = "history_ledger"
        val QUIET_COMMANDS = setOf("status", "usage", "history", "history_ack", "history_reply", "apps", "pointer", "pointer_scroll", "diag", "dev_screen", "dev_events",
            "dev_probe", "dev_tvquery", "box_log", "get_rules", "pin_pending", "programs", "requests", "prog_diag_result", "prog_report")

        val SETTINGS = ProtectedApps.SETTINGS + ProtectedApps.INSTALLERS
        val DREAMS = setOf("com.google.android.backdrop", "com.android.dreams.basic", "com.android.dreams.phototable")
        /** « 9-1-1: Lone Star, Classé 16+, Sortie… » → « 9-1-1: Lone Star ». */
        val TILE_TITLE = Regex("^\\s*([^,|]{2,80}?),\\s*(?:[^,]*,\\s*)?(?:Classé|Rated|Déconseillé|Tous publics)", RegexOption.IGNORE_CASE)
        /** Annonce d'accessibilité « Sur l'écran Détails de 9-1-1: Lone Star. » */
        val DETAILS_TITLE = Regex("(?:Détails de|Details for)\\s+(.{2,80}?)\\.\\s*$", RegexOption.IGNORE_CASE)
        val TRANSIENT = setOf("com.android.systemui", "android", "com.google.android.katniss", "com.google.android.tvrecommendations")

        // Actions système (anciennes constantes de l'accessibilité) : seule « Accueil » reste faisable
        const val GLOBAL_ACTION_BACK = 1
        const val GLOBAL_ACTION_HOME = 2
        const val GLOBAL_ACTION_RECENTS = 3
        const val GLOBAL_ACTION_NOTIFICATIONS = 4
        const val GLOBAL_ACTION_LOCK_SCREEN = 8

        /** Les deux autorisations sont données : la protection peut tourner. */
        fun enabled(ctx: Context): Boolean = Permissions.ready(ctx)

        /** Démarre (ou relance) la protection ; sans effet si une autorisation manque. */
        fun start(ctx: Context) {
            if (!Permissions.ready(ctx)) return
            val i = Intent(ctx, GuardService::class.java)
            runCatching { if (android.os.Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) }
        }
    }
}
