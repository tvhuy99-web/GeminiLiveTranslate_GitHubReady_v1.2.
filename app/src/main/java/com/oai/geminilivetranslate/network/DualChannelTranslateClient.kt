package com.oai.geminilivetranslate.network

import android.os.SystemClock
import com.oai.geminilivetranslate.core.SessionLogger
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal class DualChannelTranslateClient(
    private val apiKey: String,
    private val model: String,
    primaryTargetLanguage: String,
    secondaryTargetLanguage: String,
    private val logger: SessionLogger,
    private val listener: GeminiLiveClient.Listener,
    private val maxQueuedWireBytes: Long,
    private val voiceName: String? = null,
    private val systemInstruction: String? = null,
) {
    private class ChannelSlot(
        val index: Int,
        val targetLanguage: String,
    ) {
        @Volatile var client: GeminiApiLiveClient? = null
        @Volatile var reconnectFuture: ScheduledFuture<*>? = null
        val ready = AtomicBoolean(false)
        val closedPermanently = AtomicBoolean(false)
        val generation = AtomicLong(0L)
        val resumeHandle = AtomicReference<String?>(null)
        val reconnectAttempts = AtomicInteger(0)
        val audibleChunks = AtomicLong(0L)
        val silenceChunks = AtomicLong(0L)
    }

    private val slots = listOf(
        ChannelSlot(0, primaryTargetLanguage),
        ChannelSlot(1, secondaryTargetLanguage),
    )
    private val arbiter = DualChannelOutputArbiter()
    private val explicitlyClosed = AtomicBoolean(false)
    private val terminalDelivered = AtomicBoolean(false)
    private val openDelivered = AtomicBoolean(false)
    private val setupDelivered = AtomicBoolean(false)
    private val lastOutputLanguage = AtomicReference<String?>(null)
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "DualChannelTranslateReconnect").apply { isDaemon = true }
    }

    fun connect() {
        if (explicitlyClosed.get()) return
        logger.log(
            2,
            TAG,
            "Mở phiên dịch tự động 2 chiều model=$model pair=${slots[0].targetLanguage}<->${slots[1].targetLanguage}",
        )
        slots.forEach { slot -> connectSlot(slot, "initial") }
    }

    fun sendAudio(pcm16kMono: ByteArray): GeminiLiveClient.SendResult {
        if (explicitlyClosed.get()) return GeminiLiveClient.SendResult.CLOSED
        if (pcm16kMono.isEmpty()) return GeminiLiveClient.SendResult.SENT
        var sentAny = false
        var backpressuredAny = false
        var readyAny = false
        for (slot in slots) {
            if (!slot.ready.get()) continue
            val current = slot.client ?: continue
            readyAny = true
            when (current.sendAudio(pcm16kMono)) {
                GeminiLiveClient.SendResult.SENT -> sentAny = true
                GeminiLiveClient.SendResult.BACKPRESSURED -> backpressuredAny = true
                else -> Unit
            }
        }
        return when {
            sentAny -> GeminiLiveClient.SendResult.SENT
            backpressuredAny -> GeminiLiveClient.SendResult.BACKPRESSURED
            !readyAny -> GeminiLiveClient.SendResult.NOT_READY
            else -> GeminiLiveClient.SendResult.FAILED
        }
    }

    fun sendAudioStreamEnd(): GeminiLiveClient.SendResult {
        if (explicitlyClosed.get()) return GeminiLiveClient.SendResult.CLOSED
        var sentAny = false
        for (slot in slots) {
            if (!slot.ready.get()) continue
            if (slot.client?.sendAudioStreamEnd() == GeminiLiveClient.SendResult.SENT) {
                sentAny = true
            }
        }
        return if (sentAny) GeminiLiveClient.SendResult.SENT else GeminiLiveClient.SendResult.NOT_READY
    }

    fun backpressureStats(): GeminiLiveClient.BackpressureStats {
        var queued = 0L
        var maxObserved = 0L
        var events = 0L
        for (slot in slots) {
            val stats = slot.client?.backpressureStats() ?: continue
            queued = maxOf(queued, stats.queuedWireBytes)
            maxObserved = maxOf(maxObserved, stats.maxObservedWireBytes)
            events += stats.backpressureEvents
        }
        return GeminiLiveClient.BackpressureStats(queued, maxObserved, events)
    }

    fun responseStats(): GeminiLiveClient.ResponseStats {
        var serverContent = 0L
        var inputTranscript = 0L
        var outputObjects = 0L
        var outputText = 0L
        var modelText = 0L
        var textDispatch = 0L
        var audioChunks = 0L
        var audioBytes = 0L
        var turns = 0L
        for (slot in slots) {
            val stats = slot.client?.responseStats() ?: continue
            serverContent += stats.serverContentEvents
            inputTranscript += stats.inputTranscriptEvents
            outputObjects += stats.outputTranscriptionObjects
            outputText += stats.outputTextEvents
            modelText += stats.modelTextEvents
            textDispatch += stats.textDispatchEvents
            audioChunks += stats.audioChunks
            audioBytes += stats.audioBytes
            turns += stats.turnCompleteEvents
        }
        return GeminiLiveClient.ResponseStats(
            serverContentEvents = serverContent,
            inputTranscriptEvents = inputTranscript,
            outputTranscriptionObjects = outputObjects,
            outputTextEvents = outputText,
            modelTextEvents = modelText,
            textDispatchEvents = textDispatch,
            audioChunks = audioChunks,
            audioBytes = audioBytes,
            turnCompleteEvents = turns,
        )
    }

    fun close(graceful: Boolean = true) {
        if (!explicitlyClosed.compareAndSet(false, true)) return
        terminalDelivered.set(true)
        arbiter.reset()
        for (slot in slots) {
            logger.log(
                2,
                TAG,
                "Đóng kênh #${slot.index} (${slot.targetLanguage}) audible=${slot.audibleChunks.get()} silenceSkipped=${slot.silenceChunks.get()}",
            )
            slot.reconnectFuture?.cancel(false)
            slot.reconnectFuture = null
            slot.ready.set(false)
            slot.generation.incrementAndGet()
            val current = slot.client
            slot.client = null
            current?.close(graceful)
        }
        scheduler.shutdownNow()
    }

    private fun connectSlot(slot: ChannelSlot, reason: String) {
        if (explicitlyClosed.get() || slot.closedPermanently.get()) return
        val generation = slot.generation.incrementAndGet()
        slot.ready.set(false)
        slot.client?.close(false)
        val resumeHandle = slot.resumeHandle.get()
        logger.log(
            2,
            TAG,
            "Kết nối kênh #${slot.index} target=${slot.targetLanguage} generation=$generation reason=$reason resume=${!resumeHandle.isNullOrBlank()}",
        )
        val channelClient = GeminiApiLiveClient(
            apiKey = apiKey,
            model = model,
            targetLanguage = slot.targetLanguage,
            echoTargetLanguage = false,
            logger = logger,
            resumeHandle = resumeHandle,
            maxQueuedWireBytes = maxQueuedWireBytes,
            operationMode = GeminiLiveClient.OperationMode.TRANSLATE,
            voiceName = voiceName,
            systemInstruction = systemInstruction,
            listener = object : GeminiLiveClient.Listener {
                override fun onOpen() {
                    if (!isActive(slot, generation)) return
                    if (openDelivered.compareAndSet(false, true)) listener.onOpen()
                }

                override fun onSetupComplete() {
                    if (!isActive(slot, generation)) return
                    slot.ready.set(true)
                    slot.reconnectAttempts.set(0)
                    logger.log(2, TAG, "Kênh #${slot.index} (${slot.targetLanguage}) đã sẵn sàng")
                    if (setupDelivered.compareAndSet(false, true)) listener.onSetupComplete()
                }

                override fun onText(text: String) {
                    if (!isActive(slot, generation)) return
                    if (arbiter.onText(slot.index, SystemClock.elapsedRealtime())) {
                        notifyOutputLanguage(slot.targetLanguage)
                        listener.onText(text)
                    }
                }

                override fun onAudio(pcm24kMono: ByteArray) {
                    if (!isActive(slot, generation)) return
                    val audible = DualChannelOutputArbiter.isAudiblePcm16(pcm24kMono)
                    if (!audible) {
                        slot.silenceChunks.incrementAndGet()
                        return
                    }
                    slot.audibleChunks.incrementAndGet()
                    if (arbiter.onAudio(slot.index, SystemClock.elapsedRealtime(), audible = true)) {
                        notifyOutputLanguage(slot.targetLanguage)
                        listener.onAudio(pcm24kMono)
                    }
                }

                override fun onInputTranscript(text: String) {
                    if (!isActive(slot, generation)) return
                    if (slot.index == 0) listener.onInputTranscript(text)
                }

                override fun onTurnComplete() {
                    if (!isActive(slot, generation)) return
                    if (arbiter.onTurnComplete(slot.index)) listener.onTurnComplete()
                }

                override fun onInterrupted() {
                    if (!isActive(slot, generation)) return
                    if (arbiter.onInterrupted(slot.index)) listener.onInterrupted()
                }

                override fun onSessionResumptionUpdate(resumable: Boolean, newHandle: String?) {
                    if (!isActive(slot, generation)) return
                    if (resumable && !newHandle.isNullOrBlank()) {
                        slot.resumeHandle.set(newHandle)
                    }
                }

                override fun onGoAway(timeLeft: String?) {
                    if (!isActive(slot, generation)) return
                    logger.log(2, TAG, "Kênh #${slot.index} (${slot.targetLanguage}) nhận GoAway; nối lại độc lập")
                    scheduleSlotReconnect(slot, GO_AWAY_RECONNECT_DELAY_MS, "goAway")
                }

                override fun onError(error: Throwable) {
                    if (!isActive(slot, generation)) return
                    handleSlotFailure(slot, error)
                }

                override fun onClosed(reason: String) {
                    if (!isActive(slot, generation)) return
                    handleSlotFailure(slot, IllegalStateException(reason))
                }
            },
        )
        slot.client = channelClient
        channelClient.connect()
    }

    private fun handleSlotFailure(slot: ChannelSlot, error: Throwable) {
        slot.ready.set(false)
        arbiter.releaseIfOwner(slot.index)
        if (GeminiApiErrorClassifier.requiresKeyFailover(error)) {
            deliverTerminalError(error)
            return
        }
        val attempt = slot.reconnectAttempts.incrementAndGet()
        if (attempt <= MAX_SLOT_RECONNECT_ATTEMPTS && !explicitlyClosed.get()) {
            logger.log(
                1,
                TAG,
                "Kênh #${slot.index} (${slot.targetLanguage}) gián đoạn lần $attempt/$MAX_SLOT_RECONNECT_ATTEMPTS; tự nối lại",
                error,
            )
            scheduleSlotReconnect(slot, RECONNECT_BASE_DELAY_MS * attempt, "retry-$attempt")
            return
        }
        slot.closedPermanently.set(true)
        logger.log(0, TAG, "Kênh #${slot.index} (${slot.targetLanguage}) dừng sau $attempt lần thử", error)
        if (slots.all { it.closedPermanently.get() }) {
            deliverTerminalError(error)
        }
    }

    private fun scheduleSlotReconnect(slot: ChannelSlot, delayMs: Long, reason: String) {
        if (explicitlyClosed.get() || slot.closedPermanently.get()) return
        slot.reconnectFuture?.cancel(false)
        runCatching {
            slot.reconnectFuture = scheduler.schedule(
                { connectSlot(slot, reason) },
                delayMs.coerceAtLeast(100L),
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun notifyOutputLanguage(languageCode: String) {
        val previous = lastOutputLanguage.getAndSet(languageCode)
        if (previous != languageCode) {
            listener.onOutputLanguage(languageCode)
        }
    }

    private fun deliverTerminalError(error: Throwable) {
        if (terminalDelivered.compareAndSet(false, true)) {
            listener.onError(error)
        }
    }

    private fun isActive(slot: ChannelSlot, generation: Long): Boolean =
        !explicitlyClosed.get() && slot.generation.get() == generation

    companion object {
        private const val TAG = "DualTranslate"
        private const val MAX_SLOT_RECONNECT_ATTEMPTS = 3
        private const val RECONNECT_BASE_DELAY_MS = 1_000L
        private const val GO_AWAY_RECONNECT_DELAY_MS = 500L
    }
}
