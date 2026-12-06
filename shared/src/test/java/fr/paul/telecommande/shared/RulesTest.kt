package fr.paul.telecommande.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    private val min = 60_000L
    private fun ctx(minute: Int = 15 * 60, day: Int = 2, used: Long = 0, total: Long = 0, bonus: Long = 0, totalBonus: Long = 0) =
        UsageContext(minute, day, used, total, bonus, totalBonus)

    @Test fun usedAndLeftAddUpToTheLimit() {
        val used = 5 * min + 2_000   // 5 min 02 s sur 1 h
        assertEquals("5 min", RulesEngine.fmtUsed(used))
        assertEquals("55 min", RulesEngine.fmt(60 * min - used))
        assertEquals("0 min", RulesEngine.fmtUsed(40_000))
        assertEquals("1 h 05", RulesEngine.fmtUsed(65 * min + 59_000))
    }

    @Test fun disabledAllowsEverything() {
        val r = BoxRules(enabled = false, apps = mutableMapOf("yt" to AppRule(blocked = true)))
        assertEquals(Verdict.Allowed, RulesEngine.evaluate(r, "YouTube", r.apps["yt"], ctx()))
    }

    @Test fun blockedAppCannotRequest() {
        val r = BoxRules(enabled = true, apps = mutableMapOf("yt" to AppRule(blocked = true)))
        val v = RulesEngine.evaluate(r, "YouTube", r.apps["yt"], ctx()) as Verdict.Block
        assertFalse(v.canRequest)
    }

    @Test fun perAppLimitWarnThenBlockAndBonus() {
        val rule = AppRule(limitMin = 45)
        val r = BoxRules(enabled = true, apps = mutableMapOf("yt" to rule))
        assertEquals(Verdict.Allowed, RulesEngine.evaluate(r, "YouTube", rule, ctx(used = 30 * min)))
        val w = RulesEngine.evaluate(r, "YouTube", rule, ctx(used = 42 * min)) as Verdict.Warn
        assertEquals(3 * min, w.remainingMs)
        assertTrue(RulesEngine.evaluate(r, "YouTube", rule, ctx(used = 45 * min)) is Verdict.Block)
        // 15 minutes accordées depuis le téléphone
        assertTrue(RulesEngine.evaluate(r, "YouTube", rule, ctx(used = 45 * min, bonus = 15 * min)) !is Verdict.Block)
    }

    @Test fun totalBonusDuringNetflixAlsoExtendsNetflix() {
        // Netflix 30 min par jour, 1 h de TV en tout ; le parent donne +15 min pendant que Netflix est à l'écran
        val nf = AppRule(limitMin = 30)
        val r = BoxRules(enabled = true, dailyTotalMin = 60, apps = mutableMapOf("nf" to nf))
        // Pas encore à la limite de Netflix (20 min sur 30) : Netflix gagne aussi 15 min
        assertEquals(15 * min, RulesEngine.appShareOfBonus(r, "Netflix", nf, ctx(used = 20 * min, total = 50 * min, totalBonus = 15 * min), 15 * min))
        // Déjà au-delà (32 min, coupée) : 15 min + les 2 min de dépassement, pour avoir vraiment 15 min
        assertEquals(17 * min, RulesEngine.appShareOfBonus(r, "Netflix", nf, ctx(used = 32 * min, total = 50 * min, totalBonus = 15 * min), 15 * min))
        val after = ctx(used = 32 * min, total = 50 * min, bonus = 17 * min, totalBonus = 15 * min)
        assertTrue(RulesEngine.evaluate(r, "Netflix", nf, after) !is Verdict.Block)
        // Appli sans limite propre, ou bloquée : rien à allonger
        assertEquals(null, RulesEngine.appShareOfBonus(r, "YouTube", null, ctx(), 15 * min))
        assertEquals(null, RulesEngine.appShareOfBonus(r, "Jeu", AppRule(blocked = true), ctx(), 15 * min))
    }

    @Test fun scheduleDaysAndHours() {
        val weekend = AppRule(days = 0x60)                       // samedi + dimanche
        val r = BoxRules(enabled = true, apps = mutableMapOf("yt" to weekend))
        assertTrue(RulesEngine.evaluate(r, "YouTube", weekend, ctx(day = 2)) is Verdict.Block)   // mercredi
        assertEquals(Verdict.Allowed, RulesEngine.evaluate(r, "YouTube", weekend, ctx(day = 5)))
        val afternoon = AppRule(from = 16 * 60, to = 19 * 60)
        assertTrue(RulesEngine.evaluate(r, "YouTube", afternoon, ctx(minute = 10 * 60)) is Verdict.Block)
        assertEquals(Verdict.Allowed, RulesEngine.evaluate(r, "YouTube", afternoon, ctx(minute = 17 * 60)))
        assertEquals("le week-end", RulesEngine.daysLabel(0x60))
        assertEquals("en semaine", RulesEngine.daysLabel(0x1F))
    }

    @Test fun bedtimeAcrossMidnightAndTotal() {
        val r = BoxRules(enabled = true, bedtimeEnabled = true, bedtimeStart = 21 * 60, bedtimeEnd = 7 * 60, dailyTotalMin = 120)
        assertTrue(RulesEngine.evaluate(r, "TV", null, ctx(minute = 22 * 60)) is Verdict.Block)
        assertTrue(RulesEngine.evaluate(r, "TV", null, ctx(minute = 6 * 60 + 30)) is Verdict.Block)
        assertEquals(Verdict.Allowed, RulesEngine.evaluate(r, "TV", null, ctx(minute = 8 * 60)))
        assertTrue(RulesEngine.evaluate(r, "TV", null, ctx(total = 120 * min)) is Verdict.Block)
        assertEquals(Verdict.Allowed, RulesEngine.evaluate(r, "TV", null, ctx(total = 120 * min, totalBonus = 30 * min)).let {
            if (it is Verdict.Warn) Verdict.Allowed else it
        })
    }

    @Test fun rulesJsonRoundTrip() {
        val r = BoxRules(enabled = true, dailyTotalMin = 90, apps = mutableMapOf("a" to AppRule(30, 0x1F, 600, 1080), "b" to AppRule()),
            pinHash = BoxProtocol.pinHash("1234"), version = 7)
        val back = BoxRules.fromJson(org.json.JSONObject(r.toJson().toString()))
        assertEquals(r.copy(apps = mutableMapOf("a" to AppRule(30, 0x1F, 600, 1080))), back)   // règles vides non transmises
    }

    @Test fun pairingProofBindsBothCertificates() {
        val p = BoxProtocol.proof("123456", "aa", "bb")
        assertEquals(64, p.length)
        assertTrue(BoxProtocol.safeEquals(p, BoxProtocol.proof("123456", "aa", "bb")))
        assertNotEquals(p, BoxProtocol.proof("123457", "aa", "bb"))   // mauvais code
        assertNotEquals(p, BoxProtocol.proof("123456", "aa", "cc"))   // box usurpée (MITM)
        assertEquals(6, BoxProtocol.newPairingCode().length)
    }

    /** Bug signalé : temps total ET limite de l'appli dépassés → accepter ne levait que le premier, la TV redemandait. */
    @Test fun oneApprovalLiftsEveryBlockingRule() {
        val rule = AppRule(limitMin = 45)
        val r = BoxRules(enabled = true, dailyTotalMin = 60, apps = mutableMapOf("nf" to rule))
        val c = ctx(used = 50 * min, total = 61 * min)
        val first = RulesEngine.evaluate(r, "Netflix", rule, c) as Verdict.Block
        assertEquals(Verdict.KIND_TOTAL, first.kind)
        // Ancien comportement : on n'accordait que le temps total → la limite de l'appli bloquait aussitôt
        assertTrue(RulesEngine.evaluate(r, "Netflix", rule, c.copy(totalBonusMs = 30 * min)) is Verdict.Block)
        val kinds = RulesEngine.grantsToLift(r, "Netflix", rule, c, 30 * min)
        assertEquals(listOf(Verdict.KIND_TOTAL, Verdict.KIND_APP), kinds)
        assertTrue(RulesEngine.evaluate(r, "Netflix", rule, c.copy(totalBonusMs = 30 * min, bonusMs = 30 * min)) !is Verdict.Block)
    }

    @Test fun approvalAtBedtimeAlsoLiftsLimits() {
        val rule = AppRule(limitMin = 45)
        val r = BoxRules(enabled = true, dailyTotalMin = 60, bedtimeEnabled = true, bedtimeStart = 20 * 60, bedtimeEnd = 7 * 60, apps = mutableMapOf("nf" to rule))
        val kinds = RulesEngine.grantsToLift(r, "Netflix", rule, ctx(minute = 21 * 60, used = 50 * min, total = 70 * min), 30 * min)
        assertEquals(listOf(Verdict.KIND_BEDTIME, Verdict.KIND_TOTAL, Verdict.KIND_APP), kinds)
    }

    @Test fun forbiddenAppIsNeverLifted() {
        val rule = AppRule(blocked = true)
        val r = BoxRules(enabled = true, dailyTotalMin = 60, apps = mutableMapOf("tw" to rule))
        assertEquals(emptyList<String>(), RulesEngine.grantsToLift(r, "Twitch", rule, ctx(total = 10 * min), 30 * min))
    }
}
