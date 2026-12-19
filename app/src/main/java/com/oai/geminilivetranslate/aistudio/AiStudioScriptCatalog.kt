package com.oai.geminilivetranslate.aistudio

/**
 * Registry of all AI Studio WebView JavaScript assets stored under `assets/aistudio/`.
 *
 * Keeping scripts in real `.js` asset files enables direct `node --check` syntax verification,
 * eliminates multi-thousand-line Kotlin raw string wrappers, and centralizes injection order.
 */
object AiStudioScriptCatalog {
    const val ASSET_DIR = "aistudio"

    // Common / Diagnostics
    const val COMMON_FORENSIC_DIAGNOSTICS = "common/forensic_diagnostics.js"
    const val COMMON_NATIVE_TAP_GUARD = "common/native_tap_guard.js"

    // Batch / Request-Response (File Transcribe, Subtitle Translate, Video Description)
    const val BATCH_NETWORK_PROBE = "batch/network_probe.js"
    const val BATCH_HTTP_STATUS_GUARD = "batch/http_status_guard.js"
    const val BATCH_RESPONSE_CORE = "batch/response_core.js"
    const val BATCH_INPUT_DISCOVERY = "batch/input_discovery.js"
    const val BATCH_MODEL_AND_ATTACHMENT_SUPPORT = "batch/model_and_attachment_support.js"
    const val BATCH_STT_PAGE_BRIDGE = "batch/stt_page_bridge.js"
    const val BATCH_ATTACHMENT_REQUEST_FIX = "batch/attachment_request_fix.js"
    const val BATCH_ATTACHMENT_SUBMIT_FIX = "batch/attachment_submit_fix.js"

    // Realtime Live (Translate, Live Transcribe, Screen/Camera Description)
    const val LIVE_DIRECT_ENGINE = "live/direct_engine.js"
    const val LIVE_OUTPUT_ENGINE = "live/output_engine.js"
    const val LIVE_LANGUAGE_GUARD = "live/language_guard.js"
    const val LIVE_PRODUCTION_BOOTSTRAP = "live/production_bootstrap.js"
    const val LIVE_SCREEN_VIDEO_BRIDGE = "live/screen_video_bridge.js"

    // Catalog discovery
    const val CATALOG_VOICE_PROBE = "catalog/voice_catalog_probe.js"

    // Version tags preserved for diagnostics and telemetry continuity
    const val VERSION_PRODUCTION_BOOTSTRAP = "2026-09-17-r17.11-start-before-camera-progress"
    const val VERSION_LANGUAGE_GUARD = "2026-09-03-r18.3a-network-language-guard"
    const val VERSION_DIRECT_ENGINE = "2026-09-18-web-session-r14.6-audio-stream-end-heartbeat"
    const val VERSION_OUTPUT_ENGINE = "2026-09-18-r16.3-postsetup-heartbeat"
    const val VERSION_SCREEN_VIDEO_BRIDGE = "2026-09-18-r19.14-webrtc-sender-trace"
    const val VERSION_FORENSIC_DIAGNOSTICS = "2026-09-18-r20.3-error-only-lean-forensic"
    const val VERSION_NATIVE_TAP_GUARD = "2026-09-18-r18.12-per-purpose-touch-debounce"

    /**
     * Ordered document-start script bundle for Batch WebView sessions
     * (file transcription, subtitle translation, video description).
     */
    val BATCH_DOCUMENT_START_SCRIPTS: List<String> = listOf(
        BATCH_NETWORK_PROBE,
        BATCH_HTTP_STATUS_GUARD,
        BATCH_RESPONSE_CORE,
        BATCH_INPUT_DISCOVERY,
        BATCH_MODEL_AND_ATTACHMENT_SUPPORT,
        BATCH_STT_PAGE_BRIDGE,
        BATCH_ATTACHMENT_REQUEST_FIX,
        BATCH_ATTACHMENT_SUBMIT_FIX,
    )

    /**
     * Ordered document-start script bundle for Live WebView sessions
     * (installed right after the forensic + native tap guard script).
     */
    val LIVE_CORE_DOCUMENT_START_SCRIPTS: List<String> = listOf(
        LIVE_DIRECT_ENGINE,
        LIVE_OUTPUT_ENGINE,
        LIVE_LANGUAGE_GUARD,
        LIVE_PRODUCTION_BOOTSTRAP,
        LIVE_SCREEN_VIDEO_BRIDGE,
    )
}
