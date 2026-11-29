package fr.paul.telecommande.shared

import org.json.JSONObject

/**
 * Codes parent de la TV : un par téléphone appairé (empreinte du téléphone → empreinte du code).
 * Chaque parent garde son propre code ; sur la TV, le code de n'importe quel téléphone appairé est accepté.
 * Les règles, elles, sont communes : elles ne contiennent plus de code parent.
 */
object PhonePins {
    fun parse(s: String?): Map<String, String> = runCatching {
        val o = JSONObject(s ?: "{}")
        o.keys().asSequence().associateWith { o.getString(it) }.filterValues { it.isNotBlank() }
    }.getOrDefault(emptyMap())

    fun serialize(m: Map<String, String>): String = JSONObject(m.filterValues { it.isNotBlank() }).toString()

    /** [legacy] : code unique des versions d'avant (dans les règles), accepté tant qu'aucun téléphone n'a envoyé le sien. */
    fun hasPin(pins: Map<String, String>, legacy: String): Boolean = pins.values.any { it.isNotBlank() } || legacy.isNotBlank()

    fun matches(pins: Map<String, String>, legacy: String, pinHash: String): Boolean {
        if (pinHash.isBlank()) return false
        // Comparaison de toutes les empreintes, sans sortir à la première trouvée
        var ok = false
        for (h in pins.values + legacy) if (h.isNotBlank() && BoxProtocol.safeEquals(h, pinHash)) ok = true
        return ok
    }

    /** Code d'un téléphone enregistré (vide = ignoré : un téléphone ne peut pas retirer le code de la TV). */
    fun set(pins: Map<String, String>, phoneFp: String, pinHash: String): Map<String, String> =
        if (pinHash.isBlank() || phoneFp.isBlank()) pins else pins + (phoneFp to pinHash)

    /** Ne garde que les codes des téléphones encore appairés. */
    fun prune(pins: Map<String, String>, phones: Set<String>): Map<String, String> = pins.filterKeys { it in phones }

    /** Ce que fait le bouton « Espace parent » de l'appareil protégé. */
    enum class ParentSpace {
        /** Mise en route : aucun téléphone de parent relié, le menu sert à finir l'installation. */
        OPEN,
        /** Cas normal : le code parent est demandé. */
        ASK_PIN,
        /** Un parent est relié mais son code n'est pas encore arrivé : rien ne s'ouvre (l'enfant pourrait retirer le parent). */
        REFUSE
    }

    fun parentSpace(hasPin: Boolean, pairedPhones: Int): ParentSpace = when {
        hasPin -> ParentSpace.ASK_PIN
        pairedPhones <= 0 -> ParentSpace.OPEN
        else -> ParentSpace.REFUSE
    }
}
