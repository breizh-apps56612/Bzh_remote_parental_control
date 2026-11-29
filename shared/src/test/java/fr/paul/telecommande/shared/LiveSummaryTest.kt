package fr.paul.telecommande.shared

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Le temps d'écran en direct : événements « minutes » des écrans réunis sur le téléphone du parent. */
class LiveSummaryTest {
    private val now = 1_764_400_000_000L   // fin novembre 2026
    private val kids = mapOf("leo" to ("Léo" to "🦖"), "zoe" to ("Zoé" to "🦄"))

    private fun ev(profile: String, watching: Boolean, usage: JSONObject, label: String = "YouTube") =
        LiveFeed.event(now, if (profile.isBlank()) null else Profile(id = profile, name = kids[profile]?.first ?: profile), "pkg", label, watching, usage)

    private fun u(ms: Long, family: Long, left: Long, bonus: Long = 0) =
        JSONObject().put("ms", ms).put("family", family).put("left", left).put("familyBonus", bonus)

    @Test fun feedSendsEachMinuteAndOnChange() {
        val f = LiveFeed()
        assertTrue(f.due(0, "leo|yt|1", true))
        assertFalse(f.due(30_000, "leo|yt|1", true))
        assertTrue(f.due(60_000, "leo|yt|1", true))          // une minute d'utilisation
        assertTrue(f.due(61_000, "leo||1", false))           // fin de séance : tout de suite
        assertFalse(f.due(200_000, "leo||1", false))         // rien ne s'écoule : rien à dire
        f.soon()
        assertTrue(f.due(201_000, "leo||1", false))          // bonus, téléphone abonné…
        assertTrue(f.due(202_000, "leo||2", false))          // règles changées
    }

    @Test fun bestScreenGivesTheTimeAndWatchingScreenIsNamed() {
        // La TV connaît Léo : 20 min sur elle + 10 min sur la tablette ; la tablette n'a pas encore reçu la TV
        val tv = LiveSummary.Report("TV du salon", ev("leo", true, JSONObject().put("leo", u(20 * 60_000, 10 * 60_000, 30 * 60_000))
            .put("zoe", u(0, 0, 45 * 60_000))), now - 10_000)
        val tab = LiveSummary.Report("Tablette de Léo", ev("", false, JSONObject().put("leo", u(10 * 60_000, 0, 50 * 60_000))), now - 5_000)
        val out = LiveSummary.children(listOf(tv, tab), kids, now).associateBy { it.id }
        val leo = out.getValue("leo")
        assertEquals(30 * 60_000L, leo.usedMs)
        assertEquals(30 * 60_000L, leo.leftMs)
        assertEquals(60 * 60_000L, leo.allowedMs)
        assertEquals("TV du salon", leo.device)
        assertEquals("YouTube", leo.app)
        assertNull(out.getValue("zoe").device)
        assertEquals("Léo 30 min sur 1 h · Zoé 0 min sur 45 min", LiveSummary.line(listOf(leo, out.getValue("zoe"))))
    }

    @Test fun silentScreenIsNotWatchingAnymoreAndOldDayIsIgnored() {
        val tv = LiveSummary.Report("TV", ev("leo", true, JSONObject().put("leo", u(5 * 60_000, 0, -1))), now - 10 * 60_000)
        val leo = LiveSummary.children(listOf(tv), kids, now).first { it.id == "leo" }
        assertNull(leo.device)                               // vu il y a 10 min : plus « en ce moment »
        assertEquals(5 * 60_000L, leo.usedMs)                // mais sa dernière minute connue reste affichée
        assertNull(leo.leftMs)                               // sans limite
        val yesterday = LiveSummary.Report("TV", JSONObject(tv.ev.toString()).put("day", 20000101), now)
        assertEquals(0L, LiveSummary.children(listOf(yesterday), kids, now).first { it.id == "leo" }.usedMs)
    }

    @Test fun alertsOncePerDay() {
        fun child(used: Long, left: Long?, watching: Boolean, bonus: Long = 0) =
            LiveSummary.Child("leo", "Léo", "🦖", used, left, if (watching) "TV" else null, null, now, bonus)
        val a = LiveSummary.alerts(child(50, 11 * 60_000L, true), child(51, 9 * 60_000L, true), emptySet(), false)
        assertEquals(listOf(LiveSummary.Alert.SOON), a)
        assertTrue(LiveSummary.alerts(null, child(51, 9 * 60_000L, true), setOf(LiveSummary.Alert.SOON), false).isEmpty())
        assertEquals(listOf(LiveSummary.Alert.LIMIT), LiveSummary.alerts(null, child(60, 0, true), setOf(LiveSummary.Alert.SOON), false))
        assertEquals(listOf(LiveSummary.Alert.BONUS), LiveSummary.alerts(child(60, 0, false), child(60, 15 * 60_000L, false, 15 * 60_000L), setOf(LiveSummary.Alert.LIMIT), false))
        assertEquals(listOf(LiveSummary.Alert.CURFEW), LiveSummary.alerts(null, child(1, null, true), emptySet(), true))
    }
}
