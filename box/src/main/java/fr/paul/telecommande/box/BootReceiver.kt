package fr.paul.telecommande.box

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Démarrage de la box et mise à jour de l'appli TV : la protection repart toute seule (Box 1.6.0, service de premier
 * plan ; avant, Android relançait le service d'accessibilité).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        GuardService.start(context)
    }
}
