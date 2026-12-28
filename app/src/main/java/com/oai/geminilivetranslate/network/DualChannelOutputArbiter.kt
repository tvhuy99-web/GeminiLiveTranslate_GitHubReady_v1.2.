package com.oai.geminilivetranslate.network

import kotlin.math.abs

internal class DualChannelOutputArbiter(
    private val inactivityTimeoutMs: Long = DEFAULT_INACTIVITY_TIMEOUT_MS,
) {
    private val lock = Any()
    private var activeChannel: Int = NO_ACTIVE_CHANNEL
    private var lastActivityMs: Long = 0L

    fun onAudio(channelIndex: Int, nowMs: Long, audible: Boolean = true): Boolean {
        if (!audible) return false
        return claimOrKeep(channelIndex, nowMs)
    }

    fun onText(channelIndex: Int, nowMs: Long): Boolean = claimOrKeep(channelIndex, nowMs)

    fun onTurnComplete(channelIndex: Int): Boolean = synchronized(lock) {
        if (activeChannel != channelIndex) return false
        activeChannel = NO_ACTIVE_CHANNEL
        true
    }

    fun onInterrupted(channelIndex: Int): Boolean = synchronized(lock) {
        if (activeChannel != channelIndex) return false
        activeChannel = NO_ACTIVE_CHANNEL
        true
    }

    fun releaseIfOwner(channelIndex: Int) {
        synchronized(lock) {
            if (activeChannel == channelIndex) {
                activeChannel = NO_ACTIVE_CHANNEL
            }
        }
    }

    fun reset() {
        synchronized(lock) {
            activeChannel = NO_ACTIVE_CHANNEL
            lastActivityMs = 0L
        }
    }

    fun currentOwner(): Int = synchronized(lock) { activeChannel }

    private fun claimOrKeep(channelIndex: Int, nowMs: Long): Boolean = synchronized(lock) {
        if (activeChannel == channelIndex) {
            lastActivityMs = nowMs
            return true
        }
        val expired = activeChannel != NO_ACTIVE_CHANNEL && (nowMs - lastActivityMs) >= inactivityTimeoutMs
        if (activeChannel == NO_ACTIVE_CHANNEL || expired) {
            activeChannel = channelIndex
            lastActivityMs = nowMs
            return true
        }
        false
    }

    companion object {
        const val NO_ACTIVE_CHANNEL = -1
        const val DEFAULT_INACTIVITY_TIMEOUT_MS = 700L
        const val DEFAULT_AUDIBLE_PEAK_THRESHOLD = 180

        fun isAudiblePcm16(
            pcm16le: ByteArray,
            peakThreshold: Int = DEFAULT_AUDIBLE_PEAK_THRESHOLD,
        ): Boolean {
            if (pcm16le.size < 2) return false
            var index = 0
            val limit = pcm16le.size - 1
            while (index < limit) {
                val low = pcm16le[index].toInt() and 0xFF
                val high = pcm16le[index + 1].toInt()
                val sample = (high shl 8) or low
                if (abs(sample) >= peakThreshold) return true
                index += 2
            }
            return false
        }
    }
}
