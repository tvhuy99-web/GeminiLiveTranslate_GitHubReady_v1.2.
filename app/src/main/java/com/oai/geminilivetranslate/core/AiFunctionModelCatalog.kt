package com.oai.geminilivetranslate.core


object AiFunctionModelCatalog {
    fun summary(settings: AiApiSettings): String {
        val model = if (settings.provider == AiApiSettingsStore.PROVIDER_OPENAI) {
            settings.proxyModel.ifBlank { "unset" }
        } else settings.geminiModel
        return "provider=${settings.provider} liveTranslate=${AppPreferences.DEFAULT_MODEL} " +
            "liveTranscribe=${AppPreferences.TRANSCRIBE_LIVE_MODEL} " +
            "fileTranscribe=${AppPreferences.TRANSCRIBE_FILE_MODEL} " +
            "subtitleTranslate=$model " +
            "videoDescription=$model"
    }
}
