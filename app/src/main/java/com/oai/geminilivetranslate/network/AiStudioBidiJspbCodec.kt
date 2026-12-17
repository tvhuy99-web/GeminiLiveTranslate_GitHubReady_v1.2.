package com.oai.geminilivetranslate.network

import org.json.JSONArray
import org.json.JSONObject
import java.util.TimeZone

/**
 * Pure Kotlin JSPB + WebChannel codec for Google AI Studio's private
 * `/v1/bidiGenerateContent` protocol.
 *
 * Covers all 3 Live modes on a single wire engine:
 *  - Live Screen Description (`models/gemini-live-1`, AUDIO + MediaResolution + optional proactiveVideo)
 *  - Live Translate (`models/gemini-4-live-translate`, AUDIO + 31-slot TranslationConfig)
 *  - Live Transcribe (`models/gemini-transcribe-live-1`, TEXT + interimInputTranscription)
 */
internal object AiStudioBidiJspbCodec {
    const val MODEL_LIVE_SCREEN = "gemini-live-1"
    const val MODEL_LIVE_TRANSLATE = "gemini-4-live-translate"
    const val MODEL_LIVE_TRANSCRIBE = "gemini-transcribe-live-1"
    const val DEFAULT_VOICE = "Zephyr"

    enum class LiveProfile {
        SCREEN_DESCRIPTION,
        TRANSLATE,
        TRANSCRIBE,
    }

    data class SetupSpec(
        val profile: LiveProfile,
        val modelId: String,
        val targetLanguage: String,
        val systemInstruction: String? = null,
        val voiceName: String? = null,
        val proactiveVideo: Boolean = false,
        val resumptionToken: String? = null,
        val timezone: String = TimeZone.getDefault().id.ifBlank { "Asia/Ho_Chi_Minh" },
        val echoTargetLanguage: Boolean = false,
    )

    sealed class ServerEvent {
        data object SetupComplete : ServerEvent()
        data class ModelText(val text: String, val isThought: Boolean = false) : ServerEvent()
        data class ModelAudio(val mimeType: String, val base64Data: String) : ServerEvent()
        data class InputTranscription(val text: String, val finished: Boolean = false) : ServerEvent()
        data class OutputTranscription(val text: String, val finished: Boolean = false) : ServerEvent()
        data class InterimInputTranscription(val text: String) : ServerEvent()
        data object TurnComplete : ServerEvent()
        data object GenerationComplete : ServerEvent()
        data object Interrupted : ServerEvent()
        data class GoAway(val timeLeftSeconds: Long?, val raw: String) : ServerEvent()
        data class SessionResumption(val token: String?, val resumable: Boolean) : ServerEvent()
        data class RpcError(val code: Int, val message: String, val httpStatus: Int, val rawJson: String = "") : ServerEvent()
        data class Control(val kind: String) : ServerEvent()
        data class Unknown(val summary: String) : ServerEvent()
    }

    data class BackchannelEnvelope(
        val serverAid: Long,
        val events: List<ServerEvent>,
        val rawSnippet: String,
    )

    data class FramedParseResult(
        val frames: List<String>,
        val remaining: String,
    )

    fun canonicalModelPath(modelId: String): String {
        val clean = modelId.trim().removePrefix("models/")
        return "models/$clean"
    }

    fun buildSetupBindingPrompt(spec: SetupSpec): String {
        val parts = mutableListOf(canonicalModelPath(spec.modelId))
        val sys = spec.systemInstruction?.trim()
        if (!sys.isNullOrEmpty()) {
            parts.add(sys)
        }
        return parts.joinToString(" ")
    }

