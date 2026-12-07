package fr.paul.telecommande.shared

import fr.paul.telecommande.shared.SimpleMode.Kind
import fr.paul.telecommande.shared.SimpleMode.Kid
import fr.paul.telecommande.shared.SimpleMode.Request
import fr.paul.telecommande.shared.SimpleMode.Screen
import fr.paul.telecommande.shared.SimpleMode.Situation
import fr.paul.telecommande.shared.SimpleMode.State
import fr.paul.telecommande.shared.SimpleMode.Tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mode simple : trois boutons qui suivent ce qui se passe à la maison. */
class SimpleModeTest {
    private val tvOn = Screen("tv", "TV du salon", tv = true, protected = true, canProtect = true, state = State.ON, showing = "Bluey", watcher = "Léo")
    private val tablet = Screen("tab", "Tablette de Zoé", tv = false, protected = true, state = State.ON)

    private fun kinds(s: Situation) = SimpleMode.screen(s).buttons.map { it.kind }

    /** Toujours trois boutons, jamais deux fois le même geste. */
    private fun check(s: Situation): SimpleMode.View {
        val v = SimpleMode.screen(s)
        assertEquals(3, v.buttons.size)
        assertEquals(3, v.buttons.map { it.kind }.toSet().size)
        assertTrue(v.title.isNotBlank())
        v.buttons.forEach { assertTrue(it.title.isNotBlank()) }
        return v
    }

    @Test fun emptyHouseAddsTheTvFirst() {
        val v = check(Situation(emptyList()))
        assertEquals(null, v.remote)
        assertEquals(listOf(Kind.ADD_TV, Kind.ADD_CHILD, Kind.HELP), v.buttons.map { it.kind })
    }

    @Test fun pendingRequestComesFirst() {
        val s = Situation(listOf(tvOn), "tv", listOf(Kid("leo", "Léo", 0, "tv", "YouTube")), listOf(Request("r1", "tv", 20, "YouTube")))
        val v = check(s)
        assertEquals("Léo demande 20 min", v.title)
        assertEquals("YouTube · TV du salon", v.subtitle)
        assertEquals(listOf(Kind.ACCEPT, Kind.REFUSE, Kind.MESSAGE), v.buttons.map { it.kind })
        assertEquals("r1", v.buttons[0].request); assertEquals(20, v.buttons[0].minutes)
        assertEquals(Tone.ATTENTION, v.tone)
    }

    @Test fun requestFromAnUnknownScreenIsIgnored() {
        val s = Situation(listOf(tvOn), "tv", requests = listOf(Request("r1", "ailleurs", 15)))
        assertEquals(Kind.APPS, kinds(s).first())
    }

    @Test fun timeOverMessageFirstThenBonus() {
        val s = Situation(listOf(tvOn), "tv", listOf(Kid("leo", "Léo", 0, "tv", "Netflix")))
        val v = check(s)
        assertEquals("Temps écoulé pour Léo", v.title)
        assertEquals(Tone.ALERT, v.tone)
        assertEquals(listOf(Kind.MESSAGE, Kind.BONUS, Kind.KIDS), v.buttons.map { it.kind })
        assertEquals("leo", v.buttons[1].kid); assertEquals("tv", v.buttons[1].screenId)
        assertEquals(1f, v.progress!!, 0.001f)
        // La languette pilote la TV où Léo regarde, allumée
        assertEquals(SimpleMode.Remote("tv", "TV du salon", true), v.remote)
    }

    @Test fun soonAndCalm() {
        val soon = check(Situation(listOf(tvOn), "tv", listOf(Kid("leo", "Léo", 8 * 60_000L, "tv", "Netflix"))))
        assertEquals("Plus que 8 min pour Léo", soon.title)
        assertEquals(Tone.ATTENTION, soon.tone)
        val calm = check(Situation(listOf(tvOn), "tv", listOf(Kid("leo", "Léo", 65 * 60_000L, "tv", "Netflix", usedMs = 25 * 60_000L))))
        assertEquals(0.278f, calm.progress!!, 0.001f)
        assertEquals("Léo regarde Netflix", calm.title)
        assertEquals("encore 1 h 05 · TV du salon", calm.subtitle)
        assertEquals(listOf(Kind.MESSAGE, Kind.BONUS, Kind.APPS), calm.buttons.map { it.kind })
    }

