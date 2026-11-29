package fr.paul.telecommande.ui

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import fr.paul.telecommande.R

/**
 * Visite guidée (2.7.2) : cinq écrans courts qui expliquent l'appli à quelqu'un qui ne l'a jamais vue,
 * le contrat parental d'abord, la télécommande ensuite. Chaque écran a son petit schéma (qui fait quoi).
 * À la première ouverture (et depuis Réglages ou l'Aide). Toujours « Passer » possible.
 */
object Tour {
    private const val PREFS = "ui"
    /** Nouvelle visite : montrée une fois à tous, même à ceux qui avaient vu l'ancienne. */
    private const val KEY = "tour_2_7_seen"

    /** [icons] : le schéma de l'écran ; [arrow] : une flèche après la première icône (« le téléphone règle → la TV applique »). */
    private class Step(val icons: List<Int>, val title: String, val text: String, val arrow: Boolean = false)

    private val STEPS = listOf(
        Step(listOf(R.drawable.gl_shield, R.drawable.gl_settings_remote), "Bienvenue",
            "Deux applis en une : des règles d'écran claires pour vos enfants, et la télécommande de votre TV dans votre poche."),
        Step(listOf(R.drawable.gl_mobile, R.drawable.gl_tv, R.drawable.gl_tablet_android), "Vous réglez, les écrans appliquent",
            "Vous choisissez les règles ici, sur votre téléphone. La TV et la tablette des enfants les font respecter elles-mêmes, même quand votre téléphone est éteint ou loin de la maison.",
            arrow = true),
        Step(listOf(R.drawable.gl_contract), "Un contrat par enfant",
            "Un temps d'écran par jour, une heure pour éteindre le soir, des bonus si vous le souhaitez. Ce temps est partagé entre tous ses écrans : une heure, c'est une heure, TV et tablette comprises."),
        Step(listOf(R.drawable.gl_front_hand, R.drawable.gl_check_circle), "Il demande, vous répondez",
            "Quand le temps est fini, l'enfant peut demander du temps en plus depuis sa TV ou sa tablette. Vous recevez une notification : oui ou non, d'un geste."),
        Step(listOf(R.drawable.gl_settings_remote), "La télécommande",
            "Le bouton sombre, au milieu en bas, ouvre la télécommande. Glissez pour vous déplacer sur la TV, touchez pour valider. Pour revenir à l'appli : la flèche en haut à gauche."),
        Step(listOf(R.drawable.gl_key, R.drawable.gl_lock), "Le code parent protège tout",
            "Sans lui, un enfant ne peut ni changer les règles ni se donner du temps. Pas de compte, pas de serveur : tout reste chez vous, sur votre Wi-Fi.")
    )

    fun show(a: Activity, force: Boolean = false) {
        val prefs = a.getSharedPreferences(PREFS, Activity.MODE_PRIVATE)
        if (!force && prefs.getBoolean(KEY, false)) return
        if (a.isFinishing) return
        prefs.edit().putBoolean(KEY, true).apply()

        val c = a
        val dialog = Dialog(c, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        var index = 0

        val rootView = FrameLayout(c).apply { background = Premium.heroBackground(c) }
        val col = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Ui.dp(c, 28), Ui.dp(c, 44), Ui.dp(c, 28), Ui.dp(c, 28))
        }
        rootView.addView(col, FrameLayout.LayoutParams(-1, -1))

