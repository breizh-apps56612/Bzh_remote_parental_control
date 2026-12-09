package fr.paul.telecommande.box

import android.app.AppOpsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings

/**
 * Les deux autorisations de la protection, sans accessibilité :
 *  - « Accès aux données d'utilisation » : savoir quelle appli est à l'écran et depuis combien de temps ;
 *  - « Afficher par-dessus d'autres applis » : l'écran « Temps écoulé », le code parent, « Qui regarde ? ».
 * Aucune des deux n'est dans la liste que Play Protect bloque pour les applis installées hors Play Store.
 */
object Permissions {
    fun usage(ctx: Context): Boolean = runCatching {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun overlay(ctx: Context): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 23) runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(false) else true

    fun ready(ctx: Context): Boolean = usage(ctx) && overlay(ctx)
}

/** Démarrage de la TV et mise à jour de l'appli : la protection repart toute seule. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, "android.intent.action.QUICKBOOT_POWERON" ->
                GuardService.start(context)
        }
    }
}
