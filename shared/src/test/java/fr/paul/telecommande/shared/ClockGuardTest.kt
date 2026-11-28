package fr.paul.telecommande.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * Contournements par l'enfant avec une horloge simulée : l'émulateur du banc refuse de changer l'heure,
 * donc le banc teste ici, à chaque build, ce que fait la Box quand l'heure de la TV est modifiée.
 */
class ClockGuardTest {
    private val min = 60_000L
    private val h = 60 * min
    private val tz = TimeZone.getTimeZone("Europe/Paris")

    /** Horloge simulée : heure murale (modifiable par l'enfant) + temps écoulé depuis le démarrage (non modifiable). */
    private class Tv(var wall: Long) {
        var elapsed = 10 * 60_000L
        fun passe(ms: Long) { wall += ms; elapsed += ms }
        fun regleHeure(nouvelle: Long) { wall = nouvelle }
    }

    private fun at(y: Int, mo: Int, d: Int, hh: Int, mm: Int) = Calendar.getInstance(tz).apply {
        clear(); set(y, mo - 1, d, hh, mm)
    }.timeInMillis
    private fun minuteOfDay(t: Long) = Calendar.getInstance(tz).apply { timeInMillis = t }.let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
    private fun day(t: Long) = Calendar.getInstance(tz).apply { timeInMillis = t }.get(Calendar.DAY_OF_YEAR)

    @Test fun heureNormaleSansSaut() {
        val tv = Tv(at(2026, 11, 28, 15, 0)); val g = ClockGuard()
        repeat(100) { assertNull(g.observe(tv.wall, tv.elapsed, autoTime = false)); tv.passe(30_000) }
        assertEquals(tv.wall, g.now(tv.wall))
    }

    @Test fun reculerLHeurePourSortirDuCouvreFeu() {
        // 21 h 30, couvre-feu 21 h → 7 h : l'enfant remet la TV à 18 h
        val rules = BoxRules(enabled = true, bedtimeEnabled = true, bedtimeStart = 21 * 60, bedtimeEnd = 7 * 60)
        val tv = Tv(at(2026, 11, 28, 21, 30)); val g = ClockGuard()
        g.observe(tv.wall, tv.elapsed, false); tv.passe(5_000)
        tv.regleHeure(at(2026, 11, 28, 18, 0))
        val j = g.observe(tv.wall, tv.elapsed, false)
        assertNotNull(j); assertTrue(j!!.manual)
        val v = RulesEngine.evaluate(rules, "YouTube", null, UsageContext(minuteOfDay(g.now(tv.wall)), 5, 0, 0))
        assertTrue("toujours le couvre-feu", v is Verdict.Block && v.kind == Verdict.KIND_BEDTIME)
        // Sans le garde, l'heure murale aurait laissé passer
        assertTrue(RulesEngine.evaluate(rules, "YouTube", null, UsageContext(minuteOfDay(tv.wall), 5, 0, 0)) !is Verdict.Block)
    }

    @Test fun avancerAuLendemainNeRemetPasLeTempsAZero() {
        val tv = Tv(at(2026, 11, 28, 16, 0)); val g = ClockGuard()
        g.observe(tv.wall, tv.elapsed, false); tv.passe(10_000)
        tv.regleHeure(at(2026, 11, 29, 9, 0))
        g.observe(tv.wall, tv.elapsed, false)
        assertEquals("même jour pour la Box", day(at(2026, 11, 28, 16, 0)), day(g.now(tv.wall)))
        assertEquals(16 * 60, minuteOfDay(g.now(tv.wall)))
    }

    @Test fun plusieursChangementsSuccessifs() {
        val tv = Tv(at(2026, 11, 28, 20, 0)); val g = ClockGuard()
        g.observe(tv.wall, tv.elapsed, false)
        for (k in 1..5) { tv.passe(60_000); tv.regleHeure(tv.wall + (if (k % 2 == 0) -3 else 7) * h); g.observe(tv.wall, tv.elapsed, false) }
        assertEquals(at(2026, 11, 28, 20, 5), g.now(tv.wall))
    }

    @Test fun compensationGardeeApresRedemarrage() {
        val tv = Tv(at(2026, 11, 28, 21, 30)); val g = ClockGuard()
        g.observe(tv.wall, tv.elapsed, false); tv.passe(5_000); tv.regleHeure(tv.wall - 4 * h); g.observe(tv.wall, tv.elapsed, false)
        // Redémarrage : temps écoulé remis à zéro, l'appli relit la compensation enregistrée
        val g2 = ClockGuard(g.offsetMs); tv.elapsed = 20_000; tv.passe(60_000)
        assertNull(g2.observe(tv.wall, tv.elapsed, false))
        assertEquals(at(2026, 11, 28, 21, 31), g2.now(tv.wall) / min * min)
    }

    @Test fun heureDuReseauFaitFoi() {
        // Mise à l'heure par le réseau après le démarrage : pas une triche, aucune compensation
        val tv = Tv(at(2026, 1, 1, 0, 0)); val g = ClockGuard()
        g.observe(tv.wall, tv.elapsed, true); tv.passe(5_000); tv.regleHeure(at(2026, 11, 28, 15, 0))
        val j = g.observe(tv.wall, tv.elapsed, true)
        assertNotNull(j); assertTrue(!j!!.manual)
        assertEquals(tv.wall, g.now(tv.wall))
    }

    @Test fun retourALHeureDuReseauOublieLaCompensation() {
        val tv = Tv(at(2026, 11, 28, 21, 30)); val g = ClockGuard()
        g.observe(tv.wall, tv.elapsed, false); tv.passe(5_000); tv.regleHeure(tv.wall - 3 * h); g.observe(tv.wall, tv.elapsed, false)
        tv.passe(5_000); tv.regleHeure(at(2026, 11, 28, 21, 31))
        g.observe(tv.wall, tv.elapsed, true)
        assertEquals(0L, g.offsetMs); assertEquals(tv.wall, g.now(tv.wall))
    }

    @Test fun passageDeMinuitNormal() {
        // 23 h 58 → 0 h 02 sans triche : le jour change vraiment, le temps du jour repart à zéro
        val tv = Tv(at(2026, 11, 28, 23, 58)); val g = ClockGuard()
        repeat(8) { assertNull(g.observe(tv.wall, tv.elapsed, false)); tv.passe(30_000) }
        assertEquals(day(at(2026, 11, 29, 0, 2)), day(g.now(tv.wall)))
    }

    @Test fun petitsEcartsIgnores() {
        val tv = Tv(at(2026, 11, 28, 15, 0)); val g = ClockGuard()
        g.observe(tv.wall, tv.elapsed, false); tv.passe(30_000); tv.wall += 90_000   // dérive de 1 min 30 : ignorée
        assertNull(g.observe(tv.wall, tv.elapsed, false)); assertEquals(0L, g.offsetMs)
    }
}
