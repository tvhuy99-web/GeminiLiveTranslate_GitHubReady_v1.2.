package com.oai.geminilivetranslate.core

object AiFunctionModelCatalog {
    fun summary(): String =
        "liveTranslate=${AppPreferences.DEFAULT_MODEL} " +
            "liveTranscribe=${AppPreferences.TRANSCRIBE_LIVE_MODEL} " +
            "fileTranscribe=${AppPreferences.TRANSCRIBE_FILE_MODEL}"

    fun summary(settings: AiApiSettings): String {
        val model = if (settings.provider == AiApiSettingsStore.PROVIDER_OPENAI) {
            settings.proxyModel.ifBlank { "unset" }
        } else settings.geminiModel
        return "${summary()} provider=${settings.provider} subtitleTranslate=$model videoDescription=$model"
    }
}
