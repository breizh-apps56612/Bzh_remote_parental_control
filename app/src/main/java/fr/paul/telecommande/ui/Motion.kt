package fr.paul.telecommande.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Animations de l'appli, discrètes et coupées si le téléphone a désactivé les animations
 * (Options pour les développeurs ou Accessibilité → « Supprimer les animations ») : les boutons s'enfoncent
 * légèrement sous le doigt. Recette 2.9.3 : plus de cartes qui arrivent en cascade, de bandeau en parallaxe
 * ni de barre qui se range au défilement (effets « appli IA » retirés, l'écran reste posé).
 */
object Motion {
    fun enabled(c: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 26) ValueAnimator.areAnimatorsEnabled()
        else runCatching { Settings.Global.getFloat(c.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f) > 0f

    private val ease = DecelerateInterpolator(2.2f)

    /** Le bouton s'enfonce un peu sous le doigt et revient au relâché, sans rebond (sans gêner le clic). */
    @SuppressLint("ClickableViewAccessibility")
    fun pressable(v: View, depth: Float = 0.96f) {
        if (!enabled(v.context)) return
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(depth).scaleY(depth).setDuration(90).setInterpolator(ease).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(160).setInterpolator(ease).start()
            }
            false
        }
    }
}
