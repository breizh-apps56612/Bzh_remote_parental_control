package fr.paul.telecommande.shared

import org.junit.Assert.assertEquals
import org.junit.Test

class ParentSpaceTest {
    @Test fun miseEnRouteSansParent() =
        assertEquals(PhonePins.ParentSpace.OPEN, PhonePins.parentSpace(hasPin = false, pairedPhones = 0))

    @Test fun parentReliéSansCodeRienNeSOuvre() {
        assertEquals(PhonePins.ParentSpace.REFUSE, PhonePins.parentSpace(hasPin = false, pairedPhones = 1))
        assertEquals(PhonePins.ParentSpace.REFUSE, PhonePins.parentSpace(hasPin = false, pairedPhones = 2))
    }

    @Test fun codePresentToujoursDemandé() {
        assertEquals(PhonePins.ParentSpace.ASK_PIN, PhonePins.parentSpace(hasPin = true, pairedPhones = 1))
        assertEquals(PhonePins.ParentSpace.ASK_PIN, PhonePins.parentSpace(hasPin = true, pairedPhones = 0))
    }
}
