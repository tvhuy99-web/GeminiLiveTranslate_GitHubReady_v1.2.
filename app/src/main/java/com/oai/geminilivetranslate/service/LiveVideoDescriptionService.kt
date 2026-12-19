package com.oai.geminilivetranslate.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import androidx.core.content.ContextCompat
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.oai.geminilivetranslate.MainActivity
import com.oai.geminilivetranslate.R
import com.oai.geminilivetranslate.audio.FullDuplexVoiceProcessor
import com.oai.geminilivetranslate.audio.StreamingPcmPlayer
import com.oai.geminilivetranslate.core.AiConnectionModeStore
import com.oai.geminilivetranslate.core.ApiKeyStore
import com.oai.geminilivetranslate.core.AppPreferences
import com.oai.geminilivetranslate.core.LanguageCatalog
import com.oai.geminilivetranslate.core.SessionLogger
import com.oai.geminilivetranslate.network.GeminiApiErrorClassifier
import com.oai.geminilivetranslate.network.ScreenDescriptionLiveClient
import com.oai.geminilivetranslate.video.CameraFrameCapture
import com.oai.geminilivetranslate.video.ScreenFrameCapture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class LiveVideoDescriptionService : Service() {
    private lateinit var preferences: AppPreferences
    private lateinit var logger: SessionLogger
    private var mediaProjection: MediaProjection? = null
    private var frameCapture: ScreenFrameCapture? = null
    private var cameraCapture: CameraFrameCapture? = null
    private var activeUseCamera: Boolean = false
    private var liveClient: ScreenDescriptionLiveClient? = null
    private var outputPlayer: StreamingPcmPlayer? = null
    private var micRecord: AudioRecord? = null
    private var micEchoCanceler: AcousticEchoCanceler? = null
    private var micNoiseSuppressor: NoiseSuppressor? = null
    private var voiceProcessor: FullDuplexVoiceProcessor? = null
    private var activeModelName: String = ""
    private var micThread: Thread? = null
    private var activeMicEnabled: Boolean = false
    private var projectionCallback: MediaProjection.Callback? = null
    private val stopping = AtomicBoolean(false)
    private val frameDispatchSeq = AtomicLong(0L)
    private val setupCompleteCallbacks = AtomicLong(0L)
    private val setupExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "LiveDescSetup").apply { isDaemon = true }
    }
    private val transcript = StringBuilder()
    private var lastTranscriptChunk = ""

    override fun onCreate() {
        super.onCreate()
        preferences = AppPreferences(this)
        logger = SessionLogger(this, preferences)
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopSession("Đã dừng mô tả thời gian thực")
            ACTION_START -> startSession(intent)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopSession("Đã dừng mô tả thời gian thực", stopSelfAfter = false)
        setupExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun startSession(intent: Intent) {
        if (uiState.value.running) return
        stopping.set(false)
        transcript.setLength(0)
        lastTranscriptChunk = ""
        publish("Đang khởi động...", running = true, transcriptText = "", error = null)
        val useCamera = intent.getBooleanExtra(EXTRA_USE_CAMERA, preferences.loadLiveCameraEnabled())
        activeUseCamera = useCamera
        val micRequested = preferences.loadLiveMicEnabled()
        val hasMicPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        activeMicEnabled = micRequested && hasMicPerm
        if (micRequested && !hasMicPerm) {
            logger.log(1, TAG, "Thiếu quyền RECORD_AUDIO; tạm giữ chế độ im lặng")
        }
        if (useCamera) {
            val hasCamPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            if (!hasCamPerm) {
                failSession("Thiếu quyền camera")
                return
            }
        }
        startForegroundNow("Đang khởi động...", includeMic = activeMicEnabled, useCamera = useCamera)

        val connectionMode = AiConnectionModeStore(this).load()
        val apiKey = if (connectionMode == AiConnectionModeStore.MODE_API_KEY) {
            val keyState = ApiKeyStore(this).load()
            keyState.selected?.takeIf { it in keyState.keys } ?: keyState.keys.firstOrNull()
        } else {
            null
        }
        if (connectionMode == AiConnectionModeStore.MODE_API_KEY && apiKey.isNullOrBlank()) {
            failSession("Chưa có Gemini API Key")
            return
        }

        val projection: MediaProjection? = if (useCamera) {
            null
        } else {
            val resultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, Int.MIN_VALUE)
            val projectionData = projectionIntent(intent)
            if (resultCode == Int.MIN_VALUE || projectionData == null) {
                failSession("Thiếu quyền chia sẻ màn hình")
                return
            }

            val created = runCatching {
                getSystemService(MediaProjectionManager::class.java)
                    .getMediaProjection(resultCode, projectionData)
            }.getOrElse {
                failSession("Không tạo được phiên chia sẻ màn hình: ${it.message ?: it.javaClass.simpleName}", it)
                return
            } ?: run {
                failSession("Android không trả về phiên chia sẻ màn hình")
                return
            }
            mediaProjection = created
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    if (!stopping.get()) stopSession("Quyền chia sẻ màn hình đã kết thúc")
                }
            }
            projectionCallback = callback
            created.registerCallback(callback, null)
            created
        }

        val settings = preferences.load()
        val customPrompt = preferences.loadLiveDescriptionPrompt()
            .trim()
            .takeIf(String::isNotBlank)
        val selectedModel = preferences.loadScreenDescriptionLiveModel()
        val activeModel = AppPreferences.resolveActiveScreenDescriptionLiveModel(selectedModel)
        activeModelName = activeModel
        logger.log(2, TAG, "MODEL_SELECTED model=$activeModel modelFallback=false")
        val duplexProcessor = if (activeMicEnabled && connectionMode != AiConnectionModeStore.MODE_AI_STUDIO) {
            FullDuplexVoiceProcessor(this, logger, tag = "LiveDescVoice")
        } else {
            null
        }
        voiceProcessor = duplexProcessor
        val player = StreamingPcmPlayer(
            sampleRate = 24_000,
            bufferBytes = settings.translatedBufferBytes,
            queueCapacity = maxOf(settings.translatedQueueMax, 128),
            initialJitterChunks = if (settings.qualityMode) settings.outputJitterTarget else 1,
            logger = logger,
            diagnosticName = "TranslatedPlayer-${settings.aiAudioStreamType}",
            burstPrimingBytes = 11_520,
            onPlaybackPcmWritten = duplexProcessor?.let { proc ->
                { data, offset, length, delayMs -> proc.onPlaybackPcm24k(data, offset, length, delayMs) }
            },
        )
        runCatching {
            player.setVolume(settings.translatedVolume)
            player.start()
        }.onFailure {
            failSession("Không khởi tạo được audio output: ${it.message ?: it.javaClass.simpleName}", it)
            return
        }
        outputPlayer = player

        val dispatchFrame: (ByteArray) -> Unit = { jpeg ->
            val seq = frameDispatchSeq.incrementAndGet()
            val clientSnapshot = liveClient
            val trace = seq <= 10L || seq % 30L == 0L
            if (trace) {
                logger.log(
                    3,
                    TAG,
                    "FRAME_PIPELINE id=$seq stage=service-dispatch-begin jpegBytes=${jpeg.size} " +
                        "clientPresent=${clientSnapshot != null} stopping=${stopping.get()} thread=${Thread.currentThread().name}",
                )
            }
            val result = clientSnapshot?.sendVideoFrame(jpeg, diagnosticFrameId = seq)
            if (trace || result == ScreenDescriptionLiveClient.SendResult.NOT_READY || result == null) {
                logger.log(
                    if (result == ScreenDescriptionLiveClient.SendResult.NOT_READY || result == null) 1 else 3,
                    TAG,
                    "FRAME_PIPELINE id=$seq stage=service-dispatch-result result=${result ?: "NO_CLIENT"} " +
                        "jpegBytes=${jpeg.size} setupCallbacks=${setupCompleteCallbacks.get()}",
                )
            }
            when (result) {
                ScreenDescriptionLiveClient.SendResult.FAILED,
                ScreenDescriptionLiveClient.SendResult.CLOSED -> {
                    logger.log(1, TAG, "FRAME_PIPELINE id=$seq stage=drop reason=live-client-closed result=$result")
                }
                ScreenDescriptionLiveClient.SendResult.BACKPRESSURED -> {
                    logger.log(3, TAG, "FRAME_PIPELINE id=$seq stage=drop reason=backpressure")
                }
                ScreenDescriptionLiveClient.SendResult.NOT_READY -> {
                    logger.log(
                        1,
                        TAG,
                        "FRAME_PIPELINE id=$seq stage=hold reason=live-client-not-ready " +
                            "captureAlreadyRunning=true setupCallbacks=${setupCompleteCallbacks.get()}",
                    )
                }
                null -> {
                    logger.log(1, TAG, "FRAME_PIPELINE id=$seq stage=drop reason=live-client-null")
                }
                else -> Unit
            }
        }
        if (useCamera) {
            cameraCapture = CameraFrameCapture(
                context = this,
                logger = logger,
                onFrame = dispatchFrame,
            )
        } else {
            frameCapture = ScreenFrameCapture(
                context = this,
                mediaProjection = requireNotNull(projection),
                logger = logger,
                onFrame = dispatchFrame,
            )
        }
        logger.log(
            2,
            TAG,
            "FRAME_PIPELINE_CAPTURE_DEFERRED captureCreated=true captureStarted=false " +
                "startCondition=listener.onSetupComplete connectionMode=$connectionMode " +
                "note=no-Android-JPEG-is-produced-before-this-callback",
        )

        val outputLanguage = LanguageCatalog.displayName(settings.targetLanguage)
        val selectedBackend = if (connectionMode == AiConnectionModeStore.MODE_AI_STUDIO) "ai_studio" else "api_key"
        val client = ScreenDescriptionLiveClient(
            context = this,
            apiKey = apiKey,
            outputLanguageCode = settings.targetLanguage,
            outputLanguageDisplay = outputLanguage,
            logger = logger,
            listener = object : ScreenDescriptionLiveClient.Listener {
                override fun onSetupComplete() {
                    val callbackIndex = setupCompleteCallbacks.incrementAndGet()
                    logger.log(
                        2,
                        TAG,
                        "FRAME_PIPELINE_SETUP_CALLBACK index=$callbackIndex stopping=${stopping.get()} " +
                            "dispatchesBeforeSetup=${frameDispatchSeq.get()} action=start-screen-capture",
                    )
                    if (stopping.get()) {
                        logger.log(1, TAG, "FRAME_PIPELINE_CAPTURE_START_SKIP reason=service-stopping")
                        return
                    }
                    runCatching {
                        setupExecutor.execute {
                            if (stopping.get()) {
                                logger.log(1, TAG, "FRAME_PIPELINE_CAPTURE_START_SKIP reason=service-stopping")
                                return@execute
                            }
                            runCatching {
                                if (useCamera) cameraCapture?.start() else frameCapture?.start()
                            }
                                .onSuccess {
                                    if (stopping.get()) return@onSuccess
                                    logger.log(
                                        2,
                                        TAG,
                                        "FRAME_PIPELINE_CAPTURE_ACTIVE setupCallback=$callbackIndex " +
                                            "dispatchesBeforeStart=${frameDispatchSeq.get()}",
                                    )
                                    publish("Đang mô tả thời gian thực", running = true)
                                    if (activeMicEnabled && selectedBackend != "ai_studio") startMicCapture()
                                    logger.log(
                                        2,
                                        TAG,
                                        "LIVE_READY model=$activeModel screen=true micInput=$activeMicEnabled " +
                                            "audioOutput=true language=$outputLanguage connectionMode=$connectionMode backend=$selectedBackend " +
                                                "promptSource=${if (customPrompt == null) "default" else "custom"} " +
                                            "promptChars=${customPrompt?.length ?: 0}",
                                    )
                                }
                                .onFailure {
                                    if (!stopping.get()) {
                                        failSession("Không bắt đầu được screen capture: ${it.message ?: it.javaClass.simpleName}", it)
                                    }
                                }
                        }
                    }.onFailure {
                        if (!stopping.get()) {
                            failSession("Không lập lịch được khởi tạo screen capture: ${it.message ?: it.javaClass.simpleName}", it)
                        }
                    }
                }

                override fun onAudio(pcm24kMono: ByteArray) {
                    if (!stopping.get()) outputPlayer?.enqueue(pcm24kMono)
                }

                override fun onTranscript(text: String) {
                    appendTranscript(text)
                }

                override fun onTurnComplete() {
                    logger.log(3, TAG, "Model turn complete; tiếp tục quan sát màn hình")
                }

                override fun onInterrupted() {
                    outputPlayer?.flush()
                    logger.log(3, TAG, "Model output bị ngắt bởi cập nhật Live; đã xả audio output cũ")
                }

                override fun onError(error: Throwable) {
                    failSession(formatLiveError(error), error)
                }

                override fun onClosed(reason: String) {
                    if (!stopping.get()) failSession("Gemini Live đã đóng: $reason")
                }
            },
            systemPrompt = customPrompt,
            voiceName = preferences.loadScreenDescriptionVoiceName().takeIf(String::isNotBlank),
            voiceLanguage = preferences.loadScreenDescriptionVoiceLanguage(),
            proactiveVideo = preferences.loadProactiveVideoEnabled(),
            model = activeModel,
            micEnabled = activeMicEnabled,
        )
        liveClient = client
        logger.log(
            2,
            TAG,
            "START model=$activeModel input=screen-jpeg maxFps=1 micInput=$activeMicEnabled " +
                "audioOutput=true connectionMode=$connectionMode backend=$selectedBackend " +
                    "promptSource=${if (customPrompt == null) "default" else "custom"} " +
                "promptChars=${customPrompt?.length ?: 0}",
        )
        logger.log(
            2,
            TAG,
            "FRAME_PIPELINE_DEPENDENCY captureStart=after-client-onSetupComplete " +
                "captureStarted=false framesDispatched=0 backend=$selectedBackend",
        )
        client.connect()
    }

    private fun appendTranscript(raw: String) {
        if (stopping.get()) return
        val text = raw.trim()
        if (text.isBlank() || text == lastTranscriptChunk) return
        lastTranscriptChunk = text
        if (transcript.isNotEmpty()) transcript.append('\n')
        transcript.append(text)
        if (transcript.length > MAX_TRANSCRIPT_CHARS) {
            transcript.delete(0, transcript.length - MAX_TRANSCRIPT_CHARS)
        }
        publish(
            "Đang mô tả thời gian thực",
            running = true,
            transcriptText = transcript.toString(),
        )
    }

    private fun formatLiveError(error: Throwable): String =
        GeminiApiErrorClassifier.formatUserMessage(error, "Lỗi Gemini Live")

    private fun failSession(message: String, error: Throwable? = null) {
        logger.log(0, TAG, message, error)
        publish(message, running = false, error = message)
        stopSession(message, preserveError = true)
    }

    private fun stopSession(
        message: String,
        stopSelfAfter: Boolean = true,
        preserveError: Boolean = false,
    ) {
        if (!stopping.compareAndSet(false, true)) {
            if (stopSelfAfter) stopSelf()
            return
        }

        stopMicCapture()
        runCatching { cameraCapture?.close() }
        cameraCapture = null
        runCatching { frameCapture?.close() }
        frameCapture = null
        activeUseCamera = false
        runCatching { liveClient?.close() }
        liveClient = null
        runCatching { outputPlayer?.stop() }
        outputPlayer = null

        val projection = mediaProjection
        val callback = projectionCallback
        projectionCallback = null
        mediaProjection = null
        if (projection != null && callback != null) runCatching { projection.unregisterCallback(callback) }
        runCatching { projection?.stop() }

        val current = uiState.value
        publish(
            message,
            running = false,
            transcriptText = current.transcript,
            error = if (preserveError) current.lastError else null,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        logger.log(2, TAG, "STOP reason=${message.take(240)} micInput=$activeMicEnabled")
        if (stopSelfAfter) stopSelf()
    }

    private fun publish(
        status: String,
        running: Boolean,
        transcriptText: String = uiState.value.transcript,
        error: String? = uiState.value.lastError,
    ) {
        _uiState.value = UiState(
            status = status,
            running = running,
            transcript = transcriptText,
            lastError = error,
        )
        if (running) updateNotification(status)
    }

    private fun startForegroundNow(status: String, includeMic: Boolean = false, useCamera: Boolean = false) {
        val visualType = if (useCamera && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        val baseTypes = visualType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        val serviceTypes = if (includeMic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            baseTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            baseTypes
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(status),
            serviceTypes,
        )
    }

    @SuppressLint("MissingPermission")
    private fun startMicCapture() {
        if (micThread != null || stopping.get()) return
        val sampleRate = 16_000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val processor = voiceProcessor
        val useSoftwareAec3 = processor?.isAec3Active == true
        val audioSource = if (useSoftwareAec3) {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        } else {
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        }
        val bufferSize = maxOf(minBuf, 3_200 * 2)
        val recorder = runCatching {
            AudioRecord(
                audioSource,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
        }.getOrElse {
            logger.log(1, TAG, "Không khởi tạo được micro cho chế độ tương tác", it)
            return
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            logger.log(1, TAG, "AudioRecord không sẵn sàng")
            return
        }
        if (!useSoftwareAec3 && AcousticEchoCanceler.isAvailable()) {
            micEchoCanceler = runCatching {
                AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }
        if (NoiseSuppressor.isAvailable()) {
            micNoiseSuppressor = runCatching {
                NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }
        micRecord = recorder
        recorder.startRecording()
        // Always stream pure digital silence when suppressed so Gemini Live's server-side VAD
        // and proactiveVideo clock receive clean silence for end-of-speech detection without echo.
        val emitSilenceWhenIdle = true
        val thread = Thread({
            // Read 20 ms (640 bytes @ 16 kHz) for low-latency AEC3/VAD and batch up to 100 ms on wire
            val chunk = ByteArray(640)
            val sendBuf = java.io.ByteArrayOutputStream(3_200)
            while (!stopping.get() && !Thread.currentThread().isInterrupted) {
                val read = recorder.read(chunk, 0, chunk.size)
                if (read > 0) {
                    if (processor != null) {
                        val decision = processor.processCapturePcm16k(
                            pcm16kMono = chunk,
                            length = read,
                            emitSilenceWhenIdle = emitSilenceWhenIdle,
                        )
                        decision.pcm16kToSend?.let { payload ->
                            sendBuf.write(payload)
                            if (sendBuf.size() >= 3_200 || decision.speechJustStarted || decision.speechJustEnded) {
                                liveClient?.sendAudioChunk(sendBuf.toByteArray())
                                sendBuf.reset()
                            }
                        } ?: run {
                            if (sendBuf.size() > 0) {
                                liveClient?.sendAudioChunk(sendBuf.toByteArray())
                                sendBuf.reset()
                            }
                        }
                    } else {
                        val data = if (read == chunk.size) chunk.copyOf() else chunk.copyOf(read)
                        liveClient?.sendAudioChunk(data)
                    }
                }
            }
        }, "LiveDescMicCapture").apply { isDaemon = true }
        micThread = thread
        thread.start()
        logger.log(
            2,
            TAG,
            "MIC_CAPTURE_ACTIVE sampleRate=16000 aec3=$useSoftwareAec3 hwAec=${micEchoCanceler != null} " +
                "ns=${micNoiseSuppressor != null} sileroVad=${processor?.isVadActive == true}",
        )
    }

    private fun stopMicCapture() {
        val thread = micThread
        micThread = null
        thread?.interrupt()
        val aec = micEchoCanceler
        micEchoCanceler = null
        runCatching { aec?.release() }
        val ns = micNoiseSuppressor
        micNoiseSuppressor = null
        runCatching { ns?.release() }
        val recorder = micRecord
        micRecord = null
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        val proc = voiceProcessor
        voiceProcessor = null
        runCatching { proc?.close() }
        activeMicEnabled = false
    }

    private fun updateNotification(status: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(status))
    }

    private fun buildNotification(status: String) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_app)
        .setContentTitle("Mô tả thời gian thực")
        .setContentText(status)
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                4101,
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .addAction(
            0,
            "Dừng",
            PendingIntent.getService(
                this,
                4102,
                Intent(this, LiveVideoDescriptionService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .build()

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Mô tả thời gian thực",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    @Suppress("DEPRECATION")
    private fun projectionIntent(intent: Intent): Intent? = if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
    } else {
        intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
    }

    data class UiState(
        val status: String = "Sẵn sàng",
        val running: Boolean = false,
        val transcript: String = "",
        val lastError: String? = null,
    )

    companion object {
        const val ACTION_START = "com.oai.geminilivetranslate.action.START_LIVE_VIDEO_DESCRIPTION"
        const val ACTION_STOP = "com.oai.geminilivetranslate.action.STOP_LIVE_VIDEO_DESCRIPTION"
        const val EXTRA_PROJECTION_RESULT_CODE = "projectionResultCode"
        const val EXTRA_PROJECTION_DATA = "projectionData"
        const val EXTRA_USE_CAMERA = "useCamera"
        private const val TAG = "LiveVideoDescription"
        private const val CHANNEL_ID = "gemini_live_screen_description"
        private const val NOTIFICATION_ID = 23038
        private const val MAX_TRANSCRIPT_CHARS = 24_000

        private val _uiState = MutableStateFlow(UiState())
        val uiState: StateFlow<UiState> = _uiState.asStateFlow()
    }
}
