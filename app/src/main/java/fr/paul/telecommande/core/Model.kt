package fr.paul.telecommande.core

import org.json.JSONObject
import java.util.UUID

/** Touches logiques de la télécommande, traduites par chaque pilote. */
enum class RemoteKey {
    POWER, VOL_UP, VOL_DOWN, MUTE, CH_UP, CH_DOWN,
    UP, DOWN, LEFT, RIGHT, OK, BACK, HOME, MENU, INFO, INPUT, EXIT,
    D0, D1, D2, D3, D4, D5, D6, D7, D8, D9,
    PLAY_PAUSE, STOP, REWIND, FAST_FORWARD,
    RED, GREEN, YELLOW, BLUE,
    GUIDE, LAST_CHANNEL;

    companion object {
        val DIGITS = listOf(D0, D1, D2, D3, D4, D5, D6, D7, D8, D9)
        fun digit(n: Int) = DIGITS[n]
    }
}

enum class DeviceType(val label: String, val needsHost: Boolean, val defaultPort: Int) {
    IR("Infrarouge (émetteur IR du téléphone)", false, 0),
    SAMSUNG("Samsung Smart TV (Tizen, 2016+)", true, 8002),
    LG("LG webOS (2014+)", true, 3000),
    ANDROID_TV("Android TV / Google TV (Sony, Philips, TCL, Hisense, Xiaomi, Chromecast…)", true, 6466),
    ROKU("Roku / TV Roku", true, 8060),
    SONY("Sony Bravia (IRCC-IP, code PSK)", true, 80),
    PHILIPS("Philips (JointSpace, avant 2016)", true, 1925),
    PANASONIC("Panasonic Viera (avant 2019)", true, 55000),
    VESTEL("TV Vestel : Edenwood, Toshiba, Telefunken, Hitachi, JVC… (Smart TV non Android)", true, 56789),
    FREEBOX("Freebox Player (code télécommande réseau)", true, 80),
    KODI("Kodi / LibreELEC / OSMC", true, 8080),
    /** Téléphone ou tablette d'un enfant, avec l'appli « Contrat parental Enfant » (pas de télécommande, seulement le contrat). */
    ENFANT("Téléphone ou tablette d'un enfant", true, fr.paul.telecommande.shared.BoxProtocol.PORT);
}

/** Appareil enregistré par l'utilisateur. Les jetons d'appairage sont stockés ici. */
data class Device(
    val id: String = UUID.randomUUID().toString(),
    var name: String,
    var type: DeviceType,
    var host: String = "",
    var port: Int = type.defaultPort,
    var mac: String = "",
    var irBrand: String = "",
    var token: String = "",     // Samsung token / LG client-key
    var secret: String = "",    // PSK Sony / code Freebox / mot de passe Kodi
    var user: String = "",      // utilisateur Kodi
    var ytScreenId: String = "",       // écran YouTube associé (box Android TV)
    var ytAutoSkipAds: Boolean = true, // appui automatique sur « Passer l'annonce »
    var ytSkipSponsors: Boolean = true, // saut des segments sponsorisés (SponsorBlock)
    var monitorEnabled: Boolean = false, // suivi du temps d'écran en continu
    var boxFp: String = ""              // empreinte épinglée de l'appli Box appairée
) {
    /** Appli de protection appairée (appli Box sur une TV, appli Contrat parental Enfant sur l'appareil d'un enfant). */
    val hasBoxApp get() = (isSmartBox || isChildDevice) && boxFp.isNotBlank()

    /** Fonctions avancées (assistant contextuel) : réservées aux box Android TV / Google TV. */
    val isSmartBox get() = type == DeviceType.ANDROID_TV

    /** Téléphone ou tablette d'un enfant : pas de télécommande, seulement le contrat parental. */
    val isChildDevice get() = type == DeviceType.ENFANT

    /** Les mots pour parler de cet écran dans l'appli (« la TV » ou « l'appareil »). */
    val words get() = ScreenWords(isChildDevice)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("name", name); put("type", type.name); put("host", host)
        put("port", port); put("mac", mac); put("irBrand", irBrand); put("token", token)
        put("secret", secret); put("user", user)
        put("ytScreenId", ytScreenId); put("ytAutoSkipAds", ytAutoSkipAds); put("ytSkipSponsors", ytSkipSponsors)
        put("monitorEnabled", monitorEnabled); put("boxFp", boxFp)
    }

    companion object {
        fun fromJson(o: JSONObject): Device? {
            val type = runCatching { DeviceType.valueOf(o.getString("type")) }.getOrNull() ?: return null
            return Device(
                id = o.optString("id", UUID.randomUUID().toString()),
                name = o.optString("name", type.label),
                type = type,
                host = o.optString("host"),
                port = o.optInt("port", type.defaultPort),
                mac = o.optString("mac"),
                irBrand = o.optString("irBrand"),
                token = o.optString("token"),
                secret = o.optString("secret"),
                user = o.optString("user"),
                ytScreenId = o.optString("ytScreenId"),
                ytAutoSkipAds = o.optBoolean("ytAutoSkipAds", true),
                ytSkipSponsors = o.optBoolean("ytSkipSponsors", true),
                monitorEnabled = o.optBoolean("monitorEnabled", false),
                boxFp = o.optString("boxFp")
            )
        }
    }
}

/** Erreur de pilote. [unreachable] : l'appareil ne répond pas du tout (éteint, veille profonde, hors du Wi-Fi). */
class RemoteException(message: String, cause: Throwable? = null, val unreachable: Boolean = false) : Exception(message, cause)

/**
 * Les mots pour parler de l'écran protégé, avec l'accord qui va avec : « la TV » (appli Box) ou
 * « l'appareil » (téléphone ou tablette d'un enfant). Ex. « Vérifiez que ${w.la} est allumé${w.e}. »
 */
class ScreenWords(child: Boolean) {
    val la = if (child) "l'appareil" else "la TV"
    @get:JvmName("getLaMaj") val La = if (child) "L'appareil" else "La TV"
    val cette = if (child) "cet appareil" else "cette TV"
    @get:JvmName("getCetteMaj") val Cette = if (child) "Cet appareil" else "Cette TV"
    val de = if (child) "de l'appareil" else "de la TV"
    val sur = if (child) "sur l'appareil" else "sur la TV"
    /** « TV injoignable » / « Appareil injoignable » */
    val nom = if (child) "Appareil" else "TV"
    /** « temps de TV » / « temps d'écran » */
    val temps = if (child) "temps d'écran" else "temps de TV"
    @get:JvmName("getTempsMaj") val Temps = if (child) "Temps d'écran" else "Temps de TV"
    /** « toute la TV » / « tout l'appareil » */
    val tout = if (child) "tout l'appareil" else "toute la TV"
    @get:JvmName("getToutMaj") val Tout = if (child) "Tout l'appareil" else "Toute la TV"
    /** « regardé » / « utilisé », et « regardées » / « utilisées » (heures passées devant l'écran) */
    val vu = if (child) "utilisé" else "regardé"
    val vues = if (child) "utilisées" else "regardées"
    /** « Rien de regardé » / « Rien d'utilisé » */
    val rien = if (child) "Rien d'utilisé" else "Rien de regardé"
    val emoji = if (child) "📱" else "📺"
    /** Accord au féminin (la TV) : « allumé${e} » */
    val e = if (child) "" else "e"
}
