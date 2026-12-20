package com.oai.geminilivetranslate.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.view.Surface
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.oai.geminilivetranslate.R
import com.oai.geminilivetranslate.audio.MediaFormatPlan
import com.oai.geminilivetranslate.audio.RobustTtsEngine
import com.oai.geminilivetranslate.audio.TtsPreferences
import com.oai.geminilivetranslate.core.AppPreferences
import com.oai.geminilivetranslate.core.SessionLogger
import com.oai.geminilivetranslate.core.SrtParser
import com.oai.geminilivetranslate.core.SubtitleStore
import com.oai.geminilivetranslate.ui.SubtitlePlaybackActivity
import com.oai.geminilivetranslate.ui.duckTimeMs
import com.oai.geminilivetranslate.ui.indexAt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class SubtitlePlaybackService : Service() {
    data class PlaybackStateSnapshot(
        val mediaUri: Uri? = null,
        val mediaName: String? = null,
        val audioOnly: Boolean = false,
        val subtitleName: String? = null,
        val subtitleRaw: String = "",
        val cues: List<SubtitleStore.Cue> = emptyList(),
        val queueSubtitleTts: Boolean = false,
        val ttsReady: Boolean = false,
        val playing: Boolean = false,
        val paused: Boolean = false,
        val completed: Boolean = false,
        val playbackSpeed: Float = 1f,
        val currentPositionMs: Long = 0L,
        val durationMs: Long = 0L,
        val currentCueText: String = "",
        val captionText: String = "",
        val statusMessage: String = "Hãy chọn video hoặc âm thanh",
        val videoWidth: Int = 0,
        val videoHeight: Int = 0,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var preferences: AppPreferences
    private lateinit var readerPreferences: TtsPreferences
    private lateinit var logger: SessionLogger
    private lateinit var ttsEngine: RobustTtsEngine
    private lateinit var audioManager: AudioManager
    private lateinit var notificationManager: NotificationManager
    private var mediaSession: MediaSession? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var resumeOnFocusGain = false
    private var focusDucking = false
    private var noisyReceiverRegistered = false

    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null
    private var duckRestoreJob: Job? = null

    private var mediaUri: Uri? = null
    private var mediaName: String? = null
    private var audioOnly = false
    private var subtitleName: String? = null
    private var subtitleRaw = ""
    private var cues: List<SubtitleStore.Cue> = emptyList()
    private var queueSubtitleTts = false

    private var ttsReady = false
    private var ttsInitializing = false
    private var pendingPlayAfterTts = false
    private var playing = false
    private var paused = false
    private var completed = false
    private var ducking = false

    private var playbackSpeed = 1f
    private var currentPositionMs = 0L
    private var durationMs = 0L
    private var lastCueListIndex = -1
    private var nextCueIndex = 0
    private val cueQueue = ArrayDeque<SubtitleStore.Cue>()
    private var speakingCue: SubtitleStore.Cue? = null
    private var activeUtteranceToken = 0L
    private var lastProgressLogBucket = -1L
    private var lastSavedPosBucket = -1L
    private var cueEvents = 0L
    private var currentCueText = ""
    private var captionText = ""
    private var statusMessage = "Hãy chọn video hoặc âm thanh"
    private var videoWidth = 0
    private var videoHeight = 0

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && playing && !paused) {
                logger.log(2, TAG, "Rút tai nghe / ngắt thiết bị âm thanh -> tạm dừng phát")
                pausePlayback()
            }
        }
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                resumeOnFocusGain = false
                if (playing && !paused) {
                    logger.log(2, TAG, "Mất AudioFocus vĩnh viễn -> tạm dừng")
                    pausePlayback()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (playing && !paused) {
                    resumeOnFocusGain = true
                    logger.log(2, TAG, "Mất AudioFocus tạm thời -> tạm dừng")
                    pausePlayback()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                focusDucking = true
                applyOriginalVolume()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                focusDucking = false
                applyOriginalVolume()
                if (resumeOnFocusGain && playing && paused) {
                    resumeOnFocusGain = false
                    logger.log(2, TAG, "Khôi phục AudioFocus -> tiếp tục phát")
                    resumePlayback()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        preferences = AppPreferences(this)
        readerPreferences = TtsPreferences(this)
        logger = SessionLogger(this, preferences)
        ttsEngine = RobustTtsEngine(this, logger)
        audioManager = getSystemService(AudioManager::class.java)
        notificationManager = getSystemService(NotificationManager::class.java)
        playbackSpeed = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getFloat(KEY_SPEED, 1f)
            .coerceIn(MIN_SPEED, MAX_SPEED)
        ensureChannel()
        initMediaSession()
        publishState()
        val queued = synchronized(pendingActions) {
            val copy = pendingActions.toList()
            pendingActions.clear()
            copy
        }
        queued.forEach { it(this) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> {
                when {
                    !playing -> requestStartPlayback()
                    paused -> resumePlayback()
                    else -> pausePlayback()
                }
            }
            ACTION_REWIND -> seekBy(-10_000L)
            ACTION_FORWARD -> seekBy(10_000L)
            ACTION_STOP -> {
                stopPlayback(resetPosition = false)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        saveResumePosition(mediaUri, currentPositionMs, durationMs)
        stopPlayback(resetPosition = false)
        unregisterNoisyReceiver()
        abandonAudioFocus()
        runCatching {
            mediaSession?.isActive = false
            mediaSession?.release()
        }
        mediaSession = null
        ttsEngine.shutdown()
        scope.cancel()
        if (activeInstance === this) activeInstance = null
        super.onDestroy()
    }

    private fun initMediaSession() {
        val session = MediaSession(this, TAG)
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() {
                if (!playing) requestStartPlayback() else if (paused) resumePlayback()
            }

            override fun onPause() {
                if (playing && !paused) pausePlayback()
            }

            override fun onRewind() {
                seekBy(-10_000L)
            }

            override fun onFastForward() {
                seekBy(10_000L)
            }

            override fun onSeekTo(pos: Long) {
                seekToMs(pos)
            }

            override fun onStop() {
                stopPlayback(resetPosition = false)
                stopSelf()
            }
        })
        mediaSession = session
    }

    fun attachVideoSurface(surface: Surface?) {
        currentSurface = surface
        runCatching { mediaPlayer?.setSurface(surface) }
    }

    fun detachVideoSurface(surface: Surface?) {
        if (currentSurface === surface) {
            currentSurface = null
            runCatching { mediaPlayer?.setSurface(null) }
        }
    }

    fun setQueueSubtitleTts(enabled: Boolean) {
        queueSubtitleTts = enabled
        publishState()
    }

    fun selectMedia(uri: Uri, name: String, fromSeed: Boolean) {
        if (fromSeed && mediaUri == uri && (playing || mediaPlayer != null)) {
            logger.log(2, TAG, "Giữ nguyên phiên đang phát cho cùng media=$name positionMs=$currentPositionMs")
            publishState()
            return
        }
        saveResumePosition(mediaUri, currentPositionMs, durationMs)
        stopPlayback(resetPosition = true)
        mediaUri = uri
        mediaName = name
        audioOnly = MediaFormatPlan.fromName(name)?.let { !it.video }
            ?: runCatching { contentResolver.getType(uri)?.startsWith("audio/") == true }.getOrDefault(false)
        videoWidth = 0
        videoHeight = 0
        currentPositionMs = loadResumePosition(uri)
        logger.log(
            2,
            TAG,
            "Chọn media source=${if (fromSeed) "session" else "picker"} name=$name uriScheme=${uri.scheme} savedPosMs=$currentPositionMs",
        )
        updateReadyStatus()
    }

    fun selectSubtitle(raw: String, name: String, fromSeed: Boolean) {
        if (fromSeed && subtitleRaw == raw && cues.isNotEmpty() && (playing || mediaPlayer != null)) {
            publishState()
            return
        }
        val parsed = SrtParser.parse(raw)
        subtitleRaw = raw
        subtitleName = name
        cues = parsed.cues
        resetSequentialQueueAt(currentPositionMs)
        val first = cues.firstOrNull()
        val last = cues.lastOrNull()
        logger.log(
            if (cues.isEmpty()) 1 else 2,
            TAG,
            "Nạp phụ đề source=${if (fromSeed) "session" else "picker"} name=$name rawChars=${raw.length} normalizedChars=${parsed.normalizedChars} cues=${cues.size} skippedBlocks=${parsed.skippedBlocks} firstStartMs=${first?.startMs ?: -1} lastEndMs=${last?.endMs ?: -1}",
        )
        if (preferences.load().logIncludeTranscript && cues.isNotEmpty()) {
            logger.log(
                3,
                TAG,
                "Phụ đề preview=${cues.take(5).joinToString(" | ") { "${it.index}:${it.text.replace(Regex("\\s+"), " ").take(120)}" }}",
            )
        }
        if (cues.isNotEmpty()) ensureTtsReady(false)
        if (playing) {
            updateCueDisplayOnly(currentPositionMs)
        } else {
            updateReadyStatus()
        }
        publishState()
    }

    fun resetTtsAfterPicker() {
        stopPlayback(resetPosition = false)
        ttsEngine.shutdown()
        ttsReady = false
        ttsInitializing = false
        if (cues.isNotEmpty()) ensureTtsReady(false)
        updateReadyStatus()
    }

    fun requestStartPlayback() {
        if (mediaUri == null) {
            statusMessage = "Hãy chọn video hoặc âm thanh"
            publishState()
            return
        }
        if (cues.isNotEmpty() && !ttsReady) {
            pendingPlayAfterTts = true
            statusMessage = "Đang chuẩn bị phụ đề..."
            publishState()
            ensureTtsReady(true)
            return
        }
        startPlayback()
    }

    fun ensureTtsReady(startWhenReady: Boolean) {
        if (ttsReady) {
            if (startWhenReady && pendingPlayAfterTts) {
                pendingPlayAfterTts = false
                startPlayback()
            }
            return
        }
        if (ttsInitializing) return
        ttsInitializing = true
        logger.log(2, TAG, "Khởi tạo RobustTtsEngine")
        ttsEngine.initialize { success ->
            ttsInitializing = false
            ttsReady = success
            logger.log(
                if (success) 2 else 1,
                TAG,
                "TTS init success=$success engine=${ttsEngine.currentEngine() ?: "DEFAULT"} pendingPlay=$pendingPlayAfterTts",
            )
            if (success && pendingPlayAfterTts) {
                pendingPlayAfterTts = false
                startPlayback()
            } else if (success && playing && !paused) {
                if (speakingCue == null && cueQueue.isEmpty()) {
                    resetSequentialQueueAt(currentPositionMs)
                }
                processCue(currentPositionMs)
            } else if (!success && startWhenReady) {
                pendingPlayAfterTts = false
                startPlayback()
            } else {
                updateReadyStatus()
            }
            publishState()
        }
    }

    private fun startPlayback() {
        val uri = mediaUri ?: return
        if (playing) return

        val resumeTargetMs = if (completed) 0L else currentPositionMs.coerceAtLeast(loadResumePosition(uri))
        completed = false
        paused = false
        durationMs = 0L
        lastCueListIndex = -1
        lastProgressLogBucket = -1L
        lastSavedPosBucket = -1L
        cueEvents = 0L
        restoreDucking("start")
        releaseMediaPlayer()

        statusMessage = "Đang mở video..."
        publishState()

        val player = MediaPlayer()
        mediaPlayer = player
        runCatching {
            player.setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(if (audioOnly) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            player.setOnVideoSizeChangedListener { _, width, height ->
                if (width > 0 && height > 0) {
                    videoWidth = width
                    videoHeight = height
                    publishState()
                }
            }
            player.setOnPreparedListener { prepared ->
                if (mediaPlayer !== prepared) return@setOnPreparedListener
                durationMs = prepared.duration.toLong().coerceAtLeast(0L)
                currentSurface?.takeIf { it.isValid }?.let { surface ->
                    runCatching { prepared.setSurface(surface) }
                }
                if (resumeTargetMs > RESUME_MIN_MS && (durationMs <= 0L || resumeTargetMs < durationMs - RESUME_END_MARGIN_MS)) {
                    runCatching { prepared.seekTo(resumeTargetMs.toInt()) }
                    currentPositionMs = resumeTargetMs
                } else {
                    currentPositionMs = 0L
                }
                resetSequentialQueueAt(currentPositionMs)
                applyPlaybackSpeedToPlayer()
                applyOriginalVolume()
                requestAudioFocus()
                registerNoisyReceiver()
                playing = true
                paused = false
                prepared.start()
                startForegroundPlayback()
                updateMediaSessionState()
                startProgressLoop()
                statusMessage = "Đang phát"
                publishState()
                val settings = preferences.load()
                logger.log(
                    2,
                    TAG,
                    "Bắt đầu phát nền media=$mediaName subtitle=${subtitleName ?: "none"} cues=${cues.size} resumeMs=$currentPositionMs speed=${formatSpeed()}x originalVolume=${settings.originalVolume} ttsVolume=${settings.translatedVolume} autoDucking=${settings.autoDucking}",
                )
            }
            player.setOnCompletionListener {
                currentPositionMs = durationMs.coerceAtLeast(currentPositionMs)
                clearResumePosition(mediaUri)
                captionText = ""
                completed = true
                playing = false
                paused = false
                progressJob?.cancel()
                progressJob = null
                if (cues.isNotEmpty()) {
                    currentCueText = cues.lastOrNull()?.text ?: "Đã phát hết"
                }
                clearSpeakingQueue()
                restoreDucking("completed")
                abandonAudioFocus()
                unregisterNoisyReceiver()
                statusMessage = "Đã phát hết"
                updateMediaSessionState()
                stopForegroundCompat()
                publishState()
                logger.log(
                    2,
                    TAG,
                    "Phát hoàn tất positionMs=$currentPositionMs durationMs=$durationMs cueEvents=$cueEvents",
                )
            }
            player.setOnErrorListener { _, what, extra ->
                logger.log(0, TAG, "Phát media thất bại what=$what extra=$extra positionMs=$currentPositionMs")
                statusMessage = "Không phát được tệp media"
                stopPlayback(resetPosition = false)
                true
            }
            player.setDataSource(applicationContext, uri)
            player.prepareAsync()
        }.onFailure { error ->
            logger.log(0, TAG, "Không mở được nguồn media", error)
            statusMessage = "Không phát được tệp media"
            stopPlayback(resetPosition = false)
        }
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (playing) {
                val player = mediaPlayer
                if (!paused && player != null) {
                    val pos = runCatching { player.currentPosition.toLong() }.getOrDefault(currentPositionMs)
                    val dur = runCatching { player.duration.toLong() }.getOrDefault(durationMs)
                    if (pos >= 0L) currentPositionMs = pos
                    if (dur > 0L) durationMs = dur
                    processCue(currentPositionMs)
                    val percent = if (durationMs > 0L) {
                        ((currentPositionMs * 100L) / durationMs).toInt().coerceIn(0, 100)
                    } else {
                        0
                    }
                    logProgress(currentPositionMs, durationMs, percent)
                    val saveBucket = currentPositionMs / 3_000L
                    if (saveBucket != lastSavedPosBucket) {
                        lastSavedPosBucket = saveBucket
                        saveResumePosition(mediaUri, currentPositionMs, durationMs)
                    }
                    publishState()
                }
                delay(PROGRESS_POLL_MS)
            }
        }
    }

    fun pausePlayback() {
        if (!playing || paused) return
        paused = true
        runCatching { mediaPlayer?.pause() }
        clearSpeakingQueue()
        restoreDucking("pause")
        saveResumePosition(mediaUri, currentPositionMs, durationMs)
        statusMessage = "Đã tạm dừng"
        updateMediaSessionState()
        updateNotification()
        publishState()
        logger.log(2, TAG, "Tạm dừng positionMs=$currentPositionMs cueIndex=$lastCueListIndex")
    }

    fun resumePlayback() {
        if (!playing || !paused) return
        requestAudioFocus()
        registerNoisyReceiver()
        paused = false
        runCatching { mediaPlayer?.start() }
        resetSequentialQueueAt(currentPositionMs)
        restoreDucking("resume")
        statusMessage = "Đang phát"
        updateMediaSessionState()
        updateNotification()
        publishState()
        logger.log(2, TAG, "Tiếp tục positionMs=$currentPositionMs speed=${formatSpeed()}x")
    }

    fun stopPlayback(resetPosition: Boolean) {
        pendingPlayAfterTts = false
        resumeOnFocusGain = false
        progressJob?.cancel()
        progressJob = null
        if (!resetPosition && currentPositionMs > 0L) {
            saveResumePosition(mediaUri, currentPositionMs, durationMs)
        }
        releaseMediaPlayer()
        clearSpeakingQueue()
        duckRestoreJob?.cancel()
        duckRestoreJob = null
        ducking = false
        focusDucking = false
        playing = false
        paused = false
        completed = false
        lastCueListIndex = -1
        captionText = ""
        abandonAudioFocus()
        unregisterNoisyReceiver()
        if (resetPosition) {
            currentPositionMs = 0L
            durationMs = 0L
        }
        updateMediaSessionState()
        stopForegroundCompat()
        updateReadyStatus()
        publishState()
    }

    fun seekBy(deltaMs: Long) {
        if (!playing) return
        val maxDur = durationMs.coerceAtLeast(0L)
        val target = (currentPositionMs + deltaMs).coerceIn(0L, maxDur)
        seekToMs(target)
    }

    fun seekToMs(targetMs: Long) {
        if (!playing) return
        val maxDur = durationMs.coerceAtLeast(0L)
        val target = targetMs.coerceIn(0L, maxDur)
        logger.log(2, TAG, "Seek fromMs=$currentPositionMs targetMs=$target durationMs=$durationMs paused=$paused")
        prepareForSeek()
        runCatching { mediaPlayer?.seekTo(target.toInt()) }
        currentPositionMs = target
        resetSequentialQueueAt(target)
        saveResumePosition(mediaUri, currentPositionMs, durationMs)
        updateCueDisplayOnly(target)
        updateMediaSessionState()
        publishState()
    }

    fun setPlaybackSpeed(speed: Float) {
        val safe = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        if (abs(playbackSpeed - safe) < 0.001f) return
        playbackSpeed = safe
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putFloat(KEY_SPEED, safe).apply()
        applyPlaybackSpeedToPlayer()
        updateMediaSessionState()
        publishState()
        logger.log(2, TAG, "Đổi tốc độ speed=${formatSpeed()}x positionMs=$currentPositionMs")
        if (playing && !paused && speakingCue == null) {
            processCue(currentPositionMs)
        }
    }

    fun onOriginalVolumeChanged(value: Int) {
        applyOriginalVolume()
        logger.log(3, TAG, "Đổi âm lượng gốc value=$value ducking=$ducking")
    }

    fun onTtsVolumeChanged(value: Int) {
        logger.log(3, TAG, "Đổi âm lượng TTS value=$value")
    }

    fun onAutoDuckingChanged(enabled: Boolean) {
        logger.log(2, TAG, "Auto ducking enabled=$enabled")
        if (!enabled) restoreDucking("disabled")
    }

    private fun prepareForSeek() {
        clearSpeakingQueue()
        restoreDucking("seek")
    }

    private fun clearSpeakingQueue() {
        activeUtteranceToken++
        speakingCue = null
        cueQueue.clear()
        lastCueListIndex = -1
        ttsEngine.stop()
    }

    private fun resetSequentialQueueAt(positionMs: Long) {
        clearSpeakingQueue()
        nextCueIndex = findStartCueIndex(positionMs)
    }

    private fun findStartCueIndex(positionMs: Long): Int {
        if (cues.isEmpty()) return 0
        val active = cues.indexAt(positionMs)
        if (active >= 0) return active
        val upcoming = cues.indexOfFirst { it.startMs >= positionMs }
        return if (upcoming >= 0) upcoming else cues.size
    }

    private fun updateCueDisplayOnly(positionMs: Long) {
        if (cues.isEmpty()) return
        val index = cues.indexAt(positionMs)
        val text = cues.getOrNull(index)?.text.orEmpty()
        captionText = text
        if (text.isNotBlank()) {
            currentCueText = text
        }
    }

    private fun applyPlaybackSpeedToPlayer() {
        val current = mediaPlayer ?: return
        runCatching {
            current.playbackParams = PlaybackParams()
                .allowDefaults()
                .setSpeed(playbackSpeed)
                .setPitch(1f)
        }.onFailure {
            logger.log(1, TAG, "Không áp dụng được tốc độ ${formatSpeed()}x", it)
        }
    }

    private fun processCue(positionMs: Long) {
        if (!playing || paused || cues.isEmpty()) return
        while (nextCueIndex < cues.size && positionMs >= cues[nextCueIndex].startMs) {
            cueQueue.addLast(cues[nextCueIndex])
            nextCueIndex++
        }
        if (cueQueue.size > MAX_BUFFERED_CUES) {
            val droppedCount = cueQueue.size
            val latestCue = cueQueue.lastOrNull()
            logger.log(
                2,
                TAG_CUE,
                "Hàng đợi phụ đề vượt ngưỡng ($droppedCount > $MAX_BUFFERED_CUES) -> tự động đồng bộ về mốc gốc positionMs=$positionMs latestCue=${latestCue?.index ?: -1}",
            )
            clearSpeakingQueue()
            nextCueIndex = findStartCueIndex(positionMs)
            while (nextCueIndex < cues.size && positionMs >= cues[nextCueIndex].startMs) {
                cueQueue.addLast(cues[nextCueIndex])
                nextCueIndex++
            }
            if (cueQueue.size > 1) {
                val syncedCue = cueQueue.removeLast()
                cueQueue.clear()
                cueQueue.addLast(syncedCue)
            }
            if (cueQueue.isEmpty()) {
                captionText = ""
                publishState()
            }
        }
        if (speakingCue == null && cueQueue.isNotEmpty()) {
            speakNextQueuedCue()
        }
    }

    private fun speakNextQueuedCue() {
        if (!playing || paused || speakingCue != null) return
        val cue = cueQueue.removeFirstOrNull() ?: return
        val cueListIdx = cues.indexOf(cue).takeIf { it >= 0 } ?: lastCueListIndex
        lastCueListIndex = cueListIdx
        cueEvents++
        currentCueText = cue.text
        captionText = cue.text

        val lateMs = (currentPositionMs - cue.startMs).coerceAtLeast(0L)
        val settings = preferences.load()
        val reader = readerPreferences.load()
        val token = ++activeUtteranceToken
        val spoken = if (ttsReady) {
            speakingCue = cue
            ttsEngine.speak(
                text = cue.text,
                languageTag = "vi-VN",
                rate = reader.rate,
                pitch = reader.pitch,
                volume = settings.translatedVolume.coerceIn(0, 100) / 100f,
                queue = true,
                audioStreamType = settings.aiAudioStreamType,
                onFinished = {
                    if (token != activeUtteranceToken) return@speak
                    speakingCue = null
                    if (playing && !paused) {
                        if (cueQueue.isNotEmpty()) {
                            speakNextQueuedCue()
                        } else {
                            captionText = ""
                            publishState()
                        }
                    }
                },
            )
        } else {
            false
        }
        if (!spoken) {
            speakingCue = null
            if (!ttsReady) ensureTtsReady(false)
        }
        val estimatedTtsMs = duckTimeMs(cue.text, reader.rate)
        if (spoken) applyDucking(estimatedTtsMs, cue.index)
        publishState()
        logger.log(
            if (spoken || !ttsReady) 2 else 1,
            TAG_CUE,
            "cueEvent=$cueEvents cue=${cue.index}/${cues.size} startMs=${cue.startMs} endMs=${cue.endMs} positionMs=$currentPositionMs lateMs=$lateMs chars=${cue.text.length} speed=${formatSpeed()}x ttsQueued=$spoken sequential=true pendingQueue=${cueQueue.size} estimatedTtsMs=$estimatedTtsMs autoDucking=${settings.autoDucking}",
        )
        if (settings.logIncludeTranscript) {
            logger.log(3, TAG_CUE, "cue=${cue.index} text=${cue.text.replace(Regex("\\s+"), " ").take(500)}")
        }
    }

    private fun applyDucking(durationMs: Long, cueId: Int) {
        val settings = preferences.load()
        if (!settings.autoDucking) return
        ducking = true
        applyOriginalVolume()
        duckRestoreJob?.cancel()
        logger.log(
            3,
            TAG,
            "Duck apply cue=$cueId durationMs=$durationMs original=${settings.originalVolume} factor=${settings.duckVolumeFactor}",
        )
        duckRestoreJob = scope.launch {
            delay(durationMs + 10_000L)
            restoreDucking("timer-cue-$cueId")
        }
    }

    private fun restoreDucking(reason: String) {
        val wasDucking = ducking
        ducking = false
        applyOriginalVolume()
        if (wasDucking) logger.log(3, TAG, "Duck restore reason=$reason positionMs=$currentPositionMs")
    }

    private fun originalGain(isDucking: Boolean): Float {
        val settings = preferences.load()
        val basePercent = if ((isDucking && settings.autoDucking) || focusDucking) {
            (settings.originalVolume * settings.duckVolumeFactor).roundToInt()
        } else {
            settings.originalVolume
        }.coerceIn(0, 100)
        return basePercent / 100f
    }

    private fun applyOriginalVolume() {
        val volume = originalGain(ducking)
        runCatching { mediaPlayer?.setVolume(volume, volume) }
    }

    private fun releaseMediaPlayer() {
        val current = mediaPlayer
        mediaPlayer = null
        if (current != null) {
            runCatching { current.setSurface(null) }
            runCatching { current.stop() }
            runCatching { current.reset() }
            runCatching { current.release() }
        }
    }

    private fun requestAudioFocus() {
        if (hasAudioFocus) return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(if (audioOnly) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
        audioFocusRequest = req
        hasAudioFocus = audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        audioFocusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
        audioFocusRequest = null
        hasAudioFocus = false
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                this,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyReceiverRegistered = true
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        runCatching { unregisterReceiver(noisyReceiver) }
        noisyReceiverRegistered = false
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Phát video và phụ đề",
                NotificationManager.IMPORTANCE_LOW,
            )
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun startForegroundPlayback() {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
    }

    private fun updateNotification() {
        if (playing) {
            notificationManager.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun stopForegroundCompat() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        runCatching { notificationManager.cancel(NOTIFICATION_ID) }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            301,
            Intent(this, SubtitlePlaybackActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val rewindIntent = servicePendingIntent(302, ACTION_REWIND)
        val playPauseIntent = servicePendingIntent(303, ACTION_PLAY_PAUSE)
        val forwardIntent = servicePendingIntent(304, ACTION_FORWARD)
        val stopIntent = servicePendingIntent(305, ACTION_STOP)

        val title = mediaName?.ifBlank { null } ?: "Trình phát phụ đề"
        val subtitle = buildString {
            append(if (paused) "Đã tạm dừng" else "Đang phát")
            if (durationMs > 0L) {
                append(" · ")
                append(formatTimeMs(currentPositionMs))
                append(" / ")
                append(formatTimeMs(durationMs))
            }
        }
        val playPauseLabel = if (paused) "Phát" else "Tạm dừng"
        val playPauseIcon = if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_app)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openIntent)
            .setOngoing(playing && !paused)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_rew, "Lùi 10 giây", rewindIntent).build())
            .addAction(Notification.Action.Builder(playPauseIcon, playPauseLabel, playPauseIntent).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_ff, "Tiến 10 giây", forwardIntent).build())
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Dừng", stopIntent).build())

        mediaSession?.let { session ->
            builder.setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2),
            )
        }
        return builder.build()
    }

    private fun servicePendingIntent(requestCode: Int, action: String): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, SubtitlePlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun updateMediaSessionState() {
        val session = mediaSession ?: return
        session.isActive = playing
        val pbState = when {
            playing && !paused -> PlaybackState.STATE_PLAYING
            playing && paused -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_STOPPED
        }
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_REWIND or
            PlaybackState.ACTION_FAST_FORWARD or
            PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(pbState, currentPositionMs, if (playing && !paused) playbackSpeed else 0f)
                .build(),
        )
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, mediaName ?: "Trình phát phụ đề")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitleName ?: "Gemini Live Translate")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
                .build(),
        )
    }

    private fun updateReadyStatus() {
        if (playing) return
        statusMessage = when {
            mediaUri == null && cues.isEmpty() -> "Hãy chọn video hoặc âm thanh"
            mediaUri == null -> "Đã có phụ đề; hãy chọn video hoặc âm thanh"
            cues.isEmpty() -> "Sẵn sàng phát"
            !ttsReady -> "Sẵn sàng phát; đang chuẩn bị phụ đề"
            else -> "Sẵn sàng phát với phụ đề"
        }
    }

    private fun saveResumePosition(uri: Uri?, positionMs: Long, totalMs: Long) {
        val key = uri?.toString()?.takeIf(String::isNotBlank) ?: return
        val prefs = getSharedPreferences(POSITION_PREFS_NAME, MODE_PRIVATE)
        if (totalMs > 0L && positionMs >= (totalMs * 0.98).toLong()) {
            prefs.edit().remove(key).apply()
        } else if (positionMs > RESUME_MIN_MS) {
            prefs.edit().putLong(key, positionMs).apply()
        }
    }

    private fun loadResumePosition(uri: Uri?): Long {
        val key = uri?.toString()?.takeIf(String::isNotBlank) ?: return 0L
        return getSharedPreferences(POSITION_PREFS_NAME, MODE_PRIVATE).getLong(key, 0L).coerceAtLeast(0L)
    }

    private fun clearResumePosition(uri: Uri?) {
        val key = uri?.toString()?.takeIf(String::isNotBlank) ?: return
        getSharedPreferences(POSITION_PREFS_NAME, MODE_PRIVATE).edit().remove(key).apply()
    }

    private fun logProgress(positionMs: Long, mediaDurationMs: Long, percent: Int) {
        val bucket = positionMs / 10_000L
        if (bucket == lastProgressLogBucket) return
        lastProgressLogBucket = bucket
        logger.log(
            3,
            TAG,
            "Progress percent=$percent positionMs=$positionMs durationMs=$mediaDurationMs cueIndex=$lastCueListIndex playing=$playing paused=$paused speed=${formatSpeed()}x",
        )
    }

    private fun publishState() {
        _state.value = PlaybackStateSnapshot(
            mediaUri = mediaUri,
            mediaName = mediaName,
            audioOnly = audioOnly,
            subtitleName = subtitleName,
            subtitleRaw = subtitleRaw,
            cues = cues,
            queueSubtitleTts = queueSubtitleTts,
            ttsReady = ttsReady,
            playing = playing,
            paused = paused,
            completed = completed,
            playbackSpeed = playbackSpeed,
            currentPositionMs = currentPositionMs,
            durationMs = durationMs,
            currentCueText = currentCueText,
            captionText = captionText,
            statusMessage = statusMessage,
            videoWidth = videoWidth,
            videoHeight = videoHeight,
        )
    }

    private fun formatSpeed(): String = String.format(Locale.US, "%.1f", playbackSpeed)

    companion object {
        private const val TAG = "SubtitlePlaybackSvc"
        private const val TAG_CUE = "SubtitlePlaybackCue"
        private const val CHANNEL_ID = "subtitle_playback_active"
        private const val NOTIFICATION_ID = 23045
        private const val PREFS_NAME = "subtitle_playback_prefs"
        private const val POSITION_PREFS_NAME = "subtitle_playback_positions"
        private const val KEY_SPEED = "speed"
        private const val PROGRESS_POLL_MS = 100L
        private const val RESUME_MIN_MS = 2_000L
        private const val RESUME_END_MARGIN_MS = 3_000L
        private const val MAX_BUFFERED_CUES = 5
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 3.0f

        const val ACTION_PLAY_PAUSE = "com.oai.geminilivetranslate.subtitle.PLAY_PAUSE"
        const val ACTION_REWIND = "com.oai.geminilivetranslate.subtitle.REWIND"
        const val ACTION_FORWARD = "com.oai.geminilivetranslate.subtitle.FORWARD"
        const val ACTION_STOP = "com.oai.geminilivetranslate.subtitle.STOP"

        private val _state = MutableStateFlow(PlaybackStateSnapshot())
        val state: StateFlow<PlaybackStateSnapshot> = _state.asStateFlow()

        @Volatile
        private var activeInstance: SubtitlePlaybackService? = null

        @Volatile
        private var currentSurface: Surface? = null

        private val pendingActions = ArrayDeque<(SubtitlePlaybackService) -> Unit>()

        fun ensureRunning(context: Context, action: ((SubtitlePlaybackService) -> Unit)? = null) {
            val existing = activeInstance
            if (existing != null) {
                action?.invoke(existing)
                return
            }
            if (action != null) {
                synchronized(pendingActions) { pendingActions.addLast(action) }
            }
            val appCtx = context.applicationContext
            appCtx.startService(Intent(appCtx, SubtitlePlaybackService::class.java))
        }

        fun withService(context: Context, action: (SubtitlePlaybackService) -> Unit) {
            val existing = activeInstance
            if (existing != null) {
                action(existing)
            } else {
                ensureRunning(context, action)
            }
        }

        fun attachSurface(surface: Surface?) {
            currentSurface = surface
            activeInstance?.attachVideoSurface(surface)
        }

        fun detachSurface(surface: Surface?) {
            if (currentSurface === surface) currentSurface = null
            activeInstance?.detachVideoSurface(surface)
        }

        fun formatTimeMs(ms: Long): String {
            val totalSeconds = (ms.coerceAtLeast(0L) / 1_000L)
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return if (hours > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.US, "%02d:%02d", minutes, seconds)
            }
        }

        fun parseTimeInputToMs(rawInput: String, durationMs: Long): Long? {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.endsWith("%")) {
                if (durationMs <= 0L) return null
                val pct = trimmed.dropLast(1).trim().replace(',', '.').toDoubleOrNull() ?: return null
                if (pct < 0.0 || pct > 100.0) return null
                return ((durationMs * pct) / 100.0).toLong().coerceIn(0L, durationMs)
            }
            if (trimmed.contains(':')) {
                val parts = trimmed.split(':').map { it.trim() }
                if (parts.size !in 2..3) return null
                val nums = parts.map { it.toLongOrNull() ?: return null }
                if (nums.any { it < 0L }) return null
                val totalSeconds = if (nums.size == 2) {
                    nums[0] * 60L + nums[1]
                } else {
                    nums[0] * 3600L + nums[1] * 60L + nums[2]
                }
                val ms = totalSeconds * 1_000L
                return if (durationMs > 0L) ms.coerceIn(0L, durationMs) else ms
            }
            val secs = trimmed.replace(',', '.').toDoubleOrNull() ?: return null
            if (secs < 0.0) return null
            val ms = (secs * 1_000.0).toLong()
            return if (durationMs > 0L) ms.coerceIn(0L, durationMs) else ms
        }
    }
}
