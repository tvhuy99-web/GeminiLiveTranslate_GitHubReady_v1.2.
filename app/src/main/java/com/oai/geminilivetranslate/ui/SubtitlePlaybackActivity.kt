package com.oai.geminilivetranslate.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewConfiguration
import android.widget.EditText
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.oai.geminilivetranslate.audio.MediaFormatPlan
import com.oai.geminilivetranslate.audio.TtsPreferences
import com.oai.geminilivetranslate.core.AppPreferences
import com.oai.geminilivetranslate.core.SessionLogger
import com.oai.geminilivetranslate.databinding.ActivitySubtitlePlaybackBinding
import com.oai.geminilivetranslate.service.DubExportService
import com.oai.geminilivetranslate.service.SubtitlePlaybackService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class SubtitlePlaybackActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySubtitlePlaybackBinding
    private lateinit var preferences: AppPreferences
    private lateinit var logger: SessionLogger
    private val readerPreferences by lazy { TtsPreferences(this) }

    private var latestState = SubtitlePlaybackService.PlaybackStateSnapshot()
    private val exportLabel get() = if (latestState.audioOnly) "Xuất âm thanh lồng tiếng" else "Xuất video lồng tiếng"
    private var exporting = false
    private var lastSubtitleRendered = ""

    private val readerPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        SubtitlePlaybackService.withService(this) { it.resetTtsAfterPicker() }
    }

    private var saveRequest: CompletableDeferred<Uri?>? = null
    private val destination = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        saveRequest?.complete(if (result.resultCode == Activity.RESULT_OK) result.data?.data else null)
    }

    private val mediaPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        persistReadPermission(uri)
        val name = displayName(uri) ?: uri.lastPathSegment ?: "Tệp media"
        SubtitlePlaybackService.withService(this) { it.selectMedia(uri, name, false) }
    }

    private val subtitlePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        persistReadPermission(uri)
        runCatching {
            val text = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: error("Không đọc được tệp phụ đề")
            val name = displayName(uri) ?: uri.lastPathSegment ?: "Phụ đề"
            SubtitlePlaybackService.withService(this) { it.selectSubtitle(text, name, false) }
        }.onFailure {
            logger.log(0, TAG, "Đọc tệp phụ đề thất bại uriScheme=${uri.scheme}", it)
            status("Lỗi phụ đề: ${it.message ?: it.javaClass.simpleName}")
        }
    }

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            SubtitlePlaybackService.attachSurface(holder.surface)
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            SubtitlePlaybackService.attachSurface(holder.surface)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            SubtitlePlaybackService.detachSurface(holder.surface)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySubtitlePlaybackBinding.inflate(layoutInflater)
        setContentView(binding.root)

        preferences = AppPreferences(this)
        logger = SessionLogger(this, preferences)

        restorePreferences()
        setupUi()
        observePlaybackState()
        observeDubExport()
        applySeedIntent(intent)
        logger.log(2, TAG, "Mở màn hình trình phát phụ đề")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applySeedIntent(intent)
    }

    override fun onDestroy() {
        binding.videoView.holder.removeCallback(surfaceCallback)
        SubtitlePlaybackService.detachSurface(binding.videoView.holder.surface)
        logger.log(
            2,
            TAG,
            "Đóng màn hình playing=${latestState.playing} paused=${latestState.paused} positionMs=${latestState.currentPositionMs}",
        )
        super.onDestroy()
    }

    private fun applySeedIntent(seedIntent: Intent?) {
        val rawUri = seedIntent?.getStringExtra(EXTRA_MEDIA_URI)?.takeIf(String::isNotBlank)
        val rawSrt = seedIntent?.getStringExtra(EXTRA_SUBTITLE_SRT)?.takeIf(String::isNotBlank)
        val queueTts = seedIntent?.getBooleanExtra(EXTRA_QUEUE_SUBTITLE_TTS, false) ?: false

        SubtitlePlaybackService.withService(this) { svc ->
            if (seedIntent?.hasExtra(EXTRA_QUEUE_SUBTITLE_TTS) == true) {
                svc.setQueueSubtitleTts(queueTts)
            }
            if (rawUri != null) {
                runCatching { Uri.parse(rawUri) }.getOrNull()?.let { uri ->
                    val name = seedIntent.getStringExtra(EXTRA_MEDIA_NAME)
                        ?: uri.lastPathSegment
                        ?: "Media từ phiên hiện tại"
                    svc.selectMedia(uri, name, fromSeed = true)
                }
            }
            if (rawSrt != null) {
                val name = seedIntent.getStringExtra(EXTRA_SUBTITLE_NAME) ?: "Phụ đề từ phiên hiện tại"
                svc.selectSubtitle(rawSrt, name, fromSeed = true)
            }
        }
    }

    private fun observePlaybackState() {
        lifecycleScope.launch {
            SubtitlePlaybackService.state.collect { snapshot ->
                latestState = snapshot
                renderState(snapshot)
            }
        }
    }

    private fun renderState(state: SubtitlePlaybackService.PlaybackStateSnapshot) = with(binding) {
        selectMediaButton.text = state.mediaName ?: "Chọn video / âm thanh"
        selectMediaButton.contentDescription = state.mediaName?.let { "Tệp media: $it" } ?: "Chọn video hoặc âm thanh"

        selectSubtitleButton.text = state.subtitleName ?: "Chọn phụ đề"
        selectSubtitleButton.contentDescription = state.subtitleName?.let { "Tệp phụ đề: $it" } ?: "Chọn phụ đề"

        burnCaptions.visibility = if (state.audioOnly) View.GONE else View.VISIBLE
        captionView.visibility = if (!state.audioOnly && burnCaptions.isChecked) View.VISIBLE else View.GONE
        captionView.caption = state.captionText
        videoView.keepScreenOn = state.playing && !state.paused && !state.audioOnly

        if (!exporting) {
            exportVideoButton.text = exportLabel
        }

        status(state.statusMessage)

        val currentStr = SubtitlePlaybackService.formatTimeMs(state.currentPositionMs)
        val durationStr = SubtitlePlaybackService.formatTimeMs(state.durationMs)
        timeText.text = "Thời gian: $currentStr / $durationStr"
        timeText.contentDescription = "Thời gian: $currentStr trên $durationStr"

        val maxSec = (state.durationMs / 1_000L).toInt().coerceAtLeast(1)
        if (progressSeekBar.max != maxSec) {
            progressSeekBar.max = maxSec
        }
        val curSec = (state.currentPositionMs / 1_000L).toInt().coerceIn(0, maxSec)
        if (!progressSeekBar.isPressed) {
            progressSeekBar.progress = curSec
        }
        progressSeekBar.contentDescription = "Vị trí đang phát: $currentStr trên $durationStr, nhấn đúp để nhập số"

        val speedProgress = ((state.playbackSpeed - SubtitlePlaybackService.MIN_SPEED) * 10f).roundToInt().coerceIn(0, SPEED_SEEK_MAX)
        if (!fileSpeedSeekBar.isPressed && fileSpeedSeekBar.progress != speedProgress) {
            fileSpeedSeekBar.progress = speedProgress
        }
        syncSpeedUi(state.playbackSpeed)

        val displaySubtitle = when {
            state.currentCueText.isNotBlank() -> state.currentCueText
            state.cues.isNotEmpty() -> "Sẵn sàng (${state.cues.size} câu phụ đề)"
            else -> "Chưa có phụ đề"
        }
        if (displaySubtitle != lastSubtitleRendered) {
            lastSubtitleRendered = displaySubtitle
            subtitleText.text = displaySubtitle
            subtitleText.contentDescription = "Phụ đề: $displaySubtitle"
            subtitleScroll.post { subtitleScroll.fullScroll(View.FOCUS_DOWN) }
        }

        updateButtons(state)
    }

    private fun setupUi() = with(binding) {
        videoView.holder.addCallback(surfaceCallback)

        readerButton.setOnClickListener {
            SubtitlePlaybackService.withService(this@SubtitlePlaybackActivity) {
                it.stopPlayback(resetPosition = false)
            }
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
            captionView.visibility = if (!latestState.audioOnly && checked) View.VISIBLE else View.GONE
        }
        exportVideoButton.setOnClickListener { exportMedia() }
        selectMediaButton.setOnClickListener {
            mediaPicker.launch(arrayOf("video/*", "audio/*"))
        }
        selectSubtitleButton.setOnClickListener {
            subtitlePicker.launch(arrayOf("application/x-subrip", "text/srt", "text/plain", "text/*"))
        }
        playPauseButton.setOnClickListener {
            SubtitlePlaybackService.withService(this@SubtitlePlaybackActivity) { svc ->
                when {
                    !latestState.playing -> svc.requestStartPlayback()
                    latestState.paused -> svc.resumePlayback()
                    else -> svc.pausePlayback()
                }
            }
        }
        rewindButton.setOnClickListener {
            SubtitlePlaybackService.withService(this@SubtitlePlaybackActivity) { it.seekBy(-10_000L) }
        }
        forwardButton.setOnClickListener {
            SubtitlePlaybackService.withService(this@SubtitlePlaybackActivity) { it.seekBy(10_000L) }
        }

        fileSpeedSeekBar.max = SPEED_SEEK_MAX
        fileSpeedSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val speed = (SubtitlePlaybackService.MIN_SPEED + progress / 10f)
                    .coerceIn(SubtitlePlaybackService.MIN_SPEED, SubtitlePlaybackService.MAX_SPEED)
                SubtitlePlaybackService.withService(this@SubtitlePlaybackActivity) { it.setPlaybackSpeed(speed) }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        attachTapToOpenDialog(fileSpeedSeekBar) { openSpeedInputDialog() }

        progressSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val previewStr = SubtitlePlaybackService.formatTimeMs(progress * 1_000L)
                val durStr = SubtitlePlaybackService.formatTimeMs(latestState.durationMs)
                timeText.text = "Thời gian: $previewStr / $durStr"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val targetMs = (seekBar?.progress ?: 0) * 1_000L
                SubtitlePlaybackService.withService(this@SubtitlePlaybackActivity) { it.seekToMs(targetMs) }
            }
        })
        attachTapToOpenDialog(progressSeekBar) { openPositionInputDialog() }

        originalVolumeSeekBar.setOnSeekBarChangeListener(volumeListener { value ->
            applyOriginalVolumeChange(value)
        })
        attachTapToOpenDialog(originalVolumeSeekBar) { openVolumeInputDialog(isOriginal = true) }

        ttsVolumeSeekBar.setOnSeekBarChangeListener(volumeListener { value ->
            applyTtsVolumeChange(value)
        })
        attachTapToOpenDialog(ttsVolumeSeekBar) { openVolumeInputDialog(isOriginal = false) }

        autoDuckingSwitch.setOnCheckedChangeListener { _, checked ->
            preferences.setAutoDucking(checked)
            SubtitlePlaybackService.withService(this@SubtitlePlaybackActivity) { it.onAutoDuckingChanged(checked) }
        }
        updateButtons(latestState)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTapToOpenDialog(seekBar: SeekBar, onOpen: () -> Unit) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var downTime = 0L
        seekBar.setOnClickListener {
            if (seekBar.isEnabled) onOpen()
        }
        seekBar.setOnTouchListener { v, event ->
            if (!v.isEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downTime = event.eventTime
                    false
                }
                MotionEvent.ACTION_UP -> {
                    val moved = abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop
                    val quickTap = (event.eventTime - downTime) < 260L
                    if (!moved && quickTap) {
                        v.performClick()
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
    }

    private fun openPositionInputDialog() {
        if (!latestState.playing || latestState.durationMs <= 0L) {
            Toast.makeText(this, "Hãy bắt đầu phát trước khi nhập vị trí", Toast.LENGTH_SHORT).show()
            return
        }
        val currentStr = SubtitlePlaybackService.formatTimeMs(latestState.currentPositionMs)
        val durationStr = SubtitlePlaybackService.formatTimeMs(latestState.durationMs)
        showNumericInputDialog(
            title = "Nhập vị trí phát",
            message = "Hiện tại: $currentStr / $durationStr.\nNhập mm:ss, hh:mm:ss, số giây (ví dụ 95) hoặc phần trăm (ví dụ 50%).",
            initialText = currentStr,
            inputType = InputType.TYPE_CLASS_TEXT,
        ) { raw ->
            val targetMs = SubtitlePlaybackService.parseTimeInputToMs(raw, latestState.durationMs)
            if (targetMs == null) {
                Toast.makeText(this, "Định dạng thời gian không hợp lệ", Toast.LENGTH_SHORT).show()
            } else {
                SubtitlePlaybackService.withService(this) { it.seekToMs(targetMs) }
                Toast.makeText(
                    this,
                    "Đã chuyển đến ${SubtitlePlaybackService.formatTimeMs(targetMs)}",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun openSpeedInputDialog() {
        val current = formatSpeed(latestState.playbackSpeed)
        showNumericInputDialog(
            title = "Nhập tốc độ phát",
            message = "Nhập số từ 0.5 đến 3.0 (ví dụ: 1.0, 1.5, 2.0):",
            initialText = current,
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL,
        ) { raw ->
            val parsed = raw.trim().replace(',', '.').toFloatOrNull()
            if (parsed == null || parsed < SubtitlePlaybackService.MIN_SPEED || parsed > SubtitlePlaybackService.MAX_SPEED) {
                Toast.makeText(this, "Vui lòng nhập số từ 0.5 đến 3.0", Toast.LENGTH_SHORT).show()
            } else {
                val rounded = (parsed * 10f).roundToInt() / 10f
                SubtitlePlaybackService.withService(this) { it.setPlaybackSpeed(rounded) }
                Toast.makeText(this, "Tốc độ phát: ${formatSpeed(rounded)}×", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openVolumeInputDialog(isOriginal: Boolean) {
        val current = if (isOriginal) binding.originalVolumeSeekBar.progress else binding.ttsVolumeSeekBar.progress
        val title = if (isOriginal) "Nhập âm lượng âm thanh gốc" else "Nhập âm lượng giọng đọc phụ đề"
        showNumericInputDialog(
            title = title,
            message = "Nhập số nguyên từ 0 đến 100 (%):",
            initialText = current.toString(),
            inputType = InputType.TYPE_CLASS_NUMBER,
        ) { raw ->
            val parsed = raw.trim().toIntOrNull()
            if (parsed == null || parsed !in 0..100) {
                Toast.makeText(this, "Vui lòng nhập số từ 0 đến 100", Toast.LENGTH_SHORT).show()
            } else if (isOriginal) {
                binding.originalVolumeSeekBar.progress = parsed
                applyOriginalVolumeChange(parsed)
                Toast.makeText(this, "Âm lượng âm thanh gốc: $parsed%", Toast.LENGTH_SHORT).show()
            } else {
                binding.ttsVolumeSeekBar.progress = parsed
                applyTtsVolumeChange(parsed)
                Toast.makeText(this, "Âm lượng giọng đọc phụ đề: $parsed%", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showNumericInputDialog(
        title: String,
        message: String,
        initialText: String,
        inputType: Int,
        onConfirm: (String) -> Unit,
    ) {
        val input = EditText(this).apply {
            this.inputType = inputType
            setText(initialText)
            selectAll()
            minHeight = (48 * resources.displayMetrics.density).toInt()
            contentDescription = title
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setView(input)
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Áp dụng") { _, _ ->
                onConfirm(input.text?.toString().orEmpty())
            }
            .show()
    }

    private fun applyOriginalVolumeChange(value: Int) {
        val safe = value.coerceIn(0, 100)
        preferences.setVolumes(safe, binding.ttsVolumeSeekBar.progress)
        binding.originalVolumeSeekBar.contentDescription = "Âm lượng âm thanh gốc: $safe%, nhấn đúp để nhập số"
        SubtitlePlaybackService.withService(this) { it.onOriginalVolumeChanged(safe) }
    }

    private fun applyTtsVolumeChange(value: Int) {
        val safe = value.coerceIn(0, 100)
        preferences.setVolumes(binding.originalVolumeSeekBar.progress, safe)
        binding.ttsVolumeSeekBar.contentDescription = "Âm lượng giọng đọc phụ đề: $safe%, nhấn đúp để nhập số"
        SubtitlePlaybackService.withService(this) { it.onTtsVolumeChanged(safe) }
    }

    private fun restorePreferences() = with(binding) {
        val settings = preferences.load()
        originalVolumeSeekBar.progress = settings.originalVolume
        originalVolumeSeekBar.contentDescription = "Âm lượng âm thanh gốc: ${settings.originalVolume}%, nhấn đúp để nhập số"
        ttsVolumeSeekBar.progress = settings.translatedVolume
        ttsVolumeSeekBar.contentDescription = "Âm lượng giọng đọc phụ đề: ${settings.translatedVolume}%, nhấn đúp để nhập số"
        autoDuckingSwitch.isChecked = settings.autoDucking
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
        val state = latestState
        val source = state.mediaUri ?: return
        if (exporting || state.cues.isEmpty() || !state.ttsReady) return
        val name = state.mediaName.orEmpty()
        val format = MediaFormatPlan.fromName(name)
        if (format == null) {
            Toast.makeText(this, "Chưa hỗ trợ xuất định dạng này", Toast.LENGTH_SHORT).show()
            return
        }
        val outputName = name.substringBeforeLast('.') + "_VI." + name.substringAfterLast('.')
        val settings = preferences.load()
        val options = DubOptions(
            format,
            readerPreferences.load(),
            state.playbackSpeed,
            originalGain(false),
            originalGain(true),
            settings.translatedVolume / 100f,
            true,
            format.video && binding.burnCaptions.isChecked,
        )
        lifecycleScope.launch {
            val target = chooseDestination(format, outputName) ?: return@launch
            if (source == target) {
                val msg = "Hãy chọn tệp mới"
                status(msg)
                Toast.makeText(this@SubtitlePlaybackActivity, msg, Toast.LENGTH_LONG).show()
                return@launch
            }
            SubtitlePlaybackService.withService(this@SubtitlePlaybackActivity) {
                it.stopPlayback(resetPosition = true)
            }
            setExporting(true)
            DubExportService.start(
                this@SubtitlePlaybackActivity,
                DubExportService.ExportRequest(source = source, target = target, cues = state.cues, options = options),
            )
        }
    }

    private fun observeDubExport() {
        lifecycleScope.launch {
            DubExportService.state.collect { exportState ->
                if (exportState.running != exporting) {
                    setExporting(exportState.running)
                }
                if (exportState.running && exportState.statusText.isNotBlank()) {
                    binding.exportVideoButton.text = exportState.statusText
                }
                val msg = exportState.lastMessage
                if (!msg.isNullOrBlank()) {
                    status(msg)
                    Toast.makeText(
                        this@SubtitlePlaybackActivity,
                        msg,
                        if (exportState.isError) Toast.LENGTH_LONG else Toast.LENGTH_SHORT,
                    ).show()
                    DubExportService.consumeLastMessage()
                }
            }
        }
    }

    private fun setExporting(busy: Boolean) = with(binding) {
        exporting = busy
        listOf(
            readerButton, selectMediaButton, selectSubtitleButton, fileSpeedSeekBar,
            originalVolumeSeekBar, ttsVolumeSeekBar, autoDuckingSwitch, burnCaptions,
        ).forEach {
            it.isEnabled = !busy
        }
        exportVideoButton.keepScreenOn = busy
        exportVideoButton.text = if (busy) "Đang xuất 0%" else exportLabel
        updateButtons(latestState)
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

    private fun updateButtons(state: SubtitlePlaybackService.PlaybackStateSnapshot) = with(binding) {
        playPauseButton.text = when {
            state.playing && !state.paused -> "Tạm dừng"
            state.playing && state.paused -> "Phát"
            state.completed -> "Phát lại"
            else -> "Phát"
        }
        val ready = state.mediaUri != null
        playPauseButton.isEnabled = ready && !exporting
        exportVideoButton.isEnabled = ready && state.cues.isNotEmpty() && state.ttsReady && !exporting
        rewindButton.isEnabled = state.playing
        forwardButton.isEnabled = state.playing
        progressSeekBar.isEnabled = state.playing
    }

    private fun syncSpeedUi(speed: Float) = with(binding) {
        val display = formatSpeed(speed)
        fileSpeedLabel.text = "Tốc độ phát: ${display}×"
        fileSpeedSeekBar.contentDescription = "Tốc độ phát: $display lần, nhấn đúp để nhập số"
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
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun formatSpeed(speed: Float): String = String.format(Locale.US, "%.1f", speed)

    companion object {
        const val EXTRA_MEDIA_URI = "subtitlePlayback.mediaUri"
        const val EXTRA_MEDIA_NAME = "subtitlePlayback.mediaName"
        const val EXTRA_SUBTITLE_SRT = "subtitlePlayback.subtitleSrt"
        const val EXTRA_SUBTITLE_NAME = "subtitlePlayback.subtitleName"
        const val EXTRA_QUEUE_SUBTITLE_TTS = "subtitlePlayback.queueSubtitleTts"

        private const val TAG = "SubtitlePlayback"
        private const val SPEED_SEEK_MAX = 25
    }
}
