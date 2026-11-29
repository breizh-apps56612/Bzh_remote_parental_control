package fr.paul.telecommande.enfant

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Kit visuel de l'appli enfant — le style Aurora de l'appli du parent (fond lavande, cartes blanches, titres en Sora,
 * dégradé indigo → sarcelle, boutons nuit), avec de grandes cibles tactiles. Sert aux écrans de l'appli et aux fenêtres
 * affichées par-dessus les autres applis (temps écoulé, code parent…).
 */
object EnfantUi {
    const val BG = 0xFFF3F4FA.toInt()
    const val SURFACE = 0xFFFFFFFF.toInt()
    const val SURFACE2 = 0xFFECEDF6.toInt()
    const val LINE = 0xFFE3E4F0.toInt()
    const val INK = 0xFF05061A.toInt()
    const val MUTED = 0xFF3D3F5C.toInt()
    const val ACCENT = 0xFF4F46E5.toInt()
    const val BRAND_A = 0xFF4B48E0.toInt()
    const val BRAND_B = 0xFF0B8783.toInt()
    const val INDIGO_SOFT = 0xFFEEEDFF.toInt()
    const val MINT_SOFT = 0xFFDDF5F3.toInt()
    const val AMBER_SOFT = 0xFFFFF1D6.toInt()
    const val AMBER_INK = 0xFF8A5A00.toInt()
    const val TEAL = 0xFF0B8783.toInt()
    const val OK = 0xFF14B8A6.toInt()
    const val DANGER = 0xFFD92D20.toInt()
    const val NIGHT = 0xFF05061A.toInt()
    const val NIGHT_SOFT = 0xFFC7C8EE.toInt()
    const val MINT = 0xFF34F5C5.toInt()

    /** Titres en Sora (incluse dans l'appli) ; à défaut, la police grasse du système. */
    var sora: Typeface = Typeface.DEFAULT_BOLD; private set
    var soraBold: Typeface = Typeface.DEFAULT_BOLD; private set
    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun init(c: Context) {
        runCatching { androidx.core.content.res.ResourcesCompat.getFont(c, R.font.sora_semibold) }.getOrNull()?.let { sora = it }
        runCatching { androidx.core.content.res.ResourcesCompat.getFont(c, R.font.sora_bold) }.getOrNull()?.let { soraBold = it }
    }

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()
    private fun dpf(c: Context, v: Float) = v * c.resources.displayMetrics.density

    fun round(c: Context, color: Int, radius: Int = 28) = GradientDrawable().apply { setColor(color); cornerRadius = dpf(c, radius.toFloat()) }

    fun gradient(c: Context, radius: Int = 999, angle: GradientDrawable.Orientation = GradientDrawable.Orientation.LEFT_RIGHT) =
        GradientDrawable(angle, intArrayOf(BRAND_A, BRAND_B)).apply { cornerRadius = dpf(c, radius.toFloat()) }

