package com.oai.geminilivetranslate.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AiStudioWebSessionR18SourceTest {
    private fun source(path: String): String = sequenceOf(
        File("src/main/java/com/oai/geminilivetranslate/$path"),
        File("app/src/main/java/com/oai/geminilivetranslate/$path"),
    ).firstOrNull(File::isFile)?.readText() ?: error("Không tìm thấy source production: $path")

    private fun asset(path: String): String = sequenceOf(
        File("src/main/assets/$path"),
        File("app/src/main/assets/$path"),
    ).firstOrNull(File::isFile)?.readText() ?: error("Không tìm thấy asset production: $path")

    private fun manifest(): String = sequenceOf(
        File("src/main/AndroidManifest.xml"),
        File("app/src/main/AndroidManifest.xml"),
    ).firstOrNull(File::isFile)?.readText() ?: error("Không tìm thấy AndroidManifest.xml")

    @Test
    fun apiSettingsExposeExactlyTheOfficialConnectionChoiceWithoutRemovingExistingSettings() {
        val activity = source("ui/ApiSettingsActivity.kt")
        val modeStore = source("core/AiConnectionModeStore.kt")
        assertTrue(modeStore.contains("MODE_API_KEY = \"api_key\""))
        assertTrue(modeStore.contains("MODE_AI_STUDIO = \"ai_studio\""))
        assertTrue(modeStore.contains("LABEL_API_KEY = \"API Key\""))
        assertTrue(modeStore.contains("LABEL_AI_STUDIO = \"Tài khoản Google / AI Studio\""))
        assertTrue(activity.contains("Chế độ kết nối (Live & Chép lời cố định)"))
        assertTrue(activity.contains("ĐĂNG NHẬP / ĐĂNG XUẤT / CHUYỂN TÀI KHOẢN"))
        assertTrue(activity.contains("Gemini API Key"))
        assertTrue(activity.contains("Nhà cung cấp văn bản & phân tích (Dịch phụ đề, Mô tả video)"))
        assertTrue(activity.contains("Google AI Studio (Web)"))
        assertTrue(activity.contains("Kết nối và tự khôi phục"))
        assertTrue(activity.contains("Lời nhắc: Mô tả theo thời gian"))
        assertTrue(activity.contains("Lời nhắc: Mô tả tổng hợp"))
        assertTrue(activity.contains("AiFunctionModelCatalog.summary"))
    }

    @Test
    fun accountManagerKeepsAuthInsideWebViewAndLogsOnlyRouteMetadata() {
        val activity = source("ui/AiStudioAccountActivity.kt")
        assertTrue(activity.contains("CookieManager.getInstance()"))
        assertTrue(activity.contains("removeAllCookies"))
        assertTrue(activity.contains("WebStorage.getInstance().deleteAllData()"))
        assertTrue(activity.contains("aistudio.google.com/live"))
        assertTrue(activity.contains("AiStudioAccount"))
        assertFalse(activity.contains("getCookie("))
        assertFalse(activity.contains("Authorization"))
        assertFalse(activity.contains("access_token"))
        assertFalse(activity.contains("id_token"))
    }

    @Test
    fun liveFacadeUsesStrictSelectedModeAndNeverSilentlyCrossesBackends() {
        val facade = source("network/GeminiLiveClient.kt")
        val policy = source("core/AiStudioLiveBackendPolicy.kt")
        assertTrue(facade.contains("AiConnectionModeStore.MODE_AI_STUDIO"))
        assertTrue(facade.contains("CONNECT_AI_STUDIO"))
        assertTrue(facade.contains("CONNECT_API"))
        assertTrue(facade.contains("GEMINI_API_KEY_REQUIRED"))
        assertTrue(facade.contains("strictMode=true"))
        assertFalse(facade.contains("chuyển sang Gemini API fallback"))
        assertTrue(policy.contains("allowApiFallback(context: Context): Boolean = false"))
        assertTrue(policy.contains("AI_STUDIO_SENTINEL"))
    }

    @Test
    fun aiStudioSentinelIsScopedToLiveOperationsAndNeverBecomesANonLiveApiKey() {
        val keyStore = source("core/ApiKeyStore.kt")
        val service = source("service/TranslationService.kt")
        assertTrue(keyStore.contains("currentLiveCredential()"))
        assertTrue(keyStore.contains("selectedOperationUsesGeminiLive()"))
        assertTrue(keyStore.contains("PROCESSING_MODE_VIDEO_DESCRIPTION -> false"))
        assertTrue(keyStore.contains("PROCESSING_MODE_TRANSCRIBE"))
        assertTrue(keyStore.contains("selectedSource != SourceMode.FILE.name"))
        assertTrue(keyStore.contains("realGeminiKey(load())"))
        assertTrue(service.contains("keyStore.orderedGeminiKeys()"))
        assertTrue(service.contains("if (candidates.isEmpty()) error(\"Chưa có Gemini API Key\")"))
    }

    @Test
    fun liveAndTranscriptionModelsRemainSeparateFromSelectableSubtitleProvider() {
        val preferences = source("core/AppPreferences.kt")
        val catalog = source("core/AiFunctionModelCatalog.kt")
        val bootstrap = asset("aistudio/live/production_bootstrap.js")
        assertTrue(preferences.contains("gemini-4-live-translate"))
        assertTrue(preferences.contains("gemini-transcribe-1"))
        assertTrue(preferences.contains("gemini-transcribe-live-1"))
        assertTrue(!preferences.contains("SUBTITLE_TRANSLATE_MODEL"))
        val route = source("network/SubtitleRoute.kt")
        assertTrue(route.contains("settings.proxyModel"))
        assertTrue(route.contains("settings.geminiModel"))
        assertTrue(route.contains("AiApiEndpointRules.proxyChatEndpoint"))
        val translation = source("service/TranslationService.kt").substringAfter("fun translateSubtitlesToVietnamese()")
            .substringBefore("val currentCues = subtitles.snapshot()")
        assertTrue(translation.contains("if (route != null && !route.proxy && keyStore.orderedGeminiKeys().isEmpty())"))
        assertTrue(translation.contains("AiStudioSubtitleTranslationClient("))
        assertTrue(translation.contains("translate(keyStore.load().proxyKey.orEmpty())"))
        assertTrue(preferences.contains("gemini-3.7-flash"))
        assertTrue(catalog.contains("liveTranslate="))
        assertTrue(catalog.contains("liveTranscribe="))
        assertTrue(catalog.contains("fileTranscribe="))
        assertTrue(catalog.contains("subtitleTranslate="))
        assertTrue(catalog.contains("videoDescription="))
        val service = source("service/TranslationService.kt")
        val fileClient = source("network/AiStudioFileTranscribeClient.kt")
        assertTrue(service.contains("val useLiveFileTranscribe = false"))
        assertTrue(service.contains("FILE_TRANSCRIBE backend=aistudio-file"))
        assertTrue(fileClient.contains("AppPreferences.TRANSCRIBE_FILE_MODEL"))
        assertTrue(fileClient.contains("live=false"))
        assertTrue(bootstrap.contains("r17.11-start-before-camera-progress"))
        assertTrue(bootstrap.contains("TRANSLATE_MODEL='gemini-4-live-translate'"))
        assertTrue(bootstrap.contains("TRANSCRIBE_MODEL='gemini-transcribe-live-1'"))
    }

    @Test
    fun productionAiStudioBootstrapMayAutomateTheHiddenUiAndHasDetailedState() {
        val bootstrap = asset("aistudio/live/production_bootstrap.js")
        assertTrue(bootstrap.contains("querySelectorAll('*')"))
        assertTrue(bootstrap.contains("typeof el.click==='function'"))
        assertTrue(bootstrap.contains("new w.MouseEvent('click'"))
        assertTrue(bootstrap.contains("startScans"))
        assertTrue(bootstrap.contains("startCandidates"))
        assertTrue(bootstrap.contains("startAttempts"))
        assertTrue(bootstrap.contains("START_ACK_TIMEOUT"))
        assertTrue(bootstrap.contains("waiting-start-ack"))
        assertTrue(bootstrap.contains("startProgressEvidence"))
        assertTrue(bootstrap.contains("progress.progress?12000:10000"))
        assertTrue(bootstrap.contains("modelVerified"))
        assertTrue(bootstrap.contains("targetLanguageVerified"))
        assertTrue(bootstrap.contains("setupObserved"))
        assertTrue(bootstrap.contains("/v1/bidiGenerateContent"))
        assertFalse(bootstrap.contains("SCREEN_SETUP_POSITIONAL"))
        assertFalse(bootstrap.contains("systemInstructionField:3"))
        assertFalse(bootstrap.contains("node[2]=instruction"))
        assertFalse(bootstrap.contains("Authorization"))
        assertFalse(bootstrap.contains("document.cookie"))
    }

    @Test
    fun hiddenLiveBackendUsesIsolatedWebViewAndBoundedVerifiedBootstrapRecovery() {
        val realtime = source("network/AiStudioWebRealtimeClient.kt")
        val scriptCatalog = source("aistudio/AiStudioScriptCatalog.kt")
        assertTrue(realtime.contains("isolatedLiveHost=true"))
        assertTrue(realtime.contains("val created = WebView(appContext)"))
        assertTrue(realtime.contains("AiStudioScriptCatalog.LIVE_CORE_DOCUMENT_START_SCRIPTS"))
        assertTrue(realtime.contains("AiStudioScriptLoader.installDocumentStartRawScripts"))
        assertTrue(scriptCatalog.contains("LIVE_DIRECT_ENGINE"))
        assertTrue(scriptCatalog.contains("LIVE_OUTPUT_ENGINE"))
        assertTrue(scriptCatalog.contains("LIVE_PRODUCTION_BOOTSTRAP"))
        assertTrue(realtime.contains("bootstrapProbeScript"))
        assertTrue(realtime.contains("RECOVERY_BEGIN"))
        assertTrue(realtime.contains("RECOVERY_OK"))
        assertTrue(realtime.contains("RECOVERY_FAILED"))
        assertTrue(realtime.contains("R17_BOOTSTRAP_INSTALL_FAILED"))
        assertTrue(realtime.contains("MAX_BOOTSTRAP_RECOVERY_ATTEMPTS = 5"))
        assertTrue(realtime.contains("START_SESSION_RECOVERY"))
        assertTrue(realtime.contains("MAX_START_SESSION_RECOVERY_ATTEMPTS = 2"))
        assertTrue(realtime.contains("generation != pageGeneration"))
        assertFalse(realtime.contains("AiStudioWebSessionExecutor"))
        assertFalse(realtime.contains("AiStudioWebSessionLabScripts"))
        assertFalse(realtime.contains("AiStudioWebSessionAdaptiveRuntime"))
        assertFalse(realtime.contains("AiStudioWebSessionR11SubmitTargetFix"))
    }

    @Test
    fun screenDescriptionCameraTapAndReadyGateRequireRealVideoAttachment() {
        val nativeTap = source("network/AiStudioNativeTapDebugSupport.kt")
        val nativeTapJs = asset("aistudio/common/native_tap_guard.js")
        val screenBridge = asset("aistudio/live/screen_video_bridge.js")
        val realtime = source("network/AiStudioWebRealtimeClient.kt")

        assertTrue(nativeTapJs.contains("r18.12-per-purpose-touch-debounce"))
        assertTrue(nativeTap.contains("lastTapAtByPurpose[purpose]"))
        assertTrue(nativeTap.contains("NATIVE_TAP_DEBOUNCE_MS = 1_200L"))
        assertFalse(nativeTap.contains("@Volatile private var lastTapAt = 0L"))

        assertTrue(screenBridge.contains("r19.14-webrtc-sender-trace"))
        assertTrue(screenBridge.contains("MAX_CAMERA_TAP_ATTEMPTS=2"))
        assertTrue(screenBridge.contains("CAMERA_RETRY_NO_GUM_MS=3000"))
        assertTrue(screenBridge.contains("'CAMERA_RETRY'"))
        assertTrue(screenBridge.contains("'CAMERA_RETRY_EXHAUSTED'"))
        assertTrue(screenBridge.contains("SILENT_AUDIO_READY"))
        assertTrue(screenBridge.contains("allowRealMicInput"))
        assertTrue(screenBridge.contains("realAudio:false,silentAudio:true"))

        assertTrue(realtime.contains(".configure(true,\$realMicJs)"))
        assertTrue(realtime.contains("val allowRealMic = !screenDescription || allowRealMicInput"))
        assertTrue(realtime.contains("WAITING_VIDEO_TRANSPORT"))
        assertTrue(realtime.contains("cameraTransportReady"))
        assertTrue(realtime.contains("gumVideoRequests <= 0L"))
        assertTrue(realtime.contains("cameraTransportReady=true"))
        assertTrue(realtime.contains("GeminiScreenDescriptionLiveClient.HEARTBEAT_TEXT"))
        assertTrue(realtime.contains("configureScreenHeartbeat("))
        assertTrue(realtime.contains("WAITING_SCREEN_CONTROL"))
        assertFalse(realtime.contains("instructionApplied="))
        assertTrue(realtime.contains("screenSetupComplete"))
        val direct = asset("aistudio/live/direct_engine.js")
        val output = asset("aistudio/live/output_engine.js")
        assertTrue(direct.contains("r14.6-audio-stream-end-heartbeat"))
        assertTrue(direct.contains("realtime[4]=state.screenHeartbeatText"))
        assertTrue(direct.contains("SCREEN_HEARTBEAT_INJECTED"))
        assertTrue(direct.contains("screenTurnInFlight"))
        assertTrue(output.contains("r16.3-postsetup-heartbeat"))
        assertTrue(output.contains("notifyDirectSetupComplete()"))
        assertTrue(output.contains("notifyDirectTurnComplete()"))
        assertTrue(direct.contains("markScreenSetupComplete"))
        assertTrue(direct.contains("state.screenSetupComplete&&state.screenHeartbeatPending"))
    }

    @Test
    fun manifestContainsOnlyTheOfficialLauncherAndNoExperimentalActivity() {
        val manifest = manifest()
        assertTrue(manifest.contains(".ui.AiStudioAccountActivity"))
        assertTrue(manifest.contains(".MainActivity"))
        assertTrue(Regex("android.intent.category.LAUNCHER").findAll(manifest).count() == 1)
        assertFalse(manifest.contains(".ui.AiStudioWebSessionR"))
        assertFalse(manifest.contains(".ui.AiStudioWebSessionLabActivity"))
        assertFalse(manifest.contains("AI Studio - 1 chạm Start"))
    }
}
