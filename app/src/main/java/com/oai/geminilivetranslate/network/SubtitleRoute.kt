package com.oai.geminilivetranslate.network

import com.oai.geminilivetranslate.core.AiApiEndpointRules
import com.oai.geminilivetranslate.core.AiApiSettings
import com.oai.geminilivetranslate.core.AiApiSettingsStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Snapshot once per translation. Retries must stay with the selected provider. */
internal class SubtitleRoute(private val settings: AiApiSettings) {
    val proxy = settings.provider == AiApiSettingsStore.PROVIDER_OPENAI
    val provider = if (proxy) "OpenAI-compatible" else "Gemini"
    val model = (if (proxy) settings.proxyModel else settings.geminiModel).trim()
    val timeoutMs = settings.requestTimeoutMs.toLong()

    init {
        require(settings.provider == AiApiSettingsStore.PROVIDER_GEMINI || proxy)
        require(model.isNotBlank()) { "Chưa chọn model $provider" }
    }

    fun body(prompt: String, schema: JSONObject): JSONObject {
        val body = JSONObject().put("model", model)
        if (!proxy) {
            return body.put("store", false).put("input", prompt)
                .put("response_format", JSONObject().put("type", "text")
                    .put("mime_type", "application/json").put("schema", schema))
        }
        // Supply the same contract to proxies that lack response_format support.
        val instructions = "Chỉ trả về một đối tượng JSON hợp lệ theo JSON Schema sau, không dùng Markdown.\n$schema"
        return body.put("temperature", settings.temperature)
            .put("stream", settings.streamingEnabled)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", instructions))
                .put(JSONObject().put("role", "user").put("content", prompt)))
    }

    fun request(body: JSONObject, key: String): Request {
        val builder = Request.Builder()
        if (proxy) {
            val endpoint = AiApiEndpointRules.proxyChatEndpoint(settings.proxyUrl)
            require(endpoint.startsWith("https://")) { "URL OpenAI-compatible phải dùng HTTPS" }
            builder.url(endpoint)
            if (key.isNotBlank()) builder.header("Authorization", "Bearer $key")
            if (body.optBoolean("stream")) builder.header("Accept", "text/event-stream")
        } else {
            require(key.isNotBlank()) { "Chưa có Gemini API Key" }
            builder.url(INTERACTIONS_ENDPOINT).header("x-goog-api-key", key)
        }
        return builder.post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
    }

    companion object {
        const val INTERACTIONS_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/interactions"
    }
}

internal object ProxySubtitleResponse {
    data class Output(val text: String, val usage: JSONObject?, val id: String?)

    fun parse(body: String): Output {
        val stream = body.trimStart().let { it.startsWith("data:") || it.startsWith(":") || it.startsWith("event:") }
        val chunks = if (stream) body.lineSequence().map { it.trim() }
            .filter { it.startsWith("data:") }.map { it.removePrefix("data:").trim() }
            .takeWhile { it != "[DONE]" }.filter { it.isNotEmpty() }
        else sequenceOf(body)
        var id: String? = null
        var usage: JSONObject? = null
        val text = StringBuilder()
        for (chunk in chunks) {
            val root = runCatching { JSONObject(chunk) }.getOrNull()
                ?: error("Proxy trả về dữ liệu không hợp lệ")
            check(!root.has("error") || root.isNull("error")) { "Proxy báo lỗi khi dịch phụ đề" }
            if (id == null) id = root.optString("id").takeIf { it.isNotBlank() }
            root.optJSONObject("usage")?.let { usage = it }
            val choice = root.optJSONArray("choices")?.optJSONObject(0) ?: continue
            when (choice.optString("finish_reason")) {
                "length" -> error("Proxy đã đạt giới hạn độ dài bản dịch")
                "content_filter" -> error("Proxy đã lọc nội dung bản dịch")
            }
            val message = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: continue
            when (val content = message.opt("content")) {
                is String -> text.append(content)
                is JSONArray -> for (index in 0 until content.length()) {
                    content.optJSONObject(index)?.optString("text")?.let { text.append(it) }
                }
            }
        }
        val raw = text.toString().trim()
        val json = if (raw.startsWith("```") && raw.endsWith("```")) {
            raw.substringAfter('\n').removeSuffix("```").trim()
        } else raw
        check(json.isNotBlank()) { "Proxy không trả nội dung bản dịch" }
        return Output(json, usage, id)
    }
}
