package fr.paul.telecommande.shared

/**
 * Règles partagées entre plusieurs téléphones. La TV garde la version de référence ; chaque téléphone
 * en garde une copie locale (utilisable TV éteinte) et la renvoie avec la version dont il est parti (« base »).
 */
object RulesSync {
    /**
     * Côté TV : un téléphone qui a modifié une copie dépassée (un autre téléphone est passé entre-temps)
     * est refusé et reçoit la version de la TV. [base] = null : ancien téléphone, accepté comme avant.
     */
    fun isConflict(stored: Long, base: Long?): Boolean = base != null && base > 0 && stored > base

    /** Côté TV : la version ne recule jamais, même si l'horloge du téléphone retarde. */
    fun nextVersion(stored: Long, incoming: Long): Long = if (incoming <= stored) stored + 1 else incoming

    enum class Action { Send, Pull, InSync, Nothing }

    /**
     * Côté téléphone, à chaque reconnexion : [local] = version de la copie locale, [synced] = dernière version
     * connue des deux côtés (0 = jamais synchronisé, nouveau téléphone), [remote] = version de la TV.
     * Un téléphone neuf (aucune copie locale) récupère toujours les règles de la TV si elle en a.
     * Téléphone déjà en service avant le partage (synced = 0) : sa copie part seulement si elle est plus récente.
     */
    fun decide(local: Long, synced: Long, remote: Long): Action {
        val dirty = local > 0 && if (synced == 0L) local > remote else local > synced
        return when {
            dirty -> Action.Send
            remote > 0 && remote != local -> Action.Pull
            remote > 0 -> Action.InSync
            else -> Action.Nothing
        }
    }
}
