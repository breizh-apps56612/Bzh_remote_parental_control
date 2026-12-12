package fr.paul.telecommande.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import fr.paul.telecommande.R
import fr.paul.telecommande.core.BoxClient
import fr.paul.telecommande.core.Device
import fr.paul.telecommande.core.DeviceStore
import fr.paul.telecommande.core.LiveMinutes
import fr.paul.telecommande.core.ParentalStore
import fr.paul.telecommande.shared.SimpleMode
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Mode simple (téléphone 2.8.2) : le mélange Apple / Android voulu par Paul.
 * En haut à gauche, la languette de la télécommande (pilule noire, point vert quand la TV est allumée) : on la tire
 * vers le bas (ou on la touche) et la télécommande descend et prend tout l'écran. Elle est fixe, hors de la liste :
 * le défilement n'est jamais gêné. Puis le grand titre, une ligne d'état (avatar, phrase, jauge), trois boutons qui
 * changent avec l'activité (un large, le geste conseillé, et deux carrés ; décision dans [SimpleMode]), et « Voir plus »
 * qui ouvre les tiroirs (Enfants, Activité, Mes écrans, En direct et alertes, L'appli), dépliables sur place.
 * Le mode avancé, c'est l'appli habituelle (MainActivity et ses onglets).
 */
class SimpleActivity : AppCompatActivity() {
    companion object {
        private const val PREFS = "ui"
        private const val KEY = "simple_mode"
        fun enabled(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
        fun setEnabled(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        fun open(c: Context) = c.startActivity(Intent(c, SimpleActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private lateinit var store: DeviceStore
    private lateinit var root: FrameLayout
    private lateinit var topBar: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var curtain: View
    /** Dernier état de chaque écran protégé (null = ne répond pas ; absent = pas encore de réponse). */
    private val status = HashMap<String, JSONObject?>()
    private var more = false
    private val open = HashSet<String>()
    private var remoteId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.systemBars(this)
        store = DeviceStore(this)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        topBar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(4)) }
        column.addView(topBar, LinearLayout.LayoutParams(-1, -2))
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(6), dp(16), dp(32)) }
        column.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        root = FrameLayout(this).apply { setBackgroundResource(R.drawable.bg_screen) }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        // Le rideau de la télécommande : il suit le doigt depuis la languette, puis la vraie télécommande prend le relais
        curtain = View(this).apply { setBackgroundResource(R.drawable.bg_remote); elevation = dp(16).toFloat(); visibility = View.INVISIBLE }
        root.addView(curtain, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        // Suivi des écrans (comme l'accueil avancé) : le direct et les demandes arrivent par le lien
        val parental = ParentalStore(this)
        if (store.all().any { it.hasBoxApp || it.isSmartBox && (it.monitorEnabled || parental.rules(it.id).enabled) })
            fr.paul.telecommande.service.AssistantService.start(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { LiveMinutes.reports.collect { render() } }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { loadStatus(); delay(30_000) } }
        }
    }

    override fun onResume() {
        super.onResume()
        render()
        PhoneUpdate.checkAndOffer(this)
    }

    override fun onStop() {
        super.onStop()
        hideCurtain()
    }

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun col(id: Int) = Ui.color(this, id)

    private suspend fun loadStatus() {
        store.all().filter { it.hasBoxApp }.map { d ->
            d to lifecycleScope.async { runCatching { BoxClient.of(this@SimpleActivity, d).call("status") }.getOrNull() }
        }.forEach { (d, job) -> status[d.id] = job.await() }
        render()
    }

    // ---------- La situation, vue par le téléphone ----------

    private fun situation(devices: List<Device>): SimpleMode.Situation {
        val screens = devices.map { d ->
            val st = status[d.id]
            val state = when {
                !d.hasBoxApp || !status.containsKey(d.id) -> SimpleMode.State.UNKNOWN
                st == null -> SimpleMode.State.OFF
                st.optBoolean("interactive") -> SimpleMode.State.ON
                else -> SimpleMode.State.STANDBY
            }
            val media = st?.optJSONObject("media")?.optString("title")?.takeIf { it.isNotBlank() }
            SimpleMode.Screen(d.id, d.name, tv = !d.isChildDevice, protected = d.hasBoxApp, canProtect = d.isSmartBox, state = state,
                showing = media ?: st?.optString("label")?.takeIf { it.isNotBlank() },
                watcher = st?.optJSONObject("profile")?.takeIf { !it.optBoolean("unlimited") }?.optString("name")?.takeIf { it.isNotBlank() })
        }
        // Les enfants : le direct d'abord (tous écrans confondus), puis ce que chaque écran allumé dit de qui le regarde
        val now = System.currentTimeMillis()
        val kids = LiveMinutes.children(this, now).map { c ->
            SimpleMode.Kid(c.id, c.name, c.leftMs, devices.firstOrNull { it.name == c.device }?.id, c.app, c.usedMs)
        }.toMutableList()
        devices.forEach { d ->
            val st = status[d.id] ?: return@forEach
            if (!st.optBoolean("interactive")) return@forEach
            val p = st.optJSONObject("profile") ?: return@forEach
            val id = p.optString("id")
            if (id.isBlank() || p.optBoolean("unlimited")) return@forEach
            val u = st.optJSONObject("profileUsage")?.optJSONObject(id)
            val left = u?.takeIf { it.has("left") }?.optLong("left")
            val i = kids.indexOfFirst { it.id == id }
            if (i >= 0) { if (kids[i].screenId == null) kids[i] = kids[i].copy(screenId = d.id, app = kids[i].app ?: st.optString("label")) }
            else kids += SimpleMode.Kid(id, p.optString("name"), left, d.id, st.optString("label").takeIf { it.isNotBlank() })
        }
        val requests = devices.flatMap { d ->
            val arr = status[d.id]?.optJSONArray("pending") ?: return@flatMap emptyList()
            (0 until arr.length()).map { i -> arr.getJSONObject(i) }.map {
                SimpleMode.Request(it.optString("id"), d.id, it.optInt("minutes", 15), it.optString("label"))
            }
        }
        return SimpleMode.Situation(screens, AuroraNav.primary(this)?.id, kids, requests)
    }

    /** Emoji de chaque enfant (règles des écrans). */
    private fun emojis(): Map<String, String> = LiveMinutes.kids(this).mapValues { it.value.second }

    // ---------- L'écran ----------

    private fun render() {
        if (isFinishing) return
        val devices = store.all()
        val v = SimpleMode.screen(situation(devices))
        renderTop(v.remote)
        body.removeAllViews()
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        body.addView(TextView(this).apply {
            text = java.text.SimpleDateFormat("EEEE d MMMM", java.util.Locale.FRANCE).format(java.util.Date()).uppercase(java.util.Locale.FRANCE)
            textSize = 12f; letterSpacing = 0.05f; setTextColor(col(R.color.muted)); typeface = Ui.medium
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10); marginStart = dp(4) })
        body.addView(TextView(this).apply {
            text = if (hour >= 18 || hour < 5) "Bonsoir" else "Bonjour"
            textSize = 34f; typeface = Ui.bold; letterSpacing = -0.025f; setTextColor(col(R.color.ink)); includeFontPadding = false
            setOnClickListener { AdminMenu.secretTap(this@SimpleActivity) }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4); marginStart = dp(4) })
        body.addView(stateCard(v), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        body.addView(wideButton(v.buttons[0], v.tone), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        val row = LinearLayout(this)
        row.addView(squareButton(v.buttons[1]), LinearLayout.LayoutParams(0, dp(118), 1f).apply { marginEnd = dp(6) })
        row.addView(squareButton(v.buttons[2]), LinearLayout.LayoutParams(0, dp(118), 1f).apply { marginStart = dp(6) })
        body.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        body.addView(moreToggle(), LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(18) })
        if (more) drawers(devices)
    }

    /** La languette (pilule) de la télécommande, en haut à gauche ; rien sans TV. */
    @SuppressLint("ClickableViewAccessibility")
    private fun renderTop(r: SimpleMode.Remote?) {
        topBar.removeAllViews()
        remoteId = r?.screenId
        if (r == null) { topBar.addView(View(this), LinearLayout.LayoutParams(1, dp(36))); return }
        val pill = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(14), 0)
            background = GradientDrawable().apply { cornerRadius = dp(99).toFloat(); setColor(col(R.color.hero)) }
            elevation = dp(4).toFloat()
            contentDescription = "Télécommande de ${r.name}" + (if (r.on) ", allumée" else "") + ". Tirer vers le bas ou toucher pour l'ouvrir"
        }
        pill.addView(View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (r.on) col(R.color.ok) else 0xFF8B8DB0.toInt()) }
        }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
        pill.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_remote); imageTintList = ColorStateList.valueOf(Color.WHITE)
        }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(6) })
        pill.addView(TextView(this).apply {
            text = r.name; textSize = 13.5f; typeface = Ui.medium; setTextColor(Color.WHITE); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END; maxWidth = dp(170)
        })
        pill.addView(View(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(0x80FFFFFF.toInt()) }
        }, LinearLayout.LayoutParams(dp(16), dp(3)).apply { marginStart = dp(10) })
        pull(pill)
        topBar.addView(pill, LinearLayout.LayoutParams(-2, dp(38)))
    }

    /**
     * Tirer la pilule vers le bas : le rideau de la télécommande suit le doigt ; lâché après un quart de l'écran
     * (ou simple toucher), la télécommande s'ouvre en plein écran. Seule la pilule réagit : la liste défile librement.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun pull(pill: View) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var startY = 0f; var dragging = false
        pill.setOnTouchListener { v, e ->
            val h = root.height.toFloat().coerceAtLeast(1f)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = e.rawY; dragging = false
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(90).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - startY
                    if (!dragging && dy > slop) { dragging = true; curtain.translationY = -h; curtain.visibility = View.VISIBLE }
                    if (dragging) curtain.translationY = (-h + dy * 1.15f).coerceIn(-h, 0f)
                }
                MotionEvent.ACTION_UP -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(200).start()
                    val dy = e.rawY - startY
                    if (!dragging || dy > h * 0.25f) openRemote() else hideCurtain(animated = true)
                }
                MotionEvent.ACTION_CANCEL -> { v.animate().scaleX(1f).scaleY(1f).setDuration(200).start(); hideCurtain(animated = true) }
            }
            true
        }
        // Lecteur d'écran : un toucher simple ouvre la télécommande
        pill.setOnClickListener { openRemote() }
    }

    private fun openRemote() {
        val id = remoteId ?: return
        val d = store.get(id) ?: return
        val h = root.height.toFloat()
        if (curtain.visibility != View.VISIBLE) { curtain.translationY = -h; curtain.visibility = View.VISIBLE }
        curtain.animate().translationY(0f).setDuration(220).setInterpolator(android.view.animation.DecelerateInterpolator()).withEndAction {
            AuroraNav.setPrimary(this, d)
            startActivity(Intent(this, RemoteActivity::class.java).putExtra(RemoteActivity.EXTRA_ID, d.id).putExtra(RemoteActivity.EXTRA_FROM_TOP, true))
            overridePendingTransition(android.R.anim.fade_in, 0)
        }.start()
    }

    private fun hideCurtain(animated: Boolean = false) {
        if (!::curtain.isInitialized) return
        val h = root.height.toFloat()
        if (animated) curtain.animate().translationY(-h).setDuration(200).withEndAction { curtain.visibility = View.INVISIBLE }.start()
        else { curtain.animate().cancel(); curtain.translationY = -h; curtain.visibility = View.INVISIBLE }
    }

    /** Ligne d'état : l'enfant (ou la TV), la phrase, la jauge du jour. */
    private fun stateCard(v: SimpleMode.View): View {
        val card = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_card); elevation = dp(1).toFloat()
            setPadding(dp(14), dp(14), dp(16), dp(14))
        }
        val alert = v.tone == SimpleMode.Tone.ALERT
        val emoji = v.kid?.let { emojis()[it.id] } ?: if (v.remote != null) "📺" else "🏠"
        card.addView(avatar(emoji, alert), LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = v.title; textSize = 17f; typeface = Ui.bold; maxLines = 2
            setTextColor(col(if (alert) R.color.danger else R.color.ink))
        })
        if (v.subtitle.isNotBlank()) texts.addView(Ui.text(this, v.subtitle, 13.5f, muted = true).apply { maxLines = 2 },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
        v.progress?.let { p ->
            texts.addView(Ui.progress(this, p, p >= 1f), LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(8) })
        }
        card.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        return card
    }

    /** Le grand bouton : le geste conseillé, plein, en indigo (en rouge quand le temps est écoulé). */
    private fun wideButton(b: SimpleMode.Button, tone: SimpleMode.Tone): View {
        // Verre : le geste conseillé en blanc plein (texte nuit), une alerte en rouge (texte blanc)
        val alert = tone == SimpleMode.Tone.ALERT
        val fill = col(if (alert) R.color.danger else R.color.primary)
        val ink = if (alert) Color.WHITE else col(R.color.on_primary)
        val bt = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x33FFFFFF),
                GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(fill) }, null)
            elevation = dp(6).toFloat()
            setPadding(dp(16), dp(16), dp(18), dp(16))
            isClickable = true; isFocusable = true
            contentDescription = "${b.title}, ${b.subtitle}"
            setOnClickListener { act(b) }
        }
        bt.addView(icon(b.emoji, (ink and 0x00FFFFFF) or 0x22000000, ink), LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(14) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply { text = b.title; textSize = 18f; typeface = Ui.bold; setTextColor(ink); maxLines = 1 })
        texts.addView(TextView(this).apply { text = b.subtitle; textSize = 13f; setTextColor((ink and 0x00FFFFFF) or 0xD9000000.toInt()); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END })
        bt.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        Motion.pressable(bt, 0.97f)
        return bt
    }

    /** Les deux carrés : icône ronde teintée en haut, titre et précision en bas (centre de contrôle). */
    private fun squareButton(b: SimpleMode.Button): View {
        val sq = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card); elevation = dp(1).toFloat()
            setPadding(dp(14), dp(14), dp(14), dp(14))
            isClickable = true; isFocusable = true
            contentDescription = "${b.title}, ${b.subtitle}"
            setOnClickListener { act(b) }
        }
        sq.addView(icon(b.emoji, col(R.color.indigo_soft), col(R.color.accent)), LinearLayout.LayoutParams(dp(38), dp(38)))
        sq.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        sq.addView(TextView(this).apply { text = b.title; textSize = 15.5f; typeface = Ui.bold; setTextColor(col(R.color.ink)); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END })
        sq.addView(Ui.text(this, b.subtitle, 12.5f, muted = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        Motion.pressable(sq, 0.95f)
        return sq
    }

    /** Icône d'un trait sur une pastille ronde. */
    private fun icon(emoji: String, bg: Int, ink: Int) = View(this).apply {
        background = Glyphs.badge(this@SimpleActivity, emoji, bg, 99, ink)
            ?: GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Rond de l'enfant (son emoji) ou de la maison (icône d'un trait). */
    private fun avatar(emoji: String, alert: Boolean): View {
        val bg = if (alert) (col(R.color.danger) and 0x00FFFFFF) or 0x26000000 else col(R.color.indigo_soft)
        val ink = col(if (alert) R.color.danger else R.color.accent)
        Glyphs.badge(this, emoji, bg, 99, ink)?.let { g -> return View(this).apply { background = g; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO } }
        return TextView(this).apply {
            text = emoji; textSize = 21f; gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    private fun moreToggle() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(10), dp(14), dp(10))
        background = Ui.rowBackground(this@SimpleActivity)
        isClickable = true; isFocusable = true
        contentDescription = if (more) "Voir moins" else "Voir plus de réglages"
        addView(TextView(this@SimpleActivity).apply {
            text = if (more) "Voir moins" else "Voir plus"
            textSize = 15f; typeface = Ui.medium; setTextColor(col(R.color.accent))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        addView(ImageView(this@SimpleActivity).apply {
            setImageResource(R.drawable.ic_chevron_down); imageTintList = ColorStateList.valueOf(col(R.color.accent))
            rotation = if (more) 180f else 0f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(4) })
        setOnClickListener { more = !more; render() }
    }

    // ---------- Les gestes ----------

    private fun device(id: String?) = id?.let { store.get(it) }

    private fun act(b: SimpleMode.Button) {
        val d = device(b.screenId)
        when (b.kind) {
            SimpleMode.Kind.ADD_TV -> startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_ADD, true)
                .putExtra(MainActivity.EXTRA_FROM_SIMPLE, true))
            SimpleMode.Kind.ADD_CHILD -> ChildDevices.add(this) { render(); lifecycleScope.launch { loadStatus() } }
            SimpleMode.Kind.HELP -> startActivity(Intent(this, HelpActivity::class.java))
            SimpleMode.Kind.ACCEPT -> if (d != null) Ui.requirePin(this, "Code parent pour accorder ce temps.") { respond(d, b, true) }
            SimpleMode.Kind.REFUSE -> if (d != null) respond(d, b, false)
            SimpleMode.Kind.BONUS -> if (d != null) Ui.requirePin(this, "Code parent pour accorder ${b.minutes} min.") { bonus(d, b.minutes) }
            SimpleMode.Kind.MESSAGE -> if (d != null) BoxActions.message(this, d)
            SimpleMode.Kind.APPS -> if (d != null) BoxActions.appsSheet(this, d)
            SimpleMode.Kind.KIDS -> dashboard(d, BoxDashboardActivity.MODE_PARENTAL, b.kid)
            SimpleMode.Kind.ACTIVITY -> dashboard(d, BoxDashboardActivity.MODE_ACTIVITY, null)
            SimpleMode.Kind.RETRY -> { status.clear(); render(); lifecycleScope.launch { loadStatus() } }
            SimpleMode.Kind.PROTECT_TV -> if (d != null) startActivity(Intent(this, InstallBoxActivity::class.java).putExtra(InstallBoxActivity.EXTRA_ID, d.id))
        }
    }

    private fun respond(d: Device, b: SimpleMode.Button, accept: Boolean) = lifecycleScope.launch {
        fr.paul.telecommande.core.BoxLink.respond(this@SimpleActivity, d, b.request ?: return@launch, accept, b.minutes)
            .onSuccess { Ui.toast(this@SimpleActivity, if (accept) "Temps accordé" else "Demande refusée") }
            .onFailure { Ui.toast(this@SimpleActivity, "${d.name} ne répond pas : réessayez dans un instant") }
        loadStatus()
    }

    private fun bonus(d: Device, minutes: Int) = lifecycleScope.launch {
        runCatching { BoxClient.of(this@SimpleActivity, d).call("bonus", JSONObject().put("pkg", "*").put("minutes", minutes)) }
            .onSuccess { Ui.toast(this@SimpleActivity, "+$minutes min accordées") }
            .onFailure { Ui.toast(this@SimpleActivity, "${d.name} ne répond pas : réessayez dans un instant") }
        loadStatus()
    }

    /** Contrat ou activité : l'écran donné, sinon celui des onglets Enfants et Activité. */
    private fun dashboard(d: Device?, mode: String, profile: String?) {
        val target = d?.takeIf { it.hasBoxApp } ?: AuroraNav.kidsDevice(this)
        if (target == null) { Ui.toast(this, "Ajoutez d'abord votre TV ou l'appareil d'un enfant"); return }
        AuroraNav.setKidsDevice(this, target)
        startActivity(Intent(this, BoxDashboardActivity::class.java).putExtra(BoxDashboardActivity.EXTRA_ID, target.id)
            .putExtra(BoxDashboardActivity.EXTRA_MODE, mode).apply { profile?.let { putExtra(BoxDashboardActivity.EXTRA_PROFILE, it) } })
    }

    // ---------- « Voir plus » : les tiroirs ----------

    private fun drawers(devices: List<Device>) {
        val ps = ParentalStore(this)
        val now = System.currentTimeMillis()
        val live = LiveMinutes.children(this, now).associateBy { it.id }

        // Enfants : un tiroir par enfant (ses règles, son temps du jour, modifier)
        val kids = LinkedHashMap<String, Pair<Device, fr.paul.telecommande.shared.Profile>>()
        devices.filter { it.hasBoxApp }.forEach { d -> ps.boxRules(d.id).profiles.filter { !it.unlimited && it.id.isNotBlank() }.forEach { kids.putIfAbsent(it.id, d to it) } }
        if (kids.isNotEmpty()) {
            body.addView(Ui.groupTitle(this, "Enfants"), Ui.lp(this, 20))
            val g = Ui.group(this)
            kids.forEach { (id, pair) ->
                val (d, p) = pair
                val all = ps.boxRules(d.id)
                val r = all.forProfile(p)
                val limit = if (all.enabled && r.enabled && r.dailyTotalMin > 0) SimpleMode.fmt(r.dailyTotalMin * 60_000L) + " / jour" else "Sans limite"
                drawer(g, "kid_$id", p.emoji, p.name, limit) { box ->
                    live[id]?.let { c -> box.addView(line("Aujourd'hui", SimpleMode.fmt(c.usedMs) + (c.leftMs?.let { " · encore " + SimpleMode.fmt(it.coerceAtLeast(0)) } ?: ""))) }
                    box.addView(line("Temps par jour", limit))
                    box.addView(line("Couvre-feu", if (all.enabled && r.enabled && r.bedtimeEnabled) hm(r.bedtimeStart) + " → " + hm(r.bedtimeEnd) else "Non"))
                    box.addView(link("Modifier son contrat") { dashboard(d, BoxDashboardActivity.MODE_PARENTAL, id) })
                }
            }
            body.addView(g, Ui.lp(this, 6))
        }

        body.addView(Ui.groupTitle(this, "Maison"), Ui.lp(this, 20))
        val g = Ui.group(this)
        if (devices.any { it.hasBoxApp }) drawer(g, "activity", "📊", "Activité", null) { box ->
            if (live.isEmpty()) box.addView(line("Aujourd'hui", "Rien de reçu pour l'instant"))
            live.values.forEach { c -> box.addView(line("${c.emoji} ${c.name}", SimpleMode.fmt(c.usedMs))) }
            box.addView(link("Journée, horaires, semaine") { dashboard(null, BoxDashboardActivity.MODE_ACTIVITY, null) })
        }
        drawer(g, "screens", "📺", "Mes écrans", devices.size.toString()) { box ->
            devices.forEach { d ->
                val st = status[d.id]
                val state = when { !d.hasBoxApp -> if (d.isChildDevice) "À relier" else "Télécommande seule"; !status.containsKey(d.id) -> "Connexion…"
                    st == null -> "Ne répond pas"; st.optBoolean("interactive") -> "Allumé"; else -> "En veille" }
                box.addView(link(d.name, state) {
                    startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_EDIT, d.id).putExtra(MainActivity.EXTRA_FROM_SIMPLE, true))
                })
            }
            box.addView(link("Ajouter un écran") {
                startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_ADD, true).putExtra(MainActivity.EXTRA_FROM_SIMPLE, true))
            })
        }
        drawer(g, "live", "📡", "En direct et alertes", if (LiveMinutes.notifEnabled(this)) "Activé" else "Désactivé") { box ->
            box.addView(Ui.switchRow(this, "📡", "Notification en direct", "Le temps de chaque enfant, mis à jour chaque minute", LiveMinutes.notifEnabled(this)) { on ->
                LiveMinutes.setNotifEnabled(this, on)
                if (on) fr.paul.telecommande.service.AssistantService.start(this)
            })
            val alerts = listOf(fr.paul.telecommande.shared.LiveSummary.Alert.SOON to "Plus que 10 minutes",
                fr.paul.telecommande.shared.LiveSummary.Alert.LIMIT to "Limite atteinte",
                fr.paul.telecommande.shared.LiveSummary.Alert.BONUS to "Bonus accordé sur un écran",
                fr.paul.telecommande.shared.LiveSummary.Alert.CURFEW to "Écran utilisé pendant le couvre-feu")
            alerts.forEach { (a, label) ->
                box.addView(Ui.switchRow(this, "⏳", label, null, LiveMinutes.alertEnabled(this, a)) { on -> LiveMinutes.setAlertEnabled(this, a, on) })
            }
        }
        drawer(g, "app", "⚙️", "L'appli", "Mode simple") { box ->
            box.addView(link(if (ps.hasPin) "Changer le code parent" else "Créer le code parent") {
                if (ps.hasPin) Ui.requirePin(this, "Code actuel, pour en choisir un nouveau.") { Ui.createPin(this) { render() } }
                else Ui.createPin(this) { render() }
            })
            box.addView(Ui.switchRow(this, "🧪", "Versions d'essai", "Les nouveautés le jour même", fr.paul.telecommande.shared.Updater.trial(this)) { on ->
                fr.paul.telecommande.shared.Updater.setTrial(this, on)
                val boxes = devices.filter { it.hasBoxApp }
                fr.paul.telecommande.core.DriverHub.scope.launch { boxes.forEach { fr.paul.telecommande.core.BoxLink.syncChannel(this@SimpleActivity, it) } }
                if (on) PhoneUpdate.checkAndOffer(this, force = true)
            })
            box.addView(link("Rechercher une mise à jour", fr.paul.telecommande.BuildConfig.VERSION_NAME) { PhoneUpdate.checkAndOffer(this, force = true) })
            box.addView(link("Comment ça marche") { startActivity(Intent(this, HelpActivity::class.java)) })
            box.addView(link("Tous les réglages") { startActivity(Intent(this, SettingsActivity::class.java)) })
            box.addView(link("Passer en mode avancé") {
                setEnabled(this, false)
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish()
            })
        }
        body.addView(g, Ui.lp(this, 6))
        body.addView(Ui.text(this, "🔒 Vos données restent chez vous : aucun compte, aucun serveur.", 12.5f, muted = true)
            .apply { val p = dp(6); setPadding(p, 0, p, 0) }, Ui.lp(this, 16))
    }

    /** Un tiroir : sa ligne (touchée, elle s'ouvre ou se ferme sur place) et son contenu en dessous. */
    private fun drawer(g: LinearLayout, key: String, emoji: String, title: String, value: String?, fill: (LinearLayout) -> Unit) {
        val isOpen = key in open
        Ui.addRow(g, Ui.row(this, emoji, title, null, value) {
            if (!open.remove(key)) open += key
            render()
        }.apply { contentDescription = "$title, " + if (isOpen) "ouvert" else "fermé" })
        if (!isOpen) return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(R.color.surface2))
            setPadding(dp(46), dp(4), dp(4), dp(8))
        }
        fill(box)
        g.addView(box, LinearLayout.LayoutParams(-1, -2))
        if (Motion.enabled(this)) { box.alpha = 0f; box.animate().alpha(1f).setDuration(220).start() }
    }

    /** Une ligne d'information dans un tiroir : libellé à gauche, valeur à droite. */
    private fun line(label: String, value: String) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(44); setPadding(dp(16), 0, dp(12), 0)
        addView(Ui.text(this@SimpleActivity, label, 14.5f), LinearLayout.LayoutParams(0, -2, 1f))
        addView(Ui.text(this@SimpleActivity, value, 14.5f, muted = true).apply { gravity = Gravity.END; maxWidth = dp(180) })
    }

    /** Une ligne qui ouvre quelque chose (chevron à droite). */
    private fun link(label: String, value: String? = null, action: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(46); setPadding(dp(16), 0, dp(12), 0)
        addView(Ui.text(this@SimpleActivity, label, 14.5f).apply { setTextColor(col(R.color.accent)) }, LinearLayout.LayoutParams(0, -2, 1f))
        if (value != null) addView(Ui.text(this@SimpleActivity, value, 13.5f, muted = true))
        addView(ImageView(this@SimpleActivity).apply {
            setImageResource(R.drawable.gl_chevron_right)
            imageTintList = ColorStateList.valueOf(col(R.color.muted))
        }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(6) })
        isClickable = true; isFocusable = true; background = Ui.rowBackground(this@SimpleActivity)
        contentDescription = listOfNotNull(label, value).joinToString(", ")
        setOnClickListener { action() }
    }

    private fun hm(m: Int) = if (m % 60 == 0) "${m / 60} h" else "${m / 60} h %02d".format(m % 60)
}
