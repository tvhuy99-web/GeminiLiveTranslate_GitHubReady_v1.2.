package com.oai.geminilivetranslate.ui

import android.app.AlertDialog
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.oai.geminilivetranslate.core.AiConnectionModeStore
import com.oai.geminilivetranslate.core.ApiKeyStore
import com.oai.geminilivetranslate.core.AppPreferences
import com.oai.geminilivetranslate.core.SessionLogger
import com.oai.geminilivetranslate.network.GeminiVoiceCatalogClient
import com.oai.geminilivetranslate.network.GeminiVoiceOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object VoiceAndContextDialog {
    private data class VoiceRowBinding(
        val voice: GeminiVoiceOption,
        val labelText: String,
        val selectButton: Button,
        val previewButton: Button,
    )

    fun show(
        activity: AppCompatActivity,
        preferences: AppPreferences,
        apiKeys: ApiKeyStore,
        logger: SessionLogger,
        liveScreenDescription: Boolean,
        onSaved: () -> Unit = {},
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val isAiStudioMode = AiConnectionModeStore(activity).load() == AiConnectionModeStore.MODE_AI_STUDIO

        var selectedLanguage = if (liveScreenDescription) {
            preferences.loadScreenDescriptionVoiceLanguage()
        } else {
            preferences.loadTranslateVoiceLanguage()
        }
        var selectedVoice = if (liveScreenDescription) {
            preferences.loadScreenDescriptionVoiceName()
        } else {
            preferences.loadTranslateVoiceName()
        }
        var loadedVoices: List<GeminiVoiceOption> = GeminiVoiceCatalogClient.BUILTIN_VOICES
        var aiStudioCatalogModel = ""
        var aiStudioAllVoices: List<GeminiVoiceOption>? = null
        var filterQuery = ""
        var previewingVoiceId: String? = null
        var previewJob: Job? = null
        var fetchJob: Job? = null
        var voiceCatalogLoader: AiStudioVoiceCatalogLoader? = null
        val previewPlayer = GeminiVoiceCatalogClient.VoicePreviewPlayer(activity, logger)

        var defaultVoiceButton: Button? = null
        val rowBindings = ArrayList<VoiceRowBinding>()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }

        val languageLabel = TextView(activity).apply {
            text = "Ngôn ngữ giọng:"
            textSize = 15f
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(languageLabel)

        val languages = GeminiVoiceCatalogClient.SUPPORTED_LANGUAGES
        val languageSpinner = AccessibleSpinner(activity).apply {
            contentDescription = "Chọn ngôn ngữ giọng"
            minimumHeight = dp(48)
            adapter = ArrayAdapter(
                activity,
                android.R.layout.simple_spinner_dropdown_item,
                languages.map { it.label },
            )
            val initialIndex = languages.indexOfFirst { it.code.equals(selectedLanguage, ignoreCase = true) }
                .coerceAtLeast(0)
            setSelection(initialIndex, false)
        }
        root.addView(languageSpinner)

        val searchInput = EditText(activity).apply {
            hint = "Tìm tên giọng..."
            inputType = InputType.TYPE_CLASS_TEXT
            minHeight = dp(48)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        root.addView(searchInput)

        val statusView = TextView(activity).apply {
            text = "Đang dùng danh sách giọng mặc định"
            textSize = 13f
            setPadding(0, dp(4), 0, dp(4))
        }
        root.addView(statusView)

        val voiceListContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        val voiceScroll = ScrollView(activity).apply {
            isFillViewport = false
            addView(voiceListContainer)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(230),
            )
        }
        root.addView(voiceScroll)

        var proactiveVideoCheckBox: CheckBox? = null
        var actionsBox: CheckBox? = null
        var liveMicCheckBox: CheckBox? = null
        var liveCameraCheckBox: CheckBox? = null
        var liveModelSpinner: Spinner? = null
        val liveModelOptions = listOf(
            AppPreferences.SCREEN_DESCRIPTION_MODEL_GEMINI_LIVE_1 to "Gemini Live 1",
            AppPreferences.SCREEN_DESCRIPTION_MODEL_GEMINI_4_LIVE to "Gemini 4 Live",
            AppPreferences.SCREEN_DESCRIPTION_MODEL_GEMINI_LIVE_DUPLEX_1 to "Gemini Live Duplex 1",
        )
        var selectedLiveModel = preferences.loadScreenDescriptionLiveModel()
        if (liveScreenDescription) {
            val liveModelLabel = TextView(activity).apply {
                text = "Mô hình mô tả thời gian thực:"
                textSize = 15f
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setPadding(0, dp(8), 0, dp(4))
            }
            root.addView(liveModelLabel)

            liveModelSpinner = Spinner(activity).apply {
                minimumHeight = dp(48)
                contentDescription = "Chọn mô hình mô tả thời gian thực"
                adapter = ArrayAdapter(
                    activity,
                    android.R.layout.simple_spinner_dropdown_item,
                    liveModelOptions.map { it.second },
                )
                val initialIndex = liveModelOptions.indexOfFirst { it.first == selectedLiveModel }.coerceAtLeast(0)
                setSelection(initialIndex, false)
            }
            root.addView(liveModelSpinner)

            proactiveVideoCheckBox = CheckBox(activity).apply {
                text = "Chủ động quan sát (Proactive Video)"
                minHeight = dp(48)
                isChecked = preferences.loadProactiveVideoEnabled()
            }
            root.addView(proactiveVideoCheckBox)

            liveMicCheckBox = CheckBox(activity).apply {
                text = "Bật micro tương tác trực tiếp"
                minHeight = dp(48)
                isChecked = preferences.loadLiveMicEnabled()
            }
            root.addView(liveMicCheckBox)

            liveCameraCheckBox = CheckBox(activity).apply {
                text = "Dùng camera sau (mô tả xung quanh)"
                minHeight = dp(48)
                isChecked = preferences.loadLiveCameraEnabled()
            }
            root.addView(liveCameraCheckBox)
            if (android.os.Build.VERSION.SDK_INT >= 30 && !isAiStudioMode) {
                actionsBox = CheckBox(activity).apply {
                    text = "Điều khiển màn hình bằng giọng nói (thử nghiệm, API Key)"
                    minHeight = dp(48)
                    isChecked = preferences.voiceActionsEnabled()
                }
                root.addView(actionsBox)
                root.addView(TextView(activity).apply {
                    text = "Khi bật, Gemini chờ yêu cầu của bạn, không dùng lời nhắc mô tả đã lưu. Chia sẻ toàn màn hình và micro với Gemini. Ảnh kiểm tra được xử lý trên máy. Hãy nói tự nhiên, ví dụ “Chạm vào hình tròn màu xanh” hoặc “Kéo sang trái”. Dừng bằng thông báo."
                })
                root.addView(Button(activity).apply {
                    text = "Mở cài đặt trợ năng cho Gemini Live"
                    setOnClickListener {
                        activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                })
            }
        }

        val contextLabel = TextView(activity).apply {
            text = if (liveScreenDescription) "Lời nhắc mô tả thời gian thực:" else "Thuật ngữ / ghi chú dịch:"
            textSize = 15f
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setPadding(0, dp(8), 0, dp(4))
        }
        root.addView(contextLabel)

        val maxChars = if (liveScreenDescription) {
            AppPreferences.MAX_LIVE_DESCRIPTION_PROMPT_CHARS
        } else {
            AppPreferences.MAX_TRANSLATE_INSTRUCTION_CHARS
        }
        val contextInput = EditText(activity).apply {
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minHeight = dp(88)
            filters = arrayOf(InputFilter.LengthFilter(maxChars))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            hint = if (liveScreenDescription) {
                "Nhập lời nhắc tùy chỉnh (để trống dùng mặc định)"
            } else {
                "Ví dụ: giữ nguyên tên riêng, dịch trang trọng, bảng thuật ngữ..."
            }
            setText(
                if (liveScreenDescription) {
                    preferences.loadLiveDescriptionPrompt()
                } else {
                    preferences.loadTranslateSystemInstruction()
                },
            )
        }
        root.addView(contextInput)

        actionsBox?.let { box ->
            fun showControlMode(enabled: Boolean) {
                if (enabled) {
                    liveMicCheckBox?.isChecked = true
                    liveCameraCheckBox?.isChecked = false
                }
                liveMicCheckBox?.isEnabled = !enabled
                liveCameraCheckBox?.isEnabled = !enabled
                val visibility = if (enabled) View.GONE else View.VISIBLE
                contextLabel.visibility = visibility
                contextInput.visibility = visibility
                proactiveVideoCheckBox?.visibility = visibility
            }
            showControlMode(box.isChecked)
            box.setOnCheckedChangeListener { _, enabled -> showControlMode(enabled) }
        }

        val defaultVoiceLabel = "Mặc định (Nhân bản giọng gốc)"

        fun refreshVoiceButtonStates() {
            val defaultBtn = defaultVoiceButton
            if (defaultBtn != null) {
                val defaultSelected = selectedVoice.isBlank()
                val defaultStateText = if (defaultSelected) "Đã chọn" else "Chưa chọn"
                defaultBtn.text = "$defaultVoiceLabel — $defaultStateText"
                defaultBtn.contentDescription = "$defaultVoiceLabel, $defaultStateText"
                ViewCompat.setStateDescription(defaultBtn, defaultStateText)
                defaultBtn.isSelected = defaultSelected
            }
            for (binding in rowBindings) {
                val isChosen = selectedVoice.equals(binding.voice.id, ignoreCase = true)
                val stateLabel = if (isChosen) "Đã chọn" else "Chưa chọn"
                binding.selectButton.text = "${binding.labelText} — $stateLabel"
                binding.selectButton.contentDescription = "${binding.labelText}, $stateLabel"
                ViewCompat.setStateDescription(binding.selectButton, stateLabel)
                binding.selectButton.isSelected = isChosen

                val isPreviewing = previewingVoiceId == binding.voice.id
                binding.previewButton.text = if (isPreviewing) "Dừng" else "Nghe thử"
                binding.previewButton.contentDescription = if (isPreviewing) {
                    "Dừng nghe thử ${binding.voice.displayName}"
                } else {
                    "Nghe thử giọng ${binding.voice.displayName}"
                }
            }
        }

        fun startPreview(voice: GeminiVoiceOption) {
            if (previewingVoiceId == voice.id) {
                previewJob?.cancel()
                previewPlayer.stop()
                previewingVoiceId = null
                refreshVoiceButtonStates()
                return
            }
            previewJob?.cancel()
            previewPlayer.stop()
            previewingVoiceId = voice.id
            refreshVoiceButtonStates()

            val apiKey = apiKeys.orderedGeminiKeys().firstOrNull()
            previewJob = activity.lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    previewPlayer.preview(voice.id, selectedLanguage, apiKey, isAiStudioMode)
                }
                if (previewingVoiceId == voice.id) {
                    previewingVoiceId = null
                    refreshVoiceButtonStates()
                }
                result.onFailure { err ->
                    Toast.makeText(
                        activity,
                        err.message ?: "Không nghe thử được giọng ${voice.displayName}",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }

        fun rebuildVoiceButtons() {
            voiceListContainer.removeAllViews()
            rowBindings.clear()

            if (!liveScreenDescription) {
                val defaultBtn = Button(activity).apply {
                    isAllCaps = false
                    minHeight = dp(48)
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                    setOnClickListener {
                        selectedVoice = ""
                        refreshVoiceButtonStates()
                    }
                }
                defaultVoiceButton = defaultBtn
                voiceListContainer.addView(defaultBtn)
            } else {
                defaultVoiceButton = null
            }

            val q = filterQuery.trim().lowercase()
            val filtered = if (q.isEmpty()) {
                loadedVoices
            } else {
                loadedVoices.filter {
                    it.displayName.lowercase().contains(q) ||
                        it.id.lowercase().contains(q) ||
                        it.subtitle().lowercase().contains(q)
                }
            }

            for (voice in filtered) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }
                val sub = voice.subtitle()
                val labelText = if (sub.isNotBlank()) "${voice.displayName} ($sub)" else voice.displayName

                val selectButton = Button(activity).apply {
                    isAllCaps = false
                    minHeight = dp(48)
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        selectedVoice = voice.id
                        refreshVoiceButtonStates()
                    }
                }
                val previewButton = Button(activity).apply {
                    isAllCaps = false
                    minHeight = dp(48)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                    setOnClickListener { startPreview(voice) }
                }
                row.addView(selectButton)
                row.addView(previewButton)
                voiceListContainer.addView(row)
                rowBindings.add(VoiceRowBinding(voice, labelText, selectButton, previewButton))
            }
            refreshVoiceButtonStates()
        }

        fun currentAiStudioModel(): String = if (liveScreenDescription) {
            selectedLiveModel
        } else {
            AiStudioWebSessionR17ProductionBootstrap.TRANSLATE_MODEL
        }

        fun loadVoicesFor(languageCode: String) {
            fetchJob?.cancel()
            voiceCatalogLoader?.cancel()

            if (isAiStudioMode) {
                val targetModel = AiStudioVoiceCatalogLoader.normalizeModel(currentAiStudioModel())
                val cached = if (aiStudioCatalogModel == targetModel && !aiStudioAllVoices.isNullOrEmpty()) {
                    aiStudioAllVoices
                } else {
                    AiStudioVoiceCatalogLoader.getCached(targetModel)
                }
                if (!cached.isNullOrEmpty()) {
                    aiStudioCatalogModel = targetModel
                    aiStudioAllVoices = cached
                    val filtered = AiStudioVoiceCatalogLoader.filterByLanguage(cached, languageCode)
                    loadedVoices = filtered
                    statusView.text = "Sẵn có ${filtered.size}/${cached.size} giọng AI Studio ($targetModel)"
                    rebuildVoiceButtons()
                    return
                }
                statusView.text = "Đang tải danh sách giọng từ AI Studio ($targetModel)..."
                val loader = AiStudioVoiceCatalogLoader(activity, logger)
                voiceCatalogLoader = loader
                loader.load(targetModel) { fetched, _ ->
                    if (fetched.isNotEmpty()) {
                        aiStudioCatalogModel = targetModel
                        aiStudioAllVoices = fetched
                        val filtered = AiStudioVoiceCatalogLoader.filterByLanguage(fetched, selectedLanguage)
                        loadedVoices = filtered
                        statusView.text = "Tìm thấy ${filtered.size}/${fetched.size} giọng AI Studio ($targetModel)"
                    } else {
                        loadedVoices = GeminiVoiceCatalogClient.BUILTIN_VOICES
                        statusView.text = "Sẵn có ${loadedVoices.size} giọng chuẩn (chế độ AI Studio)"
                    }
                    rebuildVoiceButtons()
                }
                return
            }

            val apiKey = apiKeys.orderedGeminiKeys().firstOrNull()
            if (apiKey.isNullOrBlank()) {
                loadedVoices = GeminiVoiceCatalogClient.BUILTIN_VOICES
                statusView.text = "Sẵn có ${loadedVoices.size} giọng chuẩn (chưa có API Key)"
                rebuildVoiceButtons()
                return
            }
            statusView.text = "Đang tải danh sách giọng cho $languageCode..."
            fetchJob = activity.lifecycleScope.launch {
                val fetched = withContext(Dispatchers.IO) {
                    GeminiVoiceCatalogClient.fetchVoices(apiKey, languageCode, logger)
                }
                loadedVoices = fetched
                statusView.text = "Tìm thấy ${fetched.size} giọng cho $languageCode"
                rebuildVoiceButtons()
            }
        }

        searchInput.doAfterTextChanged { text ->
            filterQuery = text?.toString().orEmpty()
            rebuildVoiceButtons()
        }

        languageSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = languages.getOrNull(position) ?: return
                if (!chosen.code.equals(selectedLanguage, ignoreCase = true)) {
                    selectedLanguage = chosen.code
                    loadVoicesFor(selectedLanguage)
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        liveModelSpinner?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val nextModel = liveModelOptions.getOrNull(position)?.first
                    ?: AppPreferences.DEFAULT_SCREEN_DESCRIPTION_LIVE_MODEL
                if (nextModel != selectedLiveModel) {
                    selectedLiveModel = nextModel
                    if (isAiStudioMode) {
                        loadVoicesFor(selectedLanguage)
                    }
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        rebuildVoiceButtons()
        loadVoicesFor(selectedLanguage)

        val dialogTitle = if (liveScreenDescription) {
            "Giọng & lời nhắc mô tả trực tiếp"
        } else {
            "Giọng & thuật ngữ dịch thuật"
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(dialogTitle)
            .setView(if (liveScreenDescription) ScrollView(activity).apply { addView(root) } else root)
            .setNegativeButton("Hủy") { d, _ ->
                previewJob?.cancel()
                fetchJob?.cancel()
                voiceCatalogLoader?.cancel()
                previewPlayer.stop()
                d.dismiss()
            }
            .setPositiveButton("OK") { d, _ ->
                previewJob?.cancel()
                fetchJob?.cancel()
                voiceCatalogLoader?.cancel()
                previewPlayer.stop()
                val textValue = contextInput.text?.toString().orEmpty()
                if (liveScreenDescription) {
                    preferences.setScreenDescriptionVoiceLanguage(selectedLanguage)
                    preferences.setScreenDescriptionVoiceName(selectedVoice)
                    if (actionsBox?.isChecked != true) {
                        preferences.setLiveDescriptionPrompt(textValue)
                        proactiveVideoCheckBox?.let { preferences.setProactiveVideoEnabled(it.isChecked) }
                    }
                    actionsBox?.let {
                        preferences.setVoiceActionsEnabled(it.isChecked && liveMicCheckBox?.isChecked == true &&
                            liveCameraCheckBox?.isChecked != true)
                    }
                    liveMicCheckBox?.let { preferences.setLiveMicEnabled(it.isChecked) }
                    liveCameraCheckBox?.let { preferences.setLiveCameraEnabled(it.isChecked) }
                    preferences.setScreenDescriptionLiveModel(selectedLiveModel)
                } else {
                    preferences.setTranslateVoiceLanguage(selectedLanguage)
                    preferences.setTranslateVoiceName(selectedVoice)
                    preferences.setTranslateSystemInstruction(textValue)
                }
                onSaved()
                d.dismiss()
            }
            .create()

        dialog.setOnDismissListener {
            previewJob?.cancel()
            fetchJob?.cancel()
            voiceCatalogLoader?.cancel()
            previewPlayer.stop()
        }
        dialog.show()
    }
}
