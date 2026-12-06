package fr.paul.telecommande.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import fr.paul.telecommande.R
import fr.paul.telecommande.core.Device
import fr.paul.telecommande.core.DeviceStore

/**
 * Navigation de l'appli partagée par les écrans principaux (recette 2.9.3) : une barre d'onglets classique,
 * collée en bas sur toute la largeur (Maison · Enfants · Activité · Réglages ; l'Aide s'ouvre depuis Réglages),
 * l'onglet en cours en couleur. « Ajouter un écran » est le « + » en haut à droite de l'accueil.
 */
object AuroraNav {
    /** Les onglets de la barre : Maison, Enfants (règles), Activité, Réglages. Aide s'ouvre depuis Réglages. */
    enum class Tab { HOME, KIDS, ACTIVITY, SETTINGS, HELP }

    private const val PREFS = "ui"
    private const val KEY_PRIMARY = "primary_device"
    private const val KEY_KIDS = "kids_device"

    /** Petit espace en bas du contenu, au-dessus de la barre d'onglets. */
    fun bottomSpace(c: Context) = Ui.dp(c, 24)

    /**
     * TV « principale » : la dernière ouverte depuis l'accueil, sinon la première box équipée, sinon le premier écran.
     * Jamais le téléphone ou la tablette d'un enfant (il a son propre tableau de bord).
     */
    fun primary(c: Context): Device? {
        val all = DeviceStore(c).all().filter { !it.isChildDevice }
        if (all.isEmpty()) return null
        val id = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PRIMARY, null)
        return all.firstOrNull { it.id == id } ?: all.firstOrNull { it.hasBoxApp } ?: all.firstOrNull { it.isSmartBox } ?: all.first()
    }

    fun setPrimary(c: Context, d: Device) {
        if (d.isChildDevice) { setKidsDevice(c, d); return }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PRIMARY, d.id).apply()
    }

    /**
     * Appareil montré par les onglets Enfants et Activité : le dernier ouvert (TV ou appareil d'un enfant),
     * sinon la TV principale si son appli Box est appairée, sinon le premier appareil protégé.
     */
    fun kidsDevice(c: Context): Device? {
        val boxes = DeviceStore(c).all().filter { it.hasBoxApp }
        if (boxes.isEmpty()) return null
        val id = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_KIDS, null)
        return boxes.firstOrNull { it.id == id } ?: primary(c)?.takeIf { it.hasBoxApp } ?: boxes.firstOrNull { it.isSmartBox } ?: boxes.first()
    }

    fun setKidsDevice(c: Context, d: Device) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_KIDS, d.id).apply()
    }

    /** Pose [content] (en général un ScrollView) au-dessus de la barre d'onglets, collée en bas de l'écran. */
    fun wrap(a: Activity, content: View, selected: Tab): LinearLayout {
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.bg_screen) }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(bar(a, selected), LinearLayout.LayoutParams(-1, Ui.dp(a, 62)))
        return root
    }

    /** Barre d'onglets classique : quatre onglets de même largeur, icône et nom, l'onglet en cours en couleur. */
    private fun bar(a: Activity, selected: Tab): View {
        val c: Context = a
        val bar = LinearLayout(c).apply {
            setBackgroundResource(R.drawable.bg_nav)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(c, 1), 0, 0)
        }
        fun item(tab: Tab, icon: Int, label: String) = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            val on = tab == selected
            val col = Ui.color(c, if (on) R.color.accent else R.color.muted)
            addView(ImageView(c).apply {
                setImageResource(icon); imageTintList = ColorStateList.valueOf(col)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(Ui.dp(c, 24), Ui.dp(c, 24)))
            addView(TextView(c).apply {
                text = label; textSize = 11f; setTextColor(col); maxLines = 1; typeface = Ui.medium
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(c, 2) })
            isClickable = true; isFocusable = true
            contentDescription = label + if (on) ", page actuelle" else ""
            val tv = android.util.TypedValue()
            c.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
            setBackgroundResource(tv.resourceId)
            setOnClickListener { if (tab != selected) open(a, tab) }
        }
        bar.addView(item(Tab.HOME, R.drawable.ic_house, "Maison"), LinearLayout.LayoutParams(0, -1, 1f))
        bar.addView(item(Tab.KIDS, R.drawable.ic_shield, "Enfants"), LinearLayout.LayoutParams(0, -1, 1f))
        bar.addView(item(Tab.ACTIVITY, R.drawable.ic_stats, "Activité"), LinearLayout.LayoutParams(0, -1, 1f))
        bar.addView(item(Tab.SETTINGS, R.drawable.ic_settings, "Réglages"), LinearLayout.LayoutParams(0, -1, 1f))
        return bar
    }

    private fun Intent.top() = addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    fun open(a: Activity, tab: Tab) {
        val d = primary(a)
        val i: Intent = when (tab) {
            Tab.HOME -> Intent(a, MainActivity::class.java).top()
            Tab.HELP -> Intent(a, HelpActivity::class.java)
            Tab.SETTINGS -> Intent(a, SettingsActivity::class.java)
            Tab.KIDS, Tab.ACTIVITY -> {
                // Une TV ou l'appareil d'un enfant avec son appli de protection : son tableau de bord
                kidsDevice(a)?.let { k ->
                    a.startActivity(Intent(a, BoxDashboardActivity::class.java).putExtra(BoxDashboardActivity.EXTRA_ID, k.id)
                        .putExtra(BoxDashboardActivity.EXTRA_MODE, if (tab == Tab.ACTIVITY) BoxDashboardActivity.MODE_ACTIVITY else BoxDashboardActivity.MODE_PARENTAL))
                    if (a !is MainActivity) a.finish()
                    a.overridePendingTransition(R.anim.tab_in, R.anim.tab_out)
                    return
                }
                if (d == null) { kidsIntro(a, tab); return }
                if (!d.isSmartBox) {
                    val box = DeviceStore(a).all().firstOrNull { it.isSmartBox }
                    if (box == null) { kidsIntro(a, tab); return }
                    setPrimary(a, box); open(a, tab); return
                }
                when {
                    d.hasBoxApp -> Intent(a, BoxDashboardActivity::class.java).putExtra(BoxDashboardActivity.EXTRA_ID, d.id)
                        .putExtra(BoxDashboardActivity.EXTRA_MODE, if (tab == Tab.ACTIVITY) BoxDashboardActivity.MODE_ACTIVITY else BoxDashboardActivity.MODE_PARENTAL)
                    tab == Tab.ACTIVITY -> Intent(a, StatsActivity::class.java).putExtra(StatsActivity.EXTRA_ID, d.id)
                    else -> Intent(a, ParentalActivity::class.java).putExtra(ParentalActivity.EXTRA_ID, d.id)
                }
            }
        }
        a.startActivity(i)
        if (a !is MainActivity) a.finish()
        a.overridePendingTransition(R.anim.tab_in, R.anim.tab_out)
    }

    /**
     * Onglet Enfants sans box Android TV : au lieu d'un message qui disparaît, un volet explique quoi faire
     * et mène directement à l'ajout de la box.
     */
    private fun kidsIntro(a: Activity, tab: Tab) {
        val sheet = TileSheet(a)
        val kids = tab == Tab.KIDS
        sheet.show(TileSheet.Page(if (kids) "🛡️" else "📊", if (kids) "Règles des enfants" else "Activité",
            if (kids) "Temps de TV, couvre-feu et contrat" else "Ce que chacun a regardé") { sh, col ->
            sh.note(col, (if (kids) "Les règles s'appliquent" else "L'activité se suit") + " sur une box ou une TV Android TV, comme la Freebox Player POP, " +
                "et sur le téléphone ou la tablette d'un enfant (appli Contrat parental Enfant). Tout marche même téléphone du parent éteint.")
            sh.sections(col, TileSheet.Section(null, listOf(
                TileSheet.Tile("📺", "Ajouter ma box Android TV", "Freebox Player POP, Chromecast, Sony, TCL…", TileSheet.MINT) {
                    sheet.dismiss(); a.startActivity(Intent(a, MainActivity::class.java).putExtra(MainActivity.EXTRA_ADD, true).top())
                },
                TileSheet.Tile("📱", "Le téléphone ou la tablette d'un enfant", "Avec l'appli Contrat parental Enfant", TileSheet.INDIGO) {
                    sheet.dismiss(); a.startActivity(Intent(a, MainActivity::class.java).putExtra(MainActivity.EXTRA_ADD_CHILD, true).top())
                },
                TileSheet.Tile("❓", "Comment ça marche", "Les questions fréquentes", TileSheet.SKY) {
                    sheet.dismiss(); a.startActivity(Intent(a, HelpActivity::class.java))
                }
            )))
        })
    }

    /** Réglages : l'écran Réglages de l'appli (gardé pour les anciens appels). */
    fun settings(a: Activity) = open(a, Tab.SETTINGS)

    /** Petit espace en bas d'une liste, avant la barre d'onglets. */
    fun spacer(c: Context) = View(c).apply { layoutParams = ViewGroup.LayoutParams(1, bottomSpace(c)) }
}
