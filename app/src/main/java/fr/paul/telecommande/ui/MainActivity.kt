package fr.paul.telecommande.ui

import android.app.ProgressDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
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
import kotlinx.coroutines.launch

/**
 * Porte d'entrée de l'appli : l'accueil, c'est le mode simple ([SimpleActivity]). Ici, seulement « Mes écrans » :
 * ajouter une TV ou l'appareil d'un enfant, modifier, relier à nouveau, supprimer (ouverte depuis le mode simple).
 */
class MainActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_ADD = "add"
        /** Ouvrir directement l'ajout du téléphone ou de la tablette d'un enfant. */
        const val EXTRA_ADD_CHILD = "add_child"
        /** Ouvrir directement le menu « Modifier / réappairer / supprimer » d'un écran. */
        const val EXTRA_EDIT = "edit_device"
        /** Ouverte depuis le mode simple (ajouter, modifier un écran) : on y revient une fois le geste fini. */
        const val EXTRA_FROM_SIMPLE = "from_simple"
    }

    private lateinit var store: DeviceStore
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.systemBars(this)
        store = DeviceStore(this)
        // Relance le lien avec les écrans (après une mise à jour par exemple)
        if (store.all().any { it.hasBoxApp }) fr.paul.telecommande.service.AssistantService.start(this)
        if (!hasAction(intent)) { SimpleActivity.open(this); finish(); overridePendingTransition(0, 0); return }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(20), dp(16), dp(24)) }
        setContentView(android.widget.ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(list) })
        fromSimple = intent.getBooleanExtra(EXTRA_FROM_SIMPLE, false)
        handleExtras(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!hasAction(intent)) { SimpleActivity.open(this); finish(); return }
        handleExtras(intent)
    }

    private fun hasAction(i: Intent) = i.getBooleanExtra(EXTRA_ADD, false) || i.getBooleanExtra(EXTRA_ADD_CHILD, false) || i.getStringExtra(EXTRA_EDIT) != null

    /** Ouverte par le mode simple : au retour (écran ajouté, télécommande fermée…), on rend la main au mode simple. */
    private var fromSimple = false
    private var resumedOnce = false

    private fun handleExtras(i: Intent) {
        if (i.getBooleanExtra(EXTRA_ADD, false)) showAddMenu()
        if (i.getBooleanExtra(EXTRA_ADD_CHILD, false)) addChild()
        i.getStringExtra(EXTRA_EDIT)?.let { id -> store.get(id)?.let { openMenu(it) } }
    }

    override fun onResume() {
        super.onResume()
        if (fromSimple && resumedOnce) { finish(); return }
        resumedOnce = true
        refresh()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** « Mes écrans » : une ligne par écran, puis « Ajouter un écran ». */
    private fun refresh() {
        list.removeAllViews()
        list.addView(TextView(this).apply { text = "Mes écrans"; textSize = 28f; typeface = Ui.bold; setTextColor(Ui.color(this@MainActivity, R.color.ink)) })
        val g = Ui.group(this)
        store.all().forEach { d ->
            val detail = when {
                d.isChildDevice -> if (d.hasBoxApp) "Appareil d'un enfant" else "À relier"
                d.hasBoxApp -> "Télécommande et contrat"
                else -> "Télécommande seule"
            }
            Ui.addRow(g, Ui.row(this, if (d.isChildDevice) "📱" else "📺", d.name, detail) { openMenu(d) })
        }
        Ui.addRow(g, Ui.row(this, "➕", "Ajouter un écran", "Une TV ou l'appareil d'un enfant") { showAddMenu() })
        list.addView(g, Ui.lp(this, 16))
    }

    private fun openMenu(d: Device) {
        if (d.isChildDevice) ChildDevices.menu(this, d) { refresh() } else showDeviceMenu(d)
    }

    private fun addChild() = ChildDevices.add(this) { refresh() }

    private fun openRemote(d: Device) {
        AuroraNav.setPrimary(this, d)
        startActivity(Intent(this, RemoteActivity::class.java).putExtra(RemoteActivity.EXTRA_ID, d.id))
    }

    /**
     * Ajouter un écran : les deux cas courants en premier (la TV, trouvée seule sur le Wi-Fi ; l'appareil d'un enfant),
     * l'adresse saisie à la main dessous, en plus petit.
     */
    private fun showAddMenu() {
        val sheet = TileSheet(this)
        sheet.show(TileSheet.Page("➕", "Ajouter un écran", "Choisissez ce que vous voulez ajouter") { sh, col ->
            sh.sections(col, TileSheet.Section(null, listOf(
                TileSheet.Tile("📺", "Une TV ou une box", "L'appli la trouve toute seule sur le Wi-Fi (conseillé)", TileSheet.MINT) { sheet.dismiss(); scan() },
                TileSheet.Tile("📱", "Le téléphone ou la tablette d'un enfant", "Avec l'appli Contrat parental Enfant : son contrat s'y applique", TileSheet.SKY) {
                    sheet.dismiss(); addChild()
                }), 1, grid = false))
            val other = listOf(
                TileSheet.Tile("✍️", "Ma TV n'est pas trouvée", "Saisir son adresse", TileSheet.INDIGO) { sheet.dismiss(); editDevice(null, null) })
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
    private var scanDialog: ProgressDialog? = null

    @Suppress("DEPRECATION")
    private fun scan() {
        val progress = ProgressDialog(this).apply {
            setMessage("Recherche des TV et box sur le Wi-Fi (10 secondes environ)…"); setCancelable(false); show()
        }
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
            val fresh = found.filter { it.host !in known }
            if (fresh.isEmpty()) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Aucune nouvelle TV trouvée")
                    .setMessage("Vérifiez que :\n\n• la TV est allumée (pas en veille profonde) ;\n• ce téléphone est sur le même Wi-Fi que la TV (pas en 4G, pas sur un Wi-Fi invité).\n\nPuis réessayez.")
                    .setPositiveButton("Réessayer") { _, _ -> scan() }
                    .setNeutralButton(R.string.manual) { _, _ -> editDevice(null, null) }
                    .setNegativeButton("Fermer", null).show()
                return@launch
            }
            showFound(fresh)
        }
    }

    /**
     * Appareils trouvés sur le Wi-Fi : volet au style de l'appli, une ligne par appareil (icône, nom, type et adresse),
     * puis les autres façons (saisir l'adresse, chercher à nouveau).
     */
    private fun showFound(fresh: List<Found>) {
        val sheet = TileSheet(this)
        fun nom(f: Found) = f.name.substringBefore(" –").substringBefore(" (").trim()
        fun genre(f: Found) = f.type.label.substringBefore(" (").substringBefore(" :").substringBefore(" /").trim()
        val lignes = fresh.map { f ->
            TileSheet.Tile(if (f.type == DeviceType.ENFANT) "📱" else "📺", nom(f), "${genre(f)} · ${f.host}") {
                sheet.dismiss()
                editDevice(null, Device(name = nom(f), type = f.type, host = f.host))
            }
        }
        val autres = listOf(
            TileSheet.Tile("✏️", "Saisir l'adresse", "Votre TV n'est pas dans la liste") { sheet.dismiss(); editDevice(null, null) },
            TileSheet.Tile("🔄", "Chercher à nouveau", "TV allumée, sur le même Wi-Fi") { sheet.dismiss(); scan() })
        val titre = if (fresh.size == 1) "1 appareil trouvé" else "${fresh.size} appareils trouvés"
        sheet.show(TileSheet.Page("📡", titre, "Touchez celui à ajouter") { sh, col ->
            sh.sections(col, TileSheet.Section("Sur votre Wi-Fi", lignes, grid = false), TileSheet.Section("Autres façons", autres, grid = false))
        })
    }

    /** Un écran : ce qu'on peut faire avec, en tuiles. */
    private fun showDeviceMenu(d: Device) {
        val sheet = TileSheet(this)
        val tiles = mutableListOf(
            TileSheet.Tile("🎮", "Télécommande", "Piloter ${d.name}", TileSheet.MINT) { sheet.dismiss(); openRemote(d) })
        tiles += TileSheet.Tile("✏️", "Modifier", "Nom, adresse", TileSheet.AMBER) { sheet.dismiss(); Ui.requirePin(this, "Modifier « ${d.name} » ?") { editDevice(d, null) } }
        tiles += TileSheet.Tile("🔁", "Relier à nouveau", "Si la TV ne répond plus", TileSheet.VIOLET) {
            sheet.dismiss()
            d.token = ""
            store.save(d); Toast.makeText(this, "Liaison effacée : elle se refera au prochain usage", Toast.LENGTH_SHORT).show()
        }
        tiles += TileSheet.Tile("🗑️", "Supprimer", "Retirer cet écran de l'appli", TileSheet.ROSE) {
            sheet.dismiss()
            Ui.requirePin(this, "Supprimer « ${d.name} » ?") {
                AlertDialog.Builder(this).setMessage("Supprimer « ${d.name} » ?")
                    .setPositiveButton("Supprimer") { _, _ ->
                        store.delete(d.id)
                        fr.paul.telecommande.core.ParentalStore(this).save(d.id, fr.paul.telecommande.core.ParentalRules())
                        fr.paul.telecommande.core.BoxLink.sync(this)
                        refresh()
                    }
                    .setNegativeButton("Annuler", null).show()
            }
        }
        sheet.show(TileSheet.Page("📺", d.name, d.type.label.substringBefore(" (")) { sh, col -> sh.sections(col, TileSheet.Section(null, tiles)) })
    }

    /** Ajouter ou modifier une TV Android TV à la main : nom, adresse IP, adresse MAC (facultative, pour l'allumer). */
    private fun editDevice(existing: Device?, preset: Device?) {
        val d = existing ?: preset ?: Device(name = "", type = DeviceType.ANDROID_TV)
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }

        fun label(t: String) = TextView(this).apply { text = t; textSize = 12f; alpha = 0.7f; setPadding(0, dp(10), 0, 0) }
        fun field(hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) =
            EditText(this).apply { this.hint = hint; setText(value); inputType = type; setSingleLine() }

        val name = field("Nom (ex. TV du salon)", d.name)
        val host = field("ex. 192.168.1.20", d.host, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val mac = field("AA:BB:CC:DD:EE:FF", d.mac)
        val help = TextView(this).apply {
            textSize = 12f; alpha = 0.8f; setPadding(0, dp(12), 0, dp(4))
            text = "TV ou box Android TV / Google TV (Freebox Player POP, Sony, Philips, TCL, Chromecast…). La TV affiche un code la première fois."
        }
        form.addView(label("Nom")); form.addView(name)
        form.addView(label("Adresse IP")); form.addView(host)
        form.addView(label("Adresse MAC (facultatif, pour allumer la TV)")); form.addView(mac)
        form.addView(help)

        val scroll = android.widget.ScrollView(this).apply { addView(form) }
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Nouvelle TV" else "Modifier")
            .setView(scroll)
            .setPositiveButton("Enregistrer") { _, _ ->
                if (host.text.isBlank()) {
                    Toast.makeText(this, "Adresse IP obligatoire", Toast.LENGTH_LONG).show(); return@setPositiveButton
                }
                if (d.host != host.text.toString().trim()) d.token = ""
                d.name = name.text.toString().trim().ifBlank { "TV" }
                d.host = host.text.toString().trim()
                d.mac = mac.text.toString().trim()
                store.save(d)
                refresh()
                if (existing == null) openRemote(d)
            }
            .setNegativeButton("Annuler", null)
            .show()
    }
}
