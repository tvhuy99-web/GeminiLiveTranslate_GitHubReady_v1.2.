package com.oai.geminilivetranslate.service

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiStudioAllModesRoutingSourceTest {
    private fun source(path: String): String = sequenceOf(File(path), File("app/$path"))
        .firstOrNull(File::isFile)?.readText() ?: error("Không tìm thấy source: $path")

    @Test
    fun aiStudioBypassesGlobalGeminiKeyGateAndStreamsFileTranscribe() {
        val text = source("src/main/java/com/oai/geminilivetranslate/service/TranslationService.kt")
        assertTrue(text.contains("needsGeminiApiKey && apiKey.isNullOrBlank()"))
        assertTrue(text.contains("AiStudioSubtitleTranslationClient("))
        assertTrue(text.contains("liveCredential(apiKey)"))
        assertTrue(text.contains("useLiveFileTranscribe"))
        assertTrue(text.contains("mode == SourceMode.FILE && !transcribeFileViaLive"))
        assertTrue(text.contains("AiStudioVideoDescriptionClient("))
    }

    @Test
    fun executorHasProductionAttachmentAndModelSupport() {
        val text = source("src/main/java/com/oai/geminilivetranslate/core/AiStudioWebSessionExecutor.kt")
        val catalog = source("src/main/java/com/oai/geminilivetranslate/aistudio/AiStudioScriptCatalog.kt")
        assertTrue(text.contains("AiStudioScriptLoader.installDocumentStartAssets"))
        assertTrue(text.contains("AiStudioScriptCatalog.BATCH_DOCUMENT_START_SCRIPTS"))
        assertTrue(catalog.contains("BATCH_MODEL_AND_ATTACHMENT_SUPPORT"))
        assertTrue(catalog.contains("BATCH_ATTACHMENT_REQUEST_FIX"))
        assertTrue(text.contains("override fun onShowFileChooser"))
        assertTrue(text.contains("armTrustedFileChooser"))
    }

    @Test
    fun languageGuardDoesNotSilentlyDefaultToVietnamese() {
        val text = source("src/main/assets/aistudio/live/language_guard.js")
        assertTrue(text.contains("TARGET_LANGUAGE_MISSING_OR_INVALID"))
        assertFalse(text.contains("String(value||'vi')"))
    }
}
