package com.oai.geminilivetranslate.network

import android.os.SystemClock
import com.oai.geminilivetranslate.core.SessionLogger
import com.oai.geminilivetranslate.core.ScreenControlProtocol
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal class GeminiLiveDuplexScreenClient(
    private val apiKey: String,
    private val outputLanguage: String,
    private val logger: SessionLogger,
    private val listener: Listener,
    private val systemPrompt: String? = null,
    private val voiceName: String? = null,
    private val voiceLanguage: String = DEFAULT_VOICE_LANGUAGE,
    private val thinkingLevel: String = DEFAULT_THINKING_LEVEL,
    private val screenControlEnabled: Boolean = false,
    private val maxQueuedWireBytes: Long = DEFAULT_MAX_QUEUED_WIRE_BYTES,
) {
    interface Listener {
        fun onSetupComplete()
        fun onAudio(pcm24kMono: ByteArray)
        fun onTranscript(text: String)
        fun onTurnComplete() = Unit
        fun onInterrupted() = Unit
        fun onToolCall(callId: String, name: String, args: JSONObject) = Unit
        fun onError(error: Throwable)
        fun onClosed(reason: String)
    }

    enum class SendResult {
        SENT,
        NOT_READY,
        BACKPRESSURED,
        CLOSED,
        FAILED,
    }

    private val explicitlyClosed = AtomicBoolean(false)
    private val terminalDelivered = AtomicBoolean(false)
    private val setupComplete = AtomicBoolean(false)
    private val reconnectRequested = AtomicBoolean(false)
    private val generationSeq = AtomicLong(0L)
    private val acceptedFrames = AtomicLong(0L)
    private val sentFrames = AtomicLong(0L)
    private val audioChunks = AtomicLong(0L)
    private val keepaliveChunks = AtomicLong(0L)
    private val lastFrameSentAtMs = AtomicLong(0L)
    private val lastAudioSentAtMs = AtomicLong(0L)
    private val nextKeepaliveDeadlineMs = AtomicLong(0L)
    private val firstMessageLogged = AtomicBoolean(false)
    private val audioStartLogged = AtomicBoolean(false)
    private val unknownEventLogs = AtomicLong(0L)
    private val activeWebSocket = AtomicReference<WebSocket?>(null)
    private val interactionIdRef = AtomicReference<String?>(null)
    private val latestPendingFrame = AtomicReference<ByteArray?>(null)
    private val transcriptSources = ConcurrentHashMap<String, String>()

    @Volatile private var keepaliveFuture: ScheduledFuture<*>? = null
    @Volatile private var frameFlushFuture: ScheduledFuture<*>? = null

    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "GeminiLiveDuplexKeepalive").apply { isDaemon = true }
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    fun connect() {
        if (explicitlyClosed.get()) return
        openSocket(resumeInteractionId = null, reason = "initial")
    }

    fun sendAudioChunk(pcm16kMono: ByteArray): SendResult {
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (pcm16kMono.isEmpty()) return SendResult.SENT
        if (!setupComplete.get()) return SendResult.NOT_READY
        val ws = activeWebSocket.get() ?: return SendResult.NOT_READY
        if (ws.queueSize() > maxQueuedWireBytes) return SendResult.BACKPRESSURED
        val payload = JSONObject()
            .put("event_type", "input.audio.append")
            .put("data", Base64.getEncoder().encodeToString(pcm16kMono))
            .toString()
        return if (ws.send(payload)) {
            lastAudioSentAtMs.set(SystemClock.elapsedRealtime())
            SendResult.SENT
        } else {
            SendResult.FAILED
        }
    }

    fun sendToolResponse(callId: String, name: String, response: JSONObject): SendResult {
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (!setupComplete.get()) return SendResult.NOT_READY
        val ws = activeWebSocket.get() ?: return SendResult.NOT_READY
        val payload = JSONObject()
            .put("event_type", "input.tool_result")
            .put("call_id", callId)
            .put("name", name)
            .put("result", response)
            .toString()
        return if (ws.send(payload)) SendResult.SENT else SendResult.FAILED
    }

    fun sendVideoFrame(jpeg: ByteArray): SendResult {
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (jpeg.isEmpty()) return SendResult.SENT
        acceptedFrames.incrementAndGet()
        if (!setupComplete.get()) {
            latestPendingFrame.set(jpeg)
            return SendResult.NOT_READY
        }
        latestPendingFrame.set(jpeg)
        return flushLatestFrameIfDue()
    }

    fun close(graceful: Boolean = true) {
        if (!explicitlyClosed.compareAndSet(false, true)) return
        setupComplete.set(false)
        stopLoops()
        val ws = activeWebSocket.getAndSet(null)
        if (graceful && ws != null) {
            runCatching {
                ws.send(JSONObject().put("event_type", "interaction.complete").toString())
            }
            ws.close(1000, "client stop")
        } else {
            ws?.cancel()
        }
        scheduler.shutdownNow()
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
    }

    private fun openSocket(resumeInteractionId: String?, reason: String) {
        if (explicitlyClosed.get()) return
        val generation = generationSeq.incrementAndGet()
        firstMessageLogged.set(false)
        audioStartLogged.set(false)
        unknownEventLogs.set(0L)
        val request = Request.Builder()
            .url(ENDPOINT_URL)
            .header("x-goog-api-key", apiKey)
            .build()

        logger.log(
            2,
            TAG,
            "Mở Live Interactions WebSocket generation=$generation reason=$reason model=$MODEL " +
                "resume=${!resumeInteractionId.isNullOrBlank()} thinkingLevel=$thinkingLevel",
        )

        val ws = httpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (explicitlyClosed.get() || generation != generationSeq.get()) {
                        webSocket.cancel()
                        return
                    }
                    activeWebSocket.set(webSocket)
                    val payload = if (resumeInteractionId.isNullOrBlank()) {
                        createInteractionMessage(
                            outputLanguage = outputLanguage,
                            customPrompt = systemPrompt,
                            voiceName = voiceName,
                            voiceLanguage = voiceLanguage,
                            thinkingLevel = thinkingLevel,
                            screenControlEnabled = screenControlEnabled,
                        )
                    } else {
                        JSONObject()
                            .put("event_type", "interaction.connect")
                            .put("id", resumeInteractionId)
                            .toString()
                    }
                    val sent = webSocket.send(payload)
                    logger.log(
                        2,
                        TAG,
                        "DUPLEX_WS_OPEN generation=$generation http=${response.code} " +
                            "action=${if (resumeInteractionId.isNullOrBlank()) "interaction.create" else "interaction.connect"} " +
                            "sent=$sent payloadBytes=${payload.length}",
                    )
                    if (!sent) {
                        deliverError(IllegalStateException("Không gửi được yêu cầu khởi tạo Duplex 1"))
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (explicitlyClosed.get() || generation != generationSeq.get()) return
                    handleServerEvent(text, isBinary = false)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (explicitlyClosed.get() || generation != generationSeq.get()) return
                    handleServerEvent(bytes.utf8(), isBinary = true)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    if (generation != generationSeq.get()) return
                    logger.log(2, TAG, "DUPLEX_WS_CLOSING generation=$generation code=$code reason=${reason.ifBlank { "none" }}")
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (generation != generationSeq.get()) return
                    logger.log(2, TAG, "DUPLEX_WS_CLOSED generation=$generation code=$code reason=${reason.ifBlank { "closed" }}")
                    handleDisconnect(code, reason.ifBlank { "closed" })
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (generation != generationSeq.get() || explicitlyClosed.get()) return
                    stopLoops()
                    val detail = response?.let { "HTTP ${it.code}: ${it.message}" } ?: (t.message ?: t.javaClass.simpleName)
                    logger.log(0, TAG, "Lỗi WebSocket Duplex 1: $detail", t)
                    deliverError(t)
                }
            },
        )
        activeWebSocket.set(ws)
    }

    private fun handleServerEvent(raw: String, isBinary: Boolean = false) {
        val json = runCatching { JSONObject(raw) }.getOrElse { err ->
            logger.log(
                1,
                TAG,
                "DUPLEX_INVALID_JSON isBinary=$isBinary bytes=${raw.length} preview=${raw.take(240)}",
                err,
            )
            return
        }
        val eventType = json.optString("event_type")
        if (firstMessageLogged.compareAndSet(false, true)) {
            val keys = buildList {
                val it = json.keys()
                while (it.hasNext()) add(it.next())
            }.joinToString(",")
            logger.log(
                2,
                TAG,
                "DUPLEX_FIRST_EVENT isBinary=$isBinary eventType=${eventType.ifBlank { "<missing>" }} keys=[$keys]",
            )
        }
        if (eventType.isBlank() && json.has("error")) {
            val errObj = json.optJSONObject("error")
            val code = errObj?.optString("code").orEmpty()
            val message = errObj?.optString("message").orEmpty()
                .ifBlank { json.optString("error").ifBlank { raw.take(240) } }
            stopLoops()
            logger.log(0, TAG, "DUPLEX_ERROR_NO_EVENT_TYPE code=$code message=$message")
            deliverError(IllegalStateException(if (code.isNotBlank()) "$code: $message" else message))
            return
        }
        when (eventType) {
            "interaction.created" -> {
                val id = json.optString("interaction_id").takeIf(String::isNotBlank)
                if (id != null) interactionIdRef.set(id)
                reconnectRequested.set(false)
                val firstReady = setupComplete.compareAndSet(false, true)
                startLoops()
                logger.log(2, TAG, "DUPLEX_CREATED model=$MODEL interactionId=${id ?: "unknown"} keepaliveMs=$KEEPALIVE_INTERVAL_MS")
                if (firstReady) listener.onSetupComplete()
                flushLatestFrameIfDue()
            }

            "interaction.connected" -> {
                reconnectRequested.set(false)
                val firstReady = setupComplete.compareAndSet(false, true)
                startLoops()
                logger.log(2, TAG, "DUPLEX_CONNECTED model=$MODEL")
                if (firstReady) listener.onSetupComplete()
                flushLatestFrameIfDue()
            }

            "output.audio.start" -> {
                if (audioStartLogged.compareAndSet(false, true)) {
                    logger.log(2, TAG, "DUPLEX_AUDIO_START mime=${json.optString("mime_type").ifBlank { "default" }}")
                }
            }

            "output.audio.append" -> {
                val data = json.optString("data")
                if (data.isNotBlank()) {
                    val pcm = runCatching { Base64.getDecoder().decode(data) }.getOrNull()
                    if (pcm != null && pcm.isNotEmpty()) {
                        audioChunks.incrementAndGet()
                        listener.onAudio(pcm)
                    }
                }
            }

            "output.audio.stop" -> {
                listener.onTurnComplete()
            }

            "step.start", "step.delta", "step.stop" -> {
                dispatchDuplexToolCalls(json)
            }

            "tool.call", "function_call", "interaction.requires_action" -> {
                dispatchDuplexToolCalls(json)
            }

            "output.transcript.start" -> {
                val transcriptId = json.optString("transcript_id")
                val source = json.optString("source").ifBlank { "model" }
                if (transcriptId.isNotBlank()) {
                    transcriptSources[transcriptId] = source
                }
            }

            "output.transcript.delta" -> {
                val transcriptId = json.optString("transcript_id")
                val transcriptionType = json.optString("transcription_type")
                val text = json.optString("text")
                val source = transcriptSources[transcriptId] ?: json.optString("source").ifBlank { "model" }
                if (transcriptionType != "interim" && text.isNotBlank() && source == "model") {
                    listener.onTranscript(text)
                }
            }

            "output.transcript.stop" -> {
                val transcriptId = json.optString("transcript_id")
                if (transcriptId.isNotBlank()) {
                    transcriptSources.remove(transcriptId)
                }
            }

            "interaction.requires_reconnection" -> {
                if (interactionIdRef.get().isNullOrBlank()) {
                    logger.log(1, TAG, "Server yêu cầu reconnect nhưng thiếu interaction_id")
                    return
                }
                reconnectRequested.set(true)
                setupComplete.set(false)
                stopLoops()
                logger.log(2, TAG, "DUPLEX_RECONNECT_REQUESTED; chờ socket đóng để nối lại cùng interaction_id")
            }

            "interaction.status_update" -> {
                val status = json.optString("status")
                when (status) {
                    "idle" -> listener.onTurnComplete()
                    "failed", "cancelled", "canceled", "completed" -> {
                        stopLoops()
                        logger.log(2, TAG, "DUPLEX_STATUS_TERMINAL status=$status audioChunks=${audioChunks.get()} frames=${sentFrames.get()}")
                        deliverClosed(status)
                    }
                }
            }

            "interaction.completed", "interaction.cancelled", "interaction.canceled" -> {
                stopLoops()
                val eventType = json.optString("event_type")
                logger.log(2, TAG, "DUPLEX_TERMINAL event=$eventType audioChunks=${audioChunks.get()} frames=${sentFrames.get()}")
                deliverClosed(eventType)
            }

            "error" -> {
                val errObj = json.optJSONObject("error")
                val code = errObj?.optString("code").orEmpty()
                val message = errObj?.optString("message").orEmpty().ifBlank { "Lỗi Duplex 1 không xác định" }
                stopLoops()
                logger.log(0, TAG, "DUPLEX_ERROR code=$code message=$message")
                deliverError(IllegalStateException(if (code.isNotBlank()) "$code: $message" else message))
            }

            else -> {
                val logged = unknownEventLogs.incrementAndGet()
                if (logged <= 10L) {
                    val keys = buildList {
                        val it = json.keys()
                        while (it.hasNext()) add(it.next())
                    }.joinToString(",")
                    logger.log(
                        2,
                        TAG,
                        "DUPLEX_UNHANDLED_EVENT n=$logged isBinary=$isBinary " +
                            "eventType=${eventType.ifBlank { "<missing>" }} keys=[$keys]",
                    )
                }
            }
        }
    }

    private fun dispatchDuplexToolCalls(json: JSONObject) {
        val singleName = json.optString("name").ifBlank { json.optString("function_name") }
        if (singleName.isNotBlank()) {
            val callId = json.optString("call_id").ifBlank { json.optString("id").ifBlank { "duplex-call" } }
            val args = json.optJSONObject("arguments")
                ?: json.optJSONObject("args")
                ?: runCatching { JSONObject(json.optString("arguments", "{}")) }.getOrDefault(JSONObject())
            logger.log(2, TAG, "DUPLEX_TOOL_CALL id=$callId name=$singleName args=${args.toString().take(240)}")
            listener.onToolCall(callId, singleName, args)
            return
        }
        val arrays = listOfNotNull(
            json.optJSONArray("tool_calls"),
            json.optJSONArray("functionCalls"),
            json.optJSONObject("delta")?.optJSONArray("tool_calls"),
        )
        for (arr in arrays) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val fn = item.optJSONObject("function") ?: item
                val name = fn.optString("name")
                if (name.isBlank()) continue
                val callId = item.optString("id").ifBlank { item.optString("call_id").ifBlank { "duplex-$i" } }
                val args = fn.optJSONObject("arguments")
                    ?: fn.optJSONObject("args")
                    ?: runCatching { JSONObject(fn.optString("arguments", "{}")) }.getOrDefault(JSONObject())
                logger.log(2, TAG, "DUPLEX_TOOL_CALL id=$callId name=$name args=${args.toString().take(240)}")
                listener.onToolCall(callId, name, args)
            }
        }
    }

    private fun handleDisconnect(code: Int, reason: String) {
        stopLoops()
        if (explicitlyClosed.get()) {
            deliverClosed(reason)
            return
        }
        val resumeId = interactionIdRef.get()
        if (reconnectRequested.getAndSet(false) && !resumeId.isNullOrBlank()) {
            logger.log(2, TAG, "Nối lại phiên Duplex 1 interactionId=$resumeId sau code=$code")
            openSocket(resumeInteractionId = resumeId, reason = "requires_reconnection")
            return
        }
        deliverClosed(reason)
    }

    private fun startLoops() {
        if (explicitlyClosed.get()) return
        if (keepaliveFuture == null || keepaliveFuture?.isCancelled == true) {
            keepaliveFuture = scheduler.scheduleAtFixedRate(
                { sendSilenceKeepalive() },
                0L,
                KEEPALIVE_INTERVAL_MS,
                TimeUnit.MILLISECONDS,
            )
        }
        if (frameFlushFuture == null || frameFlushFuture?.isCancelled == true) {
            frameFlushFuture = scheduler.scheduleAtFixedRate(
                { flushLatestFrameIfDue() },
                VIDEO_MIN_INTERVAL_MS,
                VIDEO_MIN_INTERVAL_MS,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun stopLoops() {
        keepaliveFuture?.cancel(false)
        keepaliveFuture = null
        frameFlushFuture?.cancel(false)
        frameFlushFuture = null
        nextKeepaliveDeadlineMs.set(0L)
    }

    private fun sendSilenceKeepalive() {
        if (explicitlyClosed.get() || !setupComplete.get()) return
        val ws = activeWebSocket.get() ?: return
        if (ws.queueSize() > maxQueuedWireBytes) return
        val now = SystemClock.elapsedRealtime()
        val deadline = nextKeepaliveDeadlineMs.get().let { if (it <= 0L) now else it }
        val blocks = (((now - deadline).coerceAtLeast(0L) / KEEPALIVE_INTERVAL_MS) + 1L)
            .coerceAtMost(SILENCE_KEEPALIVE_JSONS.size.toLong())
            .toInt()
        val nextDeadline = deadline + blocks * KEEPALIVE_INTERVAL_MS
        nextKeepaliveDeadlineMs.set(if (nextDeadline <= now) now + KEEPALIVE_INTERVAL_MS else nextDeadline)
        if (now - lastAudioSentAtMs.get() < REAL_AUDIO_GRACE_MS) return
        val ok = ws.send(SILENCE_KEEPALIVE_JSONS[blocks - 1])
        if (ok) {
            val count = keepaliveChunks.incrementAndGet()
            if (count == 1L || count % 300L == 0L) {
                logger.log(3, TAG, "DUPLEX_KEEPALIVE chunks=$count blocks=$blocks framesSent=${sentFrames.get()} audioChunks=${audioChunks.get()}")
            }
        }
    }

    private fun flushLatestFrameIfDue(): SendResult {
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (!setupComplete.get()) return SendResult.NOT_READY
        val ws = activeWebSocket.get() ?: return SendResult.NOT_READY
        val now = SystemClock.elapsedRealtime()
        val last = lastFrameSentAtMs.get()
        if (now - last < VIDEO_MIN_INTERVAL_MS) return SendResult.SENT
        if (ws.queueSize() > maxQueuedWireBytes) return SendResult.BACKPRESSURED
        val frame = latestPendingFrame.getAndSet(null) ?: return SendResult.SENT
        val payload = createVideoMessage(frame)
        return if (ws.send(payload)) {
            lastFrameSentAtMs.set(now)
            val sent = sentFrames.incrementAndGet()
            if (sent == 1L || sent % 30L == 0L) {
                logger.log(3, TAG, "DUPLEX_FRAME sent=$sent accepted=${acceptedFrames.get()} jpegBytes=${frame.size}")
            }
            SendResult.SENT
        } else {
            latestPendingFrame.compareAndSet(null, frame)
            SendResult.FAILED
        }
    }

    private fun deliverError(error: Throwable) {
        if (terminalDelivered.compareAndSet(false, true)) {
            listener.onError(error)
        }
    }

    private fun deliverClosed(reason: String) {
        if (terminalDelivered.compareAndSet(false, true)) {
            listener.onClosed(reason)
        }
    }

    companion object {
        const val MODEL = "gemini-live-duplex-1"
        private const val TAG = "GeminiLiveDuplex"
        private const val ENDPOINT_URL = "wss://generativelanguage.googleapis.com/v1beta/interactions/live"
        private const val DEFAULT_VOICE_LANGUAGE = "en-US"
        private const val DEFAULT_THINKING_LEVEL = "medium"
        private const val DEFAULT_MAX_QUEUED_WIRE_BYTES = 512L * 1024L
        private const val KEEPALIVE_INTERVAL_MS = 100L
        private const val REAL_AUDIO_GRACE_MS = 250L
        private const val VIDEO_MIN_INTERVAL_MS = 1_000L
        private const val SILENCE_BLOCK_BYTES = 3_200

        private val SILENCE_KEEPALIVE_JSONS: List<String> = List(4) { index ->
            val pcmB64 = Base64.getEncoder().encodeToString(ByteArray(SILENCE_BLOCK_BYTES * (index + 1)))
            JSONObject()
                .put("event_type", "input.audio.append")
                .put("data", pcmB64)
                .toString()
        }

        internal fun createInteractionMessage(
            outputLanguage: String,
            customPrompt: String? = null,
            voiceName: String? = null,
            voiceLanguage: String = DEFAULT_VOICE_LANGUAGE,
            thinkingLevel: String = DEFAULT_THINKING_LEVEL,
            screenControlEnabled: Boolean = false,
        ): String {
            val rawPrompt = customPrompt?.trim()?.takeIf(String::isNotBlank)
                ?: GeminiScreenDescriptionLiveClient.systemInstruction(outputLanguage)
            val basePrompt = if (screenControlEnabled) {
                ScreenControlProtocol.appendControlInstructions(rawPrompt, useNativeTools = true)
            } else {
                rawPrompt
            }
            val safeThinking = if (thinkingLevel in setOf("low", "medium", "high")) thinkingLevel else DEFAULT_THINKING_LEVEL
            val generationConfig = JSONObject()
                .put("thinking_level", safeThinking)
                .put("audio_config", JSONObject().put("input_stream", "audio/pcm;rate=16000"))

            voiceName?.trim()?.takeIf(String::isNotBlank)?.let { chosenVoice ->
                generationConfig.put(
                    "speech_config",
                    JSONArray().put(
                        JSONObject()
                            .put("voice", chosenVoice)
                            .put("language", voiceLanguage.ifBlank { DEFAULT_VOICE_LANGUAGE }),
                    ),
                )
            }

            return JSONObject()
                .put("event_type", "interaction.create")
                .put("model", MODEL)
                .put("store", false)
                .put("system_instruction", basePrompt)
                .put("generation_config", generationConfig)
                .apply {
                    if (screenControlEnabled) {
                        put("tools", ScreenControlProtocol.interactionsToolsJson())
                    }
                }
                .toString()
        }

        internal fun createVideoMessage(jpeg: ByteArray): String = JSONObject()
            .put("event_type", "input.video.append")
            .put("mime_type", "image/jpeg")
            .put("data", Base64.getEncoder().encodeToString(jpeg))
            .toString()
    }
}
