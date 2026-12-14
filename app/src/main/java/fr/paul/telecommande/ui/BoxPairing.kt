package fr.paul.telecommande.ui

import android.app.Activity
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.LifecycleCoroutineScope
import fr.paul.telecommande.core.BoxClient
import fr.paul.telecommande.core.BoxLink
import fr.paul.telecommande.core.Device
import fr.paul.telecommande.core.DeviceStore
import fr.paul.telecommande.core.ParentalStore
import fr.paul.telecommande.service.AssistantService
import fr.paul.telecommande.shared.AppRule
import fr.paul.telecommande.shared.BoxRules
import kotlinx.coroutines.launch

/**
 * Appairage sécurisé téléphone ↔ appli de protection, avec le code affiché sur l'écran protégé :
 * l'appli Box sur la TV, ou l'appli Contrat parental Enfant sur le téléphone ou la tablette d'un enfant.
 */
object BoxPairing {

    /**
     * [ready] : l'appli TV est déjà ouverte et protégée (assistant d'installation, étape « Relier ») : on demande
     * directement le code, sans écran d'explication (demande de Paul du 14/12/2026 : « c'est cette étape qu'il faut
     * rendre plus simple »).
     */
    fun start(a: Activity, scope: LifecycleCoroutineScope, device: Device, ready: Boolean = false, done: () -> Unit) {
        // Appareil d'enfant trouvé sur le Wi-Fi : son appli est déjà ouverte, on passe directement au code
        if (device.isChildDevice || ready) { Ui.createPinIfNeeded(a) { askCode(a, scope, device, done) }; return }
        AlertDialog.Builder(a)
            .setTitle("Appli TV")
            .setMessage(
                "1. Sur la TV, ouvrez « Contrat parental TV » et donnez les deux autorisations demandées à l'écran.\n" +
                    "2. Appuyez sur « Continuer » : un code s'affiche sur la TV, tapez-le ici."
            )
            .setPositiveButton("Continuer") { _, _ -> Ui.createPinIfNeeded(a) { askCode(a, scope, device, done) } }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun askCode(a: Activity, scope: LifecycleCoroutineScope, device: Device, done: () -> Unit) {
        scope.launch {
            val client = BoxClient(a, device.host, null)
            val child = device.isChildDevice
            val (box, approvalMsg) = runCatching { client.pairStart() }.getOrElse {
                AlertDialog.Builder(a).setTitle(if (child) "L'appareil ne répond pas" else "La TV ne répond pas").setMessage(it.message).setPositiveButton("OK", null).show()
                return@launch
            }
            val input = EditText(a).apply { inputType = InputType.TYPE_CLASS_NUMBER; hint = "Code à 6 chiffres" }
            val box2 = FrameLayout(a).apply { setPadding(Ui.dp(a, 20), 0, Ui.dp(a, 20), 0); addView(input) }
            AlertDialog.Builder(a).setTitle(if (child) "Code affiché sur l'appareil de l'enfant" else "Code affiché sur la TV ($box)")
                .apply { (approvalMsg ?: if (child) box else null)?.let { setMessage(it) } }.setView(box2)
                .setPositiveButton("Relier") { _, _ ->
                    scope.launch {
                        runCatching { client.pairConfirm(input.text.toString()) }
                            .onSuccess { fp -> finish(a, device, fp); done() }
                            .onFailure { e -> AlertDialog.Builder(a).setTitle("Liaison refusée").setMessage(e.message).setPositiveButton("OK", null).show() }
                    }
                }
                .setNegativeButton("Annuler", null).show()
        }
    }

    private suspend fun finish(a: Activity, device: Device, fp: String) {
        device.boxFp = fp
        DeviceStore(a).save(device)
        val ps = ParentalStore(a)
        ps.forgetSync(device.id)
        // Code parent de CE téléphone : la TV l'accepte en plus de celui des autres parents
        BoxLink.sendPinIfNeeded(a, device)
        // La TV a déjà des règles (réglées depuis un autre téléphone) : ce téléphone les récupère telles quelles
        val tvVersion = runCatching { BoxClient.of(a, device).call("status").optLong("rulesVersion") }.getOrDefault(0L)
        val joined = tvVersion > 0 && BoxLink.pullRules(a, device) != null
        if (!joined) {
            // Première TV de la maison : reprise des règles simples déjà réglées sur le téléphone
            val old = ps.rules(device.id)
            val r = ps.boxRules(device.id).takeIf { it.version > 0 } ?: BoxRules(
                enabled = old.enabled, dailyTotalMin = old.dailyTotalMin, bedtimeEnabled = old.bedtimeEnabled,
                bedtimeStart = old.bedtimeStart, bedtimeEnd = old.bedtimeEnd,
                apps = old.perAppMin.mapValues { AppRule(limitMin = it.value) }.toMutableMap()
            )
            BoxLink.stage(a, device, r)
            BoxLink.push(a, device, r)
        }
        BoxLink.sync(a)
        AssistantService.start(a)
        Ui.toast(a, when {
            device.isChildDevice -> if (joined) "Appareil relié : règles récupérées" else "Appareil relié"
            joined -> "Appli TV reliée : règles de la maison récupérées depuis la TV"
            else -> "Appli TV reliée : la TV applique maintenant les règles elle-même"
        })
    }
}
