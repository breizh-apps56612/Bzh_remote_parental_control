package fr.paul.telecommande.shared

/**
 * Heure de confiance de la TV, contre l'astuce classique de l'enfant : changer l'heure ou la date dans les Paramètres
 * pour sortir du couvre-feu ou remettre à zéro le temps du jour.
 *
 * On compare l'horloge murale (modifiable) au temps écoulé depuis le démarrage (impossible à modifier).
 * Un écart de plus de [TOLERANCE_MS] entre deux mesures = l'heure a sauté.
 *  - Heure réglée à la main ([autoTime] faux) : le saut est compensé, l'heure de confiance continue comme si de rien n'était.
 *  - Heure du réseau ([autoTime] vrai) : le saut vient du réseau (mise à l'heure après démarrage) ; on fait confiance
 *    au réseau et on oublie toute compensation.
 * La compensation est gardée d'un démarrage à l'autre ([offsetMs] est enregistré par l'appli).
 * Classe pure (sans Android) : testée avec une horloge simulée.
 */
class ClockGuard(var offsetMs: Long = 0L) {

    data class Jump(val deltaMs: Long, val manual: Boolean)

    private var lastWall = Long.MIN_VALUE
    private var lastElapsed = 0L

    /** À appeler régulièrement. Renvoie le saut détecté depuis la mesure précédente, ou null. */
    fun observe(wall: Long, elapsed: Long, autoTime: Boolean): Jump? {
        val first = lastWall == Long.MIN_VALUE || elapsed < lastElapsed   // première mesure ou redémarrage
        val drift = if (first) 0L else (wall - lastWall) - (elapsed - lastElapsed)
        lastWall = wall; lastElapsed = elapsed
        if (autoTime) {
            // Heure du réseau : c'est elle qui fait foi. Une compensation d'un ancien réglage manuel n'a plus lieu d'être.
            val hadOffset = offsetMs != 0L
            offsetMs = 0L
            return if (!first && kotlin.math.abs(drift) > TOLERANCE_MS || hadOffset) Jump(drift, manual = false) else null
        }
        if (first || kotlin.math.abs(drift) <= TOLERANCE_MS) return null
        offsetMs += drift
        // Compensation plafonnée : au-delà d'un an d'écart, l'heure de la TV était sans doute fausse au départ (pile, usine)
        if (kotlin.math.abs(offsetMs) > MAX_OFFSET_MS) offsetMs = 0L
        return Jump(drift, manual = true)
    }

    /** Heure de confiance correspondant à l'heure murale [wall]. */
    fun now(wall: Long): Long = wall - offsetMs

    companion object {
        const val TOLERANCE_MS = 2 * 60_000L
        const val MAX_OFFSET_MS = 365L * 24 * 3600_000
    }
}
