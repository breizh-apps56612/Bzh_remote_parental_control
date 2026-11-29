package fr.paul.telecommande.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** L'historique sur le téléphone parent : effacement sur les écrans, rapport calculé sur le téléphone. */
class HistoryTest {
    private val h = 3_600_000L
    private val day = 24 * h
    private val now = HistoryReport.startOfDay(1_764_400_000_000L) + 15 * h   // un après-midi

    @Test fun erasedOnly24hAfterEveryPhoneReceivedIt() {
        val l = HistoryLedger()
        l.ack("papa", 10, now - 30 * h)
        l.ack("maman", 8, now - 2 * h)
        assertEquals(0L, l.safeId(setOf("papa", "maman"), now))            // maman l'a reçue il y a 2 h seulement
        assertEquals(10L, l.safeId(setOf("papa"), now))
        assertEquals(8L, l.safeId(setOf("papa", "maman"), now + 23 * h))
        assertEquals(0L, l.safeId(setOf("papa", "nouveau"), now))          // un téléphone sans accusé bloque
        val back = HistoryLedger(l.toJson())
        assertEquals(10L, back.acked("papa"))
        assertEquals(8L, back.safeId(setOf("papa", "maman"), now + 23 * h))
    }

    @Test fun todayIsKeptAndSevenDaysIsTheMaximum() {
        val s = listOf(
            HistSession(1, "yt", "YouTube", now - 9 * day, now - 9 * day + h, "leo"),   // 9 jours, jamais reçue
            HistSession(2, "yt", "YouTube", now - 2 * day, now - 2 * day + h, "leo"),   // reçue
            HistSession(3, "yt", "YouTube", now - 2 * day + 2 * h, now - 2 * day + 3 * h, "leo"),   // pas encore reçue
            HistSession(4, "yt", "YouTube", now - 2 * h, now - h, "leo"))               // aujourd'hui : jamais effacée
        val (gone, lost) = HistoryReport.purgeable(s, 2, now)
        assertEquals(listOf(1L, 2L), gone.map { it.id })
        assertEquals(emptyList<Long>(), lost.map { it.id })                   // 1 ≤ 2 : reçue, pas perdue
        val (gone2, lost2) = HistoryReport.purgeable(s, 0, now)
        assertEquals(listOf(1L), gone2.map { it.id })
        assertEquals(listOf(1L), lost2.map { it.id })                         // 7 jours sans téléphone : perdue
    }

    @Test fun phoneReportMatchesTheScreenReport() {
        val from = HistoryReport.addDays(HistoryReport.startOfDay(now), -6)
        val all = listOf(
            HistSession(1, "yt", "YouTube", from + 18 * h, from + 19 * h, "leo"),
            HistSession(2, "nf", "Netflix", now - 2 * h, now - h, "leo"),
            HistSession(3, "nf", "Netflix", now - 3 * h, now - 2 * h, "zoe"))
        val r = HistoryReport.usage(all, from, now, "leo")
        assertEquals(h, r.getJSONObject("byApp").getLong("yt"))
        assertEquals(h, r.getJSONObject("byApp").getLong("nf"))
        assertEquals("Netflix", r.getJSONObject("labels").getString("nf"))
        assertEquals(7, r.getJSONArray("daily").length())
        assertEquals(h, r.getJSONArray("daily").getLong(0))
        assertEquals(h, r.getJSONArray("daily").getLong(6))
        assertEquals(2, r.getJSONArray("sessions").length())
        assertEquals("leo", r.getString("profile"))
        assertEquals(2 * h, (0 until 24).sumOf { r.getJSONArray("hourly").getLong(it) })
    }

    @Test fun sessionJsonIsChecked() {
        val s = HistSession(5, "yt", "YouTube", now - h, now, "leo")
        assertEquals(s, HistSession.fromJson(s.toJson()))
        assertNull(HistSession.fromJson(org.json.JSONArray().put(1).put("yt").put("").put(now).put(now - 1).put("")))   // fin avant le début
        assertNotNull(HistSession.fromJson(org.json.JSONArray().put(1).put("yt").put("").put(now - 1).put(now).put("")))
        assertTrue(HistoryReport.keepFrom(now) < now - 390 * day)
    }
}
