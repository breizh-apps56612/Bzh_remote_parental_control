package fr.paul.telecommande.ui

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import fr.paul.telecommande.BuildConfig
import fr.paul.telecommande.core.Device
import fr.paul.telecommande.core.DeviceStore
import fr.paul.telecommande.core.ParentalStore
import kotlinx.coroutines.launch

/**
 * Onglet « Réglages » : un vrai écran (avant, une simple liste dans une fenêtre), rangé en trois parties simples :
 * mes écrans (TV principale, ajouter, modifier), les enfants (code parent, règles), et l'appli (mise à jour, aide, visite).
 * Chaque ligne est une action ; les informations (version, données) sont à droite ou en note, pas mélangées aux actions.
 */
class SettingsActivity : AppCompatActivity() {
    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.systemBars(this)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(AuroraNav.wrap(this, ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(root) }, AuroraNav.Tab.SETTINGS))
        Premium.darkStatusBar(this)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::root.isInitialized) render()
    }

    private fun render() {
        val c = this
        root.removeAllViews()
        val h = Premium.hero(c)
        h.addView(Premium.heroText(c, "Réglages", 28f, bold = true), Ui.lp(c, 8))
        h.addView(Premium.heroText(c, "Vos écrans, le code parent et l'appli.", 14.5f, soft = true), Ui.lp(c, 6))
        root.addView(h, LinearLayout.LayoutParams(-1, -2))
        val body = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; val p = Ui.dp(c, 16); setPadding(p, 0, p, 0) }
        root.addView(body, LinearLayout.LayoutParams(-1, -2))

        // ----- Mes écrans -----
        val store = DeviceStore(c)
        val devices = store.all()
        val main = AuroraNav.primary(c)
        body.addView(Ui.groupTitle(c, "Mes écrans"), Ui.lp(c, 22))
        body.addView(Ui.text(c, "La TV principale est celle affichée en grand sur l'accueil, avec sa télécommande.", 13f, muted = true), Ui.lp(c, 4))
        val screens = Ui.group(c)
        devices.forEach { d ->
            val sub = when {
                d.isChildDevice -> if (d.hasBoxApp) "Appli Contrat parental Enfant reliée" else "À relier"
                else -> listOfNotNull(d.type.label.substringBefore(" ("), if (d.hasBoxApp) "appli TV installée" else null).joinToString(" · ")
            }
            Ui.addRow(screens, Ui.row(c, if (d.isChildDevice) "📱" else "📺", d.name, sub, value = if (d.id == main?.id) "Principale" else null) {
                if (d.isChildDevice) editDevice(d) else deviceMenu(d)
            })
        }
        Ui.addRow(screens, Ui.row(c, "➕", "Ajouter un écran", "Une TV, une box, ou l'appareil d'un enfant") {
            startActivity(Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_ADD, true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        })
        if (devices.count { it.isSmartBox } > 1) Ui.addRow(screens, Ui.row(c, "🏠", "Toutes mes TV en un coup d'œil", "Ce qui passe sur chaque écran") {
            startActivity(Intent(c, HomeOverviewActivity::class.java))
        })
        body.addView(screens, Ui.lp(c, 10))

        // ----- Enfants -----
        val parental = ParentalStore(c)
        body.addView(Ui.groupTitle(c, "Enfants"), Ui.lp(c, 26))
        val kids = Ui.group(c)
        Ui.addRow(kids, Ui.row(c, "🔑", if (parental.hasPin) "Changer le code parent" else "Créer le code parent",
            "Il protège les règles. Chaque parent a le sien, sur son téléphone") {
            if (parental.hasPin) Ui.requirePin(c, "Code actuel, pour en choisir un nouveau.") { Ui.createPin(c) { render() } }
            else Ui.createPin(c) { render() }
        })
        body.addView(kids, Ui.lp(c, 10))


        // ----- L'appli : seulement des actions (une ligne = un geste) -----
        body.addView(Ui.groupTitle(c, "L'appli"), Ui.lp(c, 26))
        val app = Ui.group(c)
        Ui.addRow(app, Ui.switchRow(c, "✨", "Mode simple",
            "Trois grands boutons qui suivent ce qui se passe à la maison, et la télécommande en haut à gauche.",
            SimpleActivity.enabled(c)) { on ->
            SimpleActivity.setEnabled(c, on)
            if (on) { SimpleActivity.open(c); finish() }
        })
        Ui.addRow(app, Ui.row(c, "⬇️", "Rechercher une mise à jour", null, value = BuildConfig.VERSION_NAME) { PhoneUpdate.checkAndOffer(c, force = true) })
        Ui.addRow(app, Ui.switchRow(c, "🧪", "Versions d'essai",
            "Les nouveautés le jour même, sur ce téléphone et vos écrans. Sinon, après la vérification de la nuit.",
            fr.paul.telecommande.shared.Updater.trial(c)) { on ->
            fr.paul.telecommande.shared.Updater.setTrial(c, on)
            val devices = fr.paul.telecommande.core.DeviceStore(c).all().filter { it.hasBoxApp }
            fr.paul.telecommande.core.DriverHub.scope.launch { devices.forEach { fr.paul.telecommande.core.BoxLink.syncChannel(c, it) } }
            if (on) PhoneUpdate.checkAndOffer(c, force = true)
        })
        Ui.addRow(app, Ui.row(c, "❓", "Comment ça marche", "L'appli expliquée simplement, et les questions courantes") { AuroraNav.open(c, AuroraNav.Tab.HELP) })
        Ui.addRow(app, Ui.row(c, "🧭", "Revoir la visite guidée", "L'essentiel en six écrans, en une minute") { Tour.show(c, force = true) })
        body.addView(app, Ui.lp(c, 10))

        // ----- En direct : le temps de chaque enfant poussé par les écrans, et les alertes -----
        body.addView(Ui.groupTitle(c, "En direct"), Ui.lp(c, 26))
        val live = Ui.group(c)
        val L = fr.paul.telecommande.core.LiveMinutes
        Ui.addRow(live, Ui.switchRow(c, "📡", "Notification en direct",
            "« Léo 42 min sur 1 h » mis à jour chaque minute. Sans elle, Android coupe le direct quand le téléphone est en veille.",
            L.notifEnabled(c)) { on ->
            L.setNotifEnabled(c, on)
            if (on) fr.paul.telecommande.service.AssistantService.start(c)
        })
        val alerts = listOf(fr.paul.telecommande.shared.LiveSummary.Alert.SOON to "Plus que 10 minutes",
            fr.paul.telecommande.shared.LiveSummary.Alert.LIMIT to "Limite atteinte",
            fr.paul.telecommande.shared.LiveSummary.Alert.BONUS to "Bonus accordé sur un écran",
            fr.paul.telecommande.shared.LiveSummary.Alert.CURFEW to "Écran utilisé pendant le couvre-feu")
        val on = alerts.count { L.alertEnabled(c, it.first) }
        Ui.addRow(live, Ui.row(c, "🔔", "Alertes", alerts.filter { L.alertEnabled(c, it.first) }.joinToString(" · ") { it.second }.ifBlank { "Aucune" },
            value = "$on sur ${alerts.size}") {
            val checked = alerts.map { L.alertEnabled(c, it.first) }.toBooleanArray()
            androidx.appcompat.app.AlertDialog.Builder(c).setTitle("Me prévenir quand…")
                .setMultiChoiceItems(alerts.map { it.second }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
                .setPositiveButton("OK") { _, _ -> alerts.forEachIndexed { i, a -> L.setAlertEnabled(c, a.first, checked[i]) }; render() }
                .setNegativeButton("Annuler", null).show()
        })
        body.addView(live, Ui.lp(c, 10))

        if (AdminMenu.enabled(c)) {
            val adm = Ui.group(c)
            Ui.addRow(adm, Ui.row(c, "🛠️", "Administrateur", "Outils avancés") { AdminMenu.open(c, main) })
            body.addView(adm, Ui.lp(c, 22))
        }
        // Une information, pas une action : en note de bas de page, comme dans les réglages d'iOS
        body.addView(Ui.text(c, "🔒 Vos données restent chez vous : aucun compte, aucun serveur. Tout reste sur ce téléphone et sur vos TV, échangé en chiffré.",
            12.5f, muted = true).apply { val p = Ui.dp(c, 6); setPadding(p, 0, p, 0) }, Ui.lp(c, 18))
        body.addView(AuroraNav.spacer(c))
    }

    /** Un écran de la liste : en faire la TV principale, ouvrir sa télécommande, ou le modifier / supprimer. */
    /** Volet « Modifier, réappairer ou supprimer » (celui de l'accueil, pour une TV comme pour l'appareil d'un enfant). */
    private fun editDevice(d: Device) {
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_EDIT, d.id)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private fun deviceMenu(d: Device) {
        val items = listOf(
            "Ouvrir sa télécommande" to {
                AuroraNav.setPrimary(this, d)
                startActivity(Intent(this, RemoteActivity::class.java).putExtra(RemoteActivity.EXTRA_ID, d.id))
            },
            "En faire la TV principale" to { AuroraNav.setPrimary(this, d); Ui.toast(this, "${d.name} est la TV principale"); render() },
            "Modifier, relier à nouveau ou supprimer" to { editDevice(d) }
        )
        val icons = listOf("🎮" to TileSheet.MINT, "⭐" to TileSheet.AMBER, "✏️" to TileSheet.INDIGO)
        val sheet = TileSheet(this)
        sheet.show(TileSheet.Page("📺", d.name, d.type.label.substringBefore(" (")) { sh, col ->
            sh.sections(col, TileSheet.Section(null, items.mapIndexed { i, (label, action) ->
                TileSheet.Tile(icons[i].first, label, null, icons[i].second) { sheet.dismiss(); action() }
            }))
        })
    }
}
