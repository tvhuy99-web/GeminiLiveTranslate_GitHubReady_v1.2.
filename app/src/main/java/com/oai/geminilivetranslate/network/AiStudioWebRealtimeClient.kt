package com.oai.geminilivetranslate.network

import android.os.SystemClock
import android.util.Base64
import com.oai.geminilivetranslate.GeminiTranslateApp
import com.oai.geminilivetranslate.core.SessionLogger
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Direct WebChannel `/v1/bidiGenerateContent` client for Google AI Studio Web mode.
 *
 * Replaces all legacy DOM/UI button-clicking scripts (`R11`–`R20`) for ALL 3 Live modes
 * (Live Screen Description, Live Translate, Live Transcribe) plus Voice Preview:
 *  1. `AiStudioWaaWebViewHost`: ultra-thin hidden Chromium WebView on `aistudio.google.com`
 *     for public `x-goog-api-key` sniffing + official BotGuard/WAA VM proof signing.
 *  2. `AiStudioSessionAuthProvider`: `CookieManager` + fresh 3-part `SAPISIDHASH` + `GetAiStudioBenefitTier`.
 *  3. `AiStudioWebChannelTransport`: pure Kotlin/OkHttp Handshake + Forward POST + Backchannel.
 *  4. `AiStudioBidiJspbCodec`: sparse JSPB encoder/decoder for all 3 Live profiles.
 */
