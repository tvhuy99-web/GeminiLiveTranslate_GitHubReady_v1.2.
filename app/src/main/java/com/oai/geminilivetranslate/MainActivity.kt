package com.oai.geminilivetranslate

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.oai.geminilivetranslate.audio.FileAudioSource
import com.oai.geminilivetranslate.core.AiApiSettingsStore
import com.oai.geminilivetranslate.core.AiConnectionModeStore
import com.oai.geminilivetranslate.core.ApiKeyStore
import com.oai.geminilivetranslate.core.AppPreferences
import com.oai.geminilivetranslate.core.LanguageCatalog
import com.oai.geminilivetranslate.core.SessionLogger
import com.oai.geminilivetranslate.core.SessionUiState
import com.oai.geminilivetranslate.core.SourceMode
import com.oai.geminilivetranslate.databinding.ActivityMainBinding
import com.oai.geminilivetranslate.service.LiveVideoDescriptionService
import com.oai.geminilivetranslate.service.TranslationService
import com.oai.geminilivetranslate.ui.HistoryActivity
import com.oai.geminilivetranslate.ui.LogViewerActivity
import com.oai.geminilivetranslate.ui.MiniBrowserActivity
import com.oai.geminilivetranslate.ui.SettingsActivity
import com.oai.geminilivetranslate.ui.SubtitlePlaybackActivity
import com.oai.geminilivetranslate.ui.VoiceAndContextDialog
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var preferences: AppPreferences
    private lateinit var logger: SessionLogger
    private var translationService: TranslationService? = null
    private var bound = false
    private var spinnerReady = false
    private var processingModeSpinnerReady = false
    private var videoDescriptionModeSpinnerReady = false
    private var micSpinnerReady = false
    private var aiStreamSpinnerReady = false
    private var pendingStartMode: SourceMode? = null
    private var pendingProjectionResultCode: Int? = null
    private var pendingProjectionData: Intent? = null
    private var pendingSelectedUri: Uri? = null
    private var pendingSelectedFileName: String? = null
    private var pendingHistorySessionId: String? = null
    private var resumeHistoryAfterPlaybackId: String? = null
    private var permissionPendingMode: SourceMode? = null
    private var legacyStoragePendingMode: SourceMode? = null
    private var stateJob: Job? = null
    private var lastLiveError: String? = null
    private var lastSessionError: String? = null
    private var subtitleRenderEvents = 0L
    private var lastRenderedTranscriptChars = -1
    private var selectedFilePlaybackSpeed = 1f
    private val uiPrefs by lazy { getSharedPreferences(AppPreferences.PREFS_NAME, Context.MODE_PRIVATE) }
    private val aiStreamValues = listOf(
        "media",
        "accessibility",
        "alarm",
        "notification",
        "ring",
        "system",
        "voice_call",
        "dtmf",
        "voice_communication",
        "assistant",
    )
    private val aiStreamLabels = listOf(
        "Phương tiện / nhạc (Music)",
        "Trợ năng (Accessibility)",
        "Báo thức (Alarm)",
        "Thông báo (Notification)",
        "Nhạc chuông (Ring)",
        "Hệ thống (System)",
        "Cuộc gọi (Voice Call)",
        "DTMF",
        "Giao tiếp bằng giọng nói",
        "Trợ lý Android",
    )
    private val processingModeValues = listOf(
        AppPreferences.PROCESSING_MODE_TRANSLATE,
        AppPreferences.PROCESSING_MODE_TRANSCRIBE,
        AppPreferences.PROCESSING_MODE_VIDEO_DESCRIPTION,
    )
    private val processingModeLabels = listOf(
        "Dịch thuật",
        "Chép lời",
        "Mô tả video",
    )
    private val videoDescriptionModeValues = listOf(
        AppPreferences.VIDEO_DESCRIPTION_TIMELINE,
        AppPreferences.VIDEO_DESCRIPTION_SUMMARY,
        AppPreferences.VIDEO_DESCRIPTION_LIVE,
    )
    private val videoDescriptionModeLabels = listOf(
        "Mô tả theo thời gian",
        "Mô tả tổng hợp",
        "Mô tả thời gian thực",
    )

    private var pendingExportText: String? = null

    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val uri = result.data?.data ?: return@registerForActivityResult
        val takeFlags = (result.data?.flags ?: 0) and
            (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if (takeFlags != 0) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, takeFlags)
            }.onFailure {
                logger.log(1, "History", "Không giữ được quyền đọc lâu dài uriScheme=${uri.scheme}", it)
            }
        }
        val name = displayName(uri)
        logger.log(2, "UI", "Đã chọn tệp name=${name ?: uri.lastPathSegment} uriScheme=${uri.scheme}")
        rememberSelectedFile(uri, name)
        toast("Đã chọn: ${name ?: uri.lastPathSegment}")
    }

    private val recordPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val mode = permissionPendingMode ?: SourceMode.MICROPHONE
        permissionPendingMode = null
        logger.log(if (granted) 2 else 1, "Permission", "Kết quả quyền microphone granted=$granted mode=$mode")
        if (granted) startMode(mode) else toast("Cần quyền Microphone để bắt đầu")
    }

    private val legacyStoragePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val mode = legacyStoragePendingMode
        legacyStoragePendingMode = null
        logger.log(if (granted) 2 else 1, "Permission", "Quyền lưu tệp công khai Android 8/9 granted=$granted")
        if (granted && mode != null) startMode(mode)
        else if (!granted) toast("Cần quyền bộ nhớ để lưu WAV vào thư mục Music trên Android 8/9")
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val liveCameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val serviceIntent = Intent(this, LiveVideoDescriptionService::class.java).apply {
                action = LiveVideoDescriptionService.ACTION_START
                putExtra(LiveVideoDescriptionService.EXTRA_USE_CAMERA, true)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
        } else {
            toast("Bạn chưa cấp quyền camera")
        }
    }

    private val projectionPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val projectionData = result.data
        logger.log(if (result.resultCode == Activity.RESULT_OK && projectionData != null) 2 else 1, "Permission", "Kết quả MediaProjection resultCode=${result.resultCode} hasData=${projectionData != null}")
        if (result.resultCode == Activity.RESULT_OK && projectionData != null) {
            ensureServiceStarted()
            val service = translationService
            if (service != null) {
                service.startTranslation(SourceMode.INTERNAL, result.resultCode, projectionData)
            } else {
                pendingStartMode = SourceMode.INTERNAL
                pendingProjectionResultCode = result.resultCode
                pendingProjectionData = projectionData
            }
        } else toast("Bạn chưa cấp quyền thu âm thanh nội bộ")
    }

    private val liveProjectionPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val projectionData = result.data
        logger.log(
            if (result.resultCode == Activity.RESULT_OK && projectionData != null) 2 else 1,
            "Permission",
            "Kết quả MediaProjection mô tả thời gian thực resultCode=${result.resultCode} hasData=${projectionData != null}",
        )
        if (result.resultCode == Activity.RESULT_OK && projectionData != null) {
            val serviceIntent = Intent(this, LiveVideoDescriptionService::class.java).apply {
                action = LiveVideoDescriptionService.ACTION_START
                putExtra(LiveVideoDescriptionService.EXTRA_PROJECTION_RESULT_CODE, result.resultCode)
                putExtra(LiveVideoDescriptionService.EXTRA_PROJECTION_DATA, projectionData)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
        } else {
            toast("Bạn chưa cấp quyền chia sẻ màn hình")
        }
    }

    private val historyLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val sessionId = result.data?.getStringExtra(HistoryActivity.EXTRA_SESSION_ID)
            ?.takeIf(String::isNotBlank)
            ?: return@registerForActivityResult
        logger.log(2, "History", "Nhận yêu cầu mở phiên id=$sessionId serviceBound=${translationService != null}")
        val service = translationService
        if (service != null) {
            if (service.restoreHistorySession(sessionId)) {
                saveSourceMode(service.state.value.sourceMode)
                restorePreferencesUi()
                toast("Đã mở phiên lịch sử")
            }
        } else {
            pendingHistorySessionId = sessionId
        }
    }

    private val subtitlePlaybackLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val sessionId = resumeHistoryAfterPlaybackId
        resumeHistoryAfterPlaybackId = null
        if (sessionId.isNullOrBlank()) return@registerForActivityResult

        logger.log(
            2,
            "History",
            "Quay lại từ Xem video với phụ đề; phục hồi phiên id=$sessionId serviceBound=${translationService != null}",
        )
        val service = translationService
        if (service != null) {
            if (service.restoreHistorySession(sessionId)) {
                saveSourceMode(service.state.value.sourceMode)
                restorePreferencesUi()
            }
        } else {
            pendingHistorySessionId = sessionId
        }
    }

    private val exportDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = pendingExportText
        pendingExportText = null
        if (uri == null || text == null) return@registerForActivityResult
        runCatching {
            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(text) }
                ?: error("Không mở được tệp đích")
        }.onSuccess {
            logger.log(2, "Export", "Đã xuất transcript uriScheme=${uri.scheme} chars=${text.length}")
            toast("Đã xuất tệp")
        }.onFailure {
            logger.log(0, "Export", "Lỗi xuất transcript", it)
            toast("Lỗi xuất tệp: ${it.message}")
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            translationService = (binder as? TranslationService.LocalBinder)?.getService()
            bound = translationService != null
            logger.log(2, "Service", "Đã bind TranslationService success=$bound")
            translationService?.let { service ->
                val restoredMode = loadSourceMode()
                service.setSourceMode(restoredMode)
                service.setProcessingMode(preferences.loadProcessingMode())
                syncLegacyVideoDescriptionMode(service)
                service.setSpeakerDiarization(preferences.loadSpeakerDiarization())
                selectedFilePlaybackSpeed = loadFilePlaybackSpeed()
                service.setFilePlaybackSpeed(selectedFilePlaybackSpeed)
                syncFileSpeedUi(selectedFilePlaybackSpeed)
            }
            val activeSession = translationService?.state?.value?.running == true
            restorePersistedSelectedFile("service-connected", applyToService = !activeSession)
            if (activeSession) {
                logger.log(
                    2,
                    "Service",
                    "R37_SERVICE_REBIND_ACTIVE preserved=true transcriptChars=${translationService?.state?.value?.transcript?.length ?: 0}",
                )
            }
            pendingHistorySessionId?.let { historyId ->
                pendingHistorySessionId = null
                translationService?.let { service ->
                    if (service.restoreHistorySession(historyId)) {
                        saveSourceMode(service.state.value.sourceMode)
                        restorePreferencesUi()
                    }
                }
            }
            observeService()
            pendingStartMode?.let { mode ->
                pendingStartMode = null
                if (mode == SourceMode.INTERNAL) {
                    val resultCode = pendingProjectionResultCode
                    val data = pendingProjectionData
                    pendingProjectionResultCode = null
                    pendingProjectionData = null
                    if (resultCode != null && data != null) {
                        translationService?.startTranslation(SourceMode.INTERNAL, resultCode, data)
                    } else {
                        startMode(SourceMode.INTERNAL)
                    }
                } else {
                    startMode(mode)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            logger.log(1, "Service", "TranslationService bị ngắt component=$name")
            bound = false
            translationService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        preferences = AppPreferences(this)
        logger = SessionLogger(this, preferences)
        selectedFilePlaybackSpeed = loadFilePlaybackSpeed()
        resumeHistoryAfterPlaybackId = savedInstanceState?.getString(STATE_PLAYBACK_RETURN_SESSION_ID)
        logger.log(2, "UI", "MainActivity onCreate source=${loadSourceMode()} fileSpeed=${String.format(Locale.US, "%.1f", selectedFilePlaybackSpeed)}x playbackReturn=${resumeHistoryAfterPlaybackId ?: "none"}")
        setupUi()
        observeLiveSession()
        restorePersistedSelectedFile("create", applyToService = false)
        requestNotificationPermissionIfNeeded()
    }

    override fun onStart() {
        super.onStart()
        bindService(Intent(this, TranslationService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        resumeHistoryAfterPlaybackId?.let {
            outState.putString(STATE_PLAYBACK_RETURN_SESSION_ID, it)
        }
    }

    override fun onStop() {
        stateJob?.cancel()
        stateJob = null
        if (bound) unbindService(connection)
        bound = false
        translationService = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        restorePreferencesUi()
        restorePersistedSelectedFile("resume", applyToService = false)
    }

    private fun setupUi() = with(binding) {
        titleText.text = "Gemini Live Translate v${BuildConfig.VERSION_NAME}"
        historyButton.setOnClickListener {
            historyLauncher.launch(Intent(this@MainActivity, HistoryActivity::class.java))
        }
        processingModeSpinner.adapter = ArrayAdapter(
            this@MainActivity,
            android.R.layout.simple_spinner_item,
            processingModeLabels,
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        processingModeSpinner.onItemSelectedListener = simpleSelection { position ->
            if (!processingModeSpinnerReady) return@simpleSelection
            if (isAnySessionRunning()) {
                restoreProcessingModeUi()
                return@simpleSelection
            }
            val next = processingModeValues.getOrElse(position) {
                AppPreferences.PROCESSING_MODE_TRANSLATE
            }
            if (preferences.loadProcessingMode() == next) return@simpleSelection
            preferences.setProcessingMode(next)
            translationService?.setProcessingMode(next)
            if (next == AppPreferences.PROCESSING_MODE_VIDEO_DESCRIPTION) {
                saveSourceMode(SourceMode.FILE)
                translationService?.setSourceMode(SourceMode.FILE)
            }
            logger.log(2, "UI", "Đổi chế độ chính bằng dropdown mode=$next")
            restoreProcessingModeUi()
            updateModeUi(
                if (next == AppPreferences.PROCESSING_MODE_VIDEO_DESCRIPTION) SourceMode.FILE
                else SourceMode.entries.getOrElse(audioSourceSpinner.selectedItemPosition) { SourceMode.FILE },
                false,
            )
        }

        videoDescriptionModeSpinner.adapter = ArrayAdapter(
            this@MainActivity,
            android.R.layout.simple_spinner_item,
            videoDescriptionModeLabels,
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        videoDescriptionModeSpinner.onItemSelectedListener = simpleSelection { position ->
            if (!videoDescriptionModeSpinnerReady) return@simpleSelection
            if (isAnySessionRunning()) {
                restoreProcessingModeUi()
                return@simpleSelection
            }
            val next = videoDescriptionModeValues.getOrElse(position) {
                AppPreferences.VIDEO_DESCRIPTION_TIMELINE
            }
            if (preferences.loadVideoDescriptionMode() == next) return@simpleSelection
            preferences.setVideoDescriptionMode(next)
            if (next != AppPreferences.VIDEO_DESCRIPTION_LIVE) {
                translationService?.setVideoDescriptionMode(next)
            }
            logger.log(2, "UI", "Đổi kiểu mô tả video bằng dropdown mode=$next")
            restoreProcessingModeUi()
            updateModeUi(SourceMode.FILE, false)
        }

        voiceContextButton.setOnClickListener {
            VoiceAndContextDialog.show(
                activity = this@MainActivity,
                preferences = preferences,
                apiKeys = ApiKeyStore(this@MainActivity),
                logger = logger,
                liveScreenDescription = isVideoDescriptionSelected() && isVideoDescriptionLiveSelected(),
            )
        }

        speakerDiarizationSwitch.setOnCheckedChangeListener { _, checked ->
            if (speakerDiarizationSwitch.isPressed) {
                preferences.setSpeakerDiarization(checked)
                translationService?.setSpeakerDiarization(checked)
            }
        }
        audioSourceSpinner.adapter = ArrayAdapter(
            this@MainActivity,
            android.R.layout.simple_spinner_item,
            listOf("Tệp âm thanh/video", "Microphone", "Ghi âm nội bộ (Android 10+)")
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        audioSourceSpinner.onItemSelectedListener = simpleSelection { position ->
            if (!spinnerReady) return@simpleSelection
            val mode = SourceMode.entries.getOrElse(position) { SourceMode.FILE }
            if (mode == SourceMode.INTERNAL && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                toast("Yêu cầu Android 10 trở lên")
                saveSourceMode(SourceMode.FILE)
                audioSourceSpinner.setSelection(SourceMode.FILE.ordinal)
                return@simpleSelection
            }
            saveSourceMode(mode)
            translationService?.setSourceMode(mode)
            translationService?.setSpeakerDiarization(preferences.loadSpeakerDiarization())
            updateModeUi(mode, translationService?.state?.value?.running == true)
        }
        audioSourceSpinner.post { spinnerReady = true }

        selectFileButton.setOnClickListener { launchFilePicker() }
        miniBrowserButton.setOnClickListener { startActivity(Intent(this@MainActivity, MiniBrowserActivity::class.java)) }
        startButton.setOnClickListener {
            if (isVideoDescriptionLiveSelected()) {
                if (LiveVideoDescriptionService.uiState.value.running) {
                    stopLiveDescription()
                } else {
                    startLiveDescription()
                }
                return@setOnClickListener
            }
            val service = translationService
            if (service?.state?.value?.running == true) {
                service.stopTranslation()
            } else {
                startMode(
                    if (isVideoDescriptionSelected()) SourceMode.FILE
                    else SourceMode.entries.getOrElse(audioSourceSpinner.selectedItemPosition) { SourceMode.FILE }
                )
            }
        }
        playPauseButton.setOnClickListener { translationService?.togglePause() }
        rewindButton.setOnClickListener { translationService?.seekBy(-10_000) }
        forwardButton.setOnClickListener { translationService?.seekBy(10_000) }

        fileSpeedSeekBar.max = FILE_SPEED_STEPS
        fileSpeedSeekBar.setOnSeekBarChangeListener(seekListener(onChange = { value ->
            val speed = (1f + value / 10f).coerceIn(
                FileAudioSource.MIN_PLAYBACK_SPEED,
                FileAudioSource.MAX_PLAYBACK_SPEED,
            )
            selectedFilePlaybackSpeed = speed
            saveFilePlaybackSpeed(speed)
            syncFileSpeedUi(speed)
            translationService?.setFilePlaybackSpeed(speed)
        }))
        syncFileSpeedUi(selectedFilePlaybackSpeed)

        progressSeekBar.setOnSeekBarChangeListener(seekListener(onStop = { value ->
            if (translationService?.state?.value?.running == true) translationService?.seekToPercent(value)
        }))
        originalVolumeSeekBar.setOnSeekBarChangeListener(seekListener(onChange = { value ->
            originalVolumeSeekBar.contentDescription = "Âm lượng gốc: $value%"
            translationService?.setVolumes(value, translatedVolumeSeekBar.progress)
        }))
        translatedVolumeSeekBar.setOnSeekBarChangeListener(seekListener(onChange = { value ->
            translatedVolumeSeekBar.contentDescription = "Âm lượng dịch: $value%"
            translationService?.setVolumes(originalVolumeSeekBar.progress, value)
        }))
        aiAudioStreamSpinner.adapter = ArrayAdapter(
            this@MainActivity,
            android.R.layout.simple_spinner_item,
            aiStreamLabels,
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        aiAudioStreamSpinner.onItemSelectedListener = simpleSelection { position ->
            if (!aiStreamSpinnerReady) return@simpleSelection
            val value = aiStreamValues.getOrElse(position) { "accessibility" }
            val before = preferences.load().aiAudioStreamType
            if (before == value) return@simpleSelection
            preferences.setAiAudioStreamType(value)
            logger.log(2, "Settings", "Đổi luồng phát giọng AI từ $before sang $value")
            if (translationService?.state?.value?.running == true) {
                startService(Intent(this@MainActivity, TranslationService::class.java).setAction(TranslationService.ACTION_APPLY_SETTINGS))
                toast("Đã đổi luồng phát giọng AI")
            }
        }
        aiVoiceSwitch.setOnCheckedChangeListener { _, checked ->
            translationService?.setAiVoice(checked) ?: preferences.setAiVoice(checked)
            applyUiMode()
        }
        autoDuckingSwitch.setOnCheckedChangeListener { _, checked -> translationService?.setAutoDucking(checked) ?: preferences.setAutoDucking(checked) }
        exportButton.setOnClickListener { exportTranscript() }
        subtitlePlaybackButton.setOnClickListener { openSubtitlePlayback() }
        translateToVietnameseButton.setOnClickListener {
            val service = translationService
            if (service == null) {
                toast("Dịch vụ chưa sẵn sàng")
                return@setOnClickListener
            }
            val state = service.state.value
            if (state.subtitleTranslationAvailable) {
                service.toggleSubtitleLanguage()
            } else {
                service.translateSubtitlesToVietnamese()
            }
        }
        settingsButton.setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        logButton.setOnClickListener { startActivity(Intent(this@MainActivity, LogViewerActivity::class.java)) }
        manageLanguagesButton.setOnClickListener { showMicLanguageManager() }
        nextLanguageButton.setOnClickListener {
            val code = translationService?.switchToNextMicLanguage() ?: return@setOnClickListener
            toast("Đã chuyển sang ${LanguageCatalog.displayName(code)}")
            restoreMicLanguageSpinner()
        }
        autoTwoWayButton.setOnClickListener {
            val loaded = preferences.load()
            if (loaded.micLanguages.size < 2) {
                toast("Cần ít nhất 2 ngôn ngữ để bật tự động")
                return@setOnClickListener
            }
            val next = !loaded.micAutoTwoWay
            if (next && AiConnectionModeStore(this@MainActivity).load() == AiConnectionModeStore.MODE_AI_STUDIO) {
                toast("Chế độ tự động 2 chiều hiện chỉ hỗ trợ khi dùng Gemini API Key")
                return@setOnClickListener
            }
            val applied = translationService?.setMicAutoTwoWay(next) ?: run {
                preferences.setMicAutoTwoWay(next)
                next
            }
            syncMicAutoTwoWayUi()
            toast(if (applied) "Đã bật tự động dịch 2 chiều" else "Đã tắt tự động dịch 2 chiều")
        }
        micLanguageSpinner.onItemSelectedListener = simpleSelection { position ->
            if (!micSpinnerReady) return@simpleSelection
            val settings = preferences.load()
            val languages = settings.micLanguages
            if (position !in languages.indices) return@simpleSelection
            val code = languages[position]
            preferences.setMicLanguages(languages, position)
            preferences.setTargetLanguage(code)
            logger.log(2, "Settings", "Chọn ngôn ngữ microphone code=$code index=$position")
            syncMicAutoTwoWayUi()
            if (translationService?.state?.value?.running == true) {
                startService(Intent(this@MainActivity, TranslationService::class.java).setAction(TranslationService.ACTION_APPLY_SETTINGS))
                toast("Đang áp dụng ${LanguageCatalog.displayName(code)}")
            }
        }
        restorePreferencesUi()
    }

    private fun observeService() {
        val service = translationService ?: return
        stateJob?.cancel()
        subtitleRenderEvents = 0L
        lastRenderedTranscriptChars = -1
        logger.log(2, "SubtitleUI", "Bắt đầu collect StateFlow lifecycle=${lifecycle.currentState} running=${service.state.value.running} transcriptChars=${service.state.value.transcript.length}")
        stateJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                logger.log(2, "SubtitleUI", "Collector ACTIVE lifecycle=${lifecycle.currentState}")
                service.state.collect(::render)
            }
        }
    }

    private fun observeLiveSession() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                LiveVideoDescriptionService.uiState.collect { state ->
                    if (isVideoDescriptionLiveSelected()) renderLiveState(state)
                    val error = state.lastError?.takeIf(String::isNotBlank)
                    if (error != null && error != lastLiveError) {
                        lastLiveError = error
                        notifyModeError("Lỗi mô tả thời gian thực", error, showDialog = isVideoDescriptionLiveSelected())
                    } else if (error == null) {
                        lastLiveError = null
                    }
                }
            }
        }
    }

    private fun render(state: SessionUiState) = with(binding) {
        if (isVideoDescriptionLiveSelected()) {
            renderLiveState(LiveVideoDescriptionService.uiState.value)
            return@with
        }
        val sessionError = state.lastError?.takeIf(String::isNotBlank)
        statusText.text = buildString {
            append("Trạng thái: ").append(state.status)
            if (sessionError != null && sessionError != state.status) {
                append("\nLỗi: ").append(sessionError)
            }
            if (state.health.isNotBlank()) append('\n').append(state.health)
        }
        statusText.contentDescription = statusText.text
        if (sessionError != null && sessionError != lastSessionError) {
            lastSessionError = sessionError
            val title = when {
                isVideoDescriptionSelected() && isVideoDescriptionSummarySelected() -> "Lỗi mô tả tổng hợp"
                isVideoDescriptionSelected() -> "Lỗi mô tả theo thời gian"
                isTranscribeSelected() -> "Lỗi chép lời"
                else -> "Lỗi dịch thuật"
            }
            notifyModeError(title, sessionError, showDialog = true)
        } else if (sessionError == null) {
            lastSessionError = null
        }

        val transcriptChars = state.transcript.length
        subtitleRenderEvents++
        if (transcriptChars != lastRenderedTranscriptChars) {
            logger.log(
                if (isVideoDescriptionSelected() && state.running) 3 else 2,
                "SubtitleUI",
                "render event=$subtitleRenderEvents transcriptChars=$transcriptChars previousChars=$lastRenderedTranscriptChars running=${state.running} paused=${state.paused} setup=${state.setupComplete} lifecycle=${lifecycle.currentState}",
            )
            lastRenderedTranscriptChars = transcriptChars
        }
        val emptyTranscript = when {
            isVideoDescriptionSelected() && isVideoDescriptionSummarySelected() -> "Chưa có mô tả tổng hợp"
            isVideoDescriptionSelected() -> "Chưa có mô tả theo thời gian"
            isTranscribeSelected() -> "Chưa có nội dung chép lời"
            else -> "Chưa có nội dung dịch"
        }
        subtitleText.text = when {
            state.transcript.isNotBlank() -> state.transcript
            sessionError != null -> "Không thể tiếp tục:\n$sessionError"
            else -> emptyTranscript
        }
        subtitleScroll.contentDescription = when {
            isVideoDescriptionSelected() && isVideoDescriptionSummarySelected() && state.running ->
                "Nội dung mô tả tổng hợp, đang cập nhật"
            isVideoDescriptionSelected() && isVideoDescriptionSummarySelected() ->
                "Nội dung mô tả tổng hợp"
            isVideoDescriptionSelected() && state.running ->
                "Nội dung mô tả theo thời gian, đang cập nhật"
            isVideoDescriptionSelected() ->
                "Nội dung mô tả theo thời gian"
            isTranscribeSelected() -> "Nội dung chép lời"
            else -> "Nội dung dịch"
        }
        val expectedChars = if (transcriptChars == 0) emptyTranscript.length else transcriptChars
        val actualChars = subtitleText.text.length
        if (actualChars != expectedChars) {
            logger.log(1, "SubtitleUI", "TextView mismatch stateChars=$transcriptChars expectedChars=$expectedChars actualChars=$actualChars")
        }
        if (transcriptChars > 0) {
            logger.log(
                3,
                "SubtitleUI",
                "TextView committed stateChars=$transcriptChars viewChars=$actualChars shown=${subtitleText.isShown} visibility=${subtitleText.visibility} alpha=${subtitleText.alpha} width=${subtitleText.width} height=${subtitleText.height}",
            )
        }
        if (!(isVideoDescriptionSelected() && state.running)) {
            subtitleScroll.post { subtitleScroll.fullScroll(View.FOCUS_DOWN) }
        }
        if (!progressSeekBar.isPressed) progressSeekBar.progress = state.progressPercent
        progressSeekBar.contentDescription = when {
            isVideoDescriptionSelected() -> "Tiến trình mô tả video: ${state.progressPercent}%"
            isTranscribeSelected() -> "Tiến trình xử lý: ${state.progressPercent}%"
            else -> "Tiến trình phát: ${state.progressPercent}%"
        }
        if (!isTranscribeSelected() && !isVideoDescriptionSelected()) aiVoiceSwitch.isChecked = state.aiVoice
        if (audioSourceSpinner.selectedItemPosition != state.sourceMode.ordinal) {
            spinnerReady = false
            audioSourceSpinner.setSelection(state.sourceMode.ordinal)
            audioSourceSpinner.post { spinnerReady = true }
        }
        state.selectedFileName?.let { selectFileButton.text = it }
        setStartButtonLabel(when {
            state.running && isVideoDescriptionSelected() && isVideoDescriptionSummarySelected() ->
                "Dừng mô tả tổng hợp"
            state.running && isVideoDescriptionSelected() ->
                "Dừng mô tả theo thời gian"
            state.running && isTranscribeSelected() -> "Dừng chép lời"
            state.running -> "Dừng dịch"
            isVideoDescriptionSelected() && isVideoDescriptionSummarySelected() ->
                "Bắt đầu mô tả tổng hợp"
            isVideoDescriptionSelected() ->
                "Bắt đầu mô tả theo thời gian"
            isTranscribeSelected() -> "Bắt đầu chép lời"
            state.sourceMode == SourceMode.MICROPHONE -> "Bắt đầu thu âm"
            state.sourceMode == SourceMode.INTERNAL -> "Bắt đầu thu nội bộ"
            else -> "Bắt đầu"
        })
        playPauseButton.text = if (state.paused) "Phát" else "Tạm dừng"
        playPauseButton.isEnabled = state.running && state.setupComplete
        updateModeUi(state.sourceMode, state.running)
        updateSubtitleActionUi(state)
    }

    private fun setStartButtonLabel(label: String) {
        binding.startButton.text = label
        binding.startButton.contentDescription = label
    }

    private fun notifyModeError(title: String, error: String, showDialog: Boolean) {
        toast(error)
        binding.statusText.announceForAccessibility(error)
        if (showDialog && !isFinishing && !isDestroyed) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(error)
                .setPositiveButton("Đã hiểu", null)
                .show()
        }
    }

    private fun renderLiveState(state: LiveVideoDescriptionService.UiState) = with(binding) {
        setStartButtonLabel(if (state.running) "Dừng" else "Bắt đầu")
        val error = state.lastError?.takeIf(String::isNotBlank)
        statusText.text = buildString {
            append("Trạng thái: ").append(state.status.ifBlank { if (state.running) "Đang chạy" else "Sẵn sàng" })
            if (error != null && error != state.status) {
                append("\nLỗi: ").append(error)
            }
        }
        statusText.contentDescription = statusText.text
        subtitleText.text = when {
            state.transcript.isNotBlank() -> state.transcript
            error != null -> "Không thể chạy mô tả thời gian thực:\n$error"
            else -> "Chưa có nội dung mô tả"
        }
        subtitleScroll.contentDescription = "Nội dung mô tả thời gian thực"
        if (state.transcript.isNotBlank()) {
            subtitleScroll.post { subtitleScroll.fullScroll(View.FOCUS_DOWN) }
        }
        updateModeUi(SourceMode.FILE, state.running)
    }

    private fun updateSubtitleActionUi(state: SessionUiState) = with(binding) {
        if (isVideoDescriptionLiveSelected()) {
            subtitleActionLayout.isVisible = false
            translateToVietnameseButton.isVisible = false
            subtitlePlaybackButton.isVisible = true
            subtitlePlaybackButton.isEnabled = true
            subtitlePlaybackButton.text = "Xem video với phụ đề"
            return@with
        }
        subtitleActionLayout.isVisible = true
        val transcribe = isTranscribeSelected()
        val videoDescription = isVideoDescriptionSelected()
        val videoSummary = videoDescription && isVideoDescriptionSummarySelected()
        val hasContent = state.transcript.isNotBlank()
        subtitlePlaybackButton.isVisible = transcribe || (videoDescription && !videoSummary)
        subtitlePlaybackButton.isEnabled = !state.running && (hasContent || !videoDescription)
        translateToVietnameseButton.isVisible =
            transcribe && !state.running && (hasContent || state.subtitleTranslationInProgress)
        translateToVietnameseButton.isEnabled =
            transcribe && !state.running && hasContent && !state.subtitleTranslationInProgress
        translateToVietnameseButton.text = when {
            state.subtitleTranslationInProgress -> "Đang dịch..."
            state.subtitleTranslationAvailable && state.subtitleShowingVietnamese -> "Xem bản gốc"
            state.subtitleTranslationAvailable -> "Xem bản dịch"
            else -> "Dịch sang tiếng Việt"
        }
        translateToVietnameseButton.contentDescription = translateToVietnameseButton.text

        val format = if (videoSummary) "txt" else preferences.load().exportFormat
        val baseExport = if (format == "txt") "Xuất văn bản (.txt)" else "Xuất phụ đề (.srt)"
        exportButton.text = when {
            videoSummary -> "Xuất mô tả tổng hợp (.txt)"
            videoDescription -> if (format == "txt") "Xuất mô tả (.txt)" else "Xuất mô tả (.srt)"
            transcribe && state.subtitleTranslationAvailable && state.subtitleShowingVietnamese ->
                "$baseExport - Tiếng Việt"
            transcribe && state.subtitleTranslationAvailable ->
                "$baseExport - Bản gốc"
            else -> baseExport
        }
        exportButton.contentDescription = exportButton.text
    }

    private fun startLiveDescription() {
        val connectionMode = AiConnectionModeStore(this).load()
        if (connectionMode == AiConnectionModeStore.MODE_API_KEY) {
            val keyState = ApiKeyStore(this).load()
            if (keyState.keys.isEmpty()) {
                toast("Chưa có Gemini API Key")
                return
            }
        }
        val useCamera = preferences.loadLiveCameraEnabled()
        logger.log(2, "UI", "Bắt đầu mô tả thời gian thực connectionMode=$connectionMode useCamera=$useCamera")
        if (useCamera) {
            val hasCamera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            if (hasCamera) {
                val serviceIntent = Intent(this, LiveVideoDescriptionService::class.java).apply {
                    action = LiveVideoDescriptionService.ACTION_START
                    putExtra(LiveVideoDescriptionService.EXTRA_USE_CAMERA, true)
                }
                ContextCompat.startForegroundService(this, serviceIntent)
            } else {
                liveCameraPermission.launch(Manifest.permission.CAMERA)
            }
            return
        }
        val manager = getSystemService(MediaProjectionManager::class.java)
        liveProjectionPermission.launch(manager.createScreenCaptureIntent())
    }

    private fun stopLiveDescription() {
        startService(
            Intent(this, LiveVideoDescriptionService::class.java)
                .setAction(LiveVideoDescriptionService.ACTION_STOP),
        )
    }

    private fun startMode(mode: SourceMode) {
        saveSourceMode(mode)
        logger.log(2, "UI", "Yêu cầu bắt đầu source=$mode serviceBound=${translationService != null}")
        if (
            Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            preferences.load().saveAudioEnabled &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            legacyStoragePendingMode = mode
            legacyStoragePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        val service = translationService
        if (service == null) {
            pendingStartMode = mode
            ensureServiceStarted()
            return
        }
        if (mode == SourceMode.FILE) {
            restorePersistedSelectedFile("before-start", applyToService = true)
        }
        service.setSourceMode(mode)
        service.setProcessingMode(preferences.loadProcessingMode())
        syncLegacyVideoDescriptionMode(service)
        service.setSpeakerDiarization(preferences.loadSpeakerDiarization())
        if (mode == SourceMode.FILE && !isTranscribeSelected() && !isVideoDescriptionSelected()) {
            service.setFilePlaybackSpeed(selectedFilePlaybackSpeed)
        }
        startService(Intent(this, TranslationService::class.java))
        when (mode) {
            SourceMode.FILE -> service.startTranslation(mode)
            SourceMode.MICROPHONE -> {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    service.startTranslation(mode)
                } else {
                    permissionPendingMode = mode
                    recordPermission.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            SourceMode.INTERNAL -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    toast("Thu âm nội bộ yêu cầu Android 10 trở lên")
                    saveSourceMode(SourceMode.FILE)
                    return
                }
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    permissionPendingMode = mode
                    recordPermission.launch(Manifest.permission.RECORD_AUDIO)
                    return
                }
                val manager = getSystemService(MediaProjectionManager::class.java)
                projectionPermission.launch(manager.createScreenCaptureIntent())
            }
        }
    }

    private fun updateModeUi(mode: SourceMode, running: Boolean) = with(binding) {
        val transcribe = isTranscribeSelected()
        val videoDescription = isVideoDescriptionSelected()
        val videoSummary = videoDescription && isVideoDescriptionSummarySelected()
        val videoLive = videoDescription && isVideoDescriptionLiveSelected()
        val effectiveRunning = if (videoLive) LiveVideoDescriptionService.uiState.value.running else running
        val fileMode = mode == SourceMode.FILE
        val micMode = mode == SourceMode.MICROPHONE

        processingModeSpinner.isEnabled = !effectiveRunning
        videoDescriptionModeLayout.isVisible = videoDescription
        videoDescriptionModeSpinner.isEnabled = !effectiveRunning
        val showVoiceContext = videoLive || (!transcribe && !videoDescription)
        voiceContextButton.isVisible = showVoiceContext
        voiceContextButton.isEnabled = !effectiveRunning

        if (videoLive) {
            audioSourceLayout.isVisible = false
            speakerDiarizationSwitch.isVisible = false
            selectFileButton.isVisible = false
            miniBrowserButton.isVisible = false
            fileControls.isVisible = false
            fileSpeedLayout.isVisible = false
            progressSeekBar.isVisible = false
            originalVolumeSeekBar.isVisible = false
            translatedVolumeLabel.isVisible = false
            translatedVolumeSeekBar.isVisible = false
            aiVoiceSwitch.isVisible = false
            aiAudioStreamLayout.isVisible = false
            autoDuckingSwitch.isVisible = false
            micLanguageLayout.isVisible = false
            nextLanguageButton.isVisible = false
            autoTwoWayButton.isVisible = false
            statusText.isVisible = false
            subtitleScroll.isVisible = true
            subtitleActionLayout.isVisible = false
            subtitlePlaybackButton.isVisible = true
            subtitlePlaybackButton.isEnabled = true
            subtitlePlaybackButton.text = "Xem video với phụ đề"
            setStartButtonLabel(if (effectiveRunning) "Dừng" else "Bắt đầu")
            return@with
        }

        statusText.isVisible = true
        subtitleActionLayout.isVisible = true
        if (videoDescription) {
            audioSourceLayout.isVisible = false
            speakerDiarizationSwitch.isVisible = false
            selectFileButton.isVisible = true
            selectFileButton.isEnabled = !running
            if (translationService?.state?.value?.selectedFileName.isNullOrBlank()) {
                selectFileButton.text = "Chọn tệp âm thanh hoặc video"
            }
            miniBrowserButton.isVisible = false
            fileControls.isVisible = false
            fileSpeedLayout.isVisible = false
            progressSeekBar.isVisible = true
            progressSeekBar.isEnabled = false
            originalVolumeSeekBar.isVisible = false
            translatedVolumeLabel.isVisible = false
            translatedVolumeSeekBar.isVisible = false
            aiVoiceSwitch.isVisible = false
            aiAudioStreamLayout.isVisible = false
            autoDuckingSwitch.isVisible = false
            micLanguageLayout.isVisible = false
            nextLanguageButton.isVisible = false
            autoTwoWayButton.isVisible = false
            if (!running) {
                setStartButtonLabel(
                    if (videoSummary) "Bắt đầu mô tả tổng hợp" else "Bắt đầu mô tả theo thời gian"
                )
            }
            applyUiMode()
            return@with
        }

        audioSourceLayout.isVisible = true
        speakerDiarizationSwitch.isVisible = transcribe && fileMode
        speakerDiarizationSwitch.isEnabled = !running
        selectFileButton.isVisible = fileMode
        selectFileButton.isEnabled = !running
        miniBrowserButton.isVisible = !transcribe || mode == SourceMode.INTERNAL
        fileControls.isVisible = fileMode && !transcribe
        fileSpeedLayout.isVisible = fileMode && !transcribe
        progressSeekBar.isVisible = fileMode
        progressSeekBar.isEnabled = !transcribe
        originalVolumeSeekBar.isVisible = !transcribe && mode != SourceMode.MICROPHONE
        translatedVolumeLabel.isVisible = !transcribe
        translatedVolumeSeekBar.isVisible = !transcribe
        aiVoiceSwitch.isVisible = !transcribe
        aiAudioStreamLayout.isVisible = !transcribe
        autoDuckingSwitch.isVisible = !transcribe
        micLanguageLayout.isVisible = micMode && !transcribe
        syncMicAutoTwoWayUi()
        if (!running) {
            setStartButtonLabel(if (transcribe) {
                "Bắt đầu chép lời"
            } else {
                when (mode) {
                    SourceMode.FILE -> "Bắt đầu"
                    SourceMode.MICROPHONE -> "Bắt đầu thu âm"
                    SourceMode.INTERNAL -> "Bắt đầu thu nội bộ"
                }
            })
        }
        applyUiMode()
    }

    private fun restorePreferencesUi() = with(binding) {
        val settings = preferences.load()
        val restoredMode = if (isVideoDescriptionSelected()) SourceMode.FILE else loadSourceMode()
        if (isVideoDescriptionSelected()) saveSourceMode(SourceMode.FILE)
        selectedFilePlaybackSpeed = loadFilePlaybackSpeed()
        spinnerReady = false
        audioSourceSpinner.setSelection(restoredMode.ordinal)
        audioSourceSpinner.post { spinnerReady = true }
        translationService?.setSourceMode(restoredMode)
        translationService?.setProcessingMode(preferences.loadProcessingMode())
        translationService?.let(::syncLegacyVideoDescriptionMode)
        translationService?.setSpeakerDiarization(preferences.loadSpeakerDiarization())
        translationService?.setFilePlaybackSpeed(selectedFilePlaybackSpeed)
        originalVolumeSeekBar.progress = settings.originalVolume
        translatedVolumeSeekBar.progress = settings.translatedVolume
        aiVoiceSwitch.isChecked = settings.aiVoice
        aiStreamSpinnerReady = false
        aiAudioStreamSpinner.setSelection(aiStreamValues.indexOf(settings.aiAudioStreamType).coerceAtLeast(0))
        aiAudioStreamSpinner.post { aiStreamSpinnerReady = true }
        autoDuckingSwitch.isChecked = settings.autoDucking
        speakerDiarizationSwitch.isChecked = preferences.loadSpeakerDiarization()
        exportButton.text = if (settings.exportFormat == "txt") "Xuất văn bản (.txt)" else "Xuất phụ đề (.srt)"
        settingsButton.text = if (settings.uiMode == "simple") "Cài đặt" else "Cài đặt nâng cao"
        syncFileSpeedUi(selectedFilePlaybackSpeed)
        restoreMicLanguageSpinner()
        restoreProcessingModeUi()
        updateModeUi(restoredMode, if (isVideoDescriptionLiveSelected()) LiveVideoDescriptionService.uiState.value.running else translationService?.state?.value?.running == true)
        if (isVideoDescriptionLiveSelected()) renderLiveState(LiveVideoDescriptionService.uiState.value)
        applyUiMode()
    }

    private fun syncFileSpeedUi(speed: Float) = with(binding) {
        val safe = speed.coerceIn(FileAudioSource.MIN_PLAYBACK_SPEED, FileAudioSource.MAX_PLAYBACK_SPEED)
        val progress = ((safe - 1f) * 10f).roundToInt().coerceIn(0, FILE_SPEED_STEPS)
        if (fileSpeedSeekBar.progress != progress) fileSpeedSeekBar.progress = progress
        val display = String.format(Locale.US, "%.1f", safe)
        fileSpeedLabel.text = "Tốc độ phát tệp: ${display}×"
        fileSpeedSeekBar.contentDescription = "Tốc độ phát tệp: $display lần"
    }

    private fun restoreMicLanguageSpinner() {
        val settings = preferences.load()
        val labels = settings.micLanguages.map(LanguageCatalog::displayName)
        binding.micLanguageSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        micSpinnerReady = false
        binding.micLanguageSpinner.setSelection(settings.micLanguageIndex.coerceIn(0, labels.lastIndex.coerceAtLeast(0)))
        binding.micLanguageSpinner.post { micSpinnerReady = true }
        syncMicAutoTwoWayUi()
    }

    private fun syncMicAutoTwoWayUi() = with(binding) {
        val settings = preferences.load()
        val hasMulti = settings.micLanguages.size > 1 && micLanguageLayout.isVisible
        autoTwoWayButton.isVisible = hasMulti
        if (!hasMulti) {
            nextLanguageButton.isVisible = false
            return@with
        }
        val pair = settings.activeMicTwoWayPair()
        val autoLabel = if (pair != null) {
            "Tự động dịch 2 chiều: Bật (${LanguageCatalog.displayName(pair.first)} ↔ ${LanguageCatalog.displayName(pair.second)})"
        } else {
            "Tự động dịch 2 chiều: Tắt"
        }
        if (autoTwoWayButton.text?.toString() != autoLabel) {
            autoTwoWayButton.text = autoLabel
        }
        val showNext = !settings.micAutoTwoWay || settings.micLanguages.size > 2
        nextLanguageButton.isVisible = showNext
        if (showNext) {
            val nextLabel = if (settings.micAutoTwoWay) "Đổi cặp ngôn ngữ" else "Chuyển ngôn ngữ"
            if (nextLanguageButton.text?.toString() != nextLabel) {
                nextLanguageButton.text = nextLabel
            }
        }
    }

    private fun applyUiMode() = with(binding) {
        val simple = preferences.load().uiMode == "simple"
        val transcribe = isTranscribeSelected()
        val videoDescription = isVideoDescriptionSelected()
        val videoLive = videoDescription && isVideoDescriptionLiveSelected()
        val fileMode = audioSourceSpinner.selectedItemPosition == SourceMode.FILE.ordinal
        logButton.isVisible = !simple
        if (videoDescription) {
            autoDuckingSwitch.isVisible = false
            aiAudioStreamLayout.isVisible = false
            fileSpeedLayout.isVisible = false
            rewindButton.isVisible = false
            forwardButton.isVisible = false
            originalVolumeSeekBar.isVisible = false
            translatedVolumeLabel.isVisible = false
            translatedVolumeSeekBar.isVisible = false
            aiVoiceSwitch.isVisible = false
            progressSeekBar.isVisible = !videoLive
            progressSeekBar.isEnabled = false
            return@with
        }
        if (transcribe) {
            autoDuckingSwitch.isVisible = false
            aiAudioStreamLayout.isVisible = false
            fileSpeedLayout.isVisible = false
            rewindButton.isVisible = false
            forwardButton.isVisible = false
            originalVolumeSeekBar.isVisible = false
            translatedVolumeLabel.isVisible = false
            translatedVolumeSeekBar.isVisible = false
            aiVoiceSwitch.isVisible = false
            progressSeekBar.isVisible = fileMode
        } else {
            autoDuckingSwitch.isVisible = !simple
            aiAudioStreamLayout.isVisible = !simple && aiVoiceSwitch.isChecked
            fileSpeedLayout.isVisible = fileMode
            if (simple && fileMode) {
                rewindButton.isVisible = false
                forwardButton.isVisible = false
                progressSeekBar.isVisible = false
                originalVolumeSeekBar.isVisible = false
            } else if (fileMode) {
                rewindButton.isVisible = true
                forwardButton.isVisible = true
                progressSeekBar.isVisible = true
                originalVolumeSeekBar.isVisible = true
            }
        }
    }

    private fun openSubtitlePlayback() {
        if (isVideoDescriptionLiveSelected()) {
            resumeHistoryAfterPlaybackId = null
            subtitlePlaybackLauncher.launch(
                Intent(this, SubtitlePlaybackActivity::class.java).apply {
                    putExtra(SubtitlePlaybackActivity.EXTRA_QUEUE_SUBTITLE_TTS, false)
                },
            )
            return
        }

        val service = translationService
        val state = service?.state?.value
        resumeHistoryAfterPlaybackId = service?.currentHistorySessionId()
        val mediaUri = if (state?.sourceMode == SourceMode.FILE) service.selectedMediaUri() else null
        val mediaName = if (mediaUri != null) service?.selectedMediaName() else null
        val subtitleSrt = service?.subtitleText("srt").orEmpty()
        val vietnamese = state?.subtitleTranslationAvailable == true &&
            state.subtitleShowingVietnamese
        val subtitleName = when {
            subtitleSrt.isBlank() -> null
            isVideoDescriptionSelected() -> "Mô tả video theo thời gian - phiên hiện tại"
            vietnamese -> "Phụ đề tiếng Việt - phiên hiện tại"
            else -> "Phụ đề bản gốc - phiên hiện tại"
        }

        logger.log(
            2,
            "SubtitlePlayback",
            "Mở màn hình từ MainActivity seedMedia=${mediaUri != null} mediaName=${mediaName ?: "none"} seedSubtitle=${subtitleSrt.isNotBlank()} subtitleChars=${subtitleSrt.length} version=${if (vietnamese) "vi" else "original"} running=${state?.running == true}",
        )

        val intent = Intent(this, SubtitlePlaybackActivity::class.java).apply {
            putExtra(
                SubtitlePlaybackActivity.EXTRA_QUEUE_SUBTITLE_TTS,
                isVideoDescriptionSelected() && !isVideoDescriptionSummarySelected(),
            )
            mediaUri?.let {
                putExtra(SubtitlePlaybackActivity.EXTRA_MEDIA_URI, it.toString())
                putExtra(SubtitlePlaybackActivity.EXTRA_MEDIA_NAME, mediaName ?: "Media từ phiên hiện tại")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (subtitleSrt.isNotBlank()) {
                putExtra(SubtitlePlaybackActivity.EXTRA_SUBTITLE_SRT, subtitleSrt)
                putExtra(
                    SubtitlePlaybackActivity.EXTRA_SUBTITLE_NAME,
                    subtitleName ?: "Phụ đề từ phiên hiện tại",
                )
            }
        }
        subtitlePlaybackLauncher.launch(intent)
    }

    private fun exportTranscript() {
        val videoSummary = isVideoDescriptionSelected() && isVideoDescriptionSummarySelected()
        val format = if (videoSummary) "txt" else preferences.load().exportFormat
        val service = translationService
        val text = service?.subtitleText(format).orEmpty()
        if (text.isBlank()) { toast("Chưa có nội dung để xuất"); return }
        val state = service?.state?.value
        val vietnamese = state?.subtitleTranslationAvailable == true &&
            state.subtitleShowingVietnamese
        pendingExportText = text
        val extension = if (format == "txt") "txt" else "srt"
        val prefix = when {
            isVideoDescriptionSelected() && videoSummary -> "gemini_video_description_summary"
            isVideoDescriptionSelected() -> "gemini_video_description_timeline"
            isTranscribeSelected() && vietnamese -> "gemini_transcribe_vi"
            isTranscribeSelected() -> "gemini_transcribe_original"
            else -> "gemini_translate"
        }
        logger.log(
            2,
            "Export",
            "Chuẩn bị xuất format=$format mode=${preferences.loadProcessingMode()} videoMode=${preferences.loadVideoDescriptionMode()} version=${if (vietnamese) "vi" else "original"} chars=${text.length} prefix=$prefix",
        )
        exportDocument.launch("${prefix}_${System.currentTimeMillis()}.$extension")
    }

    private fun showMicLanguageManager() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 16, 24, 16) }
        val listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val addSpinner = android.widget.Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, LanguageCatalog.labels).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        }
        root.addView(listContainer)
        root.addView(addSpinner)
        root.addView(Button(this).apply {
            text = "Thêm ngôn ngữ đã chọn"
            setOnClickListener {
                val code = LanguageCatalog.codes[addSpinner.selectedItemPosition]
                val loaded = preferences.load()
                preferences.setMicLanguages((loaded.micLanguages + code).distinct(), loaded.micLanguageIndex)
                rebuildLanguageRows(listContainer)
            }
        })
        val custom = EditText(this).apply { hint = "Mã BCP-47, ví dụ: fr-CA"; isSingleLine = true }
        root.addView(custom)
        root.addView(Button(this).apply {
            text = "Thêm mã tùy chỉnh"
            setOnClickListener {
                val code = LanguageCatalog.normalize(custom.text.toString())
                if (code == null) toast("Mã ngôn ngữ không hợp lệ") else {
                    val loaded = preferences.load()
                    preferences.setMicLanguages((loaded.micLanguages + code).distinct(), loaded.micLanguageIndex)
                    custom.text.clear(); rebuildLanguageRows(listContainer)
                }
            }
        })
        rebuildLanguageRows(listContainer)
        AlertDialog.Builder(this).setTitle("Ngôn ngữ Microphone").setView(root)
            .setPositiveButton("Đóng") { _, _ -> restoreMicLanguageSpinner() }.show()
    }

    private fun rebuildLanguageRows(container: LinearLayout) {
        container.removeAllViews()
        val loaded = preferences.load()
        loaded.micLanguages.forEach { code ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(this).apply {
                text = LanguageCatalog.displayName(code)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(Button(this).apply {
                text = "Xóa"
                isEnabled = loaded.micLanguages.size > 1
                setOnClickListener {
                    val newList = preferences.load().micLanguages.filterNot { it == code }.ifEmpty { listOf("vi") }
                    preferences.setMicLanguages(newList, 0)
                    rebuildLanguageRows(container)
                }
            })
            container.addView(row)
        }
    }

    private fun isTranscribeSelected(): Boolean =
        preferences.loadProcessingMode() == AppPreferences.PROCESSING_MODE_TRANSCRIBE

    private fun isVideoDescriptionSelected(): Boolean =
        preferences.loadProcessingMode() == AppPreferences.PROCESSING_MODE_VIDEO_DESCRIPTION

    private fun isVideoDescriptionSummarySelected(): Boolean =
        preferences.loadVideoDescriptionMode() == AppPreferences.VIDEO_DESCRIPTION_SUMMARY

    private fun isVideoDescriptionLiveSelected(): Boolean =
        isVideoDescriptionSelected() &&
            preferences.loadVideoDescriptionMode() == AppPreferences.VIDEO_DESCRIPTION_LIVE

    private fun isAnySessionRunning(): Boolean =
        translationService?.state?.value?.running == true || LiveVideoDescriptionService.uiState.value.running

    private fun syncLegacyVideoDescriptionMode(service: TranslationService) {
        when (val mode = preferences.loadVideoDescriptionMode()) {
            AppPreferences.VIDEO_DESCRIPTION_TIMELINE,
            AppPreferences.VIDEO_DESCRIPTION_SUMMARY -> service.setVideoDescriptionMode(mode)
            AppPreferences.VIDEO_DESCRIPTION_LIVE -> Unit
        }
    }

    private fun restoreProcessingModeUi() = with(binding) {
        val transcribe = isTranscribeSelected()
        val videoDescription = isVideoDescriptionSelected()

        val processingIndex = processingModeValues
            .indexOf(preferences.loadProcessingMode())
            .coerceAtLeast(0)
        processingModeSpinnerReady = false
        if (processingModeSpinner.selectedItemPosition != processingIndex) {
            processingModeSpinner.setSelection(processingIndex)
        }
        processingModeSpinner.post { processingModeSpinnerReady = true }

        val videoModeIndex = videoDescriptionModeValues
            .indexOf(preferences.loadVideoDescriptionMode())
            .coerceAtLeast(0)
        videoDescriptionModeSpinnerReady = false
        if (videoDescriptionModeSpinner.selectedItemPosition != videoModeIndex) {
            videoDescriptionModeSpinner.setSelection(videoModeIndex)
        }
        videoDescriptionModeSpinner.post { videoDescriptionModeSpinnerReady = true }
        videoDescriptionModeLayout.isVisible = videoDescription

        speakerDiarizationSwitch.isChecked = preferences.loadSpeakerDiarization()
        val mode = if (videoDescription) {
            SourceMode.FILE
        } else {
            SourceMode.entries.getOrElse(audioSourceSpinner.selectedItemPosition) { SourceMode.FILE }
        }
        speakerDiarizationSwitch.isVisible = transcribe && mode == SourceMode.FILE
    }

    private fun loadSourceMode(): SourceMode {
        val saved = uiPrefs.getString(KEY_SOURCE_MODE, SourceMode.FILE.name).orEmpty()
        val mode = runCatching { SourceMode.valueOf(saved) }.getOrDefault(SourceMode.FILE)
        return if (mode == SourceMode.INTERNAL && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) SourceMode.FILE else mode
    }

    private fun saveSourceMode(mode: SourceMode) {
        val safe = if (mode == SourceMode.INTERNAL && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) SourceMode.FILE else mode
        uiPrefs.edit().putString(KEY_SOURCE_MODE, safe.name).apply()
    }

    private fun loadFilePlaybackSpeed(): Float = uiPrefs
        .getFloat(KEY_FILE_PLAYBACK_SPEED, 1f)
        .coerceIn(FileAudioSource.MIN_PLAYBACK_SPEED, FileAudioSource.MAX_PLAYBACK_SPEED)

    private fun saveFilePlaybackSpeed(speed: Float) {
        uiPrefs.edit()
            .putFloat(
                KEY_FILE_PLAYBACK_SPEED,
                speed.coerceIn(FileAudioSource.MIN_PLAYBACK_SPEED, FileAudioSource.MAX_PLAYBACK_SPEED),
            )
            .apply()
    }

    private fun ensureServiceStarted() {
        startService(Intent(this, TranslationService::class.java))
    }

    private fun launchFilePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*"))
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        filePicker.launch(
            Intent.createChooser(intent, "Chọn tệp âm thanh hoặc video")
        )
    }

    private fun displayName(uri: Uri): String? = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }

    private fun rememberSelectedFile(uri: Uri, name: String?) {
        pendingSelectedUri = uri
        pendingSelectedFileName = name
        uiPrefs.edit()
            .putString(KEY_SELECTED_FILE_URI, uri.toString())
            .putString(KEY_SELECTED_FILE_NAME, name)
            .apply()
        translationService?.setSelectedFile(uri, name)
        binding.selectFileButton.text = name ?: displayName(uri) ?: "Tệp đã chọn"
        logger.log(
            2,
            "UI",
            "R33_SELECTED_FILE_PERSISTED name=${name ?: uri.lastPathSegment ?: "unknown"} uriScheme=${uri.scheme}",
        )
    }

    private fun restorePersistedSelectedFile(reason: String, applyToService: Boolean): Boolean {
        val raw = uiPrefs.getString(KEY_SELECTED_FILE_URI, null)?.takeIf(String::isNotBlank)
            ?: return false
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return false
        val storedName = uiPrefs.getString(KEY_SELECTED_FILE_NAME, null)?.takeIf(String::isNotBlank)
        val hasPersistedReadGrant = contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }
        val readable = hasPersistedReadGrant || runCatching {
            contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
        if (!readable) {
            uiPrefs.edit()
                .remove(KEY_SELECTED_FILE_URI)
                .remove(KEY_SELECTED_FILE_NAME)
                .apply()
            pendingSelectedUri = null
            pendingSelectedFileName = null
            logger.log(
                1,
                "UI",
                "R33_SELECTED_FILE_RESTORE_FAILED reason=$reason uriScheme=${uri.scheme} persistedGrant=$hasPersistedReadGrant",
            )
            return false
        }
        val name = storedName ?: displayName(uri)
        pendingSelectedUri = uri
        pendingSelectedFileName = name
        if (applyToService) translationService?.setSelectedFile(uri, name)
        if (::binding.isInitialized) {
            binding.selectFileButton.text = name ?: "Tệp đã chọn"
        }
        logger.log(
            2,
            "UI",
            "R33_SELECTED_FILE_RESTORED reason=$reason applyToService=$applyToService name=${name ?: uri.lastPathSegment ?: "unknown"} uriScheme=${uri.scheme} persistedGrant=$hasPersistedReadGrant",
        )
        return true
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun simpleSelection(onSelected: (Int) -> Unit) = object : android.widget.AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) = onSelected(position)
        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
    }

    private fun seekListener(
        onChange: (Int) -> Unit = {},
        onStop: (Int) -> Unit = {},
    ) = object : android.widget.SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }
        override fun onStartTrackingTouch(seekBar: android.widget.SeekBar?) = Unit
        override fun onStopTrackingTouch(seekBar: android.widget.SeekBar?) {
            onStop(seekBar?.progress ?: 0)
        }
    }

    companion object {
        private const val FILE_SPEED_STEPS = 20
        private const val KEY_SOURCE_MODE = "lastSourceMode"
        private const val STATE_PLAYBACK_RETURN_SESSION_ID = "state.playbackReturnSessionId"
        private const val KEY_FILE_PLAYBACK_SPEED = "filePlaybackSpeed"
        private const val KEY_SELECTED_FILE_URI = "selectedFileUri"
        private const val KEY_SELECTED_FILE_NAME = "selectedFileName"
    }
}
