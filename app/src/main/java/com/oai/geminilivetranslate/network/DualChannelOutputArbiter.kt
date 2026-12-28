package com.oai.geminilivetranslate.network

internal class DualChannelOutputArbiter(
    private val inactivityTimeoutMs: Long = DEFAULT_INACTIVITY_TIMEOUT_MS,
) {
    private val lock = Any()
    private var activeChannel: Int = NO_ACTIVE_CHANNEL
    private var lastActivityMs: Long = 0L

    fun onAudio(channelIndex: Int, nowMs: Long): Boolean = claimOrKeep(channelIndex, nowMs)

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
        const val DEFAULT_INACTIVITY_TIMEOUT_MS = 800L
    }
}
