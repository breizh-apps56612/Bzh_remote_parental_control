package fr.paul.telecommande.ui

import android.app.ProgressDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.hardware.ConsumerIrManager
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import fr.paul.telecommande.R
import fr.paul.telecommande.core.Device
import fr.paul.telecommande.core.DeviceStore
import fr.paul.telecommande.core.DeviceType
import fr.paul.telecommande.core.Discovery
import fr.paul.telecommande.core.Found
import fr.paul.telecommande.drivers.IrBrands
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_ADD = "add"
        /** Ouvrir directement l'ajout du téléphone ou de la tablette d'un enfant. */
        const val EXTRA_ADD_CHILD = "add_child"
        /** Ouvrir directement le menu « Modifier / réappairer / supprimer » d'un écran (depuis Réglages). */
        const val EXTRA_EDIT = "edit_device"
        /** Ouverte depuis le mode simple (ajouter, modifier un écran) : on y revient une fois le geste fini. */
        const val EXTRA_FROM_SIMPLE = "from_simple"
    }

    private lateinit var store: DeviceStore
    private lateinit var list: LinearLayout
    /** Dernier état connu de chaque TV équipée de l'appli Box (null = injoignable). */
    private val status = HashMap<String, org.json.JSONObject?>()
    private var loading: kotlinx.coroutines.Job? = null
    /** Carte « En direct » : redessinée seule à chaque événement « minutes » reçu d'un écran. */
    private var liveBox: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.systemBars(this)
        store = DeviceStore(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(20), dp(16), 0) }
        val scroll = android.widget.ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(list) }
        setContentView(AuroraNav.wrap(this, scroll, AuroraNav.Tab.HOME))
        // Relance le suivi / l'assistant s'ils étaient actifs (après une mise à jour par exemple)
        val parental = fr.paul.telecommande.core.ParentalStore(this)
        if (store.all().any { it.hasBoxApp || it.isSmartBox && (it.monitorEnabled || parental.rules(it.id).enabled ||
                (it.ytScreenId.isNotBlank() && (it.ytAutoSkipAds || it.ytSkipSponsors))) }) {
            fr.paul.telecommande.service.AssistantService.start(this)
        }
        // Mode simple choisi : l'accueil, c'est lui (le mode avancé reste ici pour ajouter ou modifier un écran)
        if (SimpleActivity.enabled(this) && !hasAction(intent)) {
            SimpleActivity.open(this); finish(); overridePendingTransition(0, 0); return
        }
        fromSimple = intent.getBooleanExtra(EXTRA_FROM_SIMPLE, false)
        handleExtras(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                fr.paul.telecommande.core.LiveMinutes.reports.collect { liveBox?.let { fillLive(it) } }
            }
        }
        // Première ouverture : la visite guidée (4 écrans, « Passer » possible)
        if (!intent.getBooleanExtra(EXTRA_ADD, false) && !intent.getBooleanExtra(EXTRA_ADD_CHILD, false) && intent.getStringExtra(EXTRA_EDIT) == null)
            window.decorView.post { Tour.show(this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (SimpleActivity.enabled(this) && !hasAction(intent)) { SimpleActivity.open(this); finish(); return }
        handleExtras(intent)
    }

    private fun hasAction(i: Intent) = i.getBooleanExtra(EXTRA_ADD, false) || i.getBooleanExtra(EXTRA_ADD_CHILD, false) || i.getStringExtra(EXTRA_EDIT) != null

    /** Ouverte par le mode simple : au retour (écran ajouté, télécommande fermée…), on rend la main au mode simple. */
    private var fromSimple = false
    private var resumedOnce = false

    private fun handleExtras(i: Intent) {
        if (i.getBooleanExtra(EXTRA_ADD, false)) showAddMenu()
        if (i.getBooleanExtra(EXTRA_ADD_CHILD, false)) addChild()
        i.getStringExtra(EXTRA_EDIT)?.let { id -> store.get(id)?.let { openMenu(it) } }
    }

    override fun onResume() {
        super.onResume()
        if (fromSimple && resumedOnce) { finish(); return }
        resumedOnce = true
        refresh()
        loadStatus()
        PhoneUpdate.checkAndOffer(this)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun col(id: Int) = Ui.color(this, id)

    /** Interroge les TV équipées de l'appli Box (en parallèle), puis redessine. */
    private fun loadStatus() {
        loading?.cancel()
        loading = lifecycleScope.launch {
            store.all().filter { it.hasBoxApp }.map { d ->
                d to async { runCatching { fr.paul.telecommande.core.BoxClient.of(this@MainActivity, d).call("status") }.getOrNull() }
            }.forEach { (d, job) -> status[d.id] = job.await() }
            refresh()
        }
    }

    private fun refresh() {
        list.removeAllViews()
        val devices = store.all()
        list.addView(header())
        if (devices.isEmpty()) {
            list.addView(welcomeCard(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
            list.addView(howItWorks(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) })
            list.addView(AuroraNav.spacer(this))
            return
        }
        // La TV principale en grand (jamais l'appareil d'un enfant : rien à piloter dessus)
        val main = AuroraNav.primary(this)
        val children = devices.filter { it.isChildDevice }
        // Le temps de chaque enfant, tous écrans confondus, en direct (fiche « Le temps d'écran en direct »)
        if (devices.any { it.hasBoxApp }) LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }.also { box ->
            liveBox = box; fillLive(box)
            list.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        } else liveBox = null
        if (main != null) {
            list.addView(heroCard(main, devices.count { !it.isChildDevice } > 1), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
            if (main.isSmartBox) list.addView(tiles(main), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            pendingCards(main).forEach { list.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }) }
        } else list.addView(childHero(children.first()), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        // Demandes de temps venues des téléphones et tablettes des enfants
        children.forEach { d -> pendingCards(d).forEach { list.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }) } }

        // Les écrans de la maison (un seul « Ajouter », en bas de la liste)
        list.addView(TextView(this).apply { text = "Mes écrans"; textSize = 18f; typeface = Ui.bold; setTextColor(col(R.color.ink)) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })
        val grid = Ui.group(this)
        devices.forEach { d -> Ui.addRow(grid, deviceTile(d, d.id == main?.id)) }
        Ui.addRow(grid, Ui.row(this, "➕", "Ajouter un écran", "Une TV, une box, ou l'appareil d'un enfant") { showAddMenu() })
        list.addView(grid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        list.addView(AuroraNav.spacer(this))
    }

    /** Carte « En direct » : une ligne par enfant, jauge du jour, temps restant, écran et appli en ce moment. */
    private fun fillLive(box: LinearLayout) {
        box.removeAllViews()
        val now = System.currentTimeMillis()
        val kids = fr.paul.telecommande.core.LiveMinutes.children(this, now)
        if (kids.isEmpty()) { box.visibility = View.GONE; return }
        box.visibility = View.VISIBLE
        box.addView(LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(View(this@MainActivity).apply {
                background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(col(R.color.accent2)) }
            }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
            addView(Ui.groupTitle(this@MainActivity, "En direct"))
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4); bottomMargin = dp(8) })
        val g = Ui.group(this)
        val fmt = fr.paul.telecommande.shared.LiveSummary::fmt
        val hhmm = java.text.SimpleDateFormat("H 'h' mm", java.util.Locale.FRANCE)
        kids.forEach { c ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12))
                background = Ui.rowBackground(this@MainActivity)
                setOnClickListener { openChild(c.id, c.device) }
            }
            val top = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
            top.addView(Ui.badge(this, c.emoji), LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(12) })
            top.addView(TextView(this).apply { text = c.name; textSize = 16f; typeface = Ui.bold; setTextColor(col(R.color.ink)) }, LinearLayout.LayoutParams(0, -2, 1f))
            val left = c.leftMs
            top.addView(TextView(this).apply {
                text = when { left == null -> fmt(c.usedMs); left <= 0 -> "Temps écoulé"; else -> "encore " + fmt(left) }
                textSize = 14f; typeface = Ui.bold
                setTextColor(col(if (left != null && left <= 10 * 60_000L) R.color.danger else R.color.ink))
            })
            row.addView(top)
            c.allowedMs?.takeIf { it > 0 }?.let { a ->
                row.addView(Ui.progress(this, c.usedMs.toFloat() / a, (left ?: 1) <= 0), LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(10); marginStart = dp(44) })
            }
            val sub = listOfNotNull(
                c.allowedMs?.let { "${fmt(c.usedMs)} sur ${fmt(it)}" } ?: "aujourd'hui · sans limite",
                when {
                    c.device != null -> listOfNotNull(c.device, c.app).joinToString(" · ")
                    c.seenAt > 0 && now - c.seenAt > fr.paul.telecommande.shared.LiveSummary.FRESH_MS -> "vu à " + hhmm.format(java.util.Date(c.seenAt))
                    else -> null
                })
            row.addView(small(sub.joinToString(" · ")), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); marginStart = dp(44) })
            Ui.addRow(g, row)
        }
        box.addView(g)
    }

    /** Détail d'un enfant : l'écran où il est en ce moment, sinon le premier écran qui porte son contrat. */
    private fun openChild(id: String, deviceName: String?) {
        val ps = fr.paul.telecommande.core.ParentalStore(this)
        val screens = store.all().filter { it.hasBoxApp }
        val d = screens.firstOrNull { it.name == deviceName } ?: screens.firstOrNull { s -> ps.boxRules(s.id).profiles.any { it.id == id } } ?: return
        startActivity(Intent(this, BoxDashboardActivity::class.java).putExtra(BoxDashboardActivity.EXTRA_ID, d.id)
            .putExtra(BoxDashboardActivity.EXTRA_PROFILE, id))
    }

    private fun header(): View {
        val row = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        texts.addView(TextView(this).apply {
            text = java.text.SimpleDateFormat("EEEE d MMMM", java.util.Locale.FRANCE).format(java.util.Date()).replaceFirstChar { it.uppercase() }
            textSize = 13f; setTextColor(col(R.color.muted))
        })
        texts.addView(TextView(this).apply {
            text = if (hour >= 18 || hour < 5) "Bonsoir" else "Bonjour"
            textSize = 30f; typeface = Ui.bold; letterSpacing = -0.02f; setTextColor(col(R.color.ink)); includeFontPadding = false
            // Accès caché au menu Administrateur : 7 touches rapprochées
            setOnClickListener { AdminMenu.secretTap(this@MainActivity) }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))

        return row
    }

    /** Aucun appareil : grande carte d'accueil avec un seul bouton. */
    private fun welcomeCard(): View {
        val card = heroBase()
        card.addView(TextView(this).apply { text = "Bienvenue"; textSize = 26f; typeface = Ui.bold; setTextColor(Color.WHITE) })
        card.addView(TextView(this).apply {
            text = "Des règles d'écran claires pour vos enfants, et la télécommande de votre TV dans votre poche. On commence par votre TV : l'appli la trouve toute seule sur le Wi-Fi."
            textSize = 14.5f; setTextColor(HERO_MUTED); setLineSpacing(0f, 1.15f)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        card.addView(heroButton("Ajouter ma TV") { showAddMenu() }, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(18) })
        return card
    }

    /** Premier lancement : comment ça marche, en trois étapes numérotées (et l'Aide pour en savoir plus). */
    private fun howItWorks(): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(Ui.groupTitle(this, "Comment ça marche"))
        val g = Ui.group(this)
        listOf(
            "Ajoutez votre TV" to "L'appli la trouve toute seule sur le Wi-Fi. La télécommande marche tout de suite.",
            "Installez l'appli TV dessus" to "Depuis ce téléphone, guidé pas à pas, en quelques minutes. C'est elle qui fait respecter les règles.",
            "Réglez le contrat de chaque enfant" to "Temps par jour, heure du coucher, bonus. La TV l'applique seule, même téléphone éteint."
        ).forEachIndexed { i, (t, s) -> Ui.addRow(g, Ui.row(this, "${i + 1}", t, s).apply { (getChildAt(0) as? TextView)?.typeface = Ui.bold }) }
        Ui.addRow(g, Ui.row(this, "❓", "En savoir plus", "Les questions qu'on se pose, en mots simples") { startActivity(Intent(this, HelpActivity::class.java)) })
        box.addView(g, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        return box
    }

    private val HERO_MUTED = 0xFFDCDDF5.toInt()

    private fun heroBase() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.bg_hero)
        elevation = dp(10).toFloat()
        setPadding(dp(20), dp(18), dp(20), dp(20))
    }

    /** Bouton blanc en pilule posé sur la carte foncée. */
    private fun heroButton(label: String, action: () -> Unit) = TextView(this).apply {
        text = label; gravity = android.view.Gravity.CENTER; textSize = 15f; typeface = Ui.medium
        setTextColor(col(R.color.hero))
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33000000),
            android.graphics.drawable.GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(99).toFloat() }, null)
        isClickable = true; isFocusable = true
        setOnClickListener { action() }
        Motion.pressable(this)
    }

    /** Bouton rond translucide posé sur la carte foncée. */
    private fun heroRound(icon: Int, desc: String, action: () -> Unit) = android.widget.ImageButton(this).apply {
        setImageResource(icon); imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF),
            android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0x26FFFFFF); setStroke(dp(1), 0x40FFFFFF) }, null)
        contentDescription = desc
        setOnClickListener { action() }
        Motion.pressable(this, 0.9f)
    }

    /**
     * Carte foncée « en direct » de la TV principale : ce qui passe, qui regarde,
     * et les gestes du moment (télécommande, applis, message).
     */
    private fun heroCard(d: Device, canSwitch: Boolean): View {
        val st = if (d.hasBoxApp) status[d.id] else null
        val known = status.containsKey(d.id)
        val on = st?.optBoolean("interactive") == true
        val card = heroBase()

        val top = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        val dotColor = when { !d.hasBoxApp -> col(R.color.ok); on -> col(R.color.ok); else -> 0xFF8B8DB0.toInt() }
        top.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(dotColor) }
        }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
        val state = when {
            !d.hasBoxApp -> d.name
            !known -> d.name + " · connexion…"
            st == null -> d.name + " · ne répond pas"
            on -> d.name + " · en direct"
            else -> d.name + " · en veille"
        }
        top.addView(TextView(this).apply {
            text = state + if (canSwitch) "  ▾" else ""; textSize = 13.5f; setTextColor(HERO_MUTED); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            if (canSwitch) { isClickable = true; isFocusable = true; contentDescription = "Changer de TV principale, actuellement ${d.name}"; setOnClickListener { pickPrimary() } }
            setPadding(0, dp(6), 0, dp(6))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        st?.optLong("todayTotal")?.takeIf { it > 0 }?.let {
            top.addView(TextView(this).apply { text = fr.paul.telecommande.core.Usage.format(it) + " aujourd'hui"; textSize = 13f; setTextColor(HERO_MUTED) })
        }
        card.addView(top)

        val media = st?.optJSONObject("media")
        val title = when {
            !d.hasBoxApp -> when (d.type) { DeviceType.IR -> "Télécommande infrarouge"; else -> "Prête à piloter" }
            st == null -> if (known) "TV éteinte ou hors Wi-Fi" else "Connexion à la TV…"
            !on -> "TV en veille"
            media != null && media.optString("title").isNotBlank() -> media.optString("title")
            else -> st.optString("label").ifBlank { "Accueil" }
        }
        val who = st?.optJSONObject("profile")
        val sub = when {
            !d.hasBoxApp -> when (d.type) {
                DeviceType.IR -> "Infrarouge · " + (IrBrands.byId(d.irBrand)?.label ?: "Toutes marques")
                else -> d.type.label.substringBefore(" (")
            }
            st == null && known -> "Vérifiez qu'elle est allumée et sur le même Wi-Fi."
            st == null -> "Un instant…"
            !on -> "Allumez-la depuis la télécommande (appui long sur la touche marche)."
            else -> listOfNotNull(
                media?.optString("subtitle")?.takeIf { it.isNotBlank() },
                st.optString("label").takeIf { media != null && it.isNotBlank() },
                who?.let { "regardé par ${it.optString("emoji")} ${it.optString("name")}".trim() }
            ).joinToString(" · ").ifBlank { "Rien en lecture" }
        }
        card.addView(TextView(this).apply {
            text = title; textSize = 23f; typeface = Ui.bold; setTextColor(Color.WHITE); letterSpacing = -0.01f
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        card.addView(TextView(this).apply {
            text = sub; textSize = 14f; setTextColor(HERO_MUTED); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        val actions = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        actions.addView(heroButton("Télécommande") { openRemote(d) }, LinearLayout.LayoutParams(0, dp(50), 1f))
        if (d.hasBoxApp) {
            actions.addView(heroRound(R.drawable.ic_apps, "Applis de la TV") { BoxActions.appsSheet(this, d) },
                LinearLayout.LayoutParams(dp(50), dp(50)).apply { marginStart = dp(10) })
            actions.addView(heroRound(R.drawable.ic_message, "Envoyer un message sur la TV") { BoxActions.message(this, d) },
                LinearLayout.LayoutParams(dp(50), dp(50)).apply { marginStart = dp(10) })
        }
        card.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        card.isClickable = true; card.setOnClickListener { openRemote(d) }
        Motion.pressable(card, 0.98f)
        return card
    }

    private fun pickPrimary() {
        val all = store.all().filter { !it.isChildDevice }
        val main = AuroraNav.primary(this)
        val sheet = TileSheet(this)
        sheet.show(TileSheet.Page("⭐", "TV principale", "Celle que la touche Télécommande ouvre directement") { sh, col ->
            sh.sections(col, TileSheet.Section(null, all.map { d ->
                TileSheet.Tile("📺", d.name, if (d.id == main?.id) "Principale actuellement" else d.type.label.substringBefore(" ("),
                    if (d.id == main?.id) TileSheet.MINT else TileSheet.INDIGO) { sheet.dismiss(); AuroraNav.setPrimary(this, d); refresh() }
            }))
        })
    }

    /** Deux tuiles : temps de TV du jour et couvre-feu / protection. */
    private fun tiles(d: Device): View {
        val parental = fr.paul.telecommande.core.ParentalStore(this)
        val box = if (d.hasBoxApp) parental.boxRules(d.id) else null
        val phone = parental.rules(d.id)
        val enabled = box?.enabled ?: phone.enabled
        // Les limites de temps sont propres au profil qui regarde (« Qui regarde ? » sur la TV)
        val watcherId = status[d.id]?.optJSONObject("profile")?.optString("id")
        val watcher = box?.profiles?.firstOrNull { it.id == watcherId }
        val limit = if (!enabled || watcher?.unlimited == true) 0 else box?.forProfile(watcher)?.dailyTotalMin ?: phone.dailyTotalMin
        val tracking = d.hasBoxApp || d.monitorEnabled || phone.enabled
        val today: Long? = when {
            d.hasBoxApp -> status[d.id]?.optLong("todayTotal")
            tracking -> fr.paul.telecommande.core.TvMonitor.todayUsage(this, d.id).values.sum()
            else -> null
        }
        val bedtimeOn = enabled && (box?.bedtimeEnabled ?: phone.bedtimeEnabled)
        val bedtime = box?.bedtimeStart ?: phone.bedtimeStart

        val row = LinearLayout(this)
        val t1 = tile("Temps de TV", today?.let { fr.paul.telecommande.core.Usage.format(it) } ?: "—")
        if (today != null && limit > 0) {
            val over = today >= limit * 60_000L
            t1.addView(Ui.progress(this, today.toFloat() / (limit * 60_000L), over), LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(10) })
            t1.addView(small("sur " + fr.paul.telecommande.core.Usage.format(limit * 60_000L) + (watcher?.let { " · ${it.name}" } ?: " aujourd'hui")), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
        } else t1.addView(small(when { today == null && !tracking -> "Suivi désactivé"; today == null -> "La TV ne répond pas"; else -> "aujourd'hui · sans limite" }),
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
        t1.setOnClickListener { AuroraNav.open(this, AuroraNav.Tab.ACTIVITY) }
        t1.contentDescription = "Temps de TV aujourd'hui, voir l'activité"

        val t2 = tile(if (bedtimeOn) "Couvre-feu" else "Protection", if (bedtimeOn) hm(bedtime) else if (enabled) "Active" else "Inactive")
        t2.addView(LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(android.widget.ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_shield)
                imageTintList = android.content.res.ColorStateList.valueOf(col(if (enabled) R.color.accent2 else R.color.muted))
            }, LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(6) })
            addView(TextView(this@MainActivity).apply {
                text = if (enabled) "Protection active" else "Toucher pour régler"
                textSize = 12f; typeface = Ui.medium; setTextColor(col(if (enabled) R.color.accent2 else R.color.muted)); maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        t2.setOnClickListener { AuroraNav.open(this, AuroraNav.Tab.KIDS) }
        t2.contentDescription = "Contrôle parental, " + if (enabled) "actif" else "inactif"

        row.addView(t1, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(6) })
        row.addView(t2, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(6) })
        return row
    }

    private fun tile(label: String, value: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.bg_card); elevation = dp(2).toFloat()
        setPadding(dp(16), dp(16), dp(16), dp(16))
        isClickable = true; isFocusable = true
        addView(TextView(this@MainActivity).apply { text = label; textSize = 13f; setTextColor(col(R.color.muted)) })
        addView(TextView(this@MainActivity).apply { text = value; textSize = 24f; typeface = Ui.bold; setTextColor(col(R.color.ink)); maxLines = 1 },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
    }

    private fun small(t: String) = TextView(this).apply { text = t; textSize = 12f; setTextColor(col(R.color.muted)); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }

    private fun hm(m: Int) = if (m % 60 == 0) "${m / 60} h" else "${m / 60} h %02d".format(m % 60)

    /** Demandes de temps en attente, envoyées depuis la TV : réponse en un geste. */
    private fun pendingCards(d: Device): List<View> {
        val arr = status[d.id]?.optJSONArray("pending") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val r = arr.getJSONObject(i)
            val card = LinearLayout(this).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                background = android.graphics.drawable.GradientDrawable().apply { setColor(col(R.color.notice_bg)); cornerRadius = dp(26).toFloat() }
                setPadding(dp(18), dp(14), dp(12), dp(14))
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply { text = "+${r.optInt("minutes")} min demandées"; textSize = 15f; typeface = Ui.bold; setTextColor(col(R.color.ink)) })
            texts.addView(TextView(this).apply { text = listOf(r.optString("label"), d.name).filter { it.isNotBlank() }.joinToString(" · "); textSize = 13f; setTextColor(col(R.color.notice_ink)) })
            card.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            fun send(accept: Boolean) = lifecycleScope.launch {
                fr.paul.telecommande.core.BoxLink.respond(this@MainActivity, d, r.optString("id"), accept, r.optInt("minutes", 15))
                    .onSuccess { Ui.toast(this@MainActivity, if (accept) "Temps accordé" else "Demande refusée") }
                    .onFailure { Ui.toast(this@MainActivity, "Erreur : ${it.message}") }
                loadStatus()
            }
            fun answer(accept: Boolean) {
                if (accept) Ui.requirePin(this, "Code parent pour accorder ce temps.") { send(true) } else send(false)
            }
            card.addView(android.widget.ImageButton(this).apply {
                setImageResource(R.drawable.ic_close); imageTintList = android.content.res.ColorStateList.valueOf(col(R.color.ink))
                background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(col(R.color.surface)) }
                contentDescription = "Refuser"; setOnClickListener { answer(false) }
            }, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(8) })
            card.addView(android.widget.ImageButton(this).apply {
                setImageResource(R.drawable.ic_ok); imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(col(R.color.primary)) }
                contentDescription = "Accepter"; setOnClickListener { answer(true) }
            }, LinearLayout.LayoutParams(dp(46), dp(46)))
            card
        }
    }

    /** Ligne d'appareil : pastille en dégradé, nom, état, flèche. */
    /** Un écran en tuile : le toucher ouvre ses actions (télécommande, enfants, modifier…). */
    private fun deviceTile(d: Device, isMain: Boolean): View {
        val st = status[d.id]
        val detail = when {
            d.hasBoxApp && status.containsKey(d.id) -> when {
                st == null -> "Ne répond pas"
                d.isChildDevice -> childState(st)
                st.optBoolean("interactive") -> "Allumée · " + st.optString("label").ifBlank { "accueil" }
                else -> "En veille"
            }
            d.isChildDevice -> if (d.hasBoxApp) "Connexion…" else "À relier"
            d.type == DeviceType.IR -> "Infrarouge"
            else -> d.type.label.substringBefore(" (")
        }
        val emoji = when { d.type == DeviceType.IR -> "🔴"; d.isChildDevice -> "📱"; else -> "📺" }
        return Ui.row(this, emoji, d.name, detail, if (isMain) "TV principale" else null) { openMenu(d) }
    }

    private fun openMenu(d: Device) {
        if (d.isChildDevice) ChildDevices.menu(this, d) { refresh(); loadStatus() } else showDeviceMenu(d)
    }

    private fun addChild() = ChildDevices.add(this) { refresh(); loadStatus() }

    /** État d'un appareil d'enfant en une ligne : écran allumé (et l'appli ouverte), éteint, ou temps écoulé. */
    private fun childState(st: org.json.JSONObject): String {
        val left = st.optJSONObject("profileUsage")?.let { u -> st.optJSONObject("profile")?.optString("id")?.let { u.optJSONObject(it) } }
            ?.takeIf { it.has("left") }?.optLong("left")
        // « left » compte déjà le temps du même enfant sur ses autres appareils (TV comprise)
        val time = when { left == null -> null; left <= 0 -> "temps écoulé"; else -> fr.paul.telecommande.shared.RulesEngine.fmt(left) + " restantes" }
        val screen = if (st.optBoolean("interactive")) "Écran allumé" + st.optString("label").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty() else "Écran éteint"
        return listOfNotNull(screen, time).joinToString(" · ")
    }

    /**
     * Pas de TV dans la maison, seulement les appareils des enfants : la carte foncée montre le premier
     * (qui l'utilise, son temps), avec le tableau de bord des enfants et le message en un geste.
     */
    private fun childHero(d: Device): View {
        val st = status[d.id]
        val known = status.containsKey(d.id)
        val card = heroBase()
        val on = st?.optBoolean("interactive") == true
        val top = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        top.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(if (on) col(R.color.ok) else 0xFF8B8DB0.toInt()) }
        }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
        top.addView(TextView(this).apply {
            text = d.name + when { !d.hasBoxApp -> " · à relier"; !known -> " · connexion…"; st == null -> " · ne répond pas"; on -> " · écran allumé"; else -> " · écran éteint" }
            textSize = 13.5f; setTextColor(HERO_MUTED); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(6), 0, dp(6))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(top)
        val who = st?.optJSONObject("profile")
        card.addView(TextView(this).apply {
            text = when {
                st == null -> if (known) "Appareil éteint ou hors Wi-Fi" else "Connexion à l'appareil…"
                who != null -> "${who.optString("emoji")} ${who.optString("name")}".trim()
                else -> "Contrat parental"
            }
            textSize = 23f; typeface = Ui.bold; setTextColor(Color.WHITE); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        card.addView(TextView(this).apply {
            text = when {
                st == null && known -> "Vérifiez qu'il est allumé et sur le même Wi-Fi."
                st == null -> "Un instant…"
                else -> childState(st)
            }
            textSize = 14f; setTextColor(HERO_MUTED); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        val actions = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        actions.addView(heroButton("Contrat et activité") { ChildDevices.openDashboard(this, d) }, LinearLayout.LayoutParams(0, dp(50), 1f))
        if (d.hasBoxApp) actions.addView(heroRound(R.drawable.ic_message, "Envoyer un message sur l'appareil") { BoxActions.message(this, d) },
            LinearLayout.LayoutParams(dp(50), dp(50)).apply { marginStart = dp(10) })
        card.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        card.isClickable = true; card.setOnClickListener { ChildDevices.openDashboard(this, d) }
        Motion.pressable(card, 0.98f)
        return card
    }

    private fun openRemote(d: Device) {
        AuroraNav.setPrimary(this, d)
        startActivity(Intent(this, RemoteActivity::class.java).putExtra(RemoteActivity.EXTRA_ID, d.id))
    }

    /**
     * Ajouter un écran : les deux cas courants en premier (la TV, trouvée seule sur le Wi-Fi ; l'appareil d'un enfant),
     * les autres façons rangées dessous, en plus petit. L'infrarouge n'est proposé que si le téléphone en a un.
     */
    private fun showAddMenu() {
        val sheet = TileSheet(this)
        sheet.show(TileSheet.Page("➕", "Ajouter un écran", "Choisissez ce que vous voulez ajouter") { sh, col ->
            sh.sections(col, TileSheet.Section(null, listOf(
                TileSheet.Tile("📺", "Une TV ou une box", "L'appli la trouve toute seule sur le Wi-Fi (conseillé)", TileSheet.MINT) { sheet.dismiss(); scan() },
                TileSheet.Tile("📱", "Le téléphone ou la tablette d'un enfant", "Avec l'appli Contrat parental Enfant : son contrat s'y applique", TileSheet.SKY) {
                    sheet.dismiss(); addChild()
                }), 1, grid = false))
            val other = mutableListOf(
                TileSheet.Tile("✍️", "Ma TV n'est pas trouvée", "Choisir sa marque et saisir son adresse", TileSheet.INDIGO) { sheet.dismiss(); editDevice(null, null) })
            if (hasIr(this)) other += TileSheet.Tile("🔴", "Télécommande infrarouge", "Ce téléphone a un émetteur infrarouge : il pilote la TV sans Wi-Fi", TileSheet.ROSE) {
                sheet.dismiss(); editDevice(null, Device(name = "TV (infrarouge)", type = DeviceType.IR, irBrand = IrBrands.AUTO))
            }
            sh.sections(col, TileSheet.Section("Autres façons", other, 1, grid = false))
        })
    }

    override fun onDestroy() {
        // Rotation pendant « Rechercher sur le réseau » : on ferme la fenêtre d'attente avec l'écran (sinon plantage).
        runCatching { scanDialog?.dismiss() }
        scanDialog = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private var scanDialog: ProgressDialog? = null

    @Suppress("DEPRECATION")
    private fun scan() {
        val progress = ProgressDialog(this).apply {
            setMessage("Recherche des TV et box sur le Wi-Fi (10 secondes environ)…"); setCancelable(false); show()
        }
        scanDialog = progress
        lifecycleScope.launch {
            val found = try { Discovery(this@MainActivity).scan() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }   // écran tourné / fermé : on s'arrête là
                catch (_: Exception) { emptyList() }
            // Le téléphone a pu être tourné pendant la recherche : l'ancienne fenêtre n'existe plus.
            if (isFinishing || isDestroyed) return@launch
            runCatching { if (progress.isShowing) progress.dismiss() }
            scanDialog = null
            val known = store.all().map { it.host }.toSet()
            val fresh = found.filter { it.host !in known }
            if (fresh.isEmpty()) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Aucune nouvelle TV trouvée")
                    .setMessage("Vérifiez que :\n\n• la TV est allumée (pas en veille profonde) ;\n• ce téléphone est sur le même Wi-Fi que la TV (pas en 4G, pas sur un Wi-Fi invité).\n\nPuis réessayez.")
                    .setPositiveButton("Réessayer") { _, _ -> scan() }
                    .setNeutralButton(R.string.manual) { _, _ -> editDevice(null, null) }
                    .setNegativeButton("Fermer", null).show()
                return@launch
            }
            showFound(fresh)
        }
    }

    /**
     * Appareils trouvés sur le Wi-Fi : volet au style de l'appli, une ligne par appareil (icône, nom, type et adresse),
     * puis les autres façons (saisir l'adresse, chercher à nouveau).
     */
    private fun showFound(fresh: List<Found>) {
        val sheet = TileSheet(this)
        fun nom(f: Found) = f.name.substringBefore(" –").substringBefore(" (").trim()
        fun genre(f: Found) = f.type.label.substringBefore(" (").substringBefore(" :").substringBefore(" /").trim()
        val lignes = fresh.map { f ->
            TileSheet.Tile(if (f.type == DeviceType.ENFANT) "📱" else "📺", nom(f), "${genre(f)} · ${f.host}") {
                sheet.dismiss()
                editDevice(null, Device(name = nom(f), type = f.type, host = f.host))
            }
        }
        val autres = listOf(
            TileSheet.Tile("✏️", "Saisir l'adresse", "Votre TV n'est pas dans la liste") { sheet.dismiss(); editDevice(null, null) },
            TileSheet.Tile("🔄", "Chercher à nouveau", "TV allumée, sur le même Wi-Fi") { sheet.dismiss(); scan() })
        val titre = if (fresh.size == 1) "1 appareil trouvé" else "${fresh.size} appareils trouvés"
        sheet.show(TileSheet.Page("📡", titre, "Touchez celui à ajouter") { sh, col ->
            sh.sections(col, TileSheet.Section("Sur votre Wi-Fi", lignes, grid = false), TileSheet.Section("Autres façons", autres, grid = false))
        })
    }

    /** Un écran : ce qu'on peut faire avec, en tuiles. */
    private fun showDeviceMenu(d: Device) {
        val sheet = TileSheet(this)
        val tiles = mutableListOf(
            TileSheet.Tile("🎮", "Télécommande", "Piloter ${d.name}", TileSheet.MINT) { sheet.dismiss(); openRemote(d) })
        if (d.isSmartBox) tiles += TileSheet.Tile("🛡️", "Enfants", "Règles et temps de TV", TileSheet.INDIGO) {
            sheet.dismiss(); AuroraNav.setPrimary(this, d); AuroraNav.open(this, AuroraNav.Tab.KIDS)
        }
        if (d.type == DeviceType.VESTEL) tiles += TileSheet.Tile("🧪", "Tester la télécommande", "Vérifier les touches", TileSheet.SKY) { sheet.dismiss(); VestelSetup.start(this, d) { refresh() } }
        tiles += TileSheet.Tile("✏️", "Modifier", "Nom, marque, adresse", TileSheet.AMBER) { sheet.dismiss(); Ui.requirePin(this, "Modifier « ${d.name} » ?") { editDevice(d, null) } }
        tiles += TileSheet.Tile("🔁", "Relier à nouveau", "Si la TV ne répond plus", TileSheet.VIOLET) {
            sheet.dismiss()
            d.token = ""; if (d.type == DeviceType.SONY || d.type == DeviceType.FREEBOX || d.type == DeviceType.VESTEL) d.secret = ""
            store.save(d); Toast.makeText(this, "Liaison effacée : elle se refera au prochain usage", Toast.LENGTH_SHORT).show()
        }
        tiles += TileSheet.Tile("🗑️", "Supprimer", "Retirer cet écran de l'appli", TileSheet.ROSE) {
            sheet.dismiss()
            Ui.requirePin(this, "Supprimer « ${d.name} » ?") {
                AlertDialog.Builder(this).setMessage("Supprimer « ${d.name} » ?")
                    .setPositiveButton("Supprimer") { _, _ ->
                        store.delete(d.id)
                        fr.paul.telecommande.core.ParentalStore(this).save(d.id, fr.paul.telecommande.core.ParentalRules())
                        fr.paul.telecommande.core.TvMonitor.sync(this)
                        refresh()
                    }
                    .setNegativeButton("Annuler", null).show()
            }
        }
        sheet.show(TileSheet.Page("📺", d.name, d.type.label.substringBefore(" (")) { sh, col -> sh.sections(col, TileSheet.Section(null, tiles)) })
    }

    private fun editDevice(existing: Device?, preset: Device?) {
        val d = existing ?: preset ?: Device(name = "", type = DeviceType.SAMSUNG)
        // L'appareil d'un enfant ne s'ajoute pas à la main : l'appli le trouve sur le Wi-Fi (« Téléphone ou tablette d'un enfant »)
        val types = DeviceType.values().filter { it != DeviceType.ENFANT }
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }

        fun label(t: String) = TextView(this).apply { text = t; textSize = 12f; alpha = 0.7f; setPadding(0, dp(10), 0, 0) }
        fun field(hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) =
            EditText(this).apply { this.hint = hint; setText(value); inputType = type; setSingleLine() }

        val typeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, types.map { it.label })
            setSelection(types.indexOf(d.type))
        }
        val name = field("Nom (ex. TV du salon)", d.name)
        val hostLabel = label("Adresse IP")
        val host = field("ex. 192.168.1.20", d.host, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val portLabel = label("Port")
        val port = field("Port", d.port.toString(), InputType.TYPE_CLASS_NUMBER)
        val macLabel = label("Adresse MAC (facultatif, pour allumer la TV)")
        val mac = field("AA:BB:CC:DD:EE:FF", d.mac)
        val brandLabel = label("Marque infrarouge")
        val brands = listOf(IrBrands.AUTO to "Toutes marques (essai automatique)") + IrBrands.ALL.map { it.id to it.label }
        val brandSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, brands.map { it.second })
            setSelection(brands.indexOfFirst { it.first == d.irBrand }.coerceAtLeast(0))
        }
        val userLabel = label("Kodi : identifiant / mot de passe (si activés)")
        val user = field("Identifiant", d.user)
        val pass = field("Mot de passe", if (d.type == DeviceType.KODI) d.secret else "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val help = TextView(this).apply { textSize = 12f; alpha = 0.8f; setPadding(0, dp(12), 0, dp(4)) }

        form.addView(label("Type d'appareil")); form.addView(typeSpinner)
        form.addView(label("Nom")); form.addView(name)
        listOf(hostLabel, host, portLabel, port, macLabel, mac, brandLabel, brandSpinner, userLabel, user, pass, help).forEach { form.addView(it) }

        fun update(t: DeviceType) {
            val net = t != DeviceType.IR
            listOf(hostLabel, host, macLabel, mac).forEach { it.visibility = if (net) View.VISIBLE else View.GONE }
            val custom = t == DeviceType.KODI || t == DeviceType.ROKU || t == DeviceType.PHILIPS
            portLabel.visibility = if (custom) View.VISIBLE else View.GONE
            port.visibility = portLabel.visibility
            listOf(brandLabel, brandSpinner).forEach { it.visibility = if (t == DeviceType.IR) View.VISIBLE else View.GONE }
            listOf(userLabel, user, pass).forEach { it.visibility = if (t == DeviceType.KODI) View.VISIBLE else View.GONE }
            if (t == DeviceType.FREEBOX && host.text.isBlank()) host.hint = "hd1.freebox.fr (par défaut)"
            help.text = helpFor(t)
        }
        typeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val t = types[pos]
                if (port.text.toString() == d.type.defaultPort.toString() || port.text.isBlank()) port.setText(t.defaultPort.toString())
                update(t)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        update(d.type)

        val scroll = android.widget.ScrollView(this).apply { addView(form) }
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Nouvel appareil" else "Modifier")
            .setView(scroll)
            .setPositiveButton("Enregistrer") { _, _ ->
                val t = types[typeSpinner.selectedItemPosition]
                if (t.needsHost && t != DeviceType.FREEBOX && host.text.isBlank()) {
                    Toast.makeText(this, "Adresse IP obligatoire", Toast.LENGTH_LONG).show(); return@setPositiveButton
                }
                if (t != d.type) { d.token = ""; d.secret = "" }
                d.type = t
                d.name = name.text.toString().trim().ifBlank { t.label.substringBefore(" (") }
                d.host = host.text.toString().trim()
                d.port = port.text.toString().toIntOrNull() ?: t.defaultPort
                d.mac = mac.text.toString().trim()
                d.irBrand = brands[brandSpinner.selectedItemPosition].first
                if (t == DeviceType.KODI) { d.user = user.text.toString().trim(); d.secret = pass.text.toString() }
                if (t == DeviceType.IR && !hasIr(this)) {
                    Toast.makeText(this, "Attention : aucun émetteur infrarouge détecté sur ce téléphone.", Toast.LENGTH_LONG).show()
                }
                val retest = t == DeviceType.VESTEL && (existing == null || d.secret.isBlank())
                store.save(d)
                refresh()
                if (retest) VestelSetup.start(this, d) { refresh(); if (existing == null) openRemote(d) }
                else if (existing == null) openRemote(d)
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun helpFor(t: DeviceType) = when (t) {
        DeviceType.IR -> "Fonctionne sans réseau si le téléphone possède un émetteur IR (Xiaomi, Redmi, POCO, Huawei, Honor…). « Toutes marques » envoie le code Samsung, LG, Sony, Philips et Toshiba."
        DeviceType.SAMSUNG -> "Au premier envoi, la TV affiche une demande d'autorisation : choisissez « Autoriser »."
        DeviceType.LG -> "Activez « LG Connect Apps » / « Allumer via Wi-Fi » dans Réglages > Réseau. Acceptez la demande affichée sur la TV."
        DeviceType.ANDROID_TV -> "La TV affiche un code à 6 caractères la première fois. Fonctionne avec Sony, Philips, TCL, Hisense, Xiaomi, Shield, Chromecast Google TV et box Android TV."
        DeviceType.ROKU -> "Aucun réglage nécessaire. Le contrôle réseau doit être autorisé (Réglages > Système > Contrôle par applis mobiles)."
        DeviceType.SONY -> "Bravia non Android : activez Contrôle IP > Clé pré-partagée. Les Bravia Android/Google TV : préférez le type « Android TV »."
        DeviceType.PHILIPS -> "TV Philips non Android (JointSpace). Les Philips Android TV : choisissez « Android TV »."
        DeviceType.PANASONIC -> "Activez « Contrôle TV par appareil réseau » dans Réglages réseau > Paramètres TV Remote App."
        DeviceType.VESTEL -> "Smart TV non Android fabriquées par Vestel (Edenwood d'Électro Dépôt, Toshiba, Telefunken, Hitachi, JVC…). Rien à relier : un test « Volume + » trouve la bonne façon de lui parler. La TV doit être connectée au même Wi-Fi."
        DeviceType.FREEBOX -> "Le code à 8 chiffres sera demandé (Réglages > Système > Informations Freebox Player et Server). Laisser l'IP vide pour hd1.freebox.fr."
        DeviceType.KODI -> "Kodi : Paramètres > Services > Contrôle > « Autoriser le contrôle à distance via HTTP »."
        DeviceType.ENFANT -> "Ajoutez-le avec « Téléphone ou tablette d'un enfant » : l'appli le trouve toute seule sur le Wi-Fi."
    }

    private fun hasIr(ctx: Context): Boolean =
        (ctx.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager)?.hasIrEmitter() == true
}
