package fr.paul.telecommande.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeEndTest {
    private val min = 60_000L

    @Test fun sessionMultimedia() {
        // Épisode de 45 min, position 40 min lue il y a 10 s, en lecture : reste 4 min 50
        assertEquals(4 * min + 50_000, EpisodeEnd.remainingMs(45 * min, 40 * min, 1_000, 11_000, 1f, true))
        // En pause : la position ne bouge pas
        assertEquals(5 * min, EpisodeEnd.remainingMs(45 * min, 40 * min, 1_000, 11_000, 1f, false))
        // Vitesse 1,5
        assertEquals(5 * min - 15_000, EpisodeEnd.remainingMs(45 * min, 40 * min, 1_000, 11_000, 1.5f, true))
        // Fin dépassée : 0, jamais négatif
        assertEquals(0L, EpisodeEnd.remainingMs(45 * min, 45 * min, 1_000, 60_000, 1f, true))
    }

    @Test fun sessionInconnueOuDirect() {
        assertNull(EpisodeEnd.remainingMs(0, 10, 0, 0, 1f, true))                 // pas de durée publiée
        assertNull(EpisodeEnd.remainingMs(-1, 10, 0, 0, 1f, true))
        assertNull(EpisodeEnd.remainingMs(Long.MAX_VALUE, 10, 0, 0, 1f, true))    // direct sans fin
        assertNull(EpisodeEnd.remainingMs(45 * min, -1, 0, 0, 1f, true))          // position inconnue
    }

    @Test fun lecteurNetflix() {
        // Netflix n'affiche que le temps restant à côté de la barre
        assertEquals(42 * min + 10_000, EpisodeEnd.fromPlayerTexts(listOf("42:10")))
        assertEquals(121 * min + 3_000, EpisodeEnd.fromPlayerTexts(listOf("2:01:03")))
    }

    @Test fun lecteurEcouleEtDuree() {
        assertEquals(42 * min + 5_000, EpisodeEnd.fromPlayerTexts(listOf("3:05 / 45:10")))   // YouTube
        assertEquals(42 * min + 5_000, EpisodeEnd.fromPlayerTexts(listOf("3:05", "45:10")))
        assertEquals(12 * min + 3_000, EpisodeEnd.fromPlayerTexts(listOf("33:07", "-12:03")))  // restant signé
        assertEquals(12 * min + 3_000, EpisodeEnd.fromPlayerTexts(listOf("−12:03")))
    }

    @Test fun lecteurSansDuree() {
        assertNull(EpisodeEnd.fromPlayerTexts(emptyList()))
        assertNull(EpisodeEnd.fromPlayerTexts(listOf("Saison 2 · Épisode 4", "Lecture")))
        assertNull(EpisodeEnd.fromPlayerTexts(listOf("12:75")))   // pas une durée
        // Heures de la journée d'un bandeau de direct : ignorées
        assertNull(EpisodeEnd.fromPlayerTexts(listOf("20:50 - 22:30")))
        assertNull(EpisodeEnd.fromPlayerTexts(listOf("Fin à 22:15")))
        assertEquals(42 * min + 10_000, EpisodeEnd.fromPlayerTexts(listOf("Fin à 22:15", "42:10")))
    }

    @Test fun echeance() {
        val now = 1_000_000L; val cap = now + 10 * min
        // Fin dans 4 min : coupure à la fin + marge
        assertEquals(now + 4 * min + EpisodeEnd.MARGIN_MS, EpisodeEnd.deadline(now, cap, 4 * min))
        assertTrue(EpisodeEnd.fits(now, cap, 4 * min))
        // Fin dans 25 min : l'attente maximale du parent l'emporte
        assertEquals(cap, EpisodeEnd.deadline(now, cap, 25 * min))
        assertFalse(EpisodeEnd.fits(now, cap, 25 * min))
        // Fin inconnue : attente maximale
        assertEquals(cap, EpisodeEnd.deadline(now, cap, null))
        assertFalse(EpisodeEnd.fits(now, cap, null))
    }
}
