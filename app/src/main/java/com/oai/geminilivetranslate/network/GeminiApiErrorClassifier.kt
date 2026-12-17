package com.oai.geminilivetranslate.network

object GeminiApiErrorClassifier {
    private val httpCodePattern = Regex("""\bHTTP(?:=|\s+)(\d{3})\b""", RegexOption.IGNORE_CASE)

    fun httpCode(error: Throwable?): Int? {
        var current = error
        val visited = HashSet<Throwable>()
        while (current != null && visited.add(current)) {
            val match = httpCodePattern.find(current.message.orEmpty())
            if (match != null) return match.groupValues[1].toIntOrNull()
            current = current.cause
        }
        return null
    }

    fun requiresKeyFailover(error: Throwable?): Boolean =
        httpCode(error) in setOf(401, 403, 429)

    fun formatUserMessage(error: Throwable, fallbackPrefix: String = "Lỗi Gemini"): String {
        val raw = error.message.orEmpty().ifBlank { error.javaClass.simpleName }
        return formatUserMessage(raw, fallbackPrefix)
    }

    fun formatUserMessage(rawMessage: String, fallbackPrefix: String = "Lỗi Gemini"): String {
        val raw = rawMessage.trim()
        if (raw.isBlank()) return "$fallbackPrefix: Không rõ nguyên nhân"
        val lower = raw.lowercase()
        return when {
            "đã vượt giới hạn lượt dùng" in lower ||
                "api key không hợp lệ" in lower ||
                "chưa có quyền dùng mô hình" in lower ||
                "lỗi kết nối mạng" in lower -> raw
            "rate_limit_exceeded" in lower ||
                "resource_exhausted" in lower ||
                "quota" in lower ||
                "exceeded your current quota" in lower ||
                "http 429" in lower ||
                "http=429" in lower ||
                "429" in lower && "rate" in lower ->
                "Đã vượt giới hạn lượt dùng (quota/rate limit) của API key hiện tại. " +
                    "Hãy đổi API key khác, nâng cấp gói trên Google AI Studio, hoặc chờ reset rồi thử lại.\nChi tiết: $raw"
            "unauthenticated" in lower ||
                "invalid_api_key" in lower ||
                "api_key_invalid" in lower ||
                "api key not valid" in lower ||
                "http 401" in lower ||
                "http=401" in lower ->
                "API key không hợp lệ hoặc đã hết hiệu lực. Hãy kiểm tra lại trong Thiết lập API.\nChi tiết: $raw"
            "permission_denied" in lower ||
                "http 403" in lower ||
                "http=403" in lower ->
                "API key hiện tại chưa có quyền dùng mô hình này.\nChi tiết: $raw"
            "unknownhostexception" in lower ||
                "unable to resolve host" in lower ||
                "connectexception" in lower ||
                "failed to connect" in lower ||
                "sockettimeoutexception" in lower ||
                "timed out" in lower ->
                "Lỗi kết nối mạng hoặc quá thời gian chờ. Hãy kiểm tra Wi-Fi/4G rồi thử lại.\nChi tiết: $raw"
            fallbackPrefix.isNotBlank() && !raw.startsWith(fallbackPrefix, ignoreCase = true) ->
                "$fallbackPrefix: $raw"
            else -> raw
        }
    }
}
