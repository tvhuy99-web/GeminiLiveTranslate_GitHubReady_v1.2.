package com.oai.geminilivetranslate.aistudio

import android.net.Uri

/**
 * Single source of truth for Google AI Studio web endpoints, origins, and Live model IDs.
 */
object AiStudioEndpoints {
    const val ORIGIN = "https://aistudio.google.com"
    const val HOST = "aistudio.google.com"
    const val NEW_CHAT_URL = "https://aistudio.google.com/u/0/prompts/new_chat"
    const val LIVE_URL = "https://aistudio.google.com/live"

    const val TRANSLATE_MODEL = "gemini-4-live-translate"
    const val TRANSCRIBE_MODEL = "gemini-transcribe-live-1"
    const val SCREEN_DESCRIPTION_MODEL = "gemini-live-1"
    const val LIVE_PCM_FRAME_BYTES = 1_280

    fun sttPageUrl(model: String): String =
        "$NEW_CHAT_URL?model=${Uri.encode(model)}"

    fun liveModelUrl(model: String): String =
        "$LIVE_URL?model=${Uri.encode(model)}"

    fun safeHost(raw: String?): String = runCatching {
        Uri.parse(raw.orEmpty()).host.orEmpty().lowercase()
    }.getOrDefault("")

    fun safePath(raw: String?): String = runCatching {
        Uri.parse(raw.orEmpty()).path.orEmpty()
    }.getOrDefault("")
}
