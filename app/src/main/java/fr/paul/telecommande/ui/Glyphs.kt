package fr.paul.telecommande.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import fr.paul.telecommande.R

/**
 * Icônes de l'appli (2.7.2) : les emoji des listes, tuiles et volets sont dessinés avec un vrai jeu d'icônes
 * (Material Symbols arrondis, Google, licence Apache 2.0), d'un seul trait, teintées dans la couleur de leur pastille.
 * Le code garde ses emoji comme « noms » d'icônes : un emoji sans icône (l'avatar d'un enfant 🦖) reste un emoji.
 */
object Glyphs {
    private val MAP: Map<String, Int> = mapOf(
        // Écrans
        "📺" to R.drawable.gl_tv, "📱" to R.drawable.gl_mobile, "📲" to R.drawable.gl_mobile_arrow_down,
        "🎮" to R.drawable.gl_settings_remote, "🔴" to R.drawable.gl_sensors, "📡" to R.drawable.gl_wifi_find,
        "🏠" to R.drawable.gl_home, "🖱️" to R.drawable.gl_mouse, "🔵" to R.drawable.gl_bluetooth, "⌨️" to R.drawable.gl_keyboard,
        "🔢" to R.drawable.gl_dialpad, "🎙️" to R.drawable.gl_mic, "📶" to R.drawable.gl_wifi, "👆" to R.drawable.gl_touch_app,
        // Actions
        "➕" to R.drawable.gl_add, "✏️" to R.drawable.gl_edit, "✍️" to R.drawable.gl_edit_note, "📝" to R.drawable.gl_edit_note,
        "🗑️" to R.drawable.gl_delete, "🔁" to R.drawable.gl_link, "🔗" to R.drawable.gl_link, "⛓️" to R.drawable.gl_link_off,
        "🔄" to R.drawable.gl_sync, "⬇️" to R.drawable.gl_download, "⬆️" to R.drawable.gl_upload, "📤" to R.drawable.gl_share,
        "↩️" to R.drawable.gl_undo, "↩" to R.drawable.gl_undo, "🧪" to R.drawable.gl_science, "🧹" to R.drawable.gl_cleaning_services,
        // Enfants et règles
        "🛡️" to R.drawable.gl_shield, "📜" to R.drawable.gl_contract, "⏱️" to R.drawable.gl_timer, "⭐" to R.drawable.gl_star,
        "✨" to R.drawable.gl_stars, "📅" to R.drawable.gl_calendar_month, "🕗" to R.drawable.gl_schedule, "🕘" to R.drawable.gl_schedule,
        "🕒" to R.drawable.gl_schedule, "🌙" to R.drawable.gl_bedtime, "💤" to R.drawable.gl_bedtime, "🌅" to R.drawable.gl_wb_twilight,
        "⏳" to R.drawable.gl_hourglass_top, "⌛" to R.drawable.gl_hourglass_bottom, "🙋" to R.drawable.gl_front_hand,
        "👀" to R.drawable.gl_visibility, "🙈" to R.drawable.gl_visibility_off, "🚫" to R.drawable.gl_block, "⛔" to R.drawable.gl_do_not_disturb_on,
        "✅" to R.drawable.gl_check_circle, "⚠️" to R.drawable.gl_warning, "💡" to R.drawable.gl_lightbulb, "📋" to R.drawable.gl_checklist,
        "🧭" to R.drawable.gl_explore, "🎂" to R.drawable.gl_cake, "👤" to R.drawable.gl_person, "📊" to R.drawable.gl_bar_chart,
        "🎬" to R.drawable.gl_movie, "🎉" to R.drawable.gl_celebration, "👪" to R.drawable.gl_family_restroom, "🤝" to R.drawable.gl_handshake,
        // L'appli
        "🔒" to R.drawable.gl_lock, "🔑" to R.drawable.gl_key, "🩺" to R.drawable.gl_monitor_heart, "❓" to R.drawable.gl_help,
        "❔" to R.drawable.gl_help, "💬" to R.drawable.gl_chat_bubble, "📣" to R.drawable.gl_campaign, "🛠️" to R.drawable.gl_build,
        "⚙️" to R.drawable.gl_settings, "⚡" to R.drawable.gl_bolt, "🧩" to R.drawable.gl_extension, "🎨" to R.drawable.gl_palette,
        "⏻" to R.drawable.gl_power_settings_new, "⏯️" to R.drawable.gl_play_pause, "⏯" to R.drawable.gl_play_pause,
        "⏪" to R.drawable.gl_fast_rewind, "⏩" to R.drawable.gl_fast_forward, "⏹" to R.drawable.gl_stop, "⏮️" to R.drawable.gl_skip_previous,
        "🤖" to R.drawable.gl_smart_toy, "📄" to R.drawable.gl_description, "🌐" to R.drawable.gl_language, "🗣️" to R.drawable.gl_record_voice_over,
        "📦" to R.drawable.gl_inventory_2, "🍽️" to R.drawable.gl_restaurant, "📚" to R.drawable.gl_menu_book, "🚗" to R.drawable.gl_directions_car,
        "ℹ️" to R.drawable.gl_info, "🖥️" to R.drawable.gl_devices
    ).mapKeys { norm(it.key) }