    /**
     * Builds the `setup` JSPB array (placed at outer index 6 / protobuf field 7).
     */
    fun buildSetupArray(spec: SetupSpec): JSONArray {
        val setup = JSONArray()
        setSlot(setup, 0, canonicalModelPath(spec.modelId))
        setSlot(setup, 1, buildGenerationConfig(spec))

        val sys = spec.systemInstruction?.trim()
        if (!sys.isNullOrEmpty()) {
            // [[[null, "<TEXT>"]]]
            val part = JSONArray().put(JSONObject.NULL).put(sys)
            val parts = JSONArray().put(part)
            val content = JSONArray().put(parts)
            setSlot(setup, 2, content)
        }

        // Field 7 (index 6): sessionResumption — Live conversation uses [] when no token; Live Translate omits when no token
        val token = spec.resumptionToken?.trim()
        if (!token.isNullOrEmpty()) {
            setSlot(setup, 6, JSONArray().put(token))
        } else if (spec.profile == LiveProfile.SCREEN_DESCRIPTION) {
            setSlot(setup, 6, JSONArray())
        }

        // Field 8 (index 7): contextWindowCompression — omitted for Live Translate per protocol spec
        if (spec.profile != LiveProfile.TRANSLATE) {
            val compression = JSONArray()
                .put(104857)
                .put(JSONArray().put(52428))
            setSlot(setup, 7, compression)
        }

        // Field 10 (index 9): inputAudioTranscription
        setSlot(setup, 9, JSONArray())

        // Field 11 (index 10): fixed empty array
        setSlot(setup, 10, JSONArray())

        // Field 12 (index 11): ProactivityConfig [proactiveAudio, proactiveVideo]
        if (spec.profile == LiveProfile.SCREEN_DESCRIPTION && spec.proactiveVideo) {
            val proactivity = JSONArray().put(JSONObject.NULL).put(1)
            setSlot(setup, 11, proactivity)
        }

        // Field 16 (index 15): timezone [null, null, null, null, [zone]]
        val tz = JSONArray()
            .put(JSONObject.NULL)
            .put(JSONObject.NULL)
            .put(JSONObject.NULL)
            .put(JSONObject.NULL)
            .put(JSONArray().put(spec.timezone))
        setSlot(setup, 15, tz)

        return setup
    }

    private fun buildGenerationConfig(spec: SetupSpec): JSONArray {
        val cfg = JSONArray()
        when (spec.profile) {
            LiveProfile.SCREEN_DESCRIPTION -> {
                // 18-slot Live conversation configuration
                setSlot(cfg, 14, JSONArray().put(3)) // AUDIO
                val voice = spec.voiceName?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_VOICE
                setSlot(cfg, 15, buildSpeechConfig(voice, languageCode = null))
                // Thinking config: [1, null, null, 4] (MINIMAL)
                val thinking = JSONArray()
                    .put(1)
                    .put(JSONObject.NULL)
                    .put(JSONObject.NULL)
                    .put(4)
                setSlot(cfg, 16, thinking)
                // MediaResolution: 2 = MEDIUM
                setSlot(cfg, 17, 2)
            }

            LiveProfile.TRANSLATE -> {
                // 31-slot Live Translate configuration (NO MediaResolution, NO thinking)
                setSlot(cfg, 13, 0)
                setSlot(cfg, 14, JSONArray().put(3)) // AUDIO
                val voice = spec.voiceName?.trim()?.takeIf { it.isNotEmpty() }
                if (voice != null) {
                    setSlot(cfg, 15, buildSpeechConfig(voice, languageCode = spec.targetLanguage))
                }
                val translationConfig = JSONArray()
                    .put(if (spec.echoTargetLanguage) 1 else 0)
                    .put(spec.targetLanguage)
                setSlot(cfg, 30, translationConfig)
            }

            LiveProfile.TRANSCRIBE -> {
                // Live Transcribe: TEXT only, no voice, no MediaResolution, no thinking
                setSlot(cfg, 14, JSONArray().put(1)) // TEXT
            }
        }
        return cfg
    }

    private fun buildSpeechConfig(voice: String, languageCode: String?): JSONArray {
        val voiceConfig = if (voice.startsWith("voice_") || voice.startsWith("voicekey_")) {
            JSONArray()
                .put(JSONObject.NULL)
                .put(JSONObject.NULL)
                .put(JSONObject.NULL)
                .put(JSONObject.NULL)
                .put(voice)
        } else {
            JSONArray().put(JSONArray().put(voice))
        }
        val speech = JSONArray().put(voiceConfig)
        val lang = languageCode?.trim()
        if (!lang.isNullOrEmpty()) {
            speech.put(lang)
        }
        return speech
    }

    fun encodeSetupWire(setupArray: JSONArray, waaProof: String): String {
        val wire = JSONArray()
        setSlot(wire, 5, waaProof)
        setSlot(wire, 6, setupArray)
        return wire.toString()
    }

    fun encodeRealtimeAudioWire(
        base64Pcm: String,
        waaProof: String,
        mimeType: String = "audio/pcm;rate=16000",
    ): String {
        val realtime = JSONArray()
        setSlot(realtime, 1, JSONArray().put(mimeType).put(base64Pcm))
        val wire = JSONArray()
        setSlot(wire, 2, realtime)
        setSlot(wire, 5, waaProof)
        return wire.toString()
    }

