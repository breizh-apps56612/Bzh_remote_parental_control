package fr.paul.telecommande.box

import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import java.net.NetworkInterface

/**
 * Écran de l'appli sur la TV (installation simplifiée, maquettes M1/M2/C1 validées par Paul le 13/12/2026) :
 *  1. une autorisation par écran (« Afficher par-dessus les autres applis », puis « Données d'utilisation ») : OK ouvre
 *     directement la page de l'appli dans les Paramètres ; dès que l'interrupteur est activé, la TV revient ici toute seule ;
 *  2. si la TV n'ouvre pas le bon écran, ou si rien n'est autorisé au bout d'une minute (ou retour sans autoriser) :
 *     « Votre téléphone prend le relais » (l'assistant du téléphone guide), avec « Réessayer avec la télécommande » ;
 *  3. relier le téléphone du parent ;
 *  4. accueil : trois grandes cartes (protection, téléphones, réglages), le détail derrière « Réglages de la TV ».
 * Tout se fait avec les flèches et OK : chaque carte entière est un bouton, le focus est toujours visible.
 */
class SetupActivity : Activity() {
    private lateinit var root: LinearLayout
    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Int) = (v * d).toInt()
    private val main = Handler(Looper.getMainLooper())

    /** Détail des réglages (derrière la carte « Réglages de la TV ») au lieu de l'accueil. */
    private var details = false
    /** Liaison du téléphone remise à plus tard (le temps de cette ouverture de l'appli). */
    private var pairLater = false
    /** Autorisation demandée dans les Paramètres en ce moment, et depuis quand. */
    private var asking: String? = null
    private var askedAt = 0L

    companion object {
        const val OVERLAY = "overlay"
        const val USAGE = "usage"
        /** Sans autorisation au bout d'une minute dans les Paramètres : le téléphone prend le relais. */
        const val WAIT_MS = 60_000L
        /** Pendant le relais, l'appli guette l'autorisation encore 15 minutes (le téléphone guide dans les Paramètres). */
        const val RELAY_WAIT_MS = 15 * 60_000L
        private const val PREFS = "box_meta"
        private const val K_RELAY = "setup_relay"

        fun granted(ctx: Context, perm: String) = if (perm == OVERLAY) GuardService.canDrawOverlays(ctx) else GuardService.usageAccess(ctx)

        /** Autorisation que la TV n'a pas réussi à faire donner à la télécommande (null = aucune) : relais du téléphone. */
        fun relayNeeded(ctx: Context): String? = ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getString(K_RELAY, null)
            ?.takeIf { !granted(ctx, it) }

        fun line(perm: String) = if (perm == OVERLAY) "Afficher par-dessus les autres applis" else "Accès aux données d'utilisation"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BoxLog.init(this)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(72), dp(48), dp(72), dp(48)) }
        setContentView(ScrollView(this).apply { background = BoxUi.screen(this@SetupActivity); isFillViewport = true; addView(root) })
        handleLink(intent)
    }

    /**
     * Lien envoyé par l'assistant du téléphone (relais, maquette M3) : « …://ouvrir » ouvre seulement l'appli,
     * « …://autoriser » ouvre l'écran de l'autorisation qui manque (la liste des accès spéciaux, où les flèches du
     * téléphone guident ; sinon la page de l'appli). L'appli décide elle-même laquelle : le téléphone n'en sait rien.
     */
    private fun handleLink(i: Intent?) {
        if (i?.action != Intent.ACTION_VIEW) return
        val host = i.data?.host ?: return
        setIntent(Intent(this, SetupActivity::class.java))   // lien consommé : pas rejoué à la rotation ou au retour
        val missing = when { !granted(this, OVERLAY) -> OVERLAY; !granted(this, USAGE) -> USAGE; else -> null }
        BoxLog.log("CONFIG", "Lien du téléphone « $host »" + (missing?.let { " : ${line(it)} à donner" } ?: " : tout est déjà autorisé"))
        if (host == "autoriser" && missing != null) main.postDelayed({ if (!isFinishing) relayOpen(missing) }, 600)
    }

    /**
     * Relais du téléphone : le même chemin que « Autoriser » (la page demandée à Android, sinon l'écran trouvé par son
     * nom). Avant (Box 1.6.1) : la liste d'abord, qui ne s'ouvrait pas sur la Freebox (Paul, 14/12/2026).
     */
    private fun relayOpen(perm: String) {
        setRelay(perm)
        ask(perm)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    override fun onResume() {
        super.onResume()
        // Retour des Paramètres sans avoir autorisé (touche Retour, ou écran qui n'était pas le bon) : relais du téléphone
        val p = asking
        if (p != null && !granted(this, p) && SystemClock.elapsedRealtime() - askedAt > 1_500) {
            BoxLog.log("CONFIG", "${line(p)} : retour dans l'appli sans autorisation, relais du téléphone proposé")
            setRelay(p); asking = null
        }
        // Accès donnés (au retour des Paramètres, ou protection arrêtée de force) : la protection démarre d'ici
        GuardService.start(this)
        render()
        main.removeCallbacks(refresh); main.postDelayed(refresh, 2_000)
    }

    override fun onPause() { super.onPause(); main.removeCallbacks(refresh) }

    override fun onNewIntent(intent: Intent?) { super.onNewIntent(intent); handleLink(intent); render() }

    @Deprecated("Touche Retour de la télécommande")
    override fun onBackPressed() {
        if (details) { details = false; render() } else super.onBackPressed()
    }

    /** Relit l'état toutes les 2 s tant que l'écran est affiché (téléphone relié, protection démarrée, relais terminé). */
    private var lastKey = ""
    private val refresh = object : Runnable {
        override fun run() {
            if (isFinishing) return
            if (stateKey() != lastKey) render()
            main.postDelayed(this, 2_000)
        }
    }

    private fun stateKey() = listOf(granted(this, OVERLAY), granted(this, USAGE), BoxStore.get(this).phones().size,
        GuardService.instance != null, relayNeeded(this)).joinToString("|")

    private fun setRelay(perm: String?) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().apply { if (perm == null) remove(K_RELAY) else putString(K_RELAY, perm) }.apply()
    }

    // ---------- Demande d'une autorisation : la page de l'appli, puis retour tout seul ----------

    /** Guette l'autorisation pendant que les Paramètres sont à l'écran ; revient ici dès qu'elle est donnée. */
    private val watch = object : Runnable {
        override fun run() {
            val p = asking ?: return
            if (granted(this@SetupActivity, p)) {
                BoxLog.log("CONFIG", "${line(p)} : autorisé en ${(SystemClock.elapsedRealtime() - askedAt) / 1000} s, retour dans l'appli")
                asking = null; setRelay(null)
                GuardService.start(this@SetupActivity)
                comeBack(); return
            }
            val limit = if (relayNeeded(this@SetupActivity) == p) RELAY_WAIT_MS else WAIT_MS
            if (SystemClock.elapsedRealtime() - askedAt > limit) {
                BoxLog.log("CONFIG", "${line(p)} : pas autorisé en ${limit / 1000} s, relais du téléphone proposé")
                asking = null; setRelay(p); comeBack(); return
            }
            main.postDelayed(this, 500)
        }
    }

    /**
     * Ramène l'appli devant les Paramètres. Permis par Android dès que « Afficher par-dessus les autres applis » est donné
     * (exception aux lancements depuis l'arrière-plan) ; sinon rien ne se passe et le retour se fait par la touche Retour.
     */
    private fun comeBack() {
        runCatching {
            startActivity(Intent(this, SetupActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }

    /** Ouvre la page de l'autorisation : celle de l'appli si la TV la propose, sinon la liste (ou rien : relais). */
    private fun ask(perm: String) {
        val r = route(perm)
        val opened = r.intent != null && runCatching { startActivity(r.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        val how = if (opened) r.kind.label + " (" + (r.intent?.component?.flattenToShortString() ?: r.intent?.action) + ")" else null
        BoxLog.log("CONFIG", "${line(perm)} : " + (how ?: "aucun écran ne s'ouvre sur cette TV, relais du téléphone") + " · " + screensFound())
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("special_${line(perm)}", how ?: "aucun").apply()
        if (how == null) { setRelay(perm); render(); return }
        asking = perm; askedAt = SystemClock.elapsedRealtime()
        main.removeCallbacks(watch); main.postDelayed(watch, 500)
    }

    /** Ce que « Autoriser » ouvrira : la page de l'appli, la liste de l'autorisation, l'écran « Applications », ou rien. */
    private enum class Kind(val label: String) { PAGE("page de l'appli"), LIST("liste"), APPS("écran Applications"), NONE("aucun") }
    private class Route(val kind: Kind, val intent: Intent?)

    /**
     * Le meilleur écran que cette TV laisse ouvrir pour [perm]. La Freebox Player POP (Android TV 10, journal du 14/12/2026)
     * n'ouvre aucun écran « Données d'utilisation » (ni l'accès officiel, ni l'écran trouvé par son nom) : on ouvre alors
     * l'écran « Applications » des Paramètres, d'où l'écran de l'appli décrit le chemin (au lieu de tout faire à la main).
     */
    private fun route(perm: String): Route {
        directPage(perm)?.let { return Route(if (opensList(perm)) Kind.LIST else Kind.PAGE, it) }
        specialScreen(if (perm == OVERLAY) Settings.ACTION_MANAGE_OVERLAY_PERMISSION else Settings.ACTION_USAGE_ACCESS_SETTINGS,
            if (perm == OVERLAY) OVERLAY_WORDS else USAGE_WORDS)?.let { return Route(if (it.component?.className?.contains("SpecialAppAccess", true) == true) Kind.APPS else Kind.LIST, it) }
        listOf(Settings.ACTION_APPLICATION_SETTINGS, Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS, Settings.ACTION_SETTINGS)
            .map { Intent(it) }.firstOrNull { it.resolveActivity(packageManager) != null }?.let { return Route(Kind.APPS, it) }
        return Route(Kind.NONE, null)
    }

    /** Écrans d'accès spéciaux des Paramètres de la TV (pour le journal : « (fermé) » = présent mais interdit aux applis). */
    private fun screensFound(): String = runCatching {
        listOf("com.android.tv.settings", "com.android.settings").flatMap { pkg ->
            runCatching { packageManager.getPackageInfo(pkg, android.content.pm.PackageManager.GET_ACTIVITIES).activities?.toList() }.getOrNull().orEmpty()
                .filter { a -> listOf("sage", "pecial", "verlay", "lert").any { a.name.contains(it, true) } }
                .map { a -> a.name.substringAfterLast('.') + if (a.exported) "" else " (fermé)" }
        }.distinct().joinToString().ifEmpty { "aucun écran d'accès spéciaux" }
    }.getOrDefault("?")

    /**
     * L'écran qui s'ouvrira est-il la liste de toutes les applis (et non la page de l'appli) ? C'est le cas quand rien
     * n'accepte la page de l'appli, et dans les Paramètres d'Android TV (com.android.tv.settings), qui reçoivent
     * l'adresse « package: » mais montrent quand même la liste (SystemAlertActivity, AppUsageAccessActivity).
     */
    private fun opensList(perm: String): Boolean {
        val target = directPage(perm)?.resolveActivity(packageManager) ?: return true
        return target.packageName == "com.android.tv.settings"
    }

    /**
     * Page de l'appli elle-même (interrupteur déjà sélectionné) : « package: » dans l'intention. Seul un écran qui
     * déclare accepter cette adresse la reçoit (sinon resolveActivity ne trouve rien et on prend la liste).
     */
    private fun directPage(perm: String): Intent? {
        val action = if (perm == OVERLAY) Settings.ACTION_MANAGE_OVERLAY_PERMISSION
            else if (android.os.Build.VERSION.SDK_INT >= 29) Settings.ACTION_USAGE_ACCESS_SETTINGS else return null
        return Intent(action, android.net.Uri.parse("package:$packageName")).takeIf { it.resolveActivity(packageManager) != null }
    }

    // ---------- Les écrans ----------

    private fun text(t: String, size: Float, color: Int = BoxUi.INK, bold: Boolean = false) = BoxUi.text(this, t, size, color, bold, center = false)

    private fun button(label: String, primary: Boolean = false, size: Float = 16f, onClick: () -> Unit) = BoxUi.button(this, label, primary, size, onClick)

    private fun gap(h: Int) = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(h) }

    private fun render() {
        lastKey = stateKey()
        root.removeAllViews()
        changeProfileButton = null
        val overlayOk = granted(this, OVERLAY)
        val usageOk = granted(this, USAGE)
        val relay = relayNeeded(this)
        val phones = BoxStore.get(this).phones()
        when {
            !overlayOk -> if (relay == OVERLAY) relayScreen(OVERLAY, 1) else permScreen(OVERLAY, 1)
            !usageOk -> if (relay == USAGE) relayScreen(USAGE, 2) else permScreen(USAGE, 2)
            phones.isEmpty() && !pairLater && !details -> pairScreen()
            details -> detailsScreen()
            else -> homeScreen()
        }
    }

    /** En-tête commun : nom de l'appli à gauche, où l'on en est à droite. */
    private fun header(right: String) {
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(BoxUi.label(this@SetupActivity, "Contrat parental TV", BoxUi.MUTED), LinearLayout.LayoutParams(0, -2, 1f))
            addView(text(right, 16f, BoxUi.MUTED))
        })
    }

    /** M1 : une autorisation, un bouton, la TV revient toute seule. */
    private fun permScreen(perm: String, n: Int) {
        header("Autorisation $n sur 2")
        root.addView(text(line(perm), 44f, bold = true), gap(36))
        val why = if (perm == OVERLAY) "Pour montrer « Temps écoulé » et le code parent par-dessus les applis."
            else "Pour savoir quelle appli est ouverte et compter son temps. Rien n'est lu à l'écran, rien ne quitte la maison."
        // Android TV ouvre souvent la liste de toutes les applis, même quand on demande la page de l'appli (Android TV 11,
        // banc du 13/12/2026) : un OK de trop changerait alors l'accès de la première appli de la liste. On le dit.
        val how = when (route(perm).kind) {
            Kind.PAGE -> "Appuyez sur OK, puis encore OK sur l'interrupteur de « Contrat parental TV » : la TV revient ici toute seule."
            Kind.LIST -> "Appuyez sur OK : une liste s'ouvre. Descendez avec les flèches jusqu'à « Contrat parental TV », puis OK. La TV revient ici toute seule."
            // Freebox : pas d'écran direct pour « Données d'utilisation » ; le chemin depuis « Applications », pas à pas
            else -> "Cette TV n'a pas de raccourci pour cette autorisation. Appuyez sur OK : ses Paramètres s'ouvrent sur « Applications ». " +
                "Descendez tout en bas jusqu'à « Accès spéciaux des applications » (ou « Autorisations supplémentaires »), puis « ${line(perm)} », " +
                "puis « Contrat parental TV » et OK. La TV revient ici toute seule."
        }
        root.addView(text("$why $how", 21f, BoxUi.SOFT), gap(18))
        val b = button("Autoriser", primary = true, size = 22f) { ask(perm) }
        root.addView(b, gap(30))
        root.addView(text(if (perm == OVERLAY) "Ensuite : « Données d'utilisation », pareil." else "Ensuite : relier votre téléphone.", 16f, BoxUi.MUTED), gap(26))
        root.addView(text("Si cette TV n'ouvre pas le bon écran, votre téléphone prend le relais.", 16f, BoxUi.MUTED), gap(6))
        b.requestFocus()
    }

    /** M2 : l'étape n'a pas marché à la télécommande ; le téléphone guide (et on peut réessayer). */
    private fun relayScreen(perm: String, n: Int) {
        header("Autorisation $n sur 2")
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(View(this@SetupActivity).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(BoxUi.WARN) } },
                LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(10) })
            addView(text("« ${line(perm)} » n'est pas encore autorisé", 18f, BoxUi.WARN))
        }, gap(36))
        root.addView(text("Votre téléphone prend le relais", 44f, bold = true), gap(14))
        root.addView(text("Sur votre téléphone, l'assistant d'installation (appli Contrat parental › Enfants › Ajouter la TV) ouvre l'écran sur la TV " +
            "et vous guide avec ses flèches. Cet écran se ferme tout seul dès que c'est autorisé.", 21f, BoxUi.SOFT), gap(16))
        root.addView(text("À la main : Paramètres › Applications › Accès spéciaux des applications (ou « Autorisations supplémentaires ») › ${line(perm)} › Contrat parental TV.",
            16f, BoxUi.MUTED), gap(14))
        val again = button("Réessayer avec la télécommande", primary = true, size = 20f) { ask(perm) }
        // Plus de bouton « Ouvrir la liste » : il n'ouvrait rien sur la Freebox (Paul, 14/12/2026) ; « Réessayer » prend le
        // même chemin que « Autoriser », liste comprise quand la TV n'a que la liste.
        root.addView(again, gap(28))
        again.requestFocus()
    }

    /** Relier le téléphone du parent (le code s'affiche par-dessus quand le téléphone le demande). */
    private fun pairScreen() {
        header("Autorisations ✓ · dernière étape")
        root.addView(text("Reliez votre téléphone", 44f, bold = true), gap(36))
        root.addView(text("Sur votre téléphone : appli Contrat parental › Enfants › Ajouter la TV (ou « Déjà installée : appairer »). " +
            "Un code s'affichera sur la TV, le téléphone le vérifie.", 21f, BoxUi.SOFT), gap(18))
        root.addView(text("Adresse de la TV : ${ip() ?: "inconnue"}", 18f, BoxUi.MUTED), gap(18))
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(View(this@SetupActivity).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(BoxUi.WARN) } },
                LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(10) })
            addView(text(if (GuardService.instance != null) "En attente du téléphone…" else "Démarrage de la protection…", 18f, BoxUi.WARN))
        }, gap(22))
        val later = button("Plus tard", size = 18f) { pairLater = true; render() }
        root.addView(later, gap(30))
        later.requestFocus()
    }

    /** C1 : l'essentiel en trois cartes. */
    private fun homeScreen() {
        val store = BoxStore.get(this)
        val guard = GuardService.instance != null
        header(runCatching { "Version " + packageManager.getPackageInfo(packageName, 0).versionName }.getOrDefault(""))
        root.addView(text(if (guard) "La TV est protégée" else "Démarrage de la protection…", 44f, bold = true), gap(30))
        root.addView(text(if (guard) "Tout est réglé. Les changements se font depuis votre téléphone."
            else "Si ce message reste affiché, redémarrez la TV (débranchez-la 10 secondes).", 19f, if (guard) BoxUi.OK else BoxUi.WARN), gap(8))
        val rules = store.rules()
        val active = rules.profiles.firstOrNull { it.id == store.activeProfile() }
        val phones = store.phones()
        val (done, total) = optionalSettings()
        val row = LinearLayout(this)
        val first = tile("Protection", if (guard) "Active" else "Démarrage…",
            if (rules.profiles.isEmpty()) "Les enfants se règlent depuis le téléphone" else "Qui regarde : ${active?.let { "${it.emoji} ${it.name}" } ?: "à choisir"} · changer") {
            val g = GuardService.instance
            if (g == null || rules.profiles.isEmpty()) render() else { g.askWhoWatches(); moveTaskToBack(true) }
        }.also { changeProfileButton = it }
        row.addView(first, LinearLayout.LayoutParams(0, -1, 1f))
        row.addView(tile("Téléphones", if (phones.isEmpty()) "Aucun" else "${phones.size} relié" + if (phones.size > 1) "s" else "",
            if (phones.isEmpty()) "Relier le téléphone du parent" else "Ajouter un autre parent") {
            if (phones.isEmpty()) { pairLater = false; render() } else { details = true; render() }
        }, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(24) })
        row.addView(tile("Réglages de la TV", "$done sur $total", "Facultatifs, mises à jour, téléphones reliés") { details = true; render() },
            LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(24) })
        root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(36) })
        root.addView(text("Vos données restent à la maison : aucun compte, aucun serveur.", 14f, BoxUi.MUTED), gap(36))
        first.requestFocus()
    }

    /** Réglages facultatifs faits / proposés par cette TV (guide des programmes, empêcher la désinstallation). */
    private fun optionalSettings(): Pair<Int, Int> {
        var done = 0; var total = 1
        if (isAdmin()) done++
        if (TvGuide.available()) { total++; if (TvGuide.allowed(this)) done++ }
        return done to total
    }

    private fun isAdmin(): Boolean = (getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager).isAdminActive(ComponentName(this, AdminReceiver::class.java))

    /** Carte entière = un bouton : liseré blanc et léger grossissement avec le focus de la télécommande. */
    private fun tile(label: String, value: String, desc: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        isFocusable = true; isClickable = true
        setPadding(dp(28), dp(26), dp(28), dp(26))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), BoxUi.cardBg(this@SetupActivity, 24f, highlight = true).apply { setStroke(dp(3), Color.WHITE) })
            addState(intArrayOf(), BoxUi.cardBg(this@SetupActivity, 24f))
        }
        addView(BoxUi.label(this@SetupActivity, label, BoxUi.MUTED))
        addView(text(value, 28f, bold = true), gap(10))
        addView(text(desc, 16f, BoxUi.SOFT), gap(8))
        setOnClickListener { onClick() }
        setOnFocusChangeListener { v, has ->
            if (has) BoxUi.unclip(v)
            v.animate().scaleX(if (has) 1.04f else 1f).scaleY(if (has) 1.04f else 1f).setDuration(140).start()
        }
    }

    /** Le détail (ancien écran) : facultatifs, « Qui regarde », mises à jour, téléphones reliés, confidentialité. */
    private fun detailsScreen() {
        val store = BoxStore.get(this)
        val back = button("‹ Retour", size = 16f) { details = false; render() }
        root.addView(back)
        root.addView(text("Réglages de la TV", 36f, bold = true), gap(18))

        step("✓", "Autorisations", "« Afficher par-dessus les autres applis » et « Données d'utilisation » sont données.", true, null, null)

        step("↻", "Mises à jour",
            "Version ${runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrDefault("?")}. L'appli vérifie toute seule chaque jour et vous propose les nouvelles versions sur l'écran d'accueil.",
            null, "Rechercher") { startActivity(Intent(this, UpdateActivity::class.java).putExtra(UpdateActivity.EXTRA_FORCE, true)) }

        val phones = store.phones()
        step("📱", "Relier un téléphone de parent",
            "Sur le téléphone : appli Contrat parental › Enfants › « Déjà installée : appairer ». Un code s'affichera ici. Adresse de la TV : ${ip() ?: "inconnue"}",
            phones.isNotEmpty(), null, null)

        whoWatchesCard(store)

        step("+", "Guide des programmes (facultatif)",
            if (TvGuide.available()) "Lit la classification officielle (-10, -12, -16…) des chaînes qui publient leur grille dans Android TV." else "Non proposé par cette box.",
            if (TvGuide.available()) TvGuide.allowed(this) else null, if (TvGuide.available() && !TvGuide.allowed(this)) "Autoriser" else null) {
            if (android.os.Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(TvGuide.PERMISSION), 7)
        }

        val admin = ComponentName(this, AdminReceiver::class.java)
        val isAdmin = isAdmin()
        step("+", "Empêcher la désinstallation (facultatif)",
            "Un enfant ne pourra pas supprimer l'appli sans désactiver d'abord cette option.",
            isAdmin, if (isAdmin) null else "Activer") {
            runCatching {
                startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                    .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                    .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, getString(R.string.admin_desc)))
            }
        }

        if (phones.isNotEmpty()) {
            root.addView(BoxUi.label(this, "Téléphones appairés", BoxUi.MUTED), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(32) })
            root.addView(text("Les règles sont les mêmes sur chaque téléphone. Chaque parent garde son propre code parent : la TV accepte celui de chacun.", 14f))
            val pins = store.phonePins()
            phones.forEach { (fp, name) ->
                val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
                val pin = if (pins.containsKey(fp)) "son code parent" else "sans code parent"
                row.addView(text("$name  ·  $pin  ·  ${fp.take(8)}…", 16f), LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(button("Retirer") { withPin { store.removePhone(fp); render() } })
                root.addView(row)
            }
        }
        root.addView(text(
            "Confidentialité : les données restent dans votre maison (sur cette box et le téléphone appairé). Aucun compte, aucun serveur. " +
                if (store.encrypted) "Réglages chiffrés." else "Attention : le chiffrement matériel n'est pas disponible sur cette box.",
            13f, BoxUi.MUTED), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(28) })
        back.requestFocus()
    }

    /** Une ligne du détail : la ligne entière prend le focus quand elle a une action (plus de petit bouton à viser). */
    private fun step(n: String, title: String, desc: String, done: Boolean?, action: String?, onClick: (() -> Unit)?) {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = BoxUi.cardBg(this@SetupActivity, 24f)
            setPadding(dp(24), dp(20), dp(24), dp(20))
        }
        row.addView(BoxUi.badge(this, if (done == true) "✓" else n, when (done) { true -> true; false -> false; null -> null }, 48f))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(title, 20f, bold = true))
        texts.addView(text(desc, 14.5f, BoxUi.MUTED), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(20); marginEnd = dp(16) })
        if (action != null && onClick != null) {
            row.addView(text(action, 16f, BoxUi.SOFT, bold = true))
            row.isFocusable = true; row.isClickable = true
            row.background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), BoxUi.cardBg(this@SetupActivity, 24f, highlight = true).apply { setStroke(dp(3), Color.WHITE) })
                addState(intArrayOf(), BoxUi.cardBg(this@SetupActivity, 24f))
            }
            row.setOnClickListener { onClick() }
        }
        root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }

    private var changeProfileButton: View? = null

    /**
     * « Qui regarde ? » : changer de profil tout de suite, et choisir ce qui se passe à l'allumage
     * (demander à chaque fois, ou appliquer un profil par défaut). Le choix de démarrage demande le code parent.
     */
    private fun whoWatchesCard(store: BoxStore) {
        val rules = store.rules()
        if (rules.profiles.isEmpty()) return
        val active = rules.profiles.firstOrNull { it.id == store.activeProfile() }
        val def = rules.startProfile()
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = BoxUi.cardBg(this@SetupActivity, 24f)
            setPadding(dp(24), dp(20), dp(24), dp(20))
        }
        row.addView(BoxUi.badge(this, active?.emoji ?: "?", null, 48f))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text("Qui regarde : ${active?.name ?: "personne pour l'instant"}", 20f, bold = true))
        texts.addView(text("À l'allumage : " + (def?.let { "profil ${it.emoji} ${it.name} appliqué d'office" } ?: "la TV demande « Qui regarde ? »") +
            if (def?.unlimited == true) ". Attention : sans aucune limite tant que personne ne change." else ".", 14.5f, BoxUi.MUTED),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(20); marginEnd = dp(16) })
        row.addView(button("Changer de profil", true) {
            val g = GuardService.instance
            if (g == null) android.widget.Toast.makeText(this, "La protection démarre : réessayez dans un instant.", android.widget.Toast.LENGTH_LONG).show()
            else { g.askWhoWatches(); moveTaskToBack(true) }
        })
        row.addView(button("Au démarrage") { withPin { chooseStartProfile() } }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
        root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }

    private fun chooseStartProfile() {
        val store = BoxStore.get(this)
        val rules = store.rules()
        val choices = listOf("" to "Demander « Qui regarde ? » à chaque allumage") +
            rules.profiles.map { it.id to "Toujours ${it.emoji} ${it.name}" + if (it.unlimited) " (sans limite)" else "" }
        AlertDialog.Builder(this).setTitle("À l'allumage de la TV")
            .setSingleChoiceItems(choices.map { it.second }.toTypedArray(),
                choices.indexOfFirst { it.first == (rules.startProfile()?.id ?: "") }.coerceAtLeast(0)) { d, i ->
                d.dismiss()
                // version plus récente : le téléphone reprendra ce choix à sa prochaine lecture des règles
                store.saveRules(rules.copy(defaultProfile = choices[i].first, version = System.currentTimeMillis()))
                render()
            }
            .setNegativeButton("Annuler", null).show()
    }

    /** Le code parent (défini sur le téléphone) protège les actions sensibles. */
    private fun withPin(action: () -> Unit) {
        val store = BoxStore.get(this)
        if (!store.hasPin()) { action(); return }
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint = "Code parent" }
        AlertDialog.Builder(this).setTitle("Code parent").setView(input)
            .setPositiveButton("Valider") { _, _ ->
                val r = store.tryPin(input.text.toString())
                if (r == fr.paul.telecommande.shared.PinThrottle.Result.Ok) action()
                else android.widget.Toast.makeText(this, fr.paul.telecommande.shared.PinThrottle.message(r), android.widget.Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Annuler", null).show()
    }

    private val OVERLAY_WORDS = listOf("SystemAlertWindow", "DrawOverlay", "ManageOverlay", "Overlay")
    private val USAGE_WORDS = listOf("UsageAccess", "UsageStats", "AppUsageAccess")

    /**
     * Écran « Accès spéciaux » (données d'utilisation, par-dessus) : l'accès standard, sinon l'écran trouvé dans l'appli
     * Paramètres de la TV par son nom (certaines box, dont la Freebox, ne déclarent pas l'accès standard). Null = vraiment absent.
     */
    private fun specialScreen(action: String, words: List<String>): Intent? {
        Intent(action).takeIf { it.resolveActivity(packageManager) != null }?.let { return it }
        val pkgs = listOf("com.android.tv.settings", "com.android.settings") +
            runCatching { packageManager.getInstalledPackages(0).map { it.packageName }.filter { fr.paul.telecommande.shared.ProtectedApps.isSettings(it) } }.getOrDefault(emptyList())
        for (pkg in pkgs.distinct()) {
            val acts = runCatching { packageManager.getPackageInfo(pkg, android.content.pm.PackageManager.GET_ACTIVITIES).activities?.toList() }.getOrNull() ?: continue
            acts.firstOrNull { a -> a.exported && words.any { w -> a.name.contains(w, ignoreCase = true) } }?.let { return Intent().setClassName(pkg, it.name) }
        }
        // Dernier recours : l'écran « Accès spéciaux des applications », d'où l'on choisit la ligne à la main
        for (pkg in pkgs.distinct()) {
            val acts = runCatching { packageManager.getPackageInfo(pkg, android.content.pm.PackageManager.GET_ACTIVITIES).activities?.toList() }.getOrNull() ?: continue
            acts.firstOrNull { a -> a.exported && a.name.contains("SpecialAppAccess", ignoreCase = true) }?.let { return Intent().setClassName(pkg, it.name) }
        }
        return null
    }

    private fun ip(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address }?.hostAddress
    }.getOrNull()
}
