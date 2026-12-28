package com.oai.geminilivetranslate.audio

import java.util.concurrent.atomic.AtomicLong

internal class HalfDuplexEchoGate(
    private val playbackTailMs: Long = DEFAULT_PLAYBACK_TAIL_MS,
    private val maxHardwareDelayMs: Int = DEFAULT_MAX_HARDWARE_DELAY_MS,
) {
    data class Decision(
        val gateClosed: Boolean,
        val speechActive: Boolean,
        val speechJustStarted: Boolean,
        val speechJustEnded: Boolean,
    )

    private val playbackHoldUntilMs = AtomicLong(0L)
    @Volatile private var speechActive = false

    fun onPlaybackChunk(nowMs: Long, hardwareDelayMs: Int, audible: Boolean) {
        if (!audible) return
        val delay = hardwareDelayMs.coerceIn(0, maxHardwareDelayMs).toLong()
        extendHoldUntil(nowMs + delay + playbackTailMs)
    }

    fun markExternalPlayback(nowMs: Long, durationMs: Long) {
        if (durationMs <= 0L) return
        extendHoldUntil(nowMs + durationMs + playbackTailMs)
    }

    fun isPlaybackActive(nowMs: Long): Boolean {
        val until = playbackHoldUntilMs.get()
        return until > 0L && nowMs < until
    }

    fun evaluateCapture(nowMs: Long, headsetConnected: Boolean): Decision {
        val gateClosed = !headsetConnected && isPlaybackActive(nowMs)
        val wasActive = speechActive
        val nowActive = !gateClosed
        speechActive = nowActive
        return Decision(
            gateClosed = gateClosed,
            speechActive = nowActive,
            speechJustStarted = !wasActive && nowActive,
            speechJustEnded = wasActive && !nowActive,
        )
    }

    private fun extendHoldUntil(targetMs: Long) {
        while (true) {
            val current = playbackHoldUntilMs.get()
            if (targetMs <= current) return
            if (playbackHoldUntilMs.compareAndSet(current, targetMs)) return
        }
    }

    companion object {
        const val DEFAULT_PLAYBACK_TAIL_MS = 380L
        const val DEFAULT_MAX_HARDWARE_DELAY_MS = 600
    }
}
