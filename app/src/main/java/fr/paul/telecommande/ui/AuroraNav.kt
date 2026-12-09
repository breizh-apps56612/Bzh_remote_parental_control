package fr.paul.telecommande.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import fr.paul.telecommande.R
import fr.paul.telecommande.core.Device
import fr.paul.telecommande.core.DeviceStore

/**
 * Navigation partagée par les écrans (recette épurée) : plus de barre d'onglets, l'accueil est le mode simple.
 * Garde la TV « principale » et l'appareil montré par le contrat et l'activité.
 */
object AuroraNav {
    /** Les destinations : l'accueil (mode simple), le contrat des enfants, l'activité, l'aide. */
    enum class Tab { HOME, KIDS, ACTIVITY, SETTINGS, HELP }

    private const val PREFS = "ui"
    private const val KEY_PRIMARY = "primary_device"
    private const val KEY_KIDS = "kids_device"

    /**
     * TV « principale » : la dernière dont on a ouvert la télécommande, sinon la première box équipée, sinon le premier écran.
     * Jamais le téléphone ou la tablette d'un enfant (rien à piloter dessus).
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

    /** Fond de l'appli autour de [content] (plus de barre d'onglets : l'accueil est le mode simple). */
    @Suppress("UNUSED_PARAMETER")
    fun wrap(a: Activity, content: View, selected: Tab): FrameLayout {
        val root = FrameLayout(a).apply { setBackgroundResource(R.drawable.bg_screen) }
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        return root
    }

    private fun Intent.top() = addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    fun open(a: Activity, tab: Tab) {
        val i: Intent = when (tab) {
            Tab.HOME, Tab.SETTINGS -> Intent(a, SimpleActivity::class.java).top()
            Tab.HELP -> Intent(a, HelpActivity::class.java)
            Tab.KIDS, Tab.ACTIVITY -> {
                // Une TV ou l'appareil d'un enfant avec son appli de protection : son tableau de bord
                val k = kidsDevice(a) ?: run { kidsIntro(a, tab); return }
                Intent(a, BoxDashboardActivity::class.java).putExtra(BoxDashboardActivity.EXTRA_ID, k.id)
                    .putExtra(BoxDashboardActivity.EXTRA_MODE, if (tab == Tab.ACTIVITY) BoxDashboardActivity.MODE_ACTIVITY else BoxDashboardActivity.MODE_PARENTAL)
            }
        }
        a.startActivity(i)
        if (a !is SimpleActivity && tab != Tab.HELP) a.finish()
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

    /** Réglages : l'accueil, dont les tiroirs portent les réglages (gardé pour les anciens appels). */
    fun settings(a: Activity) = open(a, Tab.SETTINGS)

    /** Marge en bas des listes. */
    fun bottomSpace(c: Context) = Ui.dp(c, 32)

    /** Espace en bas d'une liste. */
    fun spacer(c: Context) = View(c).apply { layoutParams = ViewGroup.LayoutParams(1, bottomSpace(c)) }
}
