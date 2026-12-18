package com.oai.geminilivetranslate.aistudio

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiStudioScriptCatalogTest {
    private fun assetsRoot(): File = sequenceOf(
        File("src/main/assets/${AiStudioScriptCatalog.ASSET_DIR}"),
        File("app/src/main/assets/${AiStudioScriptCatalog.ASSET_DIR}"),
    ).firstOrNull(File::isDirectory) ?: error("Không tìm thấy thư mục assets/aistudio")

    @Test
    fun allCatalogScriptAssetsExistAndAreNonEmpty() {
        val root = assetsRoot()
        val allScripts = buildList {
            add(AiStudioScriptCatalog.COMMON_FORENSIC_DIAGNOSTICS)
            add(AiStudioScriptCatalog.COMMON_NATIVE_TAP_GUARD)
            addAll(AiStudioScriptCatalog.BATCH_DOCUMENT_START_SCRIPTS)
            addAll(AiStudioScriptCatalog.LIVE_CORE_DOCUMENT_START_SCRIPTS)
            add(AiStudioScriptCatalog.CATALOG_VOICE_PROBE)
        }.distinct()

        assertEquals(16, allScripts.size)
        for (rel in allScripts) {
            val file = File(root, rel)
            assertTrue("Thiếu tệp asset JS: $rel", file.isFile)
            assertTrue("Tệp asset JS rỗng: $rel", file.length() > 100L)
        }
    }

    @Test
    fun endpointsMatchExpectedAiStudioRoutes() {
        assertEquals("https://aistudio.google.com", AiStudioEndpoints.ORIGIN)
        assertEquals("gemini-4-live-translate", AiStudioEndpoints.TRANSLATE_MODEL)
        assertEquals("gemini-transcribe-live-1", AiStudioEndpoints.TRANSCRIBE_MODEL)
        assertEquals("gemini-live-1", AiStudioEndpoints.SCREEN_DESCRIPTION_MODEL)
        assertEquals(1_280, AiStudioEndpoints.LIVE_PCM_FRAME_BYTES)
    }
}
