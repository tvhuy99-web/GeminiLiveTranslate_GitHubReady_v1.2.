package com.oai.geminilivetranslate.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualChannelOutputArbiterTest {
    @Test
    fun firstChannelLocksUntilTurnCompleteAndDropsCompetingChannel() {
        val arbiter = DualChannelOutputArbiter(inactivityTimeoutMs = 700L)

        assertTrue(arbiter.onAudio(0, 1_000L, audible = true))
        assertEquals(0, arbiter.currentOwner())
        assertTrue(arbiter.onText(0, 1_050L))

        assertFalse(arbiter.onAudio(1, 1_100L, audible = true))
        assertFalse(arbiter.onText(1, 1_150L))
        assertFalse(arbiter.onTurnComplete(1))
        assertFalse(arbiter.onInterrupted(1))
        assertEquals(0, arbiter.currentOwner())

        assertTrue(arbiter.onTurnComplete(0))
        assertEquals(DualChannelOutputArbiter.NO_ACTIVE_CHANNEL, arbiter.currentOwner())

        assertTrue(arbiter.onAudio(1, 1_200L, audible = true))
        assertEquals(1, arbiter.currentOwner())
    }

    @Test
    fun silentAudioChunksNeverClaimOrRefreshLock() {
        val arbiter = DualChannelOutputArbiter(inactivityTimeoutMs = 700L)

        assertFalse(arbiter.onAudio(1, 1_000L, audible = false))
        assertEquals(DualChannelOutputArbiter.NO_ACTIVE_CHANNEL, arbiter.currentOwner())

        assertTrue(arbiter.onAudio(1, 1_100L, audible = true))
        assertEquals(1, arbiter.currentOwner())

        assertFalse(arbiter.onAudio(1, 1_350L, audible = false))
        assertFalse(arbiter.onAudio(1, 1_600L, audible = false))
        assertFalse(arbiter.onAudio(1, 1_850L, audible = false))

        assertTrue(arbiter.onText(0, 1_850L))
        assertEquals(0, arbiter.currentOwner())
        assertTrue(arbiter.onAudio(0, 1_900L, audible = true))
    }

    @Test
    fun isAudiblePcm16DistinguishesSilenceFromSpeech() {
        assertFalse(DualChannelOutputArbiter.isAudiblePcm16(ByteArray(0)))
        assertFalse(DualChannelOutputArbiter.isAudiblePcm16(ByteArray(640)))

        val quietNoise = ByteArray(4) { 0 }
        quietNoise[0] = 20
        assertFalse(DualChannelOutputArbiter.isAudiblePcm16(quietNoise))

        val speech = ByteArray(4) { 0 }
        speech[0] = (400 and 0xFF).toByte()
        speech[1] = ((400 ushr 8) and 0xFF).toByte()
        assertTrue(DualChannelOutputArbiter.isAudiblePcm16(speech))
    }

    @Test
    fun interruptAndDisconnectReleaseOnlyOwner() {
        val arbiter = DualChannelOutputArbiter(inactivityTimeoutMs = 700L)

        assertTrue(arbiter.onText(1, 2_000L))
        arbiter.releaseIfOwner(0)
        assertEquals(1, arbiter.currentOwner())

        assertTrue(arbiter.onInterrupted(1))
        assertEquals(DualChannelOutputArbiter.NO_ACTIVE_CHANNEL, arbiter.currentOwner())

        assertTrue(arbiter.onAudio(0, 2_100L, audible = true))
        arbiter.releaseIfOwner(0)
        assertEquals(DualChannelOutputArbiter.NO_ACTIVE_CHANNEL, arbiter.currentOwner())
    }
}
