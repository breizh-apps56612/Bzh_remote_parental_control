package fr.paul.telecommande.enfant

import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import fr.paul.telecommande.enfant.EnfantUi.Style
import fr.paul.telecommande.shared.PhonePins
import fr.paul.telecommande.shared.PinThrottle
import fr.paul.telecommande.shared.RulesEngine
import org.json.JSONObject

/**
 * L'écran de l'appli sur l'appareil de l'enfant.
 *  - Protection pas encore active : les étapes pour le parent (une seule obligatoire).
 *  - Active mais pas encore appairée : comment relier le téléphone du parent.
 *  - Ensuite : « Mon contrat » pour l'enfant (temps qui reste, règles du jour, demander du temps),
 *    et un espace parent protégé par le code.
 */
class HomeActivity : Activity() {
    private lateinit var root: LinearLayout
    private val main = Handler(Looper.getMainLooper())
    private val refresher = object : Runnable { override fun run() { render(); main.postDelayed(this, 30_000) } }
    private var triedAccessibility = false
    private fun dp(v: Int) = EnfantUi.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EnfantUi.init(this)
        EnfantLog.init(this)
        window.statusBarColor = EnfantUi.BG
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(28), dp(20), dp(28)) }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(EnfantUi.BG); isFillViewport = true
            addView(FrameLayout(this@HomeActivity).apply {
                addView(root, FrameLayout.LayoutParams(minOf(dp(560), resources.displayMetrics.widthPixels), -2, Gravity.CENTER_HORIZONTAL))
            })
        })
    }

    override fun onResume() {
        super.onResume()
        main.removeCallbacks(refresher); main.post(refresher)
        if (triedAccessibility && !EnfantService.enabled(this)) accessibilityHelp()
        triedAccessibility = false
    }

    override fun onPause() { super.onPause(); main.removeCallbacks(refresher) }

    private fun LinearLayout.add(v: View, top: Int = 0) = addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) })

    private fun render() {
        root.removeAllViews()
        val enabled = EnfantService.enabled(this)
        val svc = EnfantService.instance
        val store = EnfantStore.get(this)
        if (svc != null) startWait = 0
        when {
            svc == null -> setupScreen(enabled, store)
            store.phones().isEmpty() -> pairScreen()
            else -> childScreen(svc)
        }
    }

    // ---------- Étapes pour le parent ----------

    private var startWait = 0

    private fun setupScreen(enabled: Boolean, store: EnfantStore) {
        // Activée à l'instant : Android relie le service en une ou deux secondes, on réessaie avant de parler d'arrêt
        val starting = enabled && startWait < 2
        if (starting) { startWait++; main.postDelayed({ if (!isFinishing) render() }, 2_000) }
        // Activée mais pas en marche, ou coupée de force : Android l'a arrêtée et ne la relance pas seul
        val stuck = !starting && (enabled || store.guardRunning())
        root.add(EnfantUi.label(this, "Contrat parental Enfant · pour le parent"))
        root.add(EnfantUi.title(this, when { starting -> "La protection démarre…"; stuck -> "La protection est arrêtée"; else -> "Deux étapes, une seule fois" }), 6)
        root.add(EnfantUi.body(this, when {
            starting -> "Un instant : Android met la protection en route."
            stuck -> "Désactivez puis réactivez « Contrat parental Enfant » dans l'Accessibilité. Si elle ne repart pas, redémarrez l'appareil."
            else -> "À faire par le parent, sur cet appareil. Ensuite, tout se règle depuis votre téléphone."
        }), 8)
        root.add(EnfantUi.label(this, "Étape 1 sur 2", EnfantUi.MUTED), 20)
        step("1", "Activer la protection", "Android ouvre ses Paramètres : touchez « Contrat parental Enfant », puis Activer. " +
            "Elle sert seulement à savoir quelle appli est ouverte et à afficher l'écran « Temps écoulé ».",
            done = false, action = "Activer la protection") { openAccessibility() }
        if (Build.VERSION.SDK_INT >= 33) {
            val note = EnfantUi.card(this, color = EnfantUi.AMBER_SOFT)
            note.addView(EnfantUi.heading(this, "Android affiche « Paramètre restreint » ?", 15f, EnfantUi.AMBER_INK))
            note.addView(EnfantUi.body(this, "Normal pour une appli installée depuis le site : ouvrez la fiche de l'appli, touchez ⋮ en haut à droite, puis « Autoriser les paramètres restreints ». Revenez ensuite à l'étape 1.", 14f, EnfantUi.AMBER_INK),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            note.addView(EnfantUi.button(this, "Ouvrir la fiche de l'appli", Style.SOFT) {
                runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
            root.add(note, 12)
        }
        root.add(EnfantUi.label(this, "Étape 2 sur 2", EnfantUi.MUTED), 20)
        step("2", "Relier votre téléphone", PAIR_HELP, done = false, action = null, onClick = null)
        optionalSteps()
        privacy()
    }

    /** Protection en marche, aucun téléphone de parent encore relié : il ne reste que l'étape 2, mise en avant. */
    private fun pairScreen() {
        root.add(EnfantUi.label(this, "Contrat parental Enfant · pour le parent"))
        root.add(EnfantUi.title(this, "Plus qu'une étape"), 6)
        root.add(EnfantUi.heading(this, "●  Protection active", 15f, EnfantUi.TEAL), 8)
        step("✓", "Protection activée", "Elle tourne en arrière-plan.", done = true, action = null, onClick = null)
        root.add(EnfantUi.label(this, "Étape 2 sur 2", EnfantUi.MUTED), 20)
        step("2", "Relier votre téléphone", PAIR_HELP, done = false, action = null, onClick = null)
        optionalSteps()
        privacy()
    }

    private fun step(n: String, title: String, desc: String, done: Boolean, action: String?, onClick: (() -> Unit)?) {
        val row = EnfantUi.card(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(EnfantUi.heading(this, n, 16f, EnfantUi.SURFACE).apply {
            gravity = Gravity.CENTER
            background = if (done) EnfantUi.round(this@HomeActivity, EnfantUi.OK, 99) else EnfantUi.gradient(this@HomeActivity)
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(EnfantUi.heading(this, title, 16f))
        texts.addView(EnfantUi.body(this, desc, 14f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        if (action != null && onClick != null) texts.addView(EnfantUi.button(this, action, Style.NIGHT) { onClick() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
        root.add(row, 12)
    }

    /** Les options conseillées, rangées sous « Facultatif » pour ne pas brouiller les deux étapes. */
    private fun optionalSteps() {
        val usage = usageAccess()
        root.add(EnfantUi.label(this, "Facultatif, conseillé", EnfantUi.MUTED), 24)
        step("+", "Historique et protection renforcée",
            "Android demande « l'accès aux données d'utilisation » : le temps d'écran des derniers jours est repris, et les Paramètres se referment dès qu'on en sort.",
            done = usage, action = if (usage) null else "Autoriser") {
            runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        }
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = ComponentName(this, AdminReceiver::class.java)
        val isAdmin = dpm.isAdminActive(admin)
        step("+", "Empêcher la suppression de l'appli", "Pour la supprimer, il faudra d'abord retirer cette option, dans les Paramètres protégés par le code parent.",
            done = isAdmin, action = if (isAdmin) null else "Activer") {
            runCatching {
                startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                    .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, getString(R.string.admin_desc)))
            }
        }
    }

    private fun privacy() {
        val store = EnfantStore.get(this)
        root.add(EnfantUi.body(this, "Aucun compte, aucun serveur : tout reste chez vous, sur cet appareil et le téléphone du parent. " +
            (if (store.encrypted) "Réglages chiffrés." else "Attention : le chiffrement matériel n'est pas disponible sur cet appareil.") +
            "\nVersion ${runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrDefault("?")}", 13f), 20)
    }

    // ---------- « Mon contrat » pour l'enfant ----------

    private fun childScreen(svc: EnfantService) {
        val s = svc.childSummary()
        val name = s?.optString("name").orEmpty()
        root.add(EnfantUi.label(this, "Mon contrat"))
        root.add(EnfantUi.title(this, if (name.isBlank()) "Bonjour" else "Bonjour $name"), 6)
        root.add(EnfantUi.body(this, java.text.SimpleDateFormat("EEEE", java.util.Locale.FRANCE).format(java.util.Date()).replaceFirstChar { it.uppercase() } + " · ton temps d'écran du jour"), 4)
        if (s == null || !s.optBoolean("enabled")) {
            val c = EnfantUi.card(this)
            c.addView(EnfantUi.heading(this, "Pas de règle pour l'instant"))
            c.addView(EnfantUi.body(this, "Tes parents n'ont pas encore réglé de contrat sur cet appareil.", 14f))
            root.add(c, 16)
        } else {
            val left = s.optLong("leftMs", -1L); val limit = s.optLong("limitMs", -1L); val used = s.optLong("usedMs")
            val ring = EnfantUi.Ring(this).apply {
                main = if (left >= 0) RulesEngine.fmt(left) else "Libre"
                sub = if (left >= 0) "restantes" else "aujourd'hui"
                fraction = if (left >= 0 && limit > 0) left.toFloat() / limit else 1f
            }
            val c = EnfantUi.card(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            c.addView(ring, LinearLayout.LayoutParams(dp(132), dp(132)))
            val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            t.addView(EnfantUi.heading(this, if (left == 0L) "C'est fini pour aujourd'hui" else if (left > 0) "Encore ${RulesEngine.fmt(left)}" else "Pas de limite de temps", 18f))
            val usedText = RulesEngine.fmtUsed(used)   // « 5 min utilisées » + « Encore 55 min » = 1 h
            t.addView(EnfantUi.body(this, if (limit > 0) "$usedText utilisées sur ${RulesEngine.fmt(limit)}. Tu seras prévenu 5 min avant la fin."
                else "$usedText d'écran aujourd'hui.", 14f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
            c.addView(t, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(16) })
            root.add(c, 16)
            val lines = s.optJSONArray("lines")
            if (lines != null && lines.length() > 0) {
                val card = EnfantUi.card(this)
                card.addView(EnfantUi.label(this, "Aujourd'hui", EnfantUi.MUTED))
                for (i in 0 until lines.length()) {
                    val o = lines.getJSONObject(i)
                    card.addView(EnfantUi.heading(this, o.optString("title"), 16f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
                    o.optString("sub").takeIf { it.isNotBlank() }?.let { card.addView(EnfantUi.body(this, it, 14f)) }
                }
                root.add(card, 14)
            }
            val pending = s.optBoolean("pending")
            root.add(EnfantUi.button(this, if (pending) "Demande envoyée, en attente…" else "Demander du temps", Style.NIGHT) {
                Toast.makeText(this, svc.requestFromHome(), Toast.LENGTH_LONG).show(); render()
            }.apply { isEnabled = !pending }, 20)
            week(svc, s.optString("id"))
            root.add(EnfantUi.button(this, "Lire mon contrat", Style.TEXT) { svc.showContractNow() }, 8)
            if (s.optBoolean("shared")) root.add(EnfantUi.button(this, "Changer d'utilisateur", Style.SOFT) { svc.askWhoUses() }, 4)
        }
        root.add(EnfantUi.body(this, "Tes parents ont choisi ces règles. Si tu n'es pas d'accord, parle-en avec eux.", 13f, center = true), 18)
        root.add(EnfantUi.button(this, "Espace parent", Style.TEXT) { withPin { parentSpace() } }, 12)
    }

    // ---------- « Ma semaine » : l'historique est gardé sur le téléphone des parents, demandé à la demande ----------

    /** Dernière réponse du téléphone des parents (profil, heure, rapport ou null s'il n'a pas répondu). */
    private var weekAsked: Triple<String, Long, JSONObject?>? = null

    private fun week(svc: EnfantService, profile: String) {
        if (profile.isBlank()) return
        val card = EnfantUi.card(this)
        card.addView(EnfantUi.label(this, "Ma semaine", EnfantUi.MUTED))
        val w = weekAsked?.takeIf { it.first == profile }
        val report = w?.third
        when {
            w == null -> card.addView(EnfantUi.body(this, "Je demande au téléphone de tes parents…", 14f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            report == null -> card.addView(EnfantUi.body(this, "Ton historique s'affiche quand le téléphone de tes parents est à la maison.", 14f),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            else -> {
                val daily = report.optJSONArray("daily")
                val from = report.optLong("from")
                val days = java.text.SimpleDateFormat("EEE", java.util.Locale.FRANCE)
                var total = 0L
                if (daily != null) for (i in 0 until daily.length()) {
                    val ms = daily.optLong(i); total += ms
                    val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                    row.addView(EnfantUi.body(this, days.format(java.util.Date(fr.paul.telecommande.shared.HistoryReport.addDays(from, i))).replaceFirstChar { it.uppercase() }, 14f),
                        LinearLayout.LayoutParams(0, -2, 1f))
                    row.addView(EnfantUi.heading(this, if (ms < 60_000) "—" else RulesEngine.fmt(ms), 14f))
                    card.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                }
                card.addView(EnfantUi.heading(this, "En tout : ${RulesEngine.fmt(total)}", 16f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            }
        }
        root.add(card, 14)
        // Une demande par ouverture de l'écran (le téléphone calcule la semaine sur tous les écrans de la maison)
        if (w == null || System.currentTimeMillis() - w.second > 10 * 60_000L) {
            val now = System.currentTimeMillis()
            val from = fr.paul.telecommande.shared.HistoryReport.addDays(fr.paul.telecommande.shared.HistoryReport.startOfDay(now), -6)
            weekAsked = Triple(profile, now, w?.third)
            svc.askHistory(profile, from, now) { r ->
                weekAsked = Triple(profile, System.currentTimeMillis(), r?.put("from", from) ?: w?.third)
                if (!isFinishing) render()
            }
        }
    }

    // ---------- Espace parent (code parent) ----------

    private fun parentSpace() {
        val store = EnfantStore.get(this)
        val phones = store.phones()
        val items = phones.map { (fp, n) -> "Retirer « $n » (${fp.take(8)}…)" } +
            listOf("Rechercher une mise à jour", "Accès aux données d'utilisation", "Accessibilité")
        AlertDialog.Builder(this).setTitle("Espace parent · ${phones.size} téléphone(s) relié(s)")
            .setItems(items.toTypedArray()) { _, i ->
                val fp = phones.keys.toList().getOrNull(i)
                when {
                    fp != null -> { store.removePhone(fp); EnfantLog.log("APPAIRAGE", "Téléphone retiré depuis l'appareil"); render() }
                    i == phones.size -> startActivity(Intent(this, UpdateActivity::class.java).putExtra(UpdateActivity.EXTRA_FORCE, true))
                    i == phones.size + 1 -> runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                    else -> openAccessibility()
                }
            }.setNegativeButton("Fermer", null).show()
    }

    /** Le code parent (choisi sur le téléphone du parent) protège les actions sensibles. */
    private fun withPin(action: () -> Unit) {
        val store = EnfantStore.get(this)
        when (PhonePins.parentSpace(store.hasPin(), store.phones().size)) {
            PhonePins.ParentSpace.OPEN -> { action(); return }
            PhonePins.ParentSpace.REFUSE -> {
                AlertDialog.Builder(this).setTitle("Code parent pas encore reçu")
                    .setMessage("Ouvrez l'appli Contrat parental sur votre téléphone, sur le même Wi-Fi : le code parent arrive tout seul sur cet appareil. " +
                        "En attendant, tout se règle depuis votre téléphone.")
                    .setPositiveButton("OK", null).show()
                return
            }
            PhonePins.ParentSpace.ASK_PIN -> Unit
        }
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint = "Code parent" }
        AlertDialog.Builder(this).setTitle("Code parent").setView(FrameLayout(this).apply { setPadding(dp(20), 0, dp(20), 0); addView(input) })
            .setPositiveButton("Valider") { _, _ ->
                val r = store.tryPin(input.text.toString())
                if (r == PinThrottle.Result.Ok) action() else Toast.makeText(this, PinThrottle.message(r), Toast.LENGTH_LONG).show()
            }.setNegativeButton("Annuler", null).show()
    }

    // ---------- Accessibilité ----------

    private fun openAccessibility() {
        triedAccessibility = true
        val me = ComponentName(this, EnfantService::class.java).flattenToString()
        val tries = buildList {
            if (Build.VERSION.SDK_INT >= 30) add(Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").putExtra(Intent.EXTRA_COMPONENT_NAME, me))
            add(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        if (tries.none { i -> i.resolveActivity(packageManager) != null && runCatching { startActivity(i) }.isSuccess }) accessibilityHelp()
    }

    private fun accessibilityHelp() {
        AlertDialog.Builder(this).setTitle("Activer la protection")
            .setMessage("Dans les Paramètres :\n\n1. Accessibilité (parfois dans « Applis installées » ou « Services installés »).\n" +
                "2. Contrat parental Enfant › Activer › Autoriser.\n\nRevenez ensuite dans cette appli : l'étape se cochera toute seule.")
            .setPositiveButton("Ouvrir les Paramètres") { _, _ -> runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } }
            .setNegativeButton("Plus tard", null).show()
    }

    private fun usageAccess(): Boolean = runCatching {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName) == android.app.AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    companion object {
        private const val PAIR_HELP = "Sur votre téléphone, dans l'appli Contrat parental : Ajouter un écran › Le téléphone ou la tablette d'un enfant. " +
            "Cet appareil apparaît tout seul s'il est sur le même Wi-Fi, puis un code à 6 chiffres s'affiche ici : tapez-le sur votre téléphone."
    }
}
