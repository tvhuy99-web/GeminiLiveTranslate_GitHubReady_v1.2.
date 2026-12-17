package com.oai.geminilivetranslate.network

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiStudioBackgroundTimingSourceTest {
    private fun source(path: String): String = sequenceOf(File(path), File("app/$path"))
        .firstOrNull(File::isFile)?.readText() ?: error("Không tìm thấy source: $path")

    @Test
    fun attachmentExecutorResyncsBeforeTimingOutVideoAndStt() {
        val executor = source("src/main/java/com/oai/geminilivetranslate/core/AiStudioWebSessionExecutor.kt")
        assertTrue(executor.contains("GeminiTranslateApp.currentActivity() == null"))
        assertTrue(executor.contains("""resyncPendingRequest(requestSeq, "timeout-probe")"""))
        assertTrue(executor.contains("R38_ATTACHMENT_TIMEOUT_CONFIRMED"))
        assertTrue(executor.contains("R38_STT_TIMEOUT_RESYNC"))
        assertTrue(executor.contains("""put("tag","STT_RUN")"""))
        assertTrue(executor.contains("""put("role","stt-run")"""))
        assertFalse(executor.contains("performAccessibilityAction"))
    }

    @Test
    fun directWebChannelEngineProtectsWaaWebViewAndRunsTransportInKotlin() {
        val live = source("src/main/java/com/oai/geminilivetranslate/network/AiStudioWebRealtimeClient.kt")
        val waaHost = source("src/main/java/com/oai/geminilivetranslate/network/AiStudioWaaWebViewHost.kt")
        val transport = source("src/main/java/com/oai/geminilivetranslate/network/AiStudioWebChannelTransport.kt")

        assertTrue(live.contains("2026-12-17-direct-webchannel-bidi-v1"))
        assertTrue(live.contains("AiStudioWaaWebViewHost"))
        assertTrue(live.contains("AiStudioWebChannelTransport"))
        assertTrue(waaHost.contains("RENDERER_PRIORITY_IMPORTANT"))
        assertTrue(transport.contains("BACKCHANNEL_RECONNECT_AFTER_EOF"))
        assertTrue(transport.contains("WEBCHANNEL_HANDSHAKE"))
    }
}
