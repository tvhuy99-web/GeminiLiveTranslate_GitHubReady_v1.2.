package com.oai.geminilivetranslate.network

import com.oai.geminilivetranslate.core.AiApiSettings
import com.oai.geminilivetranslate.core.AiApiSettingsStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SubtitleRouteTest {
    private val proxy = AiApiSettings(
        provider = AiApiSettingsStore.PROVIDER_OPENAI,
        proxyUrl = "https://example.org/v1/",
        proxyModel = "custom/subtitle",
        geminiModel = "selected-gemini",
        temperature = 0.4,
    )

    @Test fun proxyUsesOnlyProxySettings() {
        val route = SubtitleRoute(proxy)
        val body = route.body("prompt", JSONObject())
        val request = route.request(body, "test-key")
        assertEquals("https://example.org/v1/chat/completions", request.url.toString())
        assertEquals("Bearer test-key", request.header("Authorization"))
        assertNull(request.header("x-goog-api-key"))
        assertEquals("custom/subtitle", body.getString("model"))
        assertEquals(0.4, body.getDouble("temperature"), 0.001)
        assertTrue(body.getBoolean("stream"))
        assertEquals("prompt", body.getJSONArray("messages").getJSONObject(1).getString("content"))
        assertFalse(body.has("input"))
    }

    @Test fun proxyCanBeKeylessAndNonStreaming() {
        val route = SubtitleRoute(proxy.copy(streamingEnabled = false,
            proxyUrl = "https://example.org/v1/chat/completions"))
        val body = route.body("prompt", JSONObject())
        val request = route.request(body, "")
        assertEquals("https://example.org/v1/chat/completions", request.url.toString())
        assertNull(request.header("Authorization"))
        assertNull(request.header("x-goog-api-key"))
        assertFalse(body.getBoolean("stream"))
    }

    @Test fun invalidProxyNeverSelectsGemini() {
        assertThrows(IllegalArgumentException::class.java) { SubtitleRoute(proxy.copy(proxyModel = " ")) }
        assertThrows(IllegalArgumentException::class.java) {
            SubtitleRoute(proxy.copy(proxyUrl = "http://example.org")).request(JSONObject(), "test")
        }
    }

    @Test fun geminiUsesChosenModelAndSchema() {
        val route = SubtitleRoute(proxy.copy(provider = AiApiSettingsStore.PROVIDER_GEMINI))
        val body = route.body("prompt", JSONObject())
        val request = route.request(body, "google-key")
        assertEquals("generativelanguage.googleapis.com", request.url.host)
        assertEquals("google-key", request.header("x-goog-api-key"))
        assertNull(request.header("Authorization"))
        assertEquals("selected-gemini", body.getString("model"))
        assertEquals("prompt", body.getString("input"))
        assertTrue(body.getJSONObject("response_format").has("schema"))
        assertThrows(IllegalArgumentException::class.java) { route.request(body, "") }
    }

    private fun chunk(key: String, part: String) = JSONObject().put("choices", JSONArray().put(
        JSONObject().put(key, JSONObject().put("content", part))
    )).toString()

    @Test fun responseFormatsPreserveJsonAndVietnamese() {
        val json = """{"translations":[{"id":7,"text":"Chào bạn!"}]}"""
        val message = chunk("message", "```json\n$json\n```")
        assertEquals(json, ProxySubtitleResponse.parse(message).text)
        val events = json.chunked(6).joinToString("\n\n") { "data: ${chunk("delta", it)}" }
        assertEquals(json, ProxySubtitleResponse.parse(": ping\n$events\n\ndata: [DONE]\n").text)
        assertThrows(IllegalStateException::class.java) {
            ProxySubtitleResponse.parse("""{"choices":[{"finish_reason":"length"}]}""")
        }
    }
}
