package fr.paul.telecommande.shared

/**
 * Côté téléphone du parent : la TV est allumée mais l'appli Box ne répond plus (arrêt forcé, accessibilité coupée…).
 *
 * Une TV éteinte ou hors du Wi-Fi ne répond pas du tout (délai dépassé). Une TV allumée dont l'appli Box est arrêtée
 * répond « connexion refusée » : c'est ce signe-là, vu sans interruption pendant [alertAfterMs], qui déclenche l'alerte.
 * Une seule alerte par coupure ; [success] dit si la protection revient après une alerte.
 * Classe pure (sans Android) : testée avec une horloge simulée.
 */
class OutageWatch(private val alertAfterMs: Long = 120_000L) {
    private var since = -1L      // début des refus, -1 = aucun refus en cours
    private var alerted = false

    /** Échec de connexion. [refused] = la TV a refusé la connexion. Renvoie true s'il faut prévenir le parent maintenant. */
    @Synchronized fun failure(refused: Boolean, now: Long): Boolean {
        if (!refused) { if (!alerted) since = -1L; return false }   // TV éteinte, en veille profonde ou hors du Wi-Fi
        if (since < 0L) since = now
        if (!alerted && now - since >= alertAfterMs) { alerted = true; return true }
        return false
    }

    /** Connexion réussie. Renvoie true si une alerte avait été envoyée (la protection est de retour). */
    @Synchronized fun success(): Boolean { val was = alerted; since = -1L; alerted = false; return was }

    companion object {
        /** « Connexion refusée » dans la chaîne des causes d'une erreur réseau. */
        fun isRefused(e: Throwable?): Boolean {
            var t = e; var n = 0
            while (t != null && n++ < 8) {
                // Android lève ConnectException pour toute erreur de connexion (EHOSTUNREACH quand la TV est éteinte…) :
                // seul le refus prouve que la TV est allumée
                val m = t.message ?: ""
                if (m.contains("ECONNREFUSED") || m.contains("Connection refused", ignoreCase = true)) return true
                t = t.cause
            }
            return false
        }
    }
}