internal class AiStudioWebRealtimeClient(
    private val targetLanguage: String,
    private val operationMode: GeminiLiveClient.OperationMode,
    private val logger: SessionLogger,
    private val listener: GeminiLiveClient.Listener,
    private val maxQueuedWireBytes: Long,
    private val screenDescription: Boolean = false,
    private val screenDescriptionModel: String = AiStudioBidiJspbCodec.MODEL_LIVE_SCREEN,
    private val screenDescriptionPrompt: String? = null,
    private val voiceName: String? = null,
    private val translateSystemInstruction: String? = null,
    private val proactiveVideo: Boolean = false,
) {
    private val appContext = GeminiTranslateApp.requireAppContext()
    private val closed = AtomicBoolean(false)
    private val terminalDelivered = AtomicBoolean(false)
    private val setupDelivered = AtomicBoolean(false)
    private val modelTurnInFlight = AtomicBoolean(false)

    private val responseServerEvents = AtomicLong(0L)
    private val inputTranscriptEvents = AtomicLong(0L)
    private val outputTranscriptEvents = AtomicLong(0L)
    private val interimTranscriptEvents = AtomicLong(0L)
    private val modelTextEvents = AtomicLong(0L)
    private val textDispatchEvents = AtomicLong(0L)
    private val audioChunksRx = AtomicLong(0L)
    private val audioBytesRx = AtomicLong(0L)
    private val turnCompleteEvents = AtomicLong(0L)
    private val audioChunksTx = AtomicLong(0L)
    private val videoFramesTx = AtomicLong(0L)
    private val heartbeatTx = AtomicLong(0L)

    @Volatile private var waaHost: AiStudioWaaWebViewHost? = null
    @Volatile private var transport: AiStudioWebChannelTransport? = null
    @Volatile private var connectStartedAtMs: Long = 0L
    @Volatile private var lastHeartbeatAtMs: Long = 0L
    @Volatile private var modelTurnActivityAtMs: Long = 0L
    @Volatile private var latestResumptionToken: String? = null

    private val profile: AiStudioBidiJspbCodec.LiveProfile = when {
        screenDescription -> AiStudioBidiJspbCodec.LiveProfile.SCREEN_DESCRIPTION
        operationMode == GeminiLiveClient.OperationMode.TRANSCRIBE -> AiStudioBidiJspbCodec.LiveProfile.TRANSCRIBE
        else -> AiStudioBidiJspbCodec.LiveProfile.TRANSLATE
    }

    private val modelId: String = when (profile) {
        AiStudioBidiJspbCodec.LiveProfile.SCREEN_DESCRIPTION -> {
            val raw = screenDescriptionModel.trim()
            if (raw.isBlank() || raw == AiStudioBidiJspbCodec.MODEL_LIVE_SCREEN) {
                "gemini-3.8-live"
            } else {
                raw
            }
        }
        AiStudioBidiJspbCodec.LiveProfile.TRANSLATE -> AiStudioBidiJspbCodec.MODEL_LIVE_TRANSLATE
        AiStudioBidiJspbCodec.LiveProfile.TRANSCRIBE -> AiStudioBidiJspbCodec.MODEL_LIVE_TRANSCRIBE
    }

    private val effectiveVoiceName: String? = when (profile) {
        AiStudioBidiJspbCodec.LiveProfile.TRANSCRIBE -> null
        AiStudioBidiJspbCodec.LiveProfile.SCREEN_DESCRIPTION -> {
            val raw = voiceName?.trim().orEmpty()
            if (raw.isBlank() || raw.contains('-')) "Zephyr" else raw
        }
        AiStudioBidiJspbCodec.LiveProfile.TRANSLATE -> {
            val raw = voiceName?.trim().orEmpty()
            if (raw.isBlank() || raw.contains('-')) "Arlo" else raw
        }
    }

    private val effectiveSystemInstruction: String? = when (profile) {
        AiStudioBidiJspbCodec.LiveProfile.SCREEN_DESCRIPTION -> screenDescriptionPrompt?.trim()?.takeIf { it.isNotEmpty() }
        AiStudioBidiJspbCodec.LiveProfile.TRANSLATE -> translateSystemInstruction?.trim()?.takeIf { it.isNotEmpty() }
        AiStudioBidiJspbCodec.LiveProfile.TRANSCRIBE -> null
    }

    private val isVoicePreview: Boolean =
        screenDescription && (screenDescriptionPrompt?.trim()?.startsWith("Đọc to nguyên văn") == true)

    fun connect() {
        if (closed.get()) return
        connectStartedAtMs = SystemClock.elapsedRealtime()
        logger.log(
            2,
            TAG,
            "CONNECT_START version=$VERSION profile=$profile model=$modelId target=$targetLanguage " +
                "voice=${effectiveVoiceName ?: "default"}(raw=${voiceName ?: "default"}) proactiveVideo=$proactiveVideo voicePreview=$isVoicePreview " +
                "sysInstLen=${effectiveSystemInstruction?.length ?: 0} maxQueuedBytes=$maxQueuedWireBytes",
        )

        thread(name = "AiStudioDirectConnect", isDaemon = true) {
            runConnectSequence()
        }
    }

    private fun runConnectSequence() {
        try {
            // 1. Audit cookies from Android CookieManager
            val cookieAudit = AiStudioSessionAuthProvider.readCookiesForAiStudio(logger)
            if (cookieAudit.sapisid.isNullOrBlank() &&
                cookieAudit.sapisid1p.isNullOrBlank() &&
                cookieAudit.sapisid3p.isNullOrBlank()
            ) {
                throw IllegalStateException("AI_STUDIO_NOT_LOGGED_IN_NO_SAPISID_COOKIES")
            }

            // 2. Start ultra-thin hidden WebView to sniff public x-goog-api-key + host BotGuard VM
            val host = AiStudioWaaWebViewHost(appContext, logger)
            waaHost = host
            if (closed.get()) {
                host.close()
                return
            }
            val sniffed = host.bootstrapConfig(timeoutMs = 22_000L)
            if (closed.get()) return

            // 3. Build 3-part SAPISIDHASH Authorization header (regenerated fresh on every request)
            val initialAuthHeader = AiStudioSessionAuthProvider.buildSapisidAuthorization(
                sapisid = cookieAudit.sapisid,
                sapisid1p = cookieAudit.sapisid1p,
                sapisid3p = cookieAudit.sapisid3p,
            )
            logger.log(
                2,
                TAG,
                "AUTH_READY parts=${initialAuthHeader.split(' ').count { it.startsWith("SAPISID") }} " +
                    "authLen=${initialAuthHeader.length} apiKey=${AiStudioSessionAuthProvider.maskKey(sniffed.apiKey)}",
            )

            // 4. Shared OkHttpClient for control-plane calls (BenefitTier + Waa/Create + BotGuard JS download)
            val controlHttpClient = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()

            val resolvedTier = sniffed.g1Tier ?: AiStudioSessionAuthProvider.resolveBenefitTier(
                httpClient = controlHttpClient,
                cookieHeader = cookieAudit.rawHeader,
                authorizationHeader = initialAuthHeader,
                apiKey = sniffed.apiKey,
                authUser = sniffed.authUser,
                visitId = sniffed.visitId,
                userAgent = sniffed.userAgent,
                logger = logger,
            )

            val authSnapshot = AiStudioSessionAuthProvider.AuthSnapshot(
                cookieHeader = cookieAudit.rawHeader,
                sapisid = cookieAudit.sapisid,
                sapisid1p = cookieAudit.sapisid1p,
                sapisid3p = cookieAudit.sapisid3p,
                apiKey = sniffed.apiKey,
                waaApiKey = sniffed.waaApiKey,
                authUser = sniffed.authUser,
                visitId = sniffed.visitId,
                g1Tier = resolvedTier,
                userAgent = sniffed.userAgent,
                ext519733851Bin = sniffed.ext519733851Bin,
            )

            // 5. Initialize WAA/BotGuard VM (OkHttp challenge/JS fetch + WebView evaluateJavascript)
            if (closed.get()) return
            host.initWaaVm(
                httpClient = controlHttpClient,
                authSnapshot = authSnapshot,
                timeoutMs = 22_000L,
            )
            if (closed.get()) return
            runWaaAndCatalogProbeOnce(host, authSnapshot)
            if (closed.get()) return

            // 6. Connect pure Kotlin/OkHttp WebChannel (Handshake + Backchannel + Forward POST)
            val wc = AiStudioWebChannelTransport(
                webHost = host,
                logger = logger,
                maxQueuedWireBytes = maxQueuedWireBytes,
                listener = object : AiStudioWebChannelTransport.Listener {
                    override fun onHandshakeComplete(sid: String, gsessionId: String) {
                        val ms = SystemClock.elapsedRealtime() - connectStartedAtMs
                        logger.log(
                            2,
                            TAG,
                            "TRANSPORT_OPEN ms=$ms sid=${sid.take(10)}... " +
                                "gsession=${if (gsessionId.isNotEmpty()) "${gsessionId.take(10)}..." else "<none>"}",
                        )
                        listener.onOpen()
                    }

                    override fun onServerEvent(event: AiStudioBidiJspbCodec.ServerEvent) {
                        handleServerEvent(event)
                    }

                    override fun onTransportError(error: Throwable) {
                        deliverErrorOnce(error)
                    }

                    override fun onTransportClosed(reason: String) {
                        deliverClosedOnce(reason)
                    }
                },
            )
            transport = wc
            wc.connect(authSnapshot)
            if (closed.get()) return

            // 7. Build, sign, and enqueue initial `setup` frame
            val setupSpec = AiStudioBidiJspbCodec.SetupSpec(
                profile = profile,
                modelId = modelId,
                targetLanguage = targetLanguage,
                systemInstruction = effectiveSystemInstruction,
                voiceName = effectiveVoiceName,
                proactiveVideo = proactiveVideo,
                resumptionToken = latestResumptionToken,
            )
            val setupArray = AiStudioBidiJspbCodec.buildSetupArray(setupSpec)
            val bindingPrompt = AiStudioBidiJspbCodec.buildSetupBindingPrompt(setupSpec)
            logger.log(
                2,
                TAG,
                "SETUP_SIGN_START model=$modelId profile=$profile bindingPromptLen=${bindingPrompt.length} " +
                    "setupJsonLen=${setupArray.toString().length}",
            )
            val setupProof = host.sign(bindingPrompt)
            logger.log(
                2,
                TAG,
                "SETUP_SIGNED proofLen=${setupProof.length} proofPrefix=${setupProof.take(24)} " +
                    "setupHead=${setupArray.toString().take(320)}",
            )
            val setupWire = AiStudioBidiJspbCodec.encodeSetupWire(setupArray, setupProof)
            val enqueueRes = wc.enqueue(
                kind = AiStudioWebChannelTransport.FrameKind.SETUP,
                wireJson = setupWire,
                diagnosticId = 1L,
            )
            logger.log(
                2,
                TAG,
                "SETUP_ENQUEUED result=$enqueueRes wireLen=${setupWire.length} " +
                    "elapsedMs=${SystemClock.elapsedRealtime() - connectStartedAtMs}",
            )
        } catch (e: Throwable) {
            if (!closed.get()) {
                logger.log(
                    0,
                    TAG,
                    "CONNECT_FAILED elapsedMs=${SystemClock.elapsedRealtime() - connectStartedAtMs} " +
                        "profile=$profile model=$modelId err=${e.message}",
                    e,
                )
                deliverErrorOnce(e)
                close(graceful = false)
            }
        }
    }

    fun sendAudio(pcm16kMono: ByteArray): GeminiLiveClient.SendResult {
        if (closed.get()) return GeminiLiveClient.SendResult.CLOSED
        if (!setupDelivered.get()) return GeminiLiveClient.SendResult.NOT_READY
        val wc = transport ?: return GeminiLiveClient.SendResult.NOT_READY
        val host = waaHost ?: return GeminiLiveClient.SendResult.NOT_READY
        if (pcm16kMono.isEmpty()) return GeminiLiveClient.SendResult.SENT

        return try {
            val b64 = Base64.encodeToString(pcm16kMono, Base64.NO_WRAP)
            val proof = host.sign("")
            val wire = AiStudioBidiJspbCodec.encodeRealtimeAudioWire(
                base64Pcm = b64,
                waaProof = proof,
                mimeType = "audio/pcm;rate=16000",
            )
            val seq = audioChunksTx.incrementAndGet()
            val res = wc.enqueue(
                kind = AiStudioWebChannelTransport.FrameKind.AUDIO,
                wireJson = wire,
                diagnosticId = seq,
            )
            if (seq <= 3L || seq % 50L == 0L || res != GeminiLiveClient.SendResult.SENT) {
                logger.log(
                    if (res == GeminiLiveClient.SendResult.SENT) 3 else 1,
                    TAG,
                    "AUDIO_TX seq=$seq pcmBytes=${pcm16kMono.size} wireChars=${wire.length} result=$res",
                )
            }
            res
        } catch (e: Throwable) {
            logger.log(0, TAG, "AUDIO_TX_ERROR: ${e.message}", e)
            GeminiLiveClient.SendResult.FAILED
        }
    }

    fun sendAudioStreamEnd(): GeminiLiveClient.SendResult {
        if (closed.get()) return GeminiLiveClient.SendResult.CLOSED
        if (!setupDelivered.get()) return GeminiLiveClient.SendResult.NOT_READY
        val wc = transport ?: return GeminiLiveClient.SendResult.NOT_READY
        val host = waaHost ?: return GeminiLiveClient.SendResult.NOT_READY

        return try {
            val proof = host.sign("")
            val wire = AiStudioBidiJspbCodec.encodeMediaEndWire(proof)
            val res = wc.enqueue(
                kind = AiStudioWebChannelTransport.FrameKind.MEDIA_END,
                wireJson = wire,
            )
            logger.log(2, TAG, "MEDIA_END_TX result=$res audioChunksTx=${audioChunksTx.get()}")
            res
        } catch (e: Throwable) {
            logger.log(0, TAG, "MEDIA_END_TX_ERROR: ${e.message}", e)
            GeminiLiveClient.SendResult.FAILED
        }
    }

    fun sendVideoFrame(jpeg: ByteArray, diagnosticFrameId: Long = 0L): GeminiLiveClient.SendResult {
        if (closed.get()) return GeminiLiveClient.SendResult.CLOSED
        if (!setupDelivered.get()) return GeminiLiveClient.SendResult.NOT_READY
        val wc = transport ?: return GeminiLiveClient.SendResult.NOT_READY
        val host = waaHost ?: return GeminiLiveClient.SendResult.NOT_READY
        if (jpeg.isEmpty()) return GeminiLiveClient.SendResult.FAILED

        return try {
            val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
            val proof = host.sign("")
            val wire = AiStudioBidiJspbCodec.encodeRealtimeImageWire(
                base64Jpeg = b64,
                waaProof = proof,
                mimeType = "image/jpeg",
            )
            val seq = videoFramesTx.incrementAndGet()
            val res = wc.enqueue(
                kind = AiStudioWebChannelTransport.FrameKind.IMAGE,
                wireJson = wire,
                diagnosticId = if (diagnosticFrameId > 0L) diagnosticFrameId else seq,
                dropOlderSameKindIfImage = true,
            )
            if (seq <= 5L || seq % 15L == 0L || res != GeminiLiveClient.SendResult.SENT) {
                logger.log(
                    if (res == GeminiLiveClient.SendResult.SENT) 2 else 1,
                    TAG,
                    "FRAME_TX seq=$seq diagId=$diagnosticFrameId jpegBytes=${jpeg.size} " +
                        "wireChars=${wire.length} result=$res turnInFlight=${modelTurnInFlight.get()}",
                )
            }

            // When proactiveVideo is off, send a lightweight text heartbeat if no turn is active
            if (res == GeminiLiveClient.SendResult.SENT && !proactiveVideo && !isVoicePreview) {
                maybeSendScreenHeartbeat(wc, host)
            }
            res
        } catch (e: Throwable) {
            logger.log(0, TAG, "FRAME_TX_ERROR diagId=$diagnosticFrameId: ${e.message}", e)
            GeminiLiveClient.SendResult.FAILED
        }
    }

    private fun maybeSendScreenHeartbeat(
        wc: AiStudioWebChannelTransport,
        host: AiStudioWaaWebViewHost,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (modelTurnInFlight.get()) {
            val idleMs = now - modelTurnActivityAtMs
            if (modelTurnActivityAtMs > 0L && idleMs >= STALE_TURN_RESET_MS) {
                logger.log(1, TAG, "SCREEN_HEARTBEAT_STALE_TURN_RESET idleMs=$idleMs")
                modelTurnInFlight.set(false)
            } else {
                return
            }
        }
        if (now - lastHeartbeatAtMs < SCREEN_HEARTBEAT_MIN_INTERVAL_MS) return
        lastHeartbeatAtMs = now
        val hbSeq = heartbeatTx.incrementAndGet()
        runCatching {
            val proof = host.sign("")
            val wire = AiStudioBidiJspbCodec.encodeRealtimeTextWire(
                text = GeminiScreenDescriptionLiveClient.HEARTBEAT_TEXT,
                waaProof = proof,
            )
            val res = wc.enqueue(
                kind = AiStudioWebChannelTransport.FrameKind.TEXT,
                wireJson = wire,
                diagnosticId = hbSeq,
            )
            if (res == GeminiLiveClient.SendResult.SENT) {
                modelTurnInFlight.set(true)
                modelTurnActivityAtMs = now
            }
            logger.log(2, TAG, "SCREEN_HEARTBEAT_TX seq=$hbSeq result=$res")
        }.onFailure { err ->
            logger.log(1, TAG, "SCREEN_HEARTBEAT_TX_ERROR seq=$hbSeq: ${err.message}")
        }
    }

    private fun triggerVoicePreviewTurn() {
        val prompt = screenDescriptionPrompt?.trim() ?: return
        val wc = transport ?: return
        val host = waaHost ?: return
        thread(name = "AiStudioVoicePreviewTx", isDaemon = true) {
            runCatching {
                val proof = host.sign(prompt)
                val wire = AiStudioBidiJspbCodec.encodeClientContentTextWire(
                    text = prompt,
                    turnComplete = true,
                    waaProof = proof,
                )
                val res = wc.enqueue(
                    kind = AiStudioWebChannelTransport.FrameKind.CLIENT_CONTENT,
                    wireJson = wire,
                )
                logger.log(2, TAG, "VOICE_PREVIEW_TX result=$res promptLen=${prompt.length}")
            }.onFailure { err ->
                logger.log(0, TAG, "VOICE_PREVIEW_TX_ERROR: ${err.message}", err)
                deliverErrorOnce(err)
            }
        }
    }

    private fun handleServerEvent(event: AiStudioBidiJspbCodec.ServerEvent) {
        if (closed.get()) return
        when (event) {
            AiStudioBidiJspbCodec.ServerEvent.SetupComplete -> {
                if (setupDelivered.compareAndSet(false, true)) {
                    val ms = SystemClock.elapsedRealtime() - connectStartedAtMs
                    logger.log(2, TAG, "SETUP_COMPLETE ms=$ms profile=$profile model=$modelId")
                    listener.onSetupComplete()
                    if (isVoicePreview) {
                        triggerVoicePreviewTurn()
                    }
                }
            }

            is AiStudioBidiJspbCodec.ServerEvent.ModelAudio -> {
                responseServerEvents.incrementAndGet()
                modelTurnInFlight.set(true)
                modelTurnActivityAtMs = SystemClock.elapsedRealtime()
                val pcm = runCatching { Base64.decode(event.base64Data, Base64.DEFAULT) }.getOrNull()
                if (pcm != null && pcm.isNotEmpty()) {
                    val count = audioChunksRx.incrementAndGet()
                    val totalBytes = audioBytesRx.addAndGet(pcm.size.toLong())
                    if (count <= 3L || count % 40L == 0L) {
                        logger.log(
                            3,
                            TAG,
                            "AUDIO_RX chunk=#$count bytes=${pcm.size} totalBytes=$totalBytes mime=${event.mimeType}",
                        )
                    }
                    listener.onAudio(pcm)
                }
            }

            is AiStudioBidiJspbCodec.ServerEvent.ModelText -> {
                responseServerEvents.incrementAndGet()
                if (!event.isThought && event.text.isNotEmpty()) {
                    modelTurnInFlight.set(true)
                    modelTurnActivityAtMs = SystemClock.elapsedRealtime()
                    val count = modelTextEvents.incrementAndGet()
                    textDispatchEvents.incrementAndGet()
                    if (count <= 5L || count % 20L == 0L) {
                        logger.log(3, TAG, "MODEL_TEXT_RX #$count len=${event.text.length}")
                    }
                    listener.onText(event.text)
                }
            }

            is AiStudioBidiJspbCodec.ServerEvent.OutputTranscription -> {
                responseServerEvents.incrementAndGet()
                modelTurnInFlight.set(true)
                modelTurnActivityAtMs = SystemClock.elapsedRealtime()
                val count = outputTranscriptEvents.incrementAndGet()
                textDispatchEvents.incrementAndGet()
                if (count <= 5L || count % 20L == 0L) {
                    logger.log(3, TAG, "OUTPUT_TX_RX #$count len=${event.text.length} finished=${event.finished}")
                }
                listener.onText(event.text)
            }

            is AiStudioBidiJspbCodec.ServerEvent.InputTranscription -> {
                responseServerEvents.incrementAndGet()
                val count = inputTranscriptEvents.incrementAndGet()
                if (count <= 5L || count % 20L == 0L) {
                    logger.log(3, TAG, "INPUT_TX_RX #$count len=${event.text.length} finished=${event.finished}")
                }
                listener.onInputTranscript(event.text)
                if (profile == AiStudioBidiJspbCodec.LiveProfile.TRANSCRIBE) {
                    textDispatchEvents.incrementAndGet()
                    listener.onText(event.text)
                }
            }

            is AiStudioBidiJspbCodec.ServerEvent.InterimInputTranscription -> {
                responseServerEvents.incrementAndGet()
                val count = interimTranscriptEvents.incrementAndGet()
                if (count <= 5L || count % 20L == 0L) {
                    logger.log(3, TAG, "INTERIM_TX_RX #$count len=${event.text.length}")
                }
                listener.onInterimTranscript(event.text)
            }

            AiStudioBidiJspbCodec.ServerEvent.TurnComplete -> {
                modelTurnInFlight.set(false)
                val count = turnCompleteEvents.incrementAndGet()
                logger.log(
                    2,
                    TAG,
                    "TURN_COMPLETE #$count audioChunksRx=${audioChunksRx.get()} textEvents=${textDispatchEvents.get()}",
                )
                listener.onTurnComplete()
            }

            AiStudioBidiJspbCodec.ServerEvent.GenerationComplete -> {
                logger.log(3, TAG, "GENERATION_COMPLETE")
            }

            AiStudioBidiJspbCodec.ServerEvent.Interrupted -> {
                modelTurnInFlight.set(false)
                logger.log(2, TAG, "SERVER_INTERRUPTED")
                listener.onInterrupted()
            }

            is AiStudioBidiJspbCodec.ServerEvent.GoAway -> {
                val timeLeft = event.timeLeftSeconds?.let { "${it}s" }
                logger.log(1, TAG, "SERVER_GO_AWAY timeLeft=${timeLeft ?: "unknown"} raw=${event.raw}")
                listener.onGoAway(timeLeft)
            }

            is AiStudioBidiJspbCodec.ServerEvent.SessionResumption -> {
                if (!event.token.isNullOrBlank()) {
                    latestResumptionToken = event.token
                }
                logger.log(
                    2,
                    TAG,
                    "SESSION_RESUMPTION resumable=${event.resumable} hasToken=${!event.token.isNullOrBlank()} " +
                        "tokenLen=${event.token?.length ?: 0}",
                )
                listener.onSessionResumptionUpdate(event.resumable, event.token)
            }

            is AiStudioBidiJspbCodec.ServerEvent.RpcError -> {
                // Logged and terminated by transport
            }

            is AiStudioBidiJspbCodec.ServerEvent.Control -> {
                // Handled by transport
            }

            is AiStudioBidiJspbCodec.ServerEvent.Unknown -> {
                logger.log(3, TAG, "SERVER_UNKNOWN_EVENT ${event.summary}")
            }
        }
    }

    fun backpressureStats(): GeminiLiveClient.BackpressureStats =
        transport?.backpressureStats() ?: GeminiLiveClient.BackpressureStats(0L, 0L, 0L)

    fun responseStats(): GeminiLiveClient.ResponseStats = GeminiLiveClient.ResponseStats(
        serverContentEvents = responseServerEvents.get(),
        inputTranscriptEvents = inputTranscriptEvents.get(),
        outputTranscriptionObjects = outputTranscriptEvents.get(),
        outputTextEvents = outputTranscriptEvents.get(),
        modelTextEvents = modelTextEvents.get(),
        textDispatchEvents = textDispatchEvents.get(),
        audioChunks = audioChunksRx.get(),
        audioBytes = audioBytesRx.get(),
        turnCompleteEvents = turnCompleteEvents.get(),
    )

    fun close(graceful: Boolean = true) {
        if (!closed.compareAndSet(false, true)) return
        logger.log(
            2,
            TAG,
            "CLOSE graceful=$graceful profile=$profile model=$modelId setup=${setupDelivered.get()} " +
                "audioTx=${audioChunksTx.get()} frameTx=${videoFramesTx.get()} hbTx=${heartbeatTx.get()} " +
                "audioRx=${audioChunksRx.get()} audioRxBytes=${audioBytesRx.get()} " +
                "textRx=${textDispatchEvents.get()} turns=${turnCompleteEvents.get()}",
        )
        transport?.close(graceful = graceful, reason = if (graceful) "client-close" else "client-abort")
        transport = null
        waaHost?.close()
        waaHost = null
        deliverClosedOnce(if (graceful) "client-close" else "client-abort")
    }

    private fun deliverErrorOnce(error: Throwable) {
        if (terminalDelivered.compareAndSet(false, true)) {
            listener.onError(error)
        }
    }

    private fun deliverClosedOnce(reason: String) {
        if (terminalDelivered.compareAndSet(false, true)) {
            listener.onClosed(reason)
        }
    }

    private fun runWaaAndCatalogProbeOnce(
        host: AiStudioWaaWebViewHost,
        auth: AiStudioSessionAuthProvider.AuthSnapshot,
    ) {
        if (!probeCompleted.compareAndSet(false, true)) return
        val baseHeaders = LinkedHashMap<String, String>().apply {
            put("Authorization", auth.freshAuthorizationHeader())
            put("Content-Type", "application/json+protobuf")
            put("X-Goog-Api-Key", auth.apiKey)
            put("X-Goog-AuthUser", auth.authUser)
            put("X-User-Agent", "grpc-web-javascript/0.1")
            if (auth.visitId.isNotBlank()) put("X-Aistudio-Visit-Id", auth.visitId)
            auth.ext519733851Bin?.takeIf { it.isNotBlank() }?.let { put("X-Goog-Ext-519733851-Bin", it) }
        }

        // Probe A: ListModels to inspect bidiGenerateContent models, accessModes, and voices for this account
        runCatching {
            val res = host.wcFetchText(
                method = "POST",
                url = "https://alkalimakersuite-pa.clients6.google.com/\$rpc/google.internal.alkali.applications.makersuite.v1.MakerSuiteService/ListModels",
                headers = baseHeaders,
                body = "[]",
                timeoutMs = 15_000L,
            )
            if (res.status == 200) {
                val root = JSONArray(res.body)
                val rows = root.optJSONArray(0)
                val total = rows?.length() ?: 0
                val bidiSummaries = ArrayList<String>()
                for (i in 0 until total) {
                    val row = rows?.optJSONArray(i) ?: continue
                    val methods = row.optJSONArray(7) ?: continue
                    var hasBidi = false
                    for (j in 0 until methods.length()) {
                        if (methods.optString(j) == "bidiGenerateContent") {
                            hasBidi = true
                            break
                        }
                    }
                    if (!hasBidi) continue
                    val id = row.optString(0).removePrefix("models/")
                    val access = row.optJSONArray(82)?.toString() ?: "[]"
                    val defVoice = row.optJSONArray(88)?.optString(0).orEmpty()
                    val voicesArr = row.optJSONArray(65)
                    val voiceCount = voicesArr?.length() ?: 0
                    val sampleVoices = ArrayList<String>()
                    for (k in 0 until minOf(voiceCount, 5)) {
                        val vItem = voicesArr?.opt(k)
                        val vName = when (vItem) {
                            is JSONArray -> vItem.optString(0)
                            is String -> vItem
                            else -> ""
                        }
                        if (vName.isNotBlank()) sampleVoices.add(vName)
                    }
                    bidiSummaries.add(
                        "$id(access=$access,defVoice=$defVoice,voices=$voiceCount:[${sampleVoices.joinToString(",")}])",
                    )
                }
                logger.log(
                    2,
                    TAG,
                    "DIAG_LIST_MODELS_OK total=$total bidiCount=${bidiSummaries.size} " +
                        "bidi=[${bidiSummaries.joinToString("; ").take(1200)}]",
                )
            } else {
                logger.log(
                    1,
                    TAG,
                    "DIAG_LIST_MODELS_FAIL status=${res.status} body=${res.body.take(300)}",
                )
            }
        }.onFailure { err ->
            logger.log(1, TAG, "DIAG_LIST_MODELS_ERR err=${err.message}")
        }

        // Probe B: GenerateTitle with WAA proof to test whether our BotGuard proof itself is accepted
        runCatching {
            val probeProof = host.sign("hello")
            val reqBody = JSONArray()
                .put("hello")
                .put(JSONObject.NULL)
                .put(probeProof)
                .toString()
            val titleHeaders = LinkedHashMap(baseHeaders).apply {
                put("Authorization", auth.freshAuthorizationHeader())
            }
            val res = host.wcFetchText(
                method = "POST",
                url = "https://alkalimakersuite-pa.clients6.google.com/\$rpc/google.internal.alkali.applications.makersuite.v1.MakerSuiteService/GenerateTitle",
                headers = titleHeaders,
                body = reqBody,
                timeoutMs = 15_000L,
            )
            logger.log(
                2,
                TAG,
                "DIAG_WAA_PROOF_PROBE status=${res.status} proofLen=${probeProof.length} " +
                    "extBinLen=${auth.ext519733851Bin?.length ?: 0} body=${res.body.take(260)}",
            )
        }.onFailure { err ->
            logger.log(1, TAG, "DIAG_WAA_PROOF_PROBE_ERR err=${err.message}")
        }
    }

    companion object {
        const val VERSION = "2026-12-17-direct-webchannel-bidi-v1"
        private const val TAG = "AiStudioDirectLive"
        private const val SCREEN_HEARTBEAT_MIN_INTERVAL_MS = 2_500L
        private const val STALE_TURN_RESET_MS = 15_000L
        private val probeCompleted = AtomicBoolean(false)
    }
}
