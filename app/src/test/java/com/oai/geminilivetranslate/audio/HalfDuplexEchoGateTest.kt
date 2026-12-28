package com.oai.geminilivetranslate.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HalfDuplexEchoGateTest {
    @Test
    fun idleCapturePassesThroughWithoutSuppression() {
        val gate = HalfDuplexEchoGate(playbackTailMs = 380L, maxHardwareDelayMs = 600)

        val first = gate.evaluateCapture(nowMs = 1_000L, headsetConnected = false)
        assertFalse(first.gateClosed)
        assertTrue(first.speechActive)
        assertTrue(first.speechJustStarted)
        assertFalse(first.speechJustEnded)

        val second = gate.evaluateCapture(nowMs = 1_100L, headsetConnected = false)
        assertFalse(second.gateClosed)
        assertTrue(second.speechActive)
        assertFalse(second.speechJustStarted)
        assertFalse(second.speechJustEnded)
    }

    @Test
    fun audiblePlaybackClosesGateForDelayPlusTailThenReopens() {
        val gate = HalfDuplexEchoGate(playbackTailMs = 380L, maxHardwareDelayMs = 600)
        gate.evaluateCapture(nowMs = 1_000L, headsetConnected = false)

        gate.onPlaybackChunk(nowMs = 1_200L, hardwareDelayMs = 250, audible = true)

        val duringPlayback = gate.evaluateCapture(nowMs = 1_500L, headsetConnected = false)
        assertTrue(duringPlayback.gateClosed)
        assertFalse(duringPlayback.speechActive)
        assertFalse(duringPlayback.speechJustStarted)
        assertTrue(duringPlayback.speechJustEnded)

        val stillInTail = gate.evaluateCapture(nowMs = 1_829L, headsetConnected = false)
        assertTrue(stillInTail.gateClosed)
        assertFalse(stillInTail.speechActive)
        assertFalse(stillInTail.speechJustEnded)

        val reopened = gate.evaluateCapture(nowMs = 1_830L, headsetConnected = false)
        assertFalse(reopened.gateClosed)
        assertTrue(reopened.speechActive)
        assertTrue(reopened.speechJustStarted)
        assertFalse(reopened.speechJustEnded)
    }

    @Test
    fun silentPlaybackChunkDoesNotCloseGate() {
        val gate = HalfDuplexEchoGate(playbackTailMs = 380L, maxHardwareDelayMs = 600)

        gate.onPlaybackChunk(nowMs = 2_000L, hardwareDelayMs = 300, audible = false)

        assertFalse(gate.isPlaybackActive(2_100L))
        val decision = gate.evaluateCapture(nowMs = 2_100L, headsetConnected = false)
        assertFalse(decision.gateClosed)
        assertTrue(decision.speechActive)
    }

    @Test
    fun headsetBypassesGateEvenDuringActivePlayback() {
        val gate = HalfDuplexEchoGate(playbackTailMs = 380L, maxHardwareDelayMs = 600)

        gate.onPlaybackChunk(nowMs = 3_000L, hardwareDelayMs = 350, audible = true)

        val decision = gate.evaluateCapture(nowMs = 3_100L, headsetConnected = true)
        assertFalse(decision.gateClosed)
        assertTrue(decision.speechActive)
        assertTrue(decision.speechJustStarted)
    }

    @Test
    fun externalTtsHoldExtendsAndNeverShortensExistingHold() {
        val gate = HalfDuplexEchoGate(playbackTailMs = 380L, maxHardwareDelayMs = 600)

        gate.markExternalPlayback(nowMs = 5_000L, durationMs = 2_000L)
        gate.onPlaybackChunk(nowMs = 5_100L, hardwareDelayMs = 100, audible = true)

        assertTrue(gate.isPlaybackActive(7_379L))
        assertFalse(gate.isPlaybackActive(7_380L))
    }
}