    fun encodeRealtimeImageWire(
        base64Jpeg: String,
        waaProof: String,
        mimeType: String = "image/jpeg",
    ): String {
        val realtime = JSONArray()
        setSlot(realtime, 3, JSONArray().put(mimeType).put(base64Jpeg))
        val wire = JSONArray()
        setSlot(wire, 2, realtime)
        setSlot(wire, 5, waaProof)
        return wire.toString()
    }

    fun encodeRealtimeTextWire(text: String, waaProof: String): String {
        val realtime = JSONArray()
        setSlot(realtime, 4, text)
        val wire = JSONArray()
        setSlot(wire, 2, realtime)
        setSlot(wire, 5, waaProof)
        return wire.toString()
    }

    fun encodeMediaEndWire(waaProof: String): String {
        val realtime = JSONArray()
        setSlot(realtime, 2, 1)
        val wire = JSONArray()
        setSlot(wire, 2, realtime)
        setSlot(wire, 5, waaProof)
        return wire.toString()
    }

    fun encodeClientContentTextWire(
        text: String,
        turnComplete: Boolean,
        waaProof: String,
    ): String {
        val part = JSONArray().put(JSONObject.NULL).put(text)
        val turn = JSONArray().put(JSONArray().put(part)).put("user")
        val turns = JSONArray().put(turn)
        val clientContent = JSONArray().put(turns)
        if (turnComplete) {
            clientContent.put(1)
        }
        val wire = JSONArray()
        setSlot(wire, 1, clientContent)
        setSlot(wire, 5, waaProof)
        return wire.toString()
    }

