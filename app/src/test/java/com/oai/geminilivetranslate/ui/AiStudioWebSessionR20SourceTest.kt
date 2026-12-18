package com.oai.geminilivetranslate.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiStudioWebSessionR20SourceTest {
    private fun fileText(path: String): String = sequenceOf(File(path), File("app/$path"))
        .firstOrNull(File::isFile)?.readText() ?: error("Không tìm thấy file: $path")

    @Test
    fun screenForensicDiagnosticsAreLeanErrorOnlyAndWiredBeforeNativeTapScript() {
        val loader = fileText("src/main/java/com/oai/geminilivetranslate/aistudio/AiStudioScriptLoader.kt")
        val nativeTapJs = fileText("src/main/assets/aistudio/common/native_tap_guard.js")
        val forensic = fileText("src/main/assets/aistudio/common/forensic_diagnostics.js")
        val logs = fileText("src/main/java/com/oai/geminilivetranslate/core/AppLogRepository.kt")

        val forensicWire = loader.indexOf("COMMON_FORENSIC_DIAGNOSTICS")
        val nativeTapWire = loader.indexOf("COMMON_NATIVE_TAP_GUARD", forensicWire.coerceAtLeast(0))
        assertTrue(forensicWire >= 0)
        assertTrue(nativeTapWire > forensicWire)
        assertTrue(loader.contains("gemini-live-1(?![a-z0-9_-])"))
        assertTrue(nativeTapJs.contains("window.__AIS_NATIVE_START_TAP__"))
        assertTrue(forensic.contains("gemini-live-1(?![a-z0-9_-])"))
        assertTrue(forensic.contains("r20.3-error-only-lean-forensic"))
        assertTrue(forensic.contains("XHR_ERROR"))
        assertTrue(forensic.contains("FETCH_ERROR"))
        assertTrue(forensic.contains("GUM_REJECT"))
        assertTrue(forensic.contains("CONSOLE_ERROR"))
        assertFalse(forensic.contains("setInterval(snapshot"))
        assertFalse(forensic.contains("FETCH_REQUEST_HEADER"))
        assertFalse(forensic.contains("ABORT_CONTROLLER"))
        assertTrue(logs.contains("MAX_MEMORY_ENTRIES = 12_000"))
        assertTrue(logs.contains("MAX_FILE_BYTES = 8L * 1024L * 1024L"))
        assertTrue(logs.contains("MAX_ROTATED_FILES = 3"))
        assertTrue(logs.contains("MAX_CLIPBOARD_CHARS = 220_000"))
        assertTrue(logs.contains("clipboardExport"))
    }
}
