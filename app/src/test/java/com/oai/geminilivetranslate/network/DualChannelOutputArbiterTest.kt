package com.oai.geminilivetranslate.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualChannelOutputArbiterTest {
    @Test
    fun firstChannelLocksUntilTurnCompleteAndDropsCompetingChannel() {
        val arbiter = DualChannelOutputArbiter(inactivityTimeoutMs = 800L)

        assertTrue(arbiter.onAudio(0, 1_000L))
        assertEquals(0, arbiter.currentOwner())
        assertTrue(arbiter.onText(0, 1_050L))

        assertFalse(arbiter.onAudio(1, 1_100L))
        assertFalse(arbiter.onText(1, 1_150L))
        assertFalse(arbiter.onTurnComplete(1))
        assertFalse(arbiter.onInterrupted(1))
        assertEquals(0, arbiter.currentOwner())

        assertTrue(arbiter.onTurnComplete(0))
        assertEquals(DualChannelOutputArbiter.NO_ACTIVE_CHANNEL, arbiter.currentOwner())

        assertTrue(arbiter.onAudio(1, 1_200L))
        assertEquals(1, arbiter.currentOwner())
    }

    @Test
    fun inactivityTimeoutReleasesStalledOwner() {
        val arbiter = DualChannelOutputArbiter(inactivityTimeoutMs = 800L)

        assertTrue(arbiter.onAudio(0, 1_000L))
        assertFalse(arbiter.onAudio(1, 1_799L))
        assertTrue(arbiter.onAudio(1, 1_800L))
        assertEquals(1, arbiter.currentOwner())
    }

    @Test
    fun interruptAndDisconnectReleaseOnlyOwner() {
        val arbiter = DualChannelOutputArbiter(inactivityTimeoutMs = 800L)

        assertTrue(arbiter.onText(1, 2_000L))
        arbiter.releaseIfOwner(0)
        assertEquals(1, arbiter.currentOwner())

        assertTrue(arbiter.onInterrupted(1))
        assertEquals(DualChannelOutputArbiter.NO_ACTIVE_CHANNEL, arbiter.currentOwner())

        assertTrue(arbiter.onAudio(0, 2_100L))
        arbiter.releaseIfOwner(0)
        assertEquals(DualChannelOutputArbiter.NO_ACTIVE_CHANNEL, arbiter.currentOwner())
    }
}
