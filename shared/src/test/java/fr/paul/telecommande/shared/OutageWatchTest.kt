package fr.paul.telecommande.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Téléphone du parent : alerte quand la TV est allumée mais que l'appli Box est arrêtée (arrêt forcé, accessibilité coupée). */
class OutageWatchTest {
    private val s = 1_000L

    @Test fun appliBoxArreteeAlerteApres2Minutes() {
        val w = OutageWatch()
        var t = 0L; var alertes = 0
        while (t <= 300 * s) { if (w.failure(refused = true, now = t)) alertes++; t += 15 * s }
        assertEquals("une seule alerte par coupure", 1, alertes)
    }

    @Test fun pasDAlerteAvant2Minutes() {
        val w = OutageWatch()
        for (t in 0L..105L step 15) assertFalse(w.failure(true, t * s))
    }

    @Test fun tvEteinteJamaisDAlerte() {
        val w = OutageWatch()
        for (t in 0L..3600L step 15) assertFalse(w.failure(refused = false, now = t * s))
    }

    @Test fun majDeLAppliBoxCourteSansAlerte() {
        // Mise à jour de l'appli Box : 40 s de refus puis retour
        val w = OutageWatch()
        for (t in 0L..40L step 10) assertFalse(w.failure(true, t * s))
        assertFalse(w.success())
        for (t in 100L..140L step 10) assertFalse(w.failure(true, t * s))
    }

    @Test fun retourApresAlerte() {
        val w = OutageWatch()
        assertFalse(w.failure(true, 0)); assertTrue(w.failure(true, 130 * s))
        assertTrue("protection de retour signalée", w.success())
        assertFalse(w.success())
        // Nouvelle coupure : nouvelle alerte
        assertFalse(w.failure(true, 1000 * s)); assertTrue(w.failure(true, 1121 * s))
    }

    @Test fun refusDetecteDansLesCauses() {
        assertTrue(OutageWatch.isRefused(java.net.ConnectException("failed to connect to /192.168.1.20 (port 7363): connect failed: ECONNREFUSED")))
        assertTrue(OutageWatch.isRefused(RuntimeException("x", java.io.IOException("Connection refused"))))
        assertFalse(OutageWatch.isRefused(java.net.SocketTimeoutException("connect timed out")))
        assertFalse("TV éteinte", OutageWatch.isRefused(java.net.ConnectException("failed to connect to /192.168.1.20 (port 7363): connect failed: EHOSTUNREACH (No route to host)")))
        assertFalse(OutageWatch.isRefused(null))
    }
}
