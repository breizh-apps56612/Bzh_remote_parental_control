package fr.paul.telecommande.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import fr.paul.telecommande.core.DeviceStore

/** Relance le lien avec les écrans protégés (direct, demandes) après un redémarrage du téléphone. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (DeviceStore(context).all().any { it.hasBoxApp }) AssistantService.start(context)
    }
}
