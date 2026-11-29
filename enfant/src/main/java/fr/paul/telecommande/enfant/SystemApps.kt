package fr.paul.telecommande.enfant

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager

/**
 * Applis qui ne comptent jamais comme du temps d'écran et ne sont jamais bloquées sur l'appareil de l'enfant :
 * l'écran d'accueil, le clavier, l'interface du système, et ce qui doit toujours marcher sur un téléphone
 * (appeler et répondre, SMS, réveil, appels d'urgence). Les Paramètres et l'installation d'applis sont à part :
 * ils sont protégés par le code parent.
 */
object SystemApps {
    /** Fenêtres passagères du système : jamais « l'appli à l'écran ». */
    val TRANSIENT = setOf("com.android.systemui", "android")

    /** Appels (y compris l'écran d'appel en cours), urgences : connus d'avance, quelle que soit l'appli choisie. */
    private val CALLS = setOf(
        "com.android.dialer", "com.google.android.dialer", "com.android.incallui", "com.android.server.telecom",
        "com.android.phone", "com.samsung.android.dialer", "com.samsung.android.incallui", "com.android.emergency",
        "com.google.android.apps.safetyhub", "com.android.contacts", "com.google.android.contacts",
        "com.samsung.android.app.contacts", "com.android.cellbroadcastreceiver", "com.google.android.cellbroadcastreceiver"
    )

    private fun handlers(c: Context, i: Intent) =
        runCatching { c.packageManager.queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName } }.getOrDefault(emptyList())

    /**
     * Appeler et répondre, les SMS, le réveil : toujours possibles, et rien ne les recouvre à l'écran
     * (ni l'écran de blocage, ni « Qui utilise la tablette ? », ni le pavé du code parent).
     */
    fun comms(c: Context): Set<String> {
        val dialers = handlers(c, Intent(Intent.ACTION_DIAL)) +
            listOfNotNull(runCatching { (c.getSystemService(Context.TELECOM_SERVICE) as TelecomManager).defaultDialerPackage }.getOrNull())
        val sms = handlers(c, Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"))).take(3) +
            listOfNotNull(runCatching { Telephony.Sms.getDefaultSmsPackage(c) }.getOrNull())
        val clocks = handlers(c, Intent(AlarmClock.ACTION_SHOW_ALARMS))
        return (dialers + sms + clocks + CALLS).toSet()
    }

    /** Ce qui ne compte pas et n'est jamais bloqué sur cet appareil (calculé une fois au démarrage de la protection). */
    fun exempt(c: Context, comms: Set<String>): Set<String> {
        val homes = handlers(c, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        val dreams = runCatching { c.packageManager.queryIntentServices(Intent("android.service.dreams.DreamService"), 0).map { it.serviceInfo.packageName } }.getOrDefault(emptyList())
        val imes = runCatching { (c.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).enabledInputMethodList.map { it.packageName } }.getOrDefault(emptyList())
        return (homes + comms + dreams + imes + TRANSIENT + c.packageName).toSet()
    }

    /** Applis de l'appareil qu'on peut ouvrir (pour régler leurs limites depuis le téléphone du parent). */
    fun launchable(c: Context, exempt: Set<String>): List<String> {
        val pm = c.packageManager
        val pkgs = LinkedHashSet<String>()
        runCatching { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).forEach { pkgs += it.activityInfo.packageName } }
        return pkgs.filter { it !in exempt && !fr.paul.telecommande.shared.ProtectedApps.isSettings(it) && !isInstaller(it) }
    }

    /**
     * Paramètres du système, y compris ceux d'un fabricant : Xiaomi range « Autorisations » et le démarrage auto dans
     * son centre de sécurité, Huawei dans son gestionnaire, Samsung l'entretien de l'appareil.
     */
    fun isSettings(pkg: String): Boolean = fr.paul.telecommande.shared.ProtectedApps.isSettings(pkg) || pkg.lowercase() in VENDOR_SETTINGS

    private val VENDOR_SETTINGS = setOf("com.miui.securitycenter", "com.huawei.systemmanager", "com.samsung.android.lool",
        "com.coloros.safecenter", "com.oplus.safecenter", "com.vivo.permissionmanager", "com.iqoo.secure")

    /** Installation et désinstallation d'applis. */
    fun isInstaller(pkg: String): Boolean = fr.paul.telecommande.shared.ProtectedApps.isInstaller(pkg)

    /** Ouvre l'appli Téléphone (appeler un parent), sans numéro : l'enfant choisit. */
    fun openDialer(c: Context) {
        runCatching { c.startActivity(Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** Ce téléphone sait-il appeler ? (une tablette Wi-Fi ne le sait pas : on n'affiche pas « Appeler un parent ») */
    fun canCall(c: Context): Boolean = c.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) &&
        Intent(Intent.ACTION_DIAL).resolveActivity(c.packageManager) != null
}
