package com.oai.geminilivetranslate.ui

import android.content.Intent
import android.app.Activity
import com.oai.geminilivetranslate.audio.MediaFormatPlan
import com.oai.geminilivetranslate.audio.TtsPreferences
import kotlinx.coroutines.CompletableDeferred
import android.media.MediaPlayer
import android.widget.Toast
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import android.media.PlaybackParams
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.SeekBar
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.oai.geminilivetranslate.audio.RobustTtsEngine
import com.oai.geminilivetranslate.core.AppPreferences
import com.oai.geminilivetranslate.core.SessionLogger
import com.oai.geminilivetranslate.core.SrtParser
import com.oai.geminilivetranslate.core.SubtitleStore
import com.oai.geminilivetranslate.databinding.ActivitySubtitlePlaybackBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

class SubtitlePlaybackActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySubtitlePlaybackBinding
    private lateinit var preferences: AppPreferences
    private lateinit var logger: SessionLogger
    private lateinit var ttsEngine: RobustTtsEngine

    private var mediaUri: Uri? = null
    private var mediaName: String? = null
    private var audioOnly = false
    private val readerPreferences by lazy { TtsPreferences(this) }
    private val exportLabel get() = if (audioOnly) "Xuất âm thanh lồng tiếng" else "Xuất video lồng tiếng"
    private var subtitleName: String? = null
    private var subtitleRaw: String = ""
    private var cues: List<SubtitleStore.Cue> = emptyList()

    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null
    private var duckRestoreJob: Job? = null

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
    private var lastProgressLogBucket = -1L
    private var cueEvents = 0L
    private var queueSubtitleTts = false

    private var exporting = false
    private val readerPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        ttsReady = false
        ttsInitializing = false
        if (cues.isNotEmpty()) ensureTtsReady(false)
        updateReadyStatus()
    }

    private var saveRequest: CompletableDeferred<Uri?>? = null
    private val destination = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        saveRequest?.complete(if (result.resultCode == Activity.RESULT_OK) result.data?.data else null)
    }

    private suspend fun chooseDestination(format: MediaFormatPlan, name: String): Uri? {
        val pending = CompletableDeferred<Uri?>()
        saveRequest = pending
        try {
            destination.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = format.mime
                putExtra(Intent.EXTRA_TITLE, name)
            })
            return pending.await()
        } finally {
            saveRequest = null
        }
    }

    private fun exportMedia() {
        val source = mediaUri ?: return
        if (exporting || cues.isEmpty() || !ttsReady) return
        val name = mediaName.orEmpty()
        val format = MediaFormatPlan.fromName(name)
        if (format == null) {
            Toast.makeText(this, "Chưa hỗ trợ xuất định dạng này", Toast.LENGTH_SHORT).show()
            return
        }
        val outputName = name.substringBeforeLast('.') + "_VI." + name.substringAfterLast('.')
        val settings = preferences.load()
        val options = DubOptions(
            format, readerPreferences.load(), playbackSpeed, originalGain(false), originalGain(true),
            settings.translatedVolume / 100f, queueSubtitleTts, format.video && binding.burnCaptions.isChecked,
        )
        stopPlayback(resetPosition = true)
        setExporting(true)
        lifecycleScope.launch {
            val work = File(cacheDir, "dub-${java.util.UUID.randomUUID()}")
            try {
                check(work.mkdirs()) { "Không tạo được thư mục tạm" }
                val output = File(work, "output.${format.name.lowercase()}")
                DubExport(options).render(this@SubtitlePlaybackActivity, source, cues, ttsEngine, work, output) {
                    binding.exportVideoButton.text = "Đang xuất $it%"
                }
                check(output.length() > 0) { "Tệp xuất rỗng" }
                val target = chooseDestination(format, outputName) ?: return@launch
                check(source != target) { "Hãy chọn tệp mới" }
                withContext(Dispatchers.IO) {
                    val stream = contentResolver.openOutputStream(target, "wt") ?: error("Không lưu được tệp")
                    stream.use { out -> output.inputStream().use { it.copyTo(out) } }
                }
                status("Đã lưu tệp")
                Toast.makeText(this@SubtitlePlaybackActivity, "Đã lưu tệp", Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logger.log(0, TAG, "Xuất tệp thất bại", error)
                val message = error.cause?.message ?: error.message ?: "Lỗi xuất tệp"
                status(message)
                Toast.makeText(this@SubtitlePlaybackActivity, message, Toast.LENGTH_LONG).show()
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { work.deleteRecursively() }
                setExporting(false)
            }
        }
    }

    private fun setExporting(busy: Boolean) = with(binding) {
        exporting = busy
        listOf(readerButton, selectMediaButton, selectSubtitleButton, fileSpeedSeekBar,
            originalVolumeSeekBar, ttsVolumeSeekBar, autoDuckingSwitch, burnCaptions).forEach {
            it.isEnabled = !busy
        }
        exportVideoButton.keepScreenOn = busy
        exportVideoButton.text = if (busy) "Đang xuất 0%" else exportLabel
        updateButtons()
    }

    private val mediaPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        persistReadPermission(uri)
        selectMedia(uri, displayName(uri) ?: uri.lastPathSegment ?: "Tệp media", false)
    }

    private val subtitlePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        persistReadPermission(uri)
        runCatching {
            val text = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: error("Không đọc được tệp phụ đề")
            val name = displayName(uri) ?: uri.lastPathSegment ?: "Phụ đề"
            selectSubtitle(text, name, false)
        }.onFailure {
            logger.log(0, TAG, "Đọc tệp phụ đề thất bại uriScheme=${uri.scheme}", it)
            status("Lỗi phụ đề: ${it.message ?: it.javaClass.simpleName}")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySubtitlePlaybackBinding.inflate(layoutInflater)
        setContentView(binding.root)

        preferences = AppPreferences(this)
        logger = SessionLogger(this, preferences)
        ttsEngine = RobustTtsEngine(this, logger)
        queueSubtitleTts = intent.getBooleanExtra(EXTRA_QUEUE_SUBTITLE_TTS, false)

        restorePreferences()
        setupUi()
        restoreSeedFromIntent()
        if (cues.isNotEmpty()) ensureTtsReady(false)
        logger.log(
            2,
            TAG,
            "Mở màn hình seedMedia=${mediaUri != null} seedSubtitle=${subtitleRaw.isNotBlank()} cues=${cues.size} queueSubtitleTts=$queueSubtitleTts",
        )
    }

    override fun onDestroy() {
        logger.log(
            2,
            TAG,
            "Đóng màn hình playing=$playing paused=$paused completed=$completed positionMs=$currentPositionMs durationMs=$durationMs cueEvents=$cueEvents",
        )
        stopPlayback(resetPosition = false)
        ttsEngine.shutdown()
        super.onDestroy()
    }

    private fun setupUi() = with(binding) {
        readerButton.setOnClickListener {
            stopPlayback(resetPosition = true)
            ttsEngine.shutdown()
            readerPicker.launch(Intent(this@SubtitlePlaybackActivity, TtsSettingsActivity::class.java))
        }
        videoView.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val params = captionView.layoutParams
            if (params.width != right - left || params.height != bottom - top) {
                params.width = right - left
                params.height = bottom - top
                captionView.layoutParams = params
            }
        }
        burnCaptions.setOnCheckedChangeListener { _, checked ->
            captionView.visibility = if (checked) View.VISIBLE else View.GONE
        }
        exportVideoButton.setOnClickListener { exportMedia() }
        selectMediaButton.setOnClickListener {
            mediaPicker.launch(arrayOf("video/*", "audio/*"))
        }
        selectSubtitleButton.setOnClickListener {
            subtitlePicker.launch(arrayOf("application/x-subrip", "text/srt", "text/plain", "text/*"))
        }
        playPauseButton.setOnClickListener {
            when {
                !playing -> requestStartPlayback()
                paused -> resumePlayback()
                else -> pausePlayback()
            }
        }
        rewindButton.setOnClickListener { seekBy(-10_000L) }
        forwardButton.setOnClickListener { seekBy(10_000L) }

        fileSpeedSeekBar.max = 20
        fileSpeedSeekBar.progress = ((playbackSpeed - 1f) * 10f).roundToInt().coerceIn(0, 20)
        syncSpeedUi()
        fileSpeedSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                setPlaybackSpeed((1f + progress / 10f).coerceIn(1f, 3f))
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        progressSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                seekToPercent(seekBar?.progress ?: 0)
            }
        })

        originalVolumeSeekBar.setOnSeekBarChangeListener(volumeListener { value ->
            preferences.setVolumes(value, ttsVolumeSeekBar.progress)
            applyOriginalVolume()
            originalVolumeSeekBar.contentDescription = "Âm lượng âm thanh gốc: $value%"
            logger.log(3, TAG, "Đổi âm lượng gốc value=$value ducking=$ducking")
        })
        ttsVolumeSeekBar.setOnSeekBarChangeListener(volumeListener { value ->
            preferences.setVolumes(originalVolumeSeekBar.progress, value)
            ttsVolumeSeekBar.contentDescription = "Âm lượng giọng đọc phụ đề: $value%"
            logger.log(3, TAG, "Đổi âm lượng TTS value=$value")
        })
        autoDuckingSwitch.setOnCheckedChangeListener { _, checked ->
            preferences.setAutoDucking(checked)
            logger.log(2, TAG, "Auto ducking enabled=$checked")
            if (!checked) restoreDucking("disabled")
        }
        updateButtons()
    }

    private fun restorePreferences() = with(binding) {
        val settings = preferences.load()
        originalVolumeSeekBar.progress = settings.originalVolume
        ttsVolumeSeekBar.progress = settings.translatedVolume
        autoDuckingSwitch.isChecked = settings.autoDucking
        playbackSpeed = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getFloat(KEY_SPEED, 1f)
            .coerceIn(1f, 3f)
    }

    private fun restoreSeedFromIntent() {
        intent.getStringExtra(EXTRA_MEDIA_URI)?.takeIf(String::isNotBlank)?.let { raw ->
            runCatching { Uri.parse(raw) }.getOrNull()?.let { uri ->
                selectMedia(
                    uri = uri,
                    name = intent.getStringExtra(EXTRA_MEDIA_NAME)
                        ?: uri.lastPathSegment
                        ?: "Media từ phiên hiện tại",
                    fromSeed = true,
                )
            }
        }
        intent.getStringExtra(EXTRA_SUBTITLE_SRT)?.takeIf(String::isNotBlank)?.let { srt ->
            selectSubtitle(
                raw = srt,
                name = intent.getStringExtra(EXTRA_SUBTITLE_NAME) ?: "Phụ đề từ phiên hiện tại",
                fromSeed = true,
            )
        }
        updateReadyStatus()
    }

    private fun selectMedia(uri: Uri, name: String, fromSeed: Boolean) {
        stopPlayback(resetPosition = true)
        mediaUri = uri
        audioOnly = MediaFormatPlan.fromName(name)?.let { !it.video }
            ?: runCatching { contentResolver.getType(uri)?.startsWith("audio/") == true }.getOrDefault(false)
        binding.exportVideoButton.text = exportLabel
        binding.burnCaptions.visibility = if (audioOnly) View.GONE else View.VISIBLE
        binding.captionView.visibility = if (!audioOnly && binding.burnCaptions.isChecked) View.VISIBLE else View.GONE
        mediaName = name
        binding.selectMediaButton.text = name
        binding.selectMediaButton.contentDescription = "Tệp media: $name"
        logger.log(
            2,
            TAG,
            "Chọn media source=${if (fromSeed) "session" else "picker"} name=$name uriScheme=${uri.scheme}",
        )
        updateReadyStatus()
    }

    private fun selectSubtitle(raw: String, name: String, fromSeed: Boolean) {
        val wasPlaying = playing
        if (wasPlaying) stopPlayback(resetPosition = true)
        val parsed = SrtParser.parse(raw)
        subtitleRaw = raw
        subtitleName = name
        cues = parsed.cues
        binding.selectSubtitleButton.text = name
        binding.selectSubtitleButton.contentDescription = "Tệp phụ đề: $name"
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
        updateReadyStatus()
    }

    private fun requestStartPlayback() {
        if (mediaUri == null) {
            status("Hãy chọn video hoặc âm thanh")
            return
        }
        if (cues.isNotEmpty() && !ttsReady) {
            pendingPlayAfterTts = true
            status("Đang chuẩn bị phụ đề...")
            ensureTtsReady(true)
            return
        }
        startPlayback()
    }

    private fun ensureTtsReady(startWhenReady: Boolean) {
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
                lastCueListIndex = -1
                processCue(currentPositionMs)
            } else if (!success && startWhenReady) {
                pendingPlayAfterTts = false
                startPlayback()
            } else {
                updateReadyStatus()
            }
        }
    }

    private fun startPlayback() {
        val uri = mediaUri ?: return
        if (playing) return

        completed = false
        paused = false
        currentPositionMs = 0L
        durationMs = 0L
        lastCueListIndex = -1
        lastProgressLogBucket = -1L
        cueEvents = 0L
        restoreDucking("start")

        binding.videoView.setOnPreparedListener { prepared ->
            mediaPlayer = prepared
            durationMs = prepared.duration.toLong().coerceAtLeast(0L)
            applyPlaybackSpeedToPlayer()
            applyOriginalVolume()
            playing = true
            paused = false
            binding.videoView.start()
            startProgressLoop()
            updateButtons()
            status("Đang phát")
            val settings = preferences.load()
            logger.log(
                2,
                TAG,
                "Bắt đầu phát media=$mediaName subtitle=${subtitleName ?: "none"} cues=${cues.size} speed=${formatSpeed()}x originalVolume=${settings.originalVolume} ttsVolume=${settings.translatedVolume} autoDucking=${settings.autoDucking}",
            )
        }
        binding.videoView.setOnCompletionListener {
            currentPositionMs = durationMs.coerceAtLeast(currentPositionMs)
            binding.captionView.caption = ""
            completed = true
            playing = false
            paused = false
            progressJob?.cancel()
            progressJob = null
            binding.progressSeekBar.progress = 100
            if (cues.isNotEmpty()) {
                binding.subtitleText.text = cues.lastOrNull()?.text ?: "Đã phát hết"
            }
            ttsEngine.stop()
            restoreDucking("completed")
            status("Đã phát hết")
            updateButtons()
            logger.log(
                2,
                TAG,
                "Phát hoàn tất positionMs=$currentPositionMs durationMs=$durationMs cueEvents=$cueEvents",
            )
        }
        binding.videoView.setOnErrorListener { _, what, extra ->
            logger.log(0, TAG, "Phát media thất bại what=$what extra=$extra positionMs=$currentPositionMs")
            status("Không phát được tệp media")
            stopPlayback(resetPosition = false)
            true
        }
        binding.videoView.setVideoURI(uri)
        status("Đang mở video...")
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = lifecycleScope.launch {
            while (playing) {
                if (!paused) {
                    currentPositionMs = binding.videoView.currentPosition.toLong().coerceAtLeast(0L)
                    val currentDuration = binding.videoView.duration
                    if (currentDuration > 0) durationMs = currentDuration.toLong()
                    val percent = if (durationMs > 0L) {
                        ((currentPositionMs * 100L) / durationMs).toInt().coerceIn(0, 100)
                    } else {
                        0
                    }
                    if (!binding.progressSeekBar.isPressed) binding.progressSeekBar.progress = percent
                    binding.progressSeekBar.contentDescription = "Vị trí đang phát: $percent%"
                    processCue(currentPositionMs)
                    logProgress(currentPositionMs, durationMs, percent)
                }
                delay(PROGRESS_POLL_MS)
            }
        }
    }

    private fun pausePlayback() {
        if (!playing || paused) return
        paused = true
        binding.videoView.pause()
        ttsEngine.stop()
        restoreDucking("pause")
        status("Đã tạm dừng")
        updateButtons()
        logger.log(2, TAG, "Tạm dừng positionMs=$currentPositionMs cueIndex=$lastCueListIndex")
    }

    private fun resumePlayback() {
        if (!playing || !paused) return
        paused = false
        binding.videoView.start()
        ttsEngine.stop()
        restoreDucking("resume")
        lastCueListIndex = -1
        status("Đang phát")
        updateButtons()
        logger.log(2, TAG, "Tiếp tục positionMs=$currentPositionMs speed=${formatSpeed()}x")
    }

    private fun stopPlayback(resetPosition: Boolean) {
        pendingPlayAfterTts = false
        progressJob?.cancel()
        progressJob = null
        if (::binding.isInitialized) runCatching { binding.videoView.stopPlayback() }
        mediaPlayer = null
        ttsEngine.stop()
        duckRestoreJob?.cancel()
        duckRestoreJob = null
        ducking = false
        playing = false
        paused = false
        completed = false
        lastCueListIndex = -1
        binding.captionView.caption = ""
        if (resetPosition) {
            currentPositionMs = 0L
            durationMs = 0L
            if (::binding.isInitialized) binding.progressSeekBar.progress = 0
        }
        if (::binding.isInitialized) updateButtons()
    }

    private fun seekBy(deltaMs: Long) {
        if (!playing) return
        val target = (currentPositionMs + deltaMs).coerceIn(0L, durationMs.coerceAtLeast(0L))
        logger.log(2, TAG, "Seek deltaMs=$deltaMs fromMs=$currentPositionMs targetMs=$target")
        prepareForSeek()
        binding.videoView.seekTo(target.toInt())
        currentPositionMs = target
    }

    private fun seekToPercent(percent: Int) {
        if (!playing || durationMs <= 0L) return
        val safe = percent.coerceIn(0, 100)
        val target = durationMs * safe / 100L
        logger.log(2, TAG, "Seek percent=$safe fromMs=$currentPositionMs durationMs=$durationMs targetMs=$target")
        prepareForSeek()
        binding.videoView.seekTo(target.toInt())
        currentPositionMs = target
    }

    private fun prepareForSeek() {
        ttsEngine.stop()
        restoreDucking("seek")
        lastCueListIndex = -1
    }

    private fun setPlaybackSpeed(speed: Float) {
        val safe = speed.coerceIn(1f, 3f)
        if (kotlin.math.abs(playbackSpeed - safe) < 0.001f) return
        playbackSpeed = safe
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putFloat(KEY_SPEED, safe).apply()
        applyPlaybackSpeedToPlayer()
        syncSpeedUi()
        logger.log(2, TAG, "Đổi tốc độ speed=${formatSpeed()}x positionMs=$currentPositionMs")
        if (playing && !paused) {
            ttsEngine.stop()
            restoreDucking("speed-change")
            lastCueListIndex = -1
            processCue(currentPositionMs)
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
        val index = cues.indexAt(positionMs)
        binding.captionView.caption = cues.getOrNull(index)?.text.orEmpty()
        if (index < 0 || index == lastCueListIndex) return
        lastCueListIndex = index
        val cue = cues[index]
        cueEvents++

        binding.subtitleText.text = cue.text
        binding.subtitleText.contentDescription = cue.text
        binding.subtitleScroll.post { binding.subtitleScroll.fullScroll(View.FOCUS_DOWN) }

        val lateMs = (positionMs - cue.startMs).coerceAtLeast(0L)
        val settings = preferences.load()
        val reader = readerPreferences.load()
        val spoken = if (ttsReady) {
            ttsEngine.speak(
                text = cue.text,
                languageTag = "vi-VN",
                rate = reader.rate,
                pitch = reader.pitch,
                volume = settings.translatedVolume.coerceIn(0, 100) / 100f,
                queue = queueSubtitleTts,
            )
        } else {
            false
        }
        val estimatedTtsMs = duckTimeMs(cue.text, reader.rate)
        if (spoken) applyDucking(estimatedTtsMs, cue.index)
        logger.log(
            if (spoken || !ttsReady) 2 else 1,
            TAG_CUE,
            "cueEvent=$cueEvents cue=${cue.index}/${cues.size} startMs=${cue.startMs} endMs=${cue.endMs} positionMs=$positionMs lateMs=$lateMs chars=${cue.text.length} speed=${formatSpeed()}x ttsQueued=$spoken queueMode=$queueSubtitleTts estimatedTtsMs=$estimatedTtsMs autoDucking=${settings.autoDucking}",
        )
        if (settings.logIncludeTranscript) {
            logger.log(3, TAG_CUE, "cue=${cue.index} text=${cue.text.replace(Regex("\\s+"), " ").take(500)}")
        }
        if (!spoken && !ttsReady) ensureTtsReady(false)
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
        duckRestoreJob = lifecycleScope.launch {
            delay(durationMs)
            restoreDucking("timer-cue-$cueId")
        }
    }

    private fun restoreDucking(reason: String) {
        val wasDucking = ducking
        ducking = false
        applyOriginalVolume()
        if (wasDucking) logger.log(3, TAG, "Duck restore reason=$reason positionMs=$currentPositionMs")
    }

    private fun originalGain(ducking: Boolean): Float {
        val settings = preferences.load()
        val percent = if (ducking && settings.autoDucking) {
            (settings.originalVolume * settings.duckVolumeFactor).roundToInt()
        } else {
            settings.originalVolume
        }.coerceIn(0, 100)
        return percent / 100f
    }

    private fun applyOriginalVolume() {
        val volume = originalGain(ducking)
        mediaPlayer?.setVolume(volume, volume)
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

    private fun updateReadyStatus() {
        if (!::binding.isInitialized || playing) return
        when {
            mediaUri == null && cues.isEmpty() -> status("Hãy chọn video hoặc âm thanh")
            mediaUri == null -> status("Đã có phụ đề; hãy chọn video hoặc âm thanh")
            cues.isEmpty() -> status("Sẵn sàng phát")
            !ttsReady -> status("Sẵn sàng phát; đang chuẩn bị phụ đề")
            else -> status("Sẵn sàng phát với phụ đề")
        }
        updateButtons()
    }

    private fun updateButtons() = with(binding) {
        playPauseButton.text = when {
            playing && !paused -> "Tạm dừng"
            playing && paused -> "Phát"
            completed -> "Phát lại"
            else -> "Phát"
        }
        val ready = mediaUri != null
        playPauseButton.isEnabled = ready && !exporting
        exportVideoButton.isEnabled = ready && cues.isNotEmpty() && ttsReady && !exporting
        rewindButton.isEnabled = playing
        forwardButton.isEnabled = playing
        progressSeekBar.isEnabled = playing
    }

    private fun syncSpeedUi() = with(binding) {
        val display = formatSpeed()
        fileSpeedLabel.text = "Tốc độ phát: ${display}×"
        fileSpeedSeekBar.contentDescription = "Tốc độ phát: $display lần"
    }

    private fun status(message: String) {
        binding.statusText.text = "Trạng thái: $message"
        binding.statusText.contentDescription = binding.statusText.text
    }

    private fun volumeListener(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress.coerceIn(0, 100))
        }
        override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
    }

    private fun displayName(uri: Uri): String? {
        if (uri.scheme != "content") return uri.lastPathSegment
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
        }.getOrNull()
    }

    private fun persistReadPermission(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun formatSpeed(): String = String.format(Locale.US, "%.1f", playbackSpeed)

    companion object {
        const val EXTRA_MEDIA_URI = "subtitlePlayback.mediaUri"
        const val EXTRA_MEDIA_NAME = "subtitlePlayback.mediaName"
        const val EXTRA_SUBTITLE_SRT = "subtitlePlayback.subtitleSrt"
        const val EXTRA_SUBTITLE_NAME = "subtitlePlayback.subtitleName"
        const val EXTRA_QUEUE_SUBTITLE_TTS = "subtitlePlayback.queueSubtitleTts"

        private const val TAG = "SubtitlePlayback"
        private const val TAG_CUE = "SubtitlePlaybackCue"
        private const val PREFS_NAME = "subtitle_playback_prefs"
        private const val KEY_SPEED = "speed"
        private const val PROGRESS_POLL_MS = 100L
    }
}
