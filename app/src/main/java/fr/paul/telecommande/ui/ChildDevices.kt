package fr.paul.telecommande.ui

import android.content.Intent
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import fr.paul.telecommande.core.BoxClient
import fr.paul.telecommande.core.BoxLink
import fr.paul.telecommande.core.Device
import fr.paul.telecommande.core.DeviceStore
import fr.paul.telecommande.core.DeviceType
import fr.paul.telecommande.core.Discovery
import fr.paul.telecommande.core.Found
import fr.paul.telecommande.core.ParentalStore
import fr.paul.telecommande.shared.BoxRules
import fr.paul.telecommande.shared.Profile
import kotlinx.coroutines.launch

/**
 * Téléphones et tablettes des enfants (appli « Contrat parental Enfant ») : recherche sur le Wi-Fi (jamais d'adresse IP
 * à taper), appairage avec le code affiché sur l'appareil, puis « À qui est cet appareil ? » : le contrat d'un enfant
 * déjà réglé sur la TV s'y applique tout de suite. Ensuite, mêmes écrans que pour la TV (tableau de bord, règles, activité).
 */
object ChildDevices {
    /** Lien court du site vers l'APK de l'appli enfant. */
    val LINK = fr.paul.telecommande.shared.Updater.SITE + "/e"   // recette : le site de recette

