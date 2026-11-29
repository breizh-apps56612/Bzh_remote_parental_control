package fr.paul.telecommande.ui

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
    }

    private lateinit var store: DeviceStore
    private lateinit var list: LinearLayout
    /** Dernier état connu de chaque TV équipée de l'appli Box (null = injoignable). */
    private val status = HashMap<String, org.json.JSONObject?>()
    private var loading: kotlinx.coroutines.Job? = null
    /** La fenêtre de devant est déjà arrivée (son animation d'entrée ne se rejoue pas à chaque mise à jour). */
    private var arrived = false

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
        handleExtras(intent)
        // Première ouverture : la visite guidée (4 écrans, « Passer » possible)
        if (!intent.getBooleanExtra(EXTRA_ADD, false) && !intent.getBooleanExtra(EXTRA_ADD_CHILD, false) && intent.getStringExtra(EXTRA_EDIT) == null)
            window.decorView.post { Tour.show(this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleExtras(intent)
    }

    private fun handleExtras(i: Intent) {
        if (i.getBooleanExtra(EXTRA_ADD, false)) showAddMenu()
        if (i.getBooleanExtra(EXTRA_ADD_CHILD, false)) addChild()
        i.getStringExtra(EXTRA_EDIT)?.let { id -> store.get(id)?.let { openMenu(it) } }
    }

    override fun onResume() {
        super.onResume()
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
        // La TV principale au premier plan (jamais l'appareil d'un enfant : rien à piloter dessus)
        val main = AuroraNav.primary(this)
        val children = devices.filter { it.isChildDevice }
        // Recette « Verre » : les demandes de temps viennent devant tout, comme une fenêtre qui arrive
        devices.forEach { d -> pendingCards(d).forEach { list.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }) } }
        // La pile : les autres écrans en retrait derrière, la fenêtre de devant flotte
        val front = if (main != null) heroCard(main, devices.count { !it.isChildDevice } > 1) else childHero(children.first())
        val frontId = main?.id ?: children.first().id
        list.addView(stack(devices.filter { it.id != frontId }, front), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        if (main != null && main.isSmartBox) list.addView(tiles(main), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // Les écrans de la maison (un seul « Ajouter », en bas de la liste)
        list.addView(TextView(this).apply { text = "Mes écrans"; textSize = 18f; typeface = Ui.bold; setTextColor(col(R.color.ink)) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) })
        val grid = Ui.group(this)
        devices.forEach { d -> Ui.addRow(grid, deviceTile(d, d.id == main?.id)) }
        Ui.addRow(grid, Ui.row(this, "➕", "Ajouter un écran", "Une TV, une box, ou l'appareil d'un enfant") { showAddMenu() })
        list.addView(grid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        list.addView(AuroraNav.spacer(this))
    }

    private fun header(): View {
        val row = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        texts.addView(TextView(this).apply {
            text = (java.text.SimpleDateFormat("EEEE · HH:mm", java.util.Locale.FRANCE).format(java.util.Date())).uppercase(java.util.Locale.FRANCE)
            textSize = 12.5f; typeface = Ui.medium; letterSpacing = 0.06f; setTextColor(col(R.color.muted))
        })
        texts.addView(TextView(this).apply {
            text = if (hour >= 18 || hour < 5) "Bonsoir" else "Bonjour"
            textSize = 34f; typeface = Ui.bold; letterSpacing = -0.03f; setTextColor(col(R.color.ink)); includeFontPadding = false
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
            text = "Des règles d'écran claires pour vos enfants, sur la TV et sur leurs tablettes. On commence par votre TV : l'appli la trouve toute seule sur le Wi-Fi."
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
            "Ajoutez votre TV" to "L'appli la trouve toute seule sur le Wi-Fi.",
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
        elevation = dp(16).toFloat()
        setPadding(dp(18), dp(16), dp(18), dp(18))
    }

    /** Écran de TV dessiné dans la fenêtre : nuit, avec une lueur quand elle est allumée. */
    private fun tvScreen(on: Boolean): android.graphics.drawable.Drawable {
        val r = dp(20).toFloat()
        val base = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xFF141019.toInt(), 0xFF22172E.toInt(), if (on) 0xFF4A1E36.toInt() else 0xFF151A26.toInt())).apply { cornerRadius = r; setStroke(dp(1), 0x29FFFFFF) }
        if (!on) return base
        val glow = android.graphics.drawable.GradientDrawable().apply {
            gradientType = android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT; gradientRadius = dp(150).toFloat()
            setGradientCenter(0.8f, 0.2f); colors = intArrayOf(0x66FF5A6E, 0x00FF5A6E); cornerRadius = r
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(base, glow))
    }

    /** « Léo regarde · 42′ » et sa barre de temps : pastille de l'enfant, nom, temps qui reste. */
    private fun whoRow(who: org.json.JSONObject, st: org.json.JSONObject): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        val name = who.optString("name")
        row.addView(TextView(this).apply {
            text = who.optString("emoji").ifBlank { name.take(1).uppercase() }; gravity = android.view.Gravity.CENTER; textSize = 14f
            typeface = Ui.bold; setTextColor(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFFFF9A6B.toInt(), 0xFFE5502A.toInt())).apply { shape = android.graphics.drawable.GradientDrawable.OVAL }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(10) })
        row.addView(TextView(this).apply { text = "$name regarde"; textSize = 15f; typeface = Ui.medium; setTextColor(Color.WHITE); maxLines = 1 },
            LinearLayout.LayoutParams(0, -2, 1f))
        val u = st.optJSONObject("profileUsage")?.optJSONObject(who.optString("id"))
        val left = u?.takeIf { it.has("left") }?.optLong("left")?.takeIf { it >= 0 }   // -1 : pas de limite
        if (left != null) row.addView(TextView(this).apply {
            text = if (left <= 0) "fini" else "${left / 60_000}′"; textSize = 24f; typeface = Ui.bold; setTextColor(col(R.color.kid_a))
        })
        box.addView(row)
        val used = u?.optLong("ms") ?: 0L
        if (left != null && left + used > 0) box.addView(Ui.progress(this, left.toFloat() / (left + used), left <= 0),
            LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(10) })
        return box
    }

    /**
     * La pile de verre : jusqu'à deux autres écrans en retrait derrière (plus petits, plus pâles),
     * la fenêtre [front] devant, qui flotte doucement. Toucher une fenêtre de derrière la fait passer devant.
     */
    private fun stack(others: List<Device>, front: View): View {
        val frame = android.widget.FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        val back = others.take(2).reversed()
        back.forEachIndexed { i, d ->
            val depth = back.size - i   // 2 = le plus loin
            val w = LinearLayout(this).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_card)
                setPadding(dp(18), dp(12), dp(18), dp(30))
                scaleX = 1f - 0.07f * depth; scaleY = scaleX; pivotY = 0f
                alpha = if (depth == 2) 0.6f else 0.85f
                elevation = dp(4 * (3 - depth)).toFloat()
                addView(Ui.badge(this@MainActivity, if (d.isChildDevice) "📱" else "📺"), LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(12) })
                val t = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
                t.addView(TextView(this@MainActivity).apply { text = d.name; textSize = 15f; typeface = Ui.medium; setTextColor(Color.WHITE); maxLines = 1 })
                t.addView(TextView(this@MainActivity).apply { text = deviceDetail(d); textSize = 12.5f; setTextColor(col(R.color.muted)); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                addView(t, LinearLayout.LayoutParams(0, -2, 1f))
                isClickable = true; isFocusable = true
                contentDescription = "${d.name}, ${deviceDetail(d)}, passer devant"
                setOnClickListener {
                    if (d.isChildDevice) ChildDevices.openDashboard(this@MainActivity, d)
                    else { AuroraNav.setPrimary(this@MainActivity, d); refresh() }
                }
            }
            frame.addView(w, android.widget.FrameLayout.LayoutParams(-1, -2).apply { topMargin = dp(22 * (back.size - depth)) })
        }
        frame.addView(front, android.widget.FrameLayout.LayoutParams(-1, -2).apply { topMargin = dp(22 * back.size + 14 * (if (back.isEmpty()) 0 else 1)) })
        // Arrivée depuis le fond (une fois par ouverture de l'écran), puis flottement léger
        if (Motion.enabled(this)) {
            val float = {
                val anim = android.animation.ObjectAnimator.ofFloat(front, "translationY", 0f, -dp(4).toFloat()).apply {
                    duration = 2600; repeatMode = android.animation.ValueAnimator.REVERSE; repeatCount = android.animation.ValueAnimator.INFINITE
                    interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                }
                front.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {}
                    override fun onViewDetachedFromWindow(v: View) { anim.cancel() }
                })
                anim.start()
            }
            if (!arrived) {
                arrived = true
                front.scaleX = 0.94f; front.scaleY = 0.94f; front.alpha = 0f; front.translationY = dp(24).toFloat()
                front.animate().scaleX(1f).scaleY(1f).alpha(1f).translationY(0f).setDuration(520)
                    .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0.9f, 0.3f, 1.05f)).withEndAction { float() }.start()
            } else front.post { float() }
        }
        return frame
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
     * et les gestes du moment (règles, applis, message).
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
            !d.hasBoxApp -> "Pas encore protégée"
            st == null -> if (known) "TV éteinte ou hors Wi-Fi" else "Connexion à la TV…"
            !on -> "TV en veille"
            media != null && media.optString("title").isNotBlank() -> media.optString("title")
            else -> st.optString("label").ifBlank { "Accueil" }
        }
        val who = st?.optJSONObject("profile")
        val sub = when {
            !d.hasBoxApp -> "Installez l'appli TV pour y appliquer le contrat parental."
            st == null && known -> "Vérifiez qu'elle est allumée et sur le même Wi-Fi."
            st == null -> "Un instant…"
            !on -> "Son activité s'affichera ici dès qu'elle sera allumée."
            else -> listOfNotNull(
                media?.optString("subtitle")?.takeIf { it.isNotBlank() },
                st.optString("label").takeIf { media != null && it.isNotBlank() },
                who?.let { "regardé par ${it.optString("emoji")} ${it.optString("name")}".trim() }
            ).joinToString(" · ").ifBlank { "Rien en lecture" }
        }
        // L'image de la TV : un écran sombre où s'affiche ce qui passe (lueur de couleur quand elle est allumée)
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.BOTTOM
            background = tvScreen(on)
            setPadding(dp(14), dp(14), dp(14), dp(12))
            addView(TextView(this@MainActivity).apply {
                text = sub; textSize = 12.5f; setTextColor(HERO_MUTED); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            addView(TextView(this@MainActivity).apply {
                text = title; textSize = 19f; typeface = Ui.bold; setTextColor(Color.WHITE); letterSpacing = -0.01f
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        }
        card.addView(screen, LinearLayout.LayoutParams(-1, dp(132)).apply { topMargin = dp(12) })
        // Qui regarde, et son temps restant (toutes ses télés et tablettes comprises)
        if (who != null && on && st != null) card.addView(whoRow(who, st), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })

        val actions = LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        actions.addView(heroButton(if (d.hasBoxApp) "Règles et temps" else "Protéger cette TV") { openKids(d) }, LinearLayout.LayoutParams(0, dp(50), 1f))
        if (d.hasBoxApp) {
            actions.addView(heroRound(R.drawable.ic_message, "Envoyer un message sur la TV") { BoxActions.message(this, d) },
                LinearLayout.LayoutParams(dp(50), dp(50)).apply { marginStart = dp(10) })
        }
        card.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(18) })
        card.isClickable = true; card.setOnClickListener { openKids(d) }
        Motion.pressable(card, 0.98f)
        return card
    }

    private fun pickPrimary() {
        val all = store.all().filter { !it.isChildDevice }
        val main = AuroraNav.primary(this)
        val sheet = TileSheet(this)
        sheet.show(TileSheet.Page("⭐", "TV principale", "Celle affichée en grand sur l'accueil") { sh, col ->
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
                background = android.graphics.drawable.GradientDrawable().apply { setColor(col(R.color.notice_bg)); cornerRadius = dp(28).toFloat(); setStroke(dp(1), 0x80FFB547.toInt()) }
                elevation = dp(20).toFloat()
                setPadding(dp(18), dp(16), dp(12), dp(16))
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply { text = "+${r.optInt("minutes")} min demandées"; textSize = 17f; typeface = Ui.bold; setTextColor(col(R.color.ink)) })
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
                setImageResource(R.drawable.ic_ok); imageTintList = android.content.res.ColorStateList.valueOf(col(R.color.on_primary))
                background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(col(R.color.primary)) }
                contentDescription = "Accepter"; setOnClickListener { answer(true) }
            }, LinearLayout.LayoutParams(dp(46), dp(46)))
            card
        }
    }

    /** Ligne d'appareil : pastille en dégradé, nom, état, flèche. */
    /** Un écran en tuile : le toucher ouvre ses actions (enfants, modifier…). */
    private fun deviceTile(d: Device, isMain: Boolean): View {
        val emoji = when { d.type == DeviceType.IR -> "🔴"; d.isChildDevice -> "📱"; else -> "📺" }
        return Ui.row(this, emoji, d.name, deviceDetail(d), if (isMain) "TV principale" else null) { openMenu(d) }
    }

    /** État d'un écran en quelques mots (allumé, en veille, ne répond pas…). */
    private fun deviceDetail(d: Device): String {
        val st = status[d.id]
        return when {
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

    /** Ouvrir une TV : ses règles et son temps (ou l'installation de l'appli TV si elle n'est pas encore protégée). */
    private fun openKids(d: Device) {
        AuroraNav.setPrimary(this, d)
        AuroraNav.open(this, AuroraNav.Tab.KIDS)
    }

    /**
     * Ajouter un écran : les deux cas courants en premier (la TV, trouvée seule sur le Wi-Fi ; l'appareil d'un enfant),
     * les autres façons rangées dessous, en plus petit.
     */
    private fun showAddMenu() {
        val sheet = TileSheet(this)
        sheet.show(TileSheet.Page("➕", "Ajouter un écran", "Choisissez ce que vous voulez ajouter") { sh, col ->
            sh.sections(col, TileSheet.Section(null, listOf(
                TileSheet.Tile("📺", "Une TV ou une box", "Android TV, Google TV, Freebox Player POP… trouvée sur le Wi-Fi", TileSheet.MINT) { sheet.dismiss(); scan() },
                TileSheet.Tile("📱", "Le téléphone ou la tablette d'un enfant", "Avec l'appli Contrat parental Enfant : son contrat s'y applique", TileSheet.SKY) {
                    sheet.dismiss(); addChild()
                }), 1, grid = false))
            val other = mutableListOf(
                TileSheet.Tile("✍️", "Ma TV n'est pas trouvée", "Saisir l'adresse de la TV ou de la box Android", TileSheet.INDIGO) {
                    sheet.dismiss(); editDevice(null, Device(name = "", type = DeviceType.ANDROID_TV))
                })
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
    private var scanDialog: android.app.Dialog? = null

    @Suppress("DEPRECATION")
    private fun scan() {
        val progress = searching()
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
            val fresh = found.filter { it.host !in known && it.type == DeviceType.ANDROID_TV }
            if (fresh.isEmpty()) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Aucune nouvelle TV trouvée")
                    .setMessage("Vérifiez que :\n\n• la TV est allumée (pas en veille profonde) ;\n• ce téléphone est sur le même Wi-Fi que la TV (pas en 4G, pas sur un Wi-Fi invité).\n\nPuis réessayez.")
                    .setPositiveButton("Réessayer") { _, _ -> scan() }
                    .setNeutralButton(R.string.manual) { _, _ -> editDevice(null, Device(name = "", type = DeviceType.ANDROID_TV)) }
                    .setNegativeButton("Fermer", null).show()
                return@launch
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Appareils trouvés")
                .setItems(fresh.map { "${it.name}\n${it.type.label.substringBefore(" (")}" }.toTypedArray()) { _, i ->
                    val f: Found = fresh[i]
                    editDevice(null, Device(name = f.name.substringBefore(" –").substringBefore(" ("), type = f.type, host = f.host))
                }.setNegativeButton("Fermer", null).show()
        }
    }

    /**
     * Recherche sur le Wi-Fi (recette « Verre ») : une fenêtre de verre avec des ondes qui partent du centre,
     * le temps que la recherche se fasse (≈ 10 s).
     */
    private fun searching(): android.app.Dialog {
        val dlg = android.app.Dialog(this, android.R.style.Theme_Translucent_NoTitleBar)
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(0xB3070B14.toInt()) }
        val win = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
            background = android.graphics.drawable.GradientDrawable().apply { setColor(col(R.color.bg_dialog)); cornerRadius = dp(32).toFloat(); setStroke(dp(1), col(R.color.stroke)) }
            setPadding(dp(24), dp(28), dp(24), dp(28))
        }
        val waves = android.widget.FrameLayout(this)
        val sets = mutableListOf<android.animation.AnimatorSet>()
        repeat(3) { i ->
            val ring = View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setStroke(dp(2), col(R.color.accent)) }
            }
            waves.addView(ring, android.widget.FrameLayout.LayoutParams(dp(70), dp(70), android.view.Gravity.CENTER))
            val set = android.animation.AnimatorSet().apply {
                playTogether(
                    android.animation.ObjectAnimator.ofFloat(ring, "scaleX", 0.4f, 1.7f).apply { repeatCount = android.animation.ValueAnimator.INFINITE },
                    android.animation.ObjectAnimator.ofFloat(ring, "scaleY", 0.4f, 1.7f).apply { repeatCount = android.animation.ValueAnimator.INFINITE },
                    android.animation.ObjectAnimator.ofFloat(ring, "alpha", 0.8f, 0f).apply { repeatCount = android.animation.ValueAnimator.INFINITE })
                duration = 2100; startDelay = i * 700L; interpolator = android.view.animation.DecelerateInterpolator()
            }
            set.start(); sets += set
        }
        dlg.setOnDismissListener { sets.forEach { it.cancel() } }
        waves.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.gl_tv); imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, android.widget.FrameLayout.LayoutParams(dp(30), dp(30), android.view.Gravity.CENTER))
        win.addView(waves, LinearLayout.LayoutParams(dp(150), dp(150)))
        win.addView(Ui.title(this, "Recherche sur le Wi-Fi", 20f).apply { gravity = android.view.Gravity.CENTER }, Ui.lp(this, 8))
        win.addView(Ui.text(this, "Les TV et les box allumées apparaissent dans une dizaine de secondes.", 14f, muted = true).apply { gravity = android.view.Gravity.CENTER }, Ui.lp(this, 6))
        root.addView(win, android.widget.FrameLayout.LayoutParams(-1, -2, android.view.Gravity.CENTER).apply { setMargins(dp(28), 0, dp(28), 0) })
        dlg.setContentView(root)
        dlg.setCancelable(false)
        dlg.show()
        return dlg
    }

    /** Un écran : ce qu'on peut faire avec, en tuiles. */
    private fun showDeviceMenu(d: Device) {
        val sheet = TileSheet(this)
        val tiles = mutableListOf(
            TileSheet.Tile("🛡️", "Enfants", "Règles et temps de TV", TileSheet.INDIGO) { sheet.dismiss(); openKids(d) })
        if (!d.isChildDevice && d.id != AuroraNav.primary(this)?.id) tiles += TileSheet.Tile("⭐", "En faire la TV principale", "Celle affichée en grand sur l'accueil", TileSheet.AMBER) {
            sheet.dismiss(); AuroraNav.setPrimary(this, d); Ui.toast(this, "${d.name} est la TV principale"); refresh()
        }
        tiles += TileSheet.Tile("✏️", "Modifier", "Nom, adresse", TileSheet.AMBER) { sheet.dismiss(); Ui.requirePin(this, "Modifier « ${d.name} » ?") { editDevice(d, null) } }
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
        val d = existing ?: preset ?: Device(name = "", type = DeviceType.ANDROID_TV)
        // L'appareil d'un enfant ne s'ajoute pas à la main : l'appli le trouve sur le Wi-Fi (« Téléphone ou tablette d'un enfant »)
        // Contrôle parental pur : seules les TV et box Android reçoivent l'appli TV (les autres marques ne servaient qu'à la télécommande)
        val types = listOf(DeviceType.ANDROID_TV)
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }

        fun label(t: String) = TextView(this).apply { text = t; textSize = 12f; alpha = 0.7f; setPadding(0, dp(10), 0, 0) }
        fun field(hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) =
            EditText(this).apply { this.hint = hint; setText(value); inputType = type; setSingleLine() }

        val typeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, types.map { it.label })
            setSelection(types.indexOf(d.type).coerceAtLeast(0))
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
                store.save(d)
                refresh()
                if (existing == null) openKids(d)
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun helpFor(t: DeviceType) = when (t) {
        DeviceType.IR -> "Fonctionne sans réseau si le téléphone possède un émetteur IR (Xiaomi, Redmi, POCO, Huawei, Honor…). « Toutes marques » envoie le code Samsung, LG, Sony, Philips et Toshiba."
        DeviceType.SAMSUNG -> "Au premier envoi, la TV affiche une demande d'autorisation : choisissez « Autoriser »."
        DeviceType.LG -> "Activez « LG Connect Apps » / « Allumer via Wi-Fi » dans Réglages > Réseau. Acceptez la demande affichée sur la TV."
        DeviceType.ANDROID_TV -> "L'appli TV s'installe ensuite sur cette TV pour y appliquer le contrat. Fonctionne avec Freebox Player POP, Sony, Philips, TCL, Hisense, Xiaomi, Shield, Chromecast Google TV et box Android TV."
        DeviceType.ROKU -> "Aucun réglage nécessaire. Le contrôle réseau doit être autorisé (Réglages > Système > Contrôle par applis mobiles)."
        DeviceType.SONY -> "Bravia non Android : activez Contrôle IP > Clé pré-partagée. Les Bravia Android/Google TV : préférez le type « Android TV »."
        DeviceType.PHILIPS -> "TV Philips non Android (JointSpace). Les Philips Android TV : choisissez « Android TV »."
        DeviceType.PANASONIC -> "Activez « Contrôle TV par appareil réseau » dans Réglages réseau > Paramètres TV Remote App."
        DeviceType.VESTEL -> "Smart TV non Android fabriquées par Vestel (Edenwood d'Électro Dépôt, Toshiba, Telefunken, Hitachi, JVC…). Rien à relier : un test « Volume + » trouve la bonne façon de lui parler. La TV doit être connectée au même Wi-Fi."
        DeviceType.FREEBOX -> "Le code à 8 chiffres sera demandé (Réglages > Système > Informations Freebox Player et Server). Laisser l'IP vide pour hd1.freebox.fr."
        DeviceType.KODI -> "Kodi : Paramètres > Services > Contrôle > « Autoriser le contrôle à distance via HTTP »."
        DeviceType.ENFANT -> "Ajoutez-le avec « Téléphone ou tablette d'un enfant » : l'appli le trouve toute seule sur le Wi-Fi."
    }

}