    /** Sans le sélecteur de variante (U+FE0F) : « ✏️ » et « ✏ » désignent la même icône. */
    private fun norm(s: String) = s.replace("️", "").trim()

    /** L'icône qui remplace cet emoji, ou null (on garde alors l'emoji, comme l'avatar d'un enfant). */
    fun of(emoji: String?): Int? = emoji?.let { MAP[norm(it)] }

    /**
     * Couleur du trait d'après la teinte douce de la pastille : on garde la même famille de couleur,
     * en plus soutenu (thème clair) ou plus lumineux (thème sombre), pour un contraste net.
     */
    fun inkFor(c: Context, tint: Int): Int {
        val night = (c.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val hsv = FloatArray(3)
        Color.colorToHSV(tint or 0xFF000000.toInt(), hsv)
        if (hsv[1] < 0.06f) return Ui.color(c, R.color.ink)   // gris : trait couleur d'encre
        val best = PALETTE.minByOrNull { p -> val d = Math.abs(p.hue - hsv[0]); minOf(d, 360f - d) }!!
        return if (night) best.dark else best.light
    }

    private class Hue(val hue: Float, val light: Int, val dark: Int)
    private val PALETTE = listOf(
        Hue(243f, 0xFF4F46E5.toInt(), 0xFFA5A1FF.toInt()),   // indigo
        Hue(275f, 0xFF9333EA.toInt(), 0xFFC89BFF.toInt()),   // violet
        Hue(217f, 0xFF2563EB.toInt(), 0xFF7DB3FF.toInt()),   // ciel
        Hue(168f, 0xFF0B8783.toInt(), 0xFF34F5C5.toInt()),   // menthe / sarcelle
        Hue(38f, 0xFFB45309.toInt(), 0xFFFFB020.toInt()),    // ambre
        Hue(348f, 0xFFE11D48.toInt(), 0xFFFF8A9A.toInt())    // rose
    )

    /** L'icône seule, teintée. */
    fun icon(c: Context, res: Int, color: Int): Drawable? =
        ContextCompat.getDrawable(c, res)?.mutate()?.apply { setTint(color) }

    /**
     * Pastille arrondie de couleur [bg] avec l'icône de [emoji] au centre (null si l'emoji n'a pas d'icône).
     * [ink] : couleur du trait (par défaut, d'après [bg]). [scale] : taille de l'icône par rapport à la pastille.
     */
    fun badge(c: Context, emoji: String?, bg: Int, radiusDp: Int, ink: Int = inkFor(c, bg), scale: Float = 0.6f): Drawable? {
        val res = of(emoji) ?: return null
        val ic = icon(c, res, ink) ?: return null
        return Badge(bg, Ui.dp(c, radiusDp).toFloat(), ic, scale)
    }

    /** Fond arrondi + icône centrée, à la taille de la vue (quelle que soit sa taille). */
    private class Badge(bg: Int, private val radius: Float, private val icon: Drawable, private val scale: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg }
        private val rect = RectF()
        override fun draw(canvas: Canvas) {
            val b = bounds
            if (Color.alpha(paint.color) > 0) { rect.set(b); canvas.drawRoundRect(rect, radius, radius, paint) }
            val s = (minOf(b.width(), b.height()) * scale).toInt()
            val l = b.centerX() - s / 2; val t = b.centerY() - s / 2
            icon.setBounds(l, t, l + s, t + s)
            icon.draw(canvas)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha; icon.alpha = alpha }
        override fun setColorFilter(cf: ColorFilter?) { icon.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
