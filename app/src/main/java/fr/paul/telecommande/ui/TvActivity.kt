package fr.paul.telecommande.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import fr.paul.telecommande.R
import fr.paul.telecommande.core.BoxClient
import fr.paul.telecommande.core.Device
import fr.paul.telecommande.core.DeviceStore
import fr.paul.telecommande.core.ParentalStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Recette « Verre » : la TV au premier plan. La fenêtre de la TV avance depuis la pile de l'accueil et remplit l'écran
 * (les autres écrans restent en retrait derrière) : ce qui passe, qui regarde (à changer d'un geste), son temps restant,
 * et les gestes du moment (+15 min, message, récompense, contrat).
 */
class TvActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_ID = "id"
        fun open(c: Context, d: Device) = c.startActivity(Intent(c, TvActivity::class.java).putExtra(EXTRA_ID, d.id))
    }

    private lateinit var device: Device
    private lateinit var win: LinearLayout
    private var status: JSONObject? = null
    private var loaded = false

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.systemBars(this)
        device = intent.getStringExtra(EXTRA_ID)?.let { DeviceStore(this).get(it) } ?: run { finish(); return }
        val root = FrameLayout(this).apply { setBackgroundResource(R.drawable.bg_screen) }
        // Les autres écrans, en retrait derrière la fenêtre de la TV
        fun ghost(side: Int, top: Int, alpha: Float) = View(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(26).toFloat(); setColor(0x1FFFFFFF); setStroke(dp(1), 0x33FFFFFF) }
            this.alpha = alpha
        }.also { root.addView(it, FrameLayout.LayoutParams(-1, dp(70)).apply { setMargins(dp(side), dp(top), dp(side), 0) }) }
        ghost(44, 52, 0.55f); ghost(30, 68, 0.8f)
        win = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_hero)
            elevation = dp(18).toFloat()
            setPadding(dp(16), dp(16), dp(16), dp(20))
        }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipToPadding = false; addView(win) }
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(14), dp(88), dp(14), dp(16)) })
        setContentView(root)
        render()
        // Arrivée : la fenêtre avance depuis la pile
        if (Motion.enabled(this)) {
            scroll.translationY = dp(70).toFloat(); scroll.scaleX = 0.92f; scroll.scaleY = 0.92f; scroll.alpha = 0.6f
            scroll.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(480)
                .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0.9f, 0.3f, 1.08f)).start()
        }
    }

    override fun onResume() {
        super.onResume()
        // État de la TV toutes les 10 s tant que l'écran est ouvert
        lifecycleScope.launch {
            while (isActive) {
                status = runCatching { BoxClient.of(this@TvActivity, device).call("status") }.getOrNull()
                loaded = true
                render()
                delay(10_000)
            }
        }
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(R.anim.tab_in, R.anim.tab_out)
    }

    private fun render() {
        win.removeAllViews()
        val st = status
        val on = st?.optBoolean("interactive") == true

        // En-tête : retour à la pile, nom, état
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.gl_chevron_right); rotation = -90f
            imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x26FFFFFF) }
            contentDescription = "Revenir à la pile des écrans"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) })
        head.addView(Ui.title(this, device.name, 20f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
        val (pill, pillColor) = when {
            !device.hasBoxApp -> "Pas protégée" to 0x40FFB547
            !loaded -> "Connexion…" to 0x26FFFFFF
            st == null -> "Ne répond pas" to 0x40FF7B7B
            else -> "Protégée" to 0x4734D399
        }
        head.addView(TextView(this).apply {
            text = pill; textSize = 12f; typeface = Ui.medium; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(pillColor) }
            setPadding(dp(10), dp(4), dp(10), dp(4))
        })
        win.addView(head)

        // L'écran de la TV : ce qui passe
        val media = st?.optJSONObject("media")
        val title = when {
            !device.hasBoxApp -> "Pas encore protégée"
            st == null -> if (loaded) "TV éteinte ou hors Wi-Fi" else "Connexion à la TV…"
            !on -> "TV en veille"
            media != null && media.optString("title").isNotBlank() -> media.optString("title")
            else -> st.optString("label").ifBlank { "Accueil" }
        }
        val sub = when {
            st == null || !on -> ""
            media != null -> listOf(st.optString("label"), media.optString("subtitle")).filter { it.isNotBlank() }.joinToString(" · ")
            else -> ""
        }
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.BOTTOM
            background = tvScreen(on)
            setPadding(dp(14), dp(14), dp(14), dp(12))
            if (sub.isNotBlank()) addView(TextView(this@TvActivity).apply { text = sub; textSize = 12.5f; setTextColor(0xFFC7D2E6.toInt()); maxLines = 1 })
            addView(TextView(this@TvActivity).apply {
                text = title; textSize = 19f; typeface = Ui.bold; setTextColor(Color.WHITE); maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        win.addView(screen, LinearLayout.LayoutParams(-1, dp(150)).apply { topMargin = dp(14) })

        if (!device.hasBoxApp) {
            win.addView(Ui.text(this, "Installez l'appli TV pour y appliquer le contrat parental.", 14f, muted = true), Ui.lp(this, 16))
            win.addView(Ui.button(this, "Protéger cette TV", primary = true) { openRules() }, Ui.lp(this, 14))
            return
        }

        // Qui regarde ? (changer de profil demande le code parent)
        val rules = ParentalStore(this).boxRules(device.id)
        val who = st?.optJSONObject("profile")
        win.addView(Ui.text(this, "Qui regarde ?", 13f, muted = true), Ui.lp(this, 16))
        val chips = LinearLayout(this)
        rules.profiles.take(4).forEach { p ->
            val sel = who?.optString("id") == p.id
            chips.addView(TextView(this).apply {
                text = "${p.emoji} ${p.name}"; textSize = 14f; maxLines = 1; gravity = Gravity.CENTER
                typeface = if (sel) Ui.bold else Ui.medium
                setTextColor(if (sel) Ui.color(this@TvActivity, R.color.on_primary) else Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    if (sel) setColor(Color.WHITE) else { setColor(0x14FFFFFF); setStroke(dp(1), 0x40FFFFFF) }
                }
                setPadding(dp(14), 0, dp(14), 0)
                contentDescription = p.name + if (sel) ", regarde en ce moment" else ""
                isClickable = true; isFocusable = true
                setOnClickListener { if (!sel) BoxActions.pickProfile(this@TvActivity, device, listOf(p)) { refreshSoon() } }
            }, LinearLayout.LayoutParams(-2, dp(40)).apply { marginEnd = dp(8) })
        }
        if (rules.profiles.isEmpty()) chips.addView(Ui.text(this, "Aucun enfant : ajoutez-le dans l'onglet Enfants.", 13f, muted = true))
        win.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, Ui.lp(this, 8))

        // Son temps restant, toutes ses télés et tablettes comprises
        val u = who?.let { st?.optJSONObject("profileUsage")?.optJSONObject(it.optString("id")) }
        val left = u?.takeIf { it.has("left") }?.optLong("left")?.takeIf { it >= 0 }
        val used = u?.optLong("ms") ?: 0L
        val row = LinearLayout(this).apply { gravity = Gravity.BOTTOM }
        row.addView(TextView(this).apply {
            text = when { who == null -> "—"; left == null -> "Sans limite"; left <= 0 -> "Temps fini"; else -> "${left / 60_000} min" }
            textSize = if (left != null && left > 0) 36f else 24f; typeface = Ui.bold; setTextColor(Color.WHITE); letterSpacing = -0.03f
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(Ui.text(this, who?.let { "pour ${it.optString("name")}" } ?: "personne de choisi", 13f, muted = true))
        win.addView(row, Ui.lp(this, 16))
        if (left != null && left + used > 0) win.addView(Ui.progress(this, left.toFloat() / (left + used), left <= 0), LinearLayout.LayoutParams(-1, dp(10)).apply { topMargin = dp(10) })

        // Les gestes du moment : quatre gros boutons de verre
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun pair(a: View, b: View) = LinearLayout(this).apply {
            addView(a, LinearLayout.LayoutParams(0, dp(62), 1f).apply { marginEnd = dp(5) })
            addView(b, LinearLayout.LayoutParams(0, dp(62), 1f).apply { marginStart = dp(5) })
        }
        grid.addView(pair(action("+15", "Plus de temps") { bonus(15) }, action("✉️", "Message") { BoxActions.message(this, device) }))
        grid.addView(pair(action("🎉", "Récompense") { BoxActions.reward(this, device) }, action("📜", "Contrat") { openRules() }),
            Ui.lp(this, 10))
        win.addView(grid, Ui.lp(this, 18))
        st?.optLong("todayTotal")?.takeIf { it > 0 }?.let {
            win.addView(Ui.text(this, "Aujourd'hui sur cette TV : " + fr.paul.telecommande.core.Usage.format(it), 13f, muted = true), Ui.lp(this, 14))
        }
    }

    /** Bouton de verre : grand libellé (ou icône) à gauche, texte à droite. */
    private fun action(mark: String, label: String, go: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33FFFFFF),
            GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0x1FFFFFFF) }, null)
        setPadding(dp(14), 0, dp(10), 0)
        val glyph = Glyphs.of(mark)
        if (glyph != null) addView(android.widget.ImageView(this@TvActivity).apply {
            setImageResource(glyph); imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) })
        else addView(TextView(this@TvActivity).apply { text = mark; textSize = 16f; typeface = Ui.bold; setTextColor(Ui.color(this@TvActivity, R.color.kid_a)) },
            LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) })
        addView(TextView(this@TvActivity).apply { text = label; textSize = 14.5f; typeface = Ui.medium; setTextColor(Color.WHITE); maxLines = 1 })
        contentDescription = label
        isClickable = true; isFocusable = true
        setOnClickListener { go() }
        Motion.pressable(this, 0.95f)
    }

    private fun bonus(minutes: Int) {
        Ui.requirePin(this, "Code parent pour ajouter du temps.") {
            lifecycleScope.launch {
                runCatching { BoxClient.of(this@TvActivity, device).call("bonus", JSONObject().put("pkg", "*").put("minutes", minutes)) }
                    .onSuccess { Ui.toast(this@TvActivity, "+$minutes min accordées") }
                    .onFailure { Ui.toast(this@TvActivity, "La TV ne répond pas : réessayez dans un instant") }
                refreshSoon()
            }
        }
    }

    private fun refreshSoon() {
        lifecycleScope.launch {
            delay(800)
            status = runCatching { BoxClient.of(this@TvActivity, device).call("status") }.getOrNull() ?: status
            render()
        }
    }

    /** Règles, contrat et activité de cette TV (onglet Enfants), ou l'installation de l'appli TV. */
    private fun openRules() {
        AuroraNav.setPrimary(this, device)
        AuroraNav.open(this, AuroraNav.Tab.KIDS)
    }

    private fun tvScreen(on: Boolean): android.graphics.drawable.Drawable {
        val r = dp(22).toFloat()
        val base = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xFF141019.toInt(), 0xFF22172E.toInt(), if (on) 0xFF4A1E36.toInt() else 0xFF151A26.toInt())).apply { cornerRadius = r; setStroke(dp(1), 0x29FFFFFF) }
        if (!on) return base
        val glow = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT; gradientRadius = dp(160).toFloat()
            setGradientCenter(0.8f, 0.2f); colors = intArrayOf(0x66FF5A6E, 0x00FF5A6E); cornerRadius = r
        }
        return android.graphics.drawable.LayerDrawable(arrayOf(base, glow))
    }
}
