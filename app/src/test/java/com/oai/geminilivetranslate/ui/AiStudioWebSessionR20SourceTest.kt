package com.oai.geminilivetranslate.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiStudioWebSessionR20SourceTest {
    @Test
    fun screenForensicDiagnosticsAreLeanErrorOnlyAndWiredBeforeNativeTapScript() {
        val root = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        val nativeTap = File(root, "src/main/java/com/oai/geminilivetranslate/network/AiStudioNativeTapDebugSupport.kt").readText()
        val forensic = File(root, "src/main/java/com/oai/geminilivetranslate/ui/AiStudioWebSessionR20ForensicDiagnostics.kt").readText()
        val logs = File(root, "src/main/java/com/oai/geminilivetranslate/core/AppLogRepository.kt").readText()

        val forensicWire = nativeTap.indexOf("AiStudioWebSessionR20ForensicDiagnostics.DOCUMENT_START")
        val nativeTapScript = nativeTap.indexOf("window.__AIS_NATIVE_START_TAP__", forensicWire.coerceAtLeast(0))
        assertTrue(forensicWire >= 0)
        assertTrue(nativeTapScript > forensicWire)
        assertTrue(nativeTap.contains("gemini-live-1"))
        assertTrue(nativeTap.contains("gemini-live-1(?![a-z0-9_-])"))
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