    /**
     * Normalizes Google's sparse JSPB arrays (e.g. `[,1,,2]`) into standard JSON (`[null,1,null,2]`)
     * without touching characters inside string literals.
     */
    fun normalizeSparseJson(raw: String): String {
        val out = StringBuilder(raw.length + 16)
        var inString = false
        var escaped = false
        var prevNonWs = '\u0000'
        for (i in raw.indices) {
            val ch = raw[i]
            if (inString) {
                out.append(ch)
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                    prevNonWs = '"'
                }
                continue
            }
            when (ch) {
                '"' -> {
                    inString = true
                    out.append(ch)
                    prevNonWs = '"'
                }
                ',' -> {
                    if (prevNonWs == '[' || prevNonWs == ',') {
                        out.append("null")
                    }
                    out.append(',')
                    prevNonWs = ','
                }
                ']' -> {
                    if (prevNonWs == ',') {
                        out.append("null")
                    }
                    out.append(']')
                    prevNonWs = ']'
                }
                else -> {
                    out.append(ch)
                    if (!ch.isWhitespace()) {
                        prevNonWs = ch
                    }
                }
            }
        }
        return out.toString()
    }

    /**
     * Parses WebChannel backchannel `<DECIMAL_UTF16_LENGTH>\n<JSON_TEXT>` frames.
     * Note: Google WebChannel counts length in UTF-16 code units, matching Kotlin `String.length`.
     */
    fun parseLengthPrefixedFrames(buffer: String): FramedParseResult {
        val frames = mutableListOf<String>()
        var cursor = 0
        val len = buffer.length
        while (cursor < len) {
            // Skip leading whitespace/newlines between frames
            while (cursor < len && (buffer[cursor] == '\n' || buffer[cursor] == '\r' || buffer[cursor] == ' ')) {
                cursor++
            }
            if (cursor >= len) break

            val nlIdx = buffer.indexOf('\n', cursor)
            if (nlIdx < 0) break

            val headerStr = buffer.substring(cursor, nlIdx).trim()
            val frameLen = headerStr.toIntOrNull()
            if (frameLen == null || frameLen < 0) {
                // Fallback: if server returned raw unframed JSON (e.g., error body), consume as single frame
                if (buffer[cursor] == '[' || buffer[cursor] == '{') {
                    val rest = buffer.substring(cursor).trim()
                    if (rest.isNotEmpty()) frames.add(rest)
                    cursor = len
                }
                break
            }

            val bodyStart = nlIdx + 1
            val bodyEnd = bodyStart + frameLen
            if (bodyEnd > len) {
                // Incomplete frame; wait for more bytes
                break
            }
            val frameText = buffer.substring(bodyStart, bodyEnd).trim()
            if (frameText.isNotEmpty()) {
                frames.add(frameText)
            }
            cursor = bodyEnd
        }
        val remaining = if (cursor >= len) "" else buffer.substring(cursor)
        return FramedParseResult(frames, remaining)
    }

    /**
     * Extracts SID from handshake body like `[[0,["c","<SID>","",8]]]` (with or without length prefix).
     */
    fun parseHandshakeSid(rawBody: String): String? {
        if (rawBody.isBlank()) return null
        // Do NOT trim trailing newline before length-prefixed framing: Google's WebChannel
        // length header counts the trailing '\n' at the end of the JSON line.
        val parsed = parseLengthPrefixedFrames(rawBody)
        val candidates = if (parsed.frames.isNotEmpty()) {
            parsed.frames
        } else {
            val trimmed = rawBody.trim()
            val nl = trimmed.indexOf('\n')
            if (nl > 0 && trimmed.substring(0, nl).trim().toIntOrNull() != null) {
                listOf(trimmed.substring(nl + 1).trim())
            } else {
                listOf(trimmed)
            }
        }
        for (frame in candidates) {
            val arr = runCatching { JSONArray(normalizeSparseJson(frame)) }.getOrNull() ?: continue
            for (i in 0 until arr.length()) {
                val env = arr.optJSONArray(i) ?: continue
                val payload = env.optJSONArray(1) ?: continue
                if (payload.optString(0) == "c") {
                    val sid = payload.optString(1).trim()
                    if (sid.isNotEmpty()) return sid
                }
            }
        }
        return null
    }

    /**
     * Validates WebChannel forward POST ACK: a 3-integer JSON array (e.g. `[1, 2, 0]`).
     */
    fun isValidForwardAck(rawBody: String): Boolean {
        if (rawBody.isBlank()) return false
        // Forward POST ACKs can be either raw `[1, 2, 0]` or length-prefixed `8\n[0,0,7]\n`.
        val parsed = parseLengthPrefixedFrames(rawBody)
        val candidates = if (parsed.frames.isNotEmpty()) {
            parsed.frames
        } else {
            val trimmed = rawBody.trim()
            val nl = trimmed.indexOf('\n')
            if (nl > 0 && trimmed.substring(0, nl).trim().toIntOrNull() != null) {
                listOf(trimmed.substring(nl + 1).trim())
            } else {
                listOf(trimmed)
            }
        }
        for (candidate in candidates) {
            val arr = runCatching { JSONArray(normalizeSparseJson(candidate)) }.getOrNull() ?: continue
            if (arr.length() == 3 &&
                arr.opt(0) is Number &&
                arr.opt(1) is Number &&
                arr.opt(2) is Number
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Decodes one JSON frame from the backchannel into `[serverAID, events]` envelopes.
     */
    fun decodeBackchannelFrame(frameJson: String): List<BackchannelEnvelope> {
        val normalized = normalizeSparseJson(frameJson.trim())
        if (normalized.isEmpty()) return emptyList()
        val root = runCatching { JSONArray(normalized) }.getOrNull()
        if (root == null) {
            // Possibly a top-level status error object
            val obj = runCatching { JSONObject(normalized) }.getOrNull()
            if (obj != null) {
                val err = decodeStatusObject(obj)
                if (err != null) {
                    return listOf(BackchannelEnvelope(-1L, listOf(err), normalized.take(240)))
                }
            }
            return emptyList()
        }

        val results = mutableListOf<BackchannelEnvelope>()
        for (i in 0 until root.length()) {
            val env = root.optJSONArray(i) ?: continue
            val aid = env.optLong(0, -1L)
            val payload = env.opt(1)
            val events = decodePayload(payload)
            results.add(
                BackchannelEnvelope(
                    serverAid = aid,
                    events = events,
                    rawSnippet = env.toString().take(240),
                ),
            )
        }
        return results
    }

    private fun decodePayload(payload: Any?): List<ServerEvent> {
        if (payload == null || payload === JSONObject.NULL) return emptyList()

        if (payload is String) {
            return listOf(ServerEvent.Control(payload))
        }

        if (payload is JSONObject) {
            val err = decodeStatusObject(payload)
            return if (err != null) listOf(err) else listOf(ServerEvent.Unknown(payload.toString().take(180)))
        }

        if (payload is JSONArray) {
            // Control array like ["noop"], ["stop"], ["close"], ["c", sid, ...]
            val firstStr = payload.optString(0, "")
            if (firstStr == "noop" || firstStr == "stop" || firstStr == "close" || firstStr == "c") {
                return listOf(ServerEvent.Control(firstStr))
            }

            // WebChannel sometimes wraps the business message in a 1-element array `[[...]]`
            // or a JSON-encoded string `[ "[null, []]" ]`
            if (payload.length() == 1) {
                val inner = payload.opt(0)
                if (inner is String) {
                    val trimmed = inner.trim()
                    if (trimmed == "noop" || trimmed == "stop" || trimmed == "close") {
                        return listOf(ServerEvent.Control(trimmed))
                    }
                    if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                        val parsedInner = runCatching {
                            if (trimmed.startsWith("[")) JSONArray(normalizeSparseJson(trimmed))
                            else JSONObject(normalizeSparseJson(trimmed))
                        }.getOrNull()
                        if (parsedInner != null) {
                            return decodePayload(parsedInner)
                        }
                    }
                } else if (inner is JSONArray || inner is JSONObject) {
                    return decodePayload(inner)
                }
            }

            return decodeBusinessMessage(payload)
        }

        return emptyList()
    }

    private fun decodeStatusObject(obj: JSONObject): ServerEvent.RpcError? {
        val sm = obj.optJSONObject("__sm__") ?: return null
        val rawJson = obj.toString().take(600)
        val statusNode = sm.opt("status") ?: sm.opt("error") ?: return null
        val extracted = extractRpcStatus(statusNode)
        val code = extracted?.first ?: -1
        val message = extracted?.second?.ifBlank { "Unknown WebChannel RPC status" }
            ?: "Unknown WebChannel RPC status"
        return ServerEvent.RpcError(code, message, mapRpcCodeToHttp(code), rawJson)
    }

    private fun extractRpcStatus(node: Any?, depth: Int = 0): Pair<Int, String>? {
        if (node == null || node === JSONObject.NULL || depth > 8) return null
        when (node) {
            is String -> {
                val trimmed = node.trim()
                if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                    val parsed = runCatching {
                        if (trimmed.startsWith("[")) JSONArray(normalizeSparseJson(trimmed))
                        else JSONObject(normalizeSparseJson(trimmed))
                    }.getOrNull()
                    if (parsed != null) return extractRpcStatus(parsed, depth + 1)
                }
                return null
            }
            is JSONObject -> {
                val codeVal = when {
                    node.has("code") && !node.isNull("code") -> node.optInt("code", -1)
                    node.has("1") && !node.isNull("1") -> node.optInt("1", -1)
                    else -> -1
                }
                val msgVal = when {
                    node.has("message") && !node.isNull("message") -> node.optString("message", "")
                    node.has("2") && !node.isNull("2") -> node.optString("2", "")
                    else -> ""
                }
                if (codeVal >= 0 || msgVal.isNotBlank()) {
                    return Pair(codeVal, msgVal)
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val nested = extractRpcStatus(node.opt(k), depth + 1)
                    if (nested != null) return nested
                }
                return null
            }
            is JSONArray -> {
                if (node.length() == 0) return null
                val first = node.opt(0)
                if (first is Number) {
                    val msg = if (node.length() > 1 && !node.isNull(1)) node.optString(1, "") else ""
                    return Pair(first.toInt(), msg)
                }
                if (first is String && first.trim().toIntOrNull() != null && node.length() >= 2) {
                    val msg = if (!node.isNull(1)) node.optString(1, "") else ""
                    return Pair(first.trim().toInt(), msg)
                }
                for (i in 0 until node.length()) {
                    val nested = extractRpcStatus(node.opt(i), depth + 1)
                    if (nested != null) return nested
                }
                return null
            }
            else -> return null
        }
    }

    private fun decodeBusinessMessage(msg: JSONArray): List<ServerEvent> {
        val events = mutableListOf<ServerEvent>()

        // Index 1: setupComplete
        if (msg.length() > 1 && !msg.isNull(1)) {
            events.add(ServerEvent.SetupComplete)
        }

        // Index 2: serverContent
        val serverContent = msg.optJSONArray(2)
        if (serverContent != null) {
            // 0: modelContent -> index 0 is repeated Part
            val modelContent = serverContent.optJSONArray(0)
            val parts = modelContent?.optJSONArray(0)
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONArray(i) ?: continue
                    val isThought = part.optInt(12, 0) == 1 || part.optBoolean(12, false)
                    val text = part.optString(1, "")
                    if (text.isNotEmpty() && !part.isNull(1)) {
                        events.add(ServerEvent.ModelText(text, isThought))
                    }
                    val inlineData = part.optJSONArray(2)
                    if (inlineData != null) {
                        val mime = inlineData.optString(0, "")
                        val data = inlineData.optString(1, "")
                        if (data.isNotEmpty() && mime.startsWith("audio/")) {
                            events.add(ServerEvent.ModelAudio(mime, data))
                        }
                    }
                }
            }

            // 5: inputTranscription [text, finished, durationMs, lang]
            val inputTx = serverContent.optJSONArray(5)
            if (inputTx != null && !inputTx.isNull(0)) {
                val txText = inputTx.optString(0, "")
                val finished = inputTx.optInt(1, 0) == 1 || inputTx.optBoolean(1, false)
                if (txText.isNotEmpty()) {
                    events.add(ServerEvent.InputTranscription(txText, finished))
                }
            }

            // 6: outputTranscription [text, finished, durationMs, lang]
            val outputTx = serverContent.optJSONArray(6)
            if (outputTx != null && !outputTx.isNull(0)) {
                val txText = outputTx.optString(0, "")
                val finished = outputTx.optInt(1, 0) == 1 || outputTx.optBoolean(1, false)
                if (txText.isNotEmpty()) {
                    events.add(ServerEvent.OutputTranscription(txText, finished))
                }
            }

            // 10: interimInputTranscription (Live Transcribe)
            val interimTx = serverContent.optJSONArray(10)
            if (interimTx != null && !interimTx.isNull(0)) {
                val txText = interimTx.optString(0, "")
                if (txText.isNotEmpty()) {
                    events.add(ServerEvent.InterimInputTranscription(txText))
                }
            }

            // 2: interrupted
            if (serverContent.length() > 2 && !serverContent.isNull(2)) {
                val v = serverContent.opt(2)
                if (v == true || (v is Number && v.toInt() != 0)) {
                    events.add(ServerEvent.Interrupted)
                }
            }

            // 4: generationComplete
            if (serverContent.length() > 4 && !serverContent.isNull(4)) {
                val v = serverContent.opt(4)
                if (v == true || (v is Number && v.toInt() != 0)) {
                    events.add(ServerEvent.GenerationComplete)
                }
            }

            // 1: turnComplete
            if (serverContent.length() > 1 && !serverContent.isNull(1)) {
                val v = serverContent.opt(1)
                if (v == true || (v is Number && v.toInt() != 0)) {
                    events.add(ServerEvent.TurnComplete)
                }
            }
        }

        // Index 6: goAway -> sub index 0 is Duration [seconds, nanos?]
        val goAway = msg.optJSONArray(6)
        if (goAway != null) {
            val dur = goAway.optJSONArray(0)
            val seconds = dur?.optLong(0, -1L)?.takeIf { it >= 0L }
            events.add(ServerEvent.GoAway(seconds, goAway.toString().take(120)))
        }

        // Index 7: sessionResumption -> [token, resumable]
        val resumption = msg.optJSONArray(7)
        if (resumption != null) {
            val token = if (resumption.isNull(0)) null else resumption.optString(0, "").ifBlank { null }
            val resumableVal = resumption.opt(1)
            val resumable = resumableVal == true || (resumption.length() > 1 && resumption.optInt(1, 0) != 0)
            events.add(ServerEvent.SessionResumption(token, resumable))
        }

        if (events.isEmpty()) {
            events.add(ServerEvent.Unknown(msg.toString().take(180)))
        }
        return events
    }

    fun mapRpcCodeToHttp(code: Int): Int = when {
        code in 400..599 -> code
        else -> when (code) {
        3, 9, 11 -> 400
        16 -> 401
        7 -> 403
        5 -> 404
        6, 10 -> 409
        8 -> 429
        2, 13, 15 -> 500
        12 -> 501
        14 -> 503
        4 -> 504
        else -> 502
        }
    }

    private fun setSlot(array: JSONArray, index: Int, value: Any?) {
        while (array.length() < index) {
            array.put(JSONObject.NULL)
        }
        array.put(index, value ?: JSONObject.NULL)
    }
}