        val skip = TextView(c).apply {
            text = "Passer"; textSize = 15f; typeface = Ui.medium; setTextColor(Ui.color(c, R.color.hero_soft))
            setPadding(Ui.dp(c, 12), Ui.dp(c, 12), Ui.dp(c, 12), Ui.dp(c, 12))
            isClickable = true; isFocusable = true; setOnClickListener { dialog.dismiss() }
        }
        col.addView(skip, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })

        val stage = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        col.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))
        val schema = LinearLayout(c).apply { gravity = Gravity.CENTER }
        stage.addView(View(c), LinearLayout.LayoutParams(1, 0, 1f))
        stage.addView(schema, LinearLayout.LayoutParams(-1, Ui.dp(c, 104)))
        val count = Premium.heroText(c, "", 13f, soft = true).apply { gravity = Gravity.CENTER; letterSpacing = 0.12f; typeface = Ui.medium }
        stage.addView(count, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(c, 26) })
        val title = Premium.heroText(c, "", 28f, bold = true).apply { gravity = Gravity.CENTER }
        stage.addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(c, 8) })
        val body = Premium.heroText(c, "", 17f, soft = true).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.28f) }
        stage.addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(c, 14) })
        stage.addView(View(c), LinearLayout.LayoutParams(1, 0, 1f))

        val dots = LinearLayout(c).apply { gravity = Gravity.CENTER }
        col.addView(dots, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(c, 22) })
        lateinit var next: TextView
        val views = Views(schema, count, title, body, dots)
        next = Premium.heroButton(c, "Suivant", true) {
            if (index < STEPS.lastIndex) { index++; showStep(c, index, views, next, true) } else dialog.dismiss()
        }
        col.addView(next, LinearLayout.LayoutParams(-1, Ui.dp(c, 56)))

        showStep(c, 0, views, next, false)
        dialog.setContentView(rootView, ViewGroup.LayoutParams(-1, -1))
        dialog.setOnShowListener { Motion.pop(schema, 80) }
        dialog.show()
    }

    private class Views(val schema: LinearLayout, val count: TextView, val title: TextView, val body: TextView, val dots: LinearLayout)

    /** Une pastille nuit cerclée de menthe, avec son icône. */
    private fun badge(c: Activity, icon: Int, sizeDp: Int) = FrameLayout(c).apply {
        background = GradientDrawable().apply {
            cornerRadius = Ui.dp(c, sizeDp / 3).toFloat(); setColor(Ui.color(c, R.color.hero_bg)); setStroke(Ui.dp(c, 2), 0x6634F5C5)
        }
        addView(ImageView(c).apply {
            setImageResource(icon); imageTintList = ColorStateList.valueOf(Ui.color(c, R.color.mint))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(Ui.dp(c, sizeDp * 44 / 100), Ui.dp(c, sizeDp * 44 / 100), Gravity.CENTER))
    }

    private fun drawSchema(c: Activity, s: Step, into: LinearLayout) {
        into.removeAllViews()
        val size = when (s.icons.size) { 1 -> 104; 2 -> 88; else -> 72 }
        s.icons.forEachIndexed { k, icon ->
            if (k > 0) {
                if (s.arrow && k == 1) into.addView(ImageView(c).apply {
                    setImageResource(R.drawable.gl_arrow_forward); imageTintList = ColorStateList.valueOf(Ui.color(c, R.color.hero_soft))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(Ui.dp(c, 26), Ui.dp(c, 26)).apply { marginStart = Ui.dp(c, 10); marginEnd = Ui.dp(c, 10) })
                else into.addView(View(c), LinearLayout.LayoutParams(Ui.dp(c, 14), 1))
            }
            into.addView(badge(c, icon, size), LinearLayout.LayoutParams(Ui.dp(c, size), Ui.dp(c, size)))
        }
    }

    private fun showStep(c: Activity, i: Int, v: Views, next: TextView, animate: Boolean) {
        val s = STEPS[i]
        val apply = {
            drawSchema(c, s, v.schema)
            v.count.text = "${i + 1} SUR ${STEPS.size}"
            v.title.text = s.title; v.body.text = s.text
            next.text = if (i == STEPS.lastIndex) "C'est parti" else "Suivant"
            v.dots.removeAllViews()
            STEPS.indices.forEach { k ->
                v.dots.addView(View(c).apply {
                    background = GradientDrawable().apply { cornerRadius = 99f; setColor(if (k == i) Ui.color(c, R.color.mint) else 0x40FFFFFF) }
                }, LinearLayout.LayoutParams(Ui.dp(c, if (k == i) 22 else 8), Ui.dp(c, 8)).apply { marginStart = Ui.dp(c, 4); marginEnd = Ui.dp(c, 4) })
            }
            v.title.announceForAccessibility("${s.title}. ${s.text}")
        }
        if (!animate || !Motion.enabled(c)) { apply(); return }
        listOf<View>(v.schema, v.title, v.body).forEachIndexed { k, view ->
            view.animate().alpha(0f).translationX(-Ui.dp(c, 24).toFloat()).setDuration(140).withEndAction {
                if (k == 0) apply()
                view.translationX = Ui.dp(c, 24).toFloat()
                view.animate().alpha(1f).translationX(0f).setStartDelay(k * 50L).setDuration(260).start()
            }.start()
        }
    }
}