    /** Carte blanche à coins très arrondis. */
    fun card(c: Context, padH: Int = 20, padV: Int = 18, color: Int = SURFACE) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = round(c, color, 28)
        setPadding(dp(c, padH), dp(c, padV), dp(c, padH), dp(c, padV))
        elevation = if (color == SURFACE) dpf(c, 1f) else 0f
    }

    /** Petit intitulé en capitales espacées. */
    fun label(c: Context, t: String, color: Int = ACCENT) = TextView(c).apply {
        text = t.uppercase(); textSize = 12f; setTextColor(color); typeface = medium; letterSpacing = 0.14f
    }

    fun title(c: Context, t: String, size: Float = 28f, color: Int = INK, center: Boolean = false) = TextView(c).apply {
        text = t; textSize = size; setTextColor(color); typeface = soraBold; letterSpacing = -0.02f
        setLineSpacing(0f, 1.08f)
        if (center) gravity = Gravity.CENTER_HORIZONTAL
    }

    /** Titre d'une carte ou d'une ligne (Sora demi-gras). */
    fun heading(c: Context, t: String, size: Float = 17f, color: Int = INK) = TextView(c).apply {
        text = t; textSize = size; setTextColor(color); typeface = sora
    }

    fun body(c: Context, t: String, size: Float = 15f, color: Int = MUTED, center: Boolean = false) = TextView(c).apply {
        text = t; textSize = size; setTextColor(color); setLineSpacing(0f, 1.18f)
        if (center) gravity = Gravity.CENTER_HORIZONTAL
    }

    enum class Style { PRIMARY, NIGHT, SOFT, TEXT }

    /**
     * Bouton pilule, grand (52 dp au moins) : dégradé (action principale), nuit, doux ou simple texte.
     * Focusable : un clavier ou les touches du banc de test peuvent le déclencher (focus = liseré indigo).
     */
    fun button(c: Context, label: String, style: Style, onClick: () -> Unit) = Button(c).apply {
        text = label; textSize = 16f; isAllCaps = false; typeface = medium
        setTextColor(when (style) { Style.PRIMARY, Style.NIGHT -> Color.WHITE; Style.SOFT -> INK; Style.TEXT -> TEAL })
        fun base(): GradientDrawable = when (style) {
            Style.PRIMARY -> gradient(c)
            Style.NIGHT -> round(c, NIGHT, 999)
            Style.SOFT -> round(c, SURFACE2, 999)
            Style.TEXT -> round(c, Color.TRANSPARENT, 999)
        }
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), base().apply { setStroke(dp(c, 3), ACCENT) })
            addState(intArrayOf(-android.R.attr.state_enabled), base().apply { alpha = 120 })
            addState(intArrayOf(), base())
        }
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), states, null)
        stateListAnimator = null; elevation = 0f
        minHeight = dp(c, 52); minimumHeight = dp(c, 52)
        setPadding(dp(c, 22), dp(c, 10), dp(c, 22), dp(c, 10))
        isFocusable = true
        setOnClickListener { onClick() }
    }

    fun spacer(c: Context, h: Int) = View(c).apply { layoutParams = LinearLayout.LayoutParams(1, dp(c, h)) }

    /** Pastille carrée arrondie avec une icône (emoji) : en-tête des fenêtres. */
    fun badge(c: Context, icon: String, sizeDp: Int = 88, gradientBg: Boolean = true) = TextView(c).apply {
        text = icon; gravity = Gravity.CENTER; textSize = sizeDp * 0.4f
        background = if (gradientBg) gradient(c, 30, GradientDrawable.Orientation.TL_BR) else round(c, INDIGO_SOFT, 30)
        layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
    }

    /** Anneau du temps restant aujourd'hui (dégradé indigo → sarcelle), le texte au centre. */
    class Ring(c: Context) : View(c) {
        private val d = c.resources.displayMetrics.density
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 12 * d; color = 0xFFE6E7F3.toInt() }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 12 * d; strokeCap = Paint.Cap.ROUND }
        private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; textAlign = Paint.Align.CENTER; textSize = 26 * d; typeface = soraBold }
        private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MUTED; textAlign = Paint.Align.CENTER; textSize = 12.5f * d }
        private val box = RectF()
        /** Part du temps qui reste (0..1), texte principal, texte du dessous. */
        var fraction = 1f; set(v) { field = v.coerceIn(0f, 1f); invalidate() }
        var main = ""; set(v) { field = v; invalidate() }
        var sub = ""; set(v) { field = v; invalidate() }

        override fun onDraw(canvas: Canvas) {
            val s = minOf(width, height).toFloat(); val pad = 8 * d
            box.set((width - s) / 2 + pad, (height - s) / 2 + pad, (width + s) / 2 - pad, (height + s) / 2 - pad)
            canvas.drawArc(box, 0f, 360f, false, track)
            arc.shader = LinearGradient(box.left, box.top, box.right, box.bottom, BRAND_A, BRAND_B, Shader.TileMode.CLAMP)
            if (fraction > 0f) canvas.drawArc(box, -90f, 360f * fraction, false, arc)
            canvas.drawText(main, width / 2f, height / 2f + 4 * d, big)
            canvas.drawText(sub, width / 2f, height / 2f + 24 * d, small)
        }
    }
}