    fun add(a: AppCompatActivity, onDone: () -> Unit) {
        @Suppress("DEPRECATION")
        val progress = android.app.ProgressDialog(a).apply {
            setMessage("Recherche des téléphones et tablettes d'enfant sur le Wi-Fi (6 secondes environ)…"); setCancelable(false); show()
        }
        // Écran tourné ou fermé pendant la recherche : la fenêtre d'attente part avec lui (sinon fenêtre perdue)
        val closer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_DESTROY) runCatching { progress.dismiss() } }
        a.lifecycle.addObserver(closer)
        a.lifecycleScope.launch {
            val found = try { Discovery(a).children() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { emptyList() }
            a.lifecycle.removeObserver(closer)
            runCatching { progress.dismiss() }
            if (a.isFinishing || a.isDestroyed) return@launch
            val store = DeviceStore(a)
            val known = store.all().filter { it.isChildDevice }
            fun same(d: Device, f: Found) = if (f.fp.isNotBlank() && d.boxFp.isNotBlank()) d.boxFp == f.fp else d.host == f.host
            // Appareil déjà appairé qui a changé d'adresse sur le Wi-Fi : sa fiche est mise à jour, sans doublon
            found.forEach { f -> known.firstOrNull { it.boxFp.isNotBlank() && same(it, f) && it.host != f.host }?.let { d -> d.host = f.host; store.save(d); BoxLink.sync(a) } }
            val fresh = found.filter { f -> known.none { it.boxFp.isNotBlank() && same(it, f) } }
            if (fresh.isEmpty()) { notFound(a, onDone); return@launch }
            AlertDialog.Builder(a).setTitle("Appareils d'enfant trouvés")
                .setItems(fresh.map { "📱  ${it.name}\nAppli Contrat parental Enfant" }.toTypedArray()) { _, i ->
                    val f = fresh[i]
                    // Même appareil déjà connu (adresse changée, ou appairage à refaire) : on garde sa fiche
                    val d = known.firstOrNull { same(it, f) }?.also { it.host = f.host } ?: Device(name = f.name, type = DeviceType.ENFANT, host = f.host, port = DeviceType.ENFANT.defaultPort)
                    store.save(d)
                    pair(a, d, onDone)
                }.setNegativeButton("Fermer", null).show()
        }
    }

    private fun notFound(a: AppCompatActivity, onDone: () -> Unit) {
        AlertDialog.Builder(a).setTitle("Aucun appareil d'enfant trouvé")
            .setMessage("Sur le téléphone ou la tablette de l'enfant :\n\n1. Installez « Contrat parental Enfant » ($LINK).\n" +
                "2. Ouvrez-la et touchez « Activer la protection ».\n3. Vérifiez qu'il est sur le même Wi-Fi que ce téléphone.\n\nPuis réessayez.")
            .setPositiveButton("Réessayer") { _, _ -> add(a, onDone) }
            .setNeutralButton("Partager le lien") { _, _ -> share(a) }
            .setNegativeButton("Fermer", null).show()
    }

    /** Envoie le lien de téléchargement de l'appli enfant (SMS, messagerie…), pour l'ouvrir sur l'appareil de l'enfant. */
    fun share(a: AppCompatActivity) {
        runCatching {
            a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "Contrat parental Enfant, à installer sur le téléphone ou la tablette de l'enfant : $LINK"), "Partager le lien"))
        }
    }

    fun pair(a: AppCompatActivity, d: Device, onDone: () -> Unit) {
        BoxPairing.start(a, a.lifecycleScope, d) {
            // Appareil déjà réglé par un autre parent : ses règles sont récupérées telles quelles
            if (ParentalStore(a).boxRules(d.id).profiles.isNotEmpty()) { openDashboard(a, d); onDone() } else chooseOwner(a, d, onDone)
        }
    }

    /**
     * « À qui est cet appareil ? » : un enfant dont le contrat est déjà réglé (sur la TV ou un autre appareil),
     * la tablette partagée (tous les enfants), ou un nouvel enfant à créer.
     */
    fun chooseOwner(a: AppCompatActivity, d: Device, onDone: () -> Unit) {
        val ps = ParentalStore(a)
        val sources = DeviceStore(a).all().filter { it.hasBoxApp && it.id != d.id }.map { ps.boxRules(it.id) }
        val kids = sources.flatMap { r -> r.profiles.filter { !it.unlimited }.map { it to r } }.distinctBy { it.first.name.trim().lowercase() }
        if (kids.isEmpty()) {
            Ui.toast(a, "Ajoutez un enfant : son contrat s'appliquera sur cet appareil.")
            openDashboard(a, d); onDone(); return
        }
        val labels = kids.map { (p, _) -> "${p.emoji}  ${p.name}" } + listOf("👪  Tablette partagée (chaque enfant choisit son prénom)", "➕  Un nouvel enfant")
        AlertDialog.Builder(a).setTitle("À qui est cet appareil ?")
            .setItems(labels.toTypedArray()) { _, i ->
                when {
                    i < kids.size -> { val (p, src) = kids[i]; apply(a, d, rulesFor(listOf(p), src, p.id), p.name) }
                    i == kids.size -> {
                        val parents = sources.flatMap { r -> r.profiles.filter { it.unlimited } }.distinctBy { it.name.trim().lowercase() }.take(1)
                        apply(a, d, rulesFor(kids.map { it.first } + parents, kids.first().second, ""), "la famille")
                    }
                    else -> openDashboard(a, d)
                }
                onDone()
            }.setNegativeButton("Plus tard") { _, _ -> onDone() }.show()
    }

    /**
     * Règles de l'appareil : les profils choisis (avec leur contrat, mêmes identifiants que sur la TV) et l'extinction
     * du soir de la famille. Pas de rab de fin d'épisode ni de « Tu es toujours là ? » sur un téléphone.
     */
    private fun rulesFor(profiles: List<Profile>, src: BoxRules, defaultId: String) = BoxRules(
        enabled = true, bedtimeEnabled = src.bedtimeEnabled, bedtimeStart = src.bedtimeStart, bedtimeEnd = src.bedtimeEnd,
        protectSettings = true, requestMinutes = src.requestMinutes, profiles = profiles.map { Profile.fromJson(it.toJson()) }.toMutableList(),
        graceMin = 0, showTimer = true, stillThereMin = 0, activeFrom = src.activeFrom, activeTo = src.activeTo, activeDays = src.activeDays,
        defaultProfile = defaultId, dailyTotalMin = src.dailyTotalMin, scheduleRev = src.scheduleRev
    )

    /** Applique le contrat choisi et nomme l'appareil (« Tablette de Léo », « Téléphone de Zoé ») d'après sa taille d'écran. */
    private fun apply(a: AppCompatActivity, d: Device, rules: BoxRules, owner: String) {
        a.lifecycleScope.launch {
            val st = runCatching { BoxClient.of(a, d).call("status") }.getOrNull()
            d.name = (if (st?.optString("form") == "tablette") "Tablette de " else "Téléphone de ") + owner
            DeviceStore(a).save(d)
            BoxLink.stage(a, d, rules)
            val r = BoxLink.push(a, d, rules)
            Ui.toast(a, when (r) {
                BoxLink.SendResult.Sent -> "Contrat appliqué sur ${d.name}"
                BoxLink.SendResult.Conflict -> "Règles mises à jour depuis l'appareil : refaites votre choix"
                BoxLink.SendResult.Offline -> "L'appareil ne répond pas : le contrat partira dès qu'il répondra"
            })
            openDashboard(a, d)
        }
    }

    fun openDashboard(a: AppCompatActivity, d: Device) {
        AuroraNav.setKidsDevice(a, d)
        a.startActivity(Intent(a, BoxDashboardActivity::class.java).putExtra(BoxDashboardActivity.EXTRA_ID, d.id))
    }

    /** Volet d'un appareil d'enfant : contrat et activité, à qui il est, renommer, réappairer, supprimer. */
    fun menu(a: AppCompatActivity, d: Device, refresh: () -> Unit) {
        val sheet = TileSheet(a)
        val tiles = mutableListOf(
            TileSheet.Tile("🛡️", "Contrat et activité", "Règles, temps du jour, demandes", TileSheet.INDIGO) { sheet.dismiss(); openDashboard(a, d) })
        if (d.hasBoxApp) tiles += TileSheet.Tile("👤", "À qui est cet appareil ?", "Le contrat d'un enfant, ou la tablette partagée", TileSheet.MINT) {
            sheet.dismiss(); Ui.requirePin(a, "Changer le contrat de « ${d.name} » ?") { chooseOwner(a, d, refresh) }
        }
        tiles += TileSheet.Tile("✏️", "Renommer", "Ex. « Tablette de Léo »", TileSheet.AMBER) { sheet.dismiss(); rename(a, d, refresh) }
        tiles += TileSheet.Tile("🔁", "Relier à nouveau", "Si l'appareil ne répond plus", TileSheet.VIOLET) { sheet.dismiss(); pair(a, d, refresh) }
        tiles += TileSheet.Tile("🗑️", "Supprimer", "Retirer cet appareil de l'appli", TileSheet.ROSE) {
            sheet.dismiss()
            Ui.requirePin(a, "Supprimer « ${d.name} » ?") {
                AlertDialog.Builder(a).setMessage("Supprimer « ${d.name} » ? Le contrat ne sera plus réglable depuis ce téléphone.")
                    .setPositiveButton("Supprimer") { _, _ ->
                        a.lifecycleScope.launch {
                            if (d.hasBoxApp) runCatching { BoxClient.of(a, d).call("unpair") }
                            DeviceStore(a).delete(d.id); BoxLink.sync(a); refresh()
                        }
                    }.setNegativeButton("Annuler", null).show()
            }
        }
        sheet.show(TileSheet.Page("📱", d.name, "Téléphone ou tablette d'un enfant") { sh, col -> sh.sections(col, TileSheet.Section(null, tiles)) })
    }

    private fun rename(a: AppCompatActivity, d: Device, refresh: () -> Unit) {
        val input = EditText(a).apply { setText(d.name); setSingleLine(); selectAll() }
        AlertDialog.Builder(a).setTitle("Nom de l'appareil")
            .setView(FrameLayout(a).apply { setPadding(Ui.dp(a, 20), 0, Ui.dp(a, 20), 0); addView(input) })
            .setPositiveButton("Enregistrer") { _, _ ->
                input.text.toString().trim().takeIf { it.isNotBlank() }?.let { d.name = it.take(40); DeviceStore(a).save(d); refresh() }
            }.setNegativeButton("Annuler", null).show()
    }
}