    @Test fun mostUrgentChildWins() {
        val s = Situation(listOf(tvOn, tablet), "tv", listOf(
            Kid("leo", "Léo", 40 * 60_000L, "tv", "Netflix"), Kid("zoe", "Zoé", -1, "tab", "Coloriage"), Kid("max", "Max", 0, null)))
        val v = check(s)
        assertEquals("Temps écoulé pour Zoé", v.title)
        // Sur la tablette, rien à piloter : son contrat à la place de la télécommande
        assertEquals(listOf(Kind.MESSAGE, Kind.BONUS, Kind.KIDS), v.buttons.map { it.kind })
        assertEquals("tab", v.buttons[0].screenId)
        // La languette reste celle de la TV principale
        assertEquals("tv", v.remote?.screenId)
    }

    @Test fun childWithoutLimitOnATablet() {
        val v = check(Situation(listOf(tablet), null, listOf(Kid("zoe", "Zoé", null, "tab"))))
        assertEquals("Zoé est sur Tablette de Zoé", v.title)
        assertEquals("sans limite aujourd'hui · Tablette de Zoé", v.subtitle)
        assertEquals(null, v.remote)                         // pas de TV : pas de languette
        assertEquals(null, v.progress)
    }

    @Test fun tvStates() {
        assertEquals(listOf(Kind.APPS, Kind.MESSAGE, Kind.KIDS), kinds(Situation(listOf(tvOn), "tv")))
        assertEquals("Bluey", SimpleMode.screen(Situation(listOf(tvOn), "tv")).title)
        val standby = check(Situation(listOf(tvOn.copy(state = State.STANDBY)), "tv"))
        assertEquals("Tout est calme", standby.title)
        assertEquals(listOf(Kind.KIDS, Kind.ACTIVITY, Kind.MESSAGE), standby.buttons.map { it.kind })
        assertEquals(false, standby.remote?.on)
        val off = check(Situation(listOf(tvOn.copy(state = State.OFF)), "tv"))
        assertEquals(Tone.ALERT, off.tone)
        assertEquals(Kind.RETRY, off.buttons.first().kind)
        check(Situation(listOf(tvOn.copy(state = State.UNKNOWN)), "tv"))
    }

    @Test fun tvWithoutTheTvAppOffersToProtectIt() {
        val plain = Screen("tv", "TV de la chambre", tv = true, protected = false, canProtect = true)
        assertEquals(listOf(Kind.PROTECT_TV, Kind.ADD_CHILD, Kind.HELP), kinds(Situation(listOf(plain), "tv")))
        assertEquals(listOf(Kind.ADD_CHILD, Kind.ADD_TV, Kind.HELP), kinds(Situation(listOf(plain.copy(canProtect = false)), "tv")))
        assertEquals("tv", SimpleMode.screen(Situation(listOf(plain), "tv")).remote?.screenId)
    }

    @Test fun onlyChildDevices() {
        listOf(State.ON, State.STANDBY, State.OFF, State.UNKNOWN).forEach { check(Situation(listOf(tablet.copy(state = it)))) }
        assertEquals(Kind.RETRY, kinds(Situation(listOf(tablet.copy(state = State.OFF)))).first())
    }

    @Test fun mainTvIsUsedEvenIfNotFirst() {
        val other = Screen("tv2", "TV de la chambre", tv = true, protected = true, state = State.STANDBY)
        assertEquals("Bluey", SimpleMode.screen(Situation(listOf(other, tvOn), "tv")).title)
        assertEquals("Tout est calme", SimpleMode.screen(Situation(listOf(other, tvOn), "tv2")).title)
    }

    @Test fun shortTimes() {
        assertEquals("1 min", SimpleMode.fmt(1))
        assertEquals("10 min", SimpleMode.fmt(10 * 60_000L))
        assertEquals("2 h", SimpleMode.fmt(120 * 60_000L))
        assertEquals("0 min", SimpleMode.fmt(-5))
    }
}
