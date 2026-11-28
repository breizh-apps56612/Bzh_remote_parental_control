package fr.paul.telecommande.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiPhoneTest {
    private val papa = BoxProtocol.pinHash("1234")
    private val maman = BoxProtocol.pinHash("9876")

    @Test fun eachPhoneKeepsItsOwnPin() {
        var pins = PhonePins.set(emptyMap(), "fpA", papa)
        pins = PhonePins.set(pins, "fpB", maman)
        assertTrue(PhonePins.matches(pins, "", papa))
        assertTrue(PhonePins.matches(pins, "", maman))
        assertFalse(PhonePins.matches(pins, "", BoxProtocol.pinHash("0000")))
    }

    @Test fun changingOnePinDoesNotTouchTheOther() {
        var pins = PhonePins.set(PhonePins.set(emptyMap(), "fpA", papa), "fpB", maman)
        pins = PhonePins.set(pins, "fpA", BoxProtocol.pinHash("5555"))
        assertFalse(PhonePins.matches(pins, "", papa))
        assertTrue(PhonePins.matches(pins, "", maman))
        assertTrue(PhonePins.matches(pins, "", BoxProtocol.pinHash("5555")))
    }

    @Test fun blankPinNeverRemovesOrMatches() {
        val pins = PhonePins.set(PhonePins.set(emptyMap(), "fpA", papa), "fpA", "")
        assertTrue(PhonePins.matches(pins, "", papa))
        assertFalse(PhonePins.matches(pins, "", ""))
        assertFalse(PhonePins.hasPin(emptyMap(), ""))
    }

    @Test fun unpairedPhonePinIsDropped() {
        val pins = PhonePins.prune(PhonePins.set(PhonePins.set(emptyMap(), "fpA", papa), "fpB", maman), setOf("fpB"))
        assertFalse(PhonePins.matches(pins, "", papa))
        assertTrue(PhonePins.matches(pins, "", maman))
    }

    @Test fun legacySinglePinStillWorks() {
        assertTrue(PhonePins.hasPin(emptyMap(), papa))
        assertTrue(PhonePins.matches(emptyMap(), papa, papa))
    }

    @Test fun serializeRoundTrip() {
        val pins = mapOf("fpA" to papa, "fpB" to maman)
        assertEquals(pins, PhonePins.parse(PhonePins.serialize(pins)))
        assertEquals(emptyMap<String, String>(), PhonePins.parse("pas du json"))
    }

    @Test fun staleCopyIsRefused() {
        assertTrue(RulesSync.isConflict(stored = 200, base = 100))
        assertFalse(RulesSync.isConflict(stored = 200, base = 200))
        assertFalse(RulesSync.isConflict(stored = 200, base = null))   // ancien téléphone
        assertFalse(RulesSync.isConflict(stored = 0, base = 0))
    }

    @Test fun versionNeverGoesBack() {
        assertEquals(201, RulesSync.nextVersion(200, 150))
        assertEquals(300, RulesSync.nextVersion(200, 300))
    }

    @Test fun newPhoneGetsRulesFromTv() {
        assertEquals(RulesSync.Action.Pull, RulesSync.decide(local = 0, synced = 0, remote = 500))
        assertEquals(RulesSync.Action.Nothing, RulesSync.decide(local = 0, synced = 0, remote = 0))
    }

    @Test fun offlineChangeIsSentOtherPhoneChangeIsPulled() {
        assertEquals(RulesSync.Action.Send, RulesSync.decide(local = 600, synced = 500, remote = 500))
        assertEquals(RulesSync.Action.Pull, RulesSync.decide(local = 500, synced = 500, remote = 700))
        assertEquals(RulesSync.Action.InSync, RulesSync.decide(local = 500, synced = 500, remote = 500))
    }

    @Test fun phoneUpdatedFromOldVersion() {
        assertEquals(RulesSync.Action.InSync, RulesSync.decide(local = 500, synced = 0, remote = 500))
        assertEquals(RulesSync.Action.Send, RulesSync.decide(local = 600, synced = 0, remote = 500))
        assertEquals(RulesSync.Action.Pull, RulesSync.decide(local = 400, synced = 0, remote = 500))
    }
}
