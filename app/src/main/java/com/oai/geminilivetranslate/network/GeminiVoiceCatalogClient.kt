package com.oai.geminilivetranslate.network

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import com.oai.geminilivetranslate.core.SessionLogger
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class GeminiVoiceOption(
    val id: String,
    val displayName: String,
    val languageCode: String = "",
    val gender: String = "",
    val accent: String = "",
    val description: String = "",
) {
    fun subtitle(): String = listOf(gender, accent, languageCode, description)
        .map(String::trim)
        .filter(String::isNotBlank)
        .joinToString(" • ")
}

data class VoiceLanguageOption(
    val code: String,
    val label: String,
    val sampleText: String,
)

object GeminiVoiceCatalogClient {
    private const val HOST = "generativelanguage.googleapis.com"
    private const val TAG = "GeminiVoiceCatalog"

    val SUPPORTED_LANGUAGES: List<VoiceLanguageOption> = listOf(
        VoiceLanguageOption("vi-VN", "Tiếng Việt (vi-VN)", "Xin chào, đây là giọng đọc thử của tôi."),
        VoiceLanguageOption("en-US", "Tiếng Anh - Mỹ (en-US)", "Hello, this is a quick sample of my voice."),
        VoiceLanguageOption("en-GB", "Tiếng Anh - Anh (en-GB)", "Hello, this is a quick sample of my voice."),
        VoiceLanguageOption("ja-JP", "Tiếng Nhật (ja-JP)", "こんにちは、これは音声のサンプルです。"),
        VoiceLanguageOption("ko-KR", "Tiếng Hàn (ko-KR)", "안녕하세요, 제 목소리 샘플입니다."),
        VoiceLanguageOption("zh-CN", "Tiếng Trung (zh-CN)", "你好，这是我的声音试听样本。"),
        VoiceLanguageOption("fr-FR", "Tiếng Pháp (fr-FR)", "Bonjour, ceci est un extrait de ma voix."),
        VoiceLanguageOption("de-DE", "Tiếng Đức (de-DE)", "Hallo, dies ist eine kurze Hörprobe meiner Stimme."),
        VoiceLanguageOption("es-ES", "Tiếng Tây Ban Nha (es-ES)", "Hola, esta es una breve muestra de mi voz."),
        VoiceLanguageOption("th-TH", "Tiếng Thái (th-TH)", "สวัสดี นี่คือตัวอย่างเสียงของฉัน"),
        VoiceLanguageOption("id-ID", "Tiếng Indonesia (id-ID)", "Halo, ini adalah contoh suara saya."),
        VoiceLanguageOption("ru-RU", "Tiếng Nga (ru-RU)", "Привет, это короткий образец моего голоса."),
        VoiceLanguageOption("pt-BR", "Tiếng Bồ Đào Nha (pt-BR)", "Olá, esta é uma amostra da minha voz."),
        VoiceLanguageOption("hi-IN", "Tiếng Hindi (hi-IN)", "नमस्ते, यह मेरी आवाज़ का एक नमूना है।"),
        VoiceLanguageOption("ar-XA", "Tiếng Ả Rập (ar-XA)", "مرحباً، هذه عينة قصيرة من صوتي."),
        VoiceLanguageOption("all", "Tất cả ngôn ngữ", "Xin chào, đây là giọng đọc thử của tôi."),
    )

    val BUILTIN_VOICES: List<GeminiVoiceOption> = listOf(
        GeminiVoiceOption("Fola", "Fola", description = "Mặc định Gemini 4 Live"),
        GeminiVoiceOption("Puck", "Puck", description = "Tươi sáng, năng động"),
        GeminiVoiceOption("Charon", "Charon", description = "Trầm ấm, rõ ràng"),
        GeminiVoiceOption("Kore", "Kore", description = "Tự nhiên, dứt khoát"),
        GeminiVoiceOption("Fenrir", "Fenrir", description = "Mạnh mẽ, biểu cảm"),
        GeminiVoiceOption("Aoede", "Aoede", description = "Nhẹ nhàng, truyền cảm"),
        GeminiVoiceOption("Leda", "Leda", description = "Trẻ trung, dễ nghe"),
        GeminiVoiceOption("Orus", "Orus", description = "Ổn định, điềm tĩnh"),
        GeminiVoiceOption("Zephyr", "Zephyr", description = "Sáng, nhanh nhẹn"),
        GeminiVoiceOption("Callirrhoe", "Callirrhoe", description = "Thoải mái, tự nhiên"),
        GeminiVoiceOption("Autonoe", "Autonoe", description = "Sáng rõ, thân thiện"),
        GeminiVoiceOption("Enceladus", "Enceladus", description = "Êm dịu, ấm áp"),
        GeminiVoiceOption("Iapetus", "Iapetus", description = "Rõ nét, mạch lạc"),
        GeminiVoiceOption("Umbriel", "Umbriel", description = "Nhẹ nhàng, dễ chịu"),
        GeminiVoiceOption("Algieba", "Algieba", description = "Mượt mà, cân bằng"),
        GeminiVoiceOption("Despina", "Despina", description = "Mềm mại, rõ chữ"),
        GeminiVoiceOption("Erinome", "Erinome", description = "Trong trẻo, chính xác"),
        GeminiVoiceOption("Algenib", "Algenib", description = "Trầm, chắc giọng"),
        GeminiVoiceOption("Rasalgethi", "Rasalgethi", description = "Giàu thông tin, điềm đạm"),
        GeminiVoiceOption("Laomedeia", "Laomedeia", description = "Vui tươi, linh hoạt"),
        GeminiVoiceOption("Achernar", "Achernar", description = "Nhẹ, êm tai"),
        GeminiVoiceOption("Alnilam", "Alnilam", description = "Vững vàng, dứt khoát"),
        GeminiVoiceOption("Schedar", "Schedar", description = "Đều nhịp, rõ ràng"),
        GeminiVoiceOption("Gacrux", "Gacrux", description = "Chín chắn, tự tin"),
        GeminiVoiceOption("Pulcherrima", "Pulcherrima", description = "Thẳng thắn, sáng rõ"),
        GeminiVoiceOption("Achird", "Achird", description = "Thân thiện, gần gũi"),
        GeminiVoiceOption("Zubenelgenubi", "Zubenelgenubi", description = "Tự nhiên, đời thường"),
        GeminiVoiceOption("Vindemiatrix", "Vindemiatrix", description = "Dịu dàng, chậm rãi"),
        GeminiVoiceOption("Sadachbia", "Sadachbia", description = "Sôi nổi, rõ ràng"),
        GeminiVoiceOption("Sadaltager", "Sadaltager", description = "Chuyên nghiệp, điềm tĩnh"),
        GeminiVoiceOption("Sulafat", "Sulafat", description = "Ấm áp, thân thiện"),
    )

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    fun sampleTextFor(languageCode: String): String =
        SUPPORTED_LANGUAGES.firstOrNull { it.code.equals(languageCode, ignoreCase = true) }?.sampleText
            ?: SUPPORTED_LANGUAGES.first().sampleText

    fun fetchVoices(
        apiKey: String?,
        languageCode: String,
        logger: SessionLogger? = null,
    ): List<GeminiVoiceOption> {
        val key = apiKey?.trim().orEmpty()
        if (key.isBlank()) return BUILTIN_VOICES
        val urlBuilder = HttpUrl.Builder()
            .scheme("https")
            .host(HOST)
            .addPathSegments("v1beta/voices")
            .addQueryParameter("type", "prebuilt")
            .addQueryParameter("page_size", "100")
        if (languageCode.isNotBlank() && !languageCode.equals("all", ignoreCase = true)) {
            urlBuilder.addQueryParameter("language_code", languageCode)
        }
        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("x-goog-api-key", key)
            .get()
            .build()
        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    logger?.log(1, TAG, "Không tải được danh sách giọng HTTP=${response.code}")
                    return@runCatching BUILTIN_VOICES
                }
                val parsed = parseVoicesResponse(body)
                if (parsed.isEmpty()) BUILTIN_VOICES else mergeWithBuiltins(parsed)
            }
        }.getOrElse { error ->
            logger?.log(1, TAG, "Lỗi tải danh sách giọng: ${error.message}", error)
            BUILTIN_VOICES
        }
    }

    internal fun parseVoicesResponse(rawJson: String): List<GeminiVoiceOption> {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val array = root.optJSONArray("voices") ?: return emptyList()
        val out = ArrayList<GeminiVoiceOption>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val rawId = item.optString("id")
                .ifBlank { item.optString("name").removePrefix("voices/") }
                .trim()
            if (rawId.isBlank()) continue
            val display = item.optString("display_name")
                .ifBlank { item.optString("displayName") }
                .ifBlank { rawId }
                .trim()
            val lang = item.optString("language_code")
                .ifBlank { item.optString("languageCode") }
                .trim()
            val gender = item.optString("gender").trim()
            val accent = item.optString("accent").trim()
            val desc = item.optString("description").trim()
            out.add(GeminiVoiceOption(rawId, display, lang, gender, accent, desc))
        }
        return out
    }

    private fun mergeWithBuiltins(remote: List<GeminiVoiceOption>): List<GeminiVoiceOption> {
        val seen = LinkedHashMap<String, GeminiVoiceOption>()
        for (voice in remote) {
            seen.putIfAbsent(voice.id.lowercase(), voice)
        }
        for (voice in BUILTIN_VOICES) {
            seen.putIfAbsent(voice.id.lowercase(), voice)
        }
        return seen.values.toList()
    }

    class VoicePreviewPlayer(
        context: Context,
        private val logger: SessionLogger,
    ) {
        private val cacheDir = File(context.applicationContext.cacheDir, "voice_previews").apply { mkdirs() }
        private val cancelled = AtomicBoolean(false)
        @Volatile private var activeTrack: AudioTrack? = null
        @Volatile private var activeSocket: WebSocket? = null
        @Volatile private var activeStudio: AiStudioWebRealtimeClient? = null

        fun stop() {
            cancelled.set(true)
            runCatching { activeSocket?.close(1000, "preview-stop") }
            activeSocket = null
            runCatching { activeStudio?.close(false) }
            activeStudio = null
            val track = activeTrack
            activeTrack = null
            if (track != null) {
                runCatching { track.stop() }
                runCatching { track.release() }
            }
        }

        fun preview(
            voiceId: String,
            languageCode: String,
            apiKey: String?,
            useAiStudio: Boolean,
        ): Result<Unit> {
            stop()
            cancelled.set(false)
            val cleanVoice = voiceId.trim()
            if (cleanVoice.isBlank()) return Result.failure(IllegalArgumentException("Chưa chọn giọng để nghe thử"))
            val cacheFile = cacheFileFor(cleanVoice, languageCode)
            val cachedBytes = runCatching {
                if (cacheFile.isFile && cacheFile.length() > 1600L) cacheFile.readBytes() else null
            }.getOrNull()
            val pcm = cachedBytes ?: run {
                val fetched = if (!useAiStudio && !apiKey.isNullOrBlank()) {
                    fetchPreviewViaApi(cleanVoice, languageCode, apiKey)
                } else if (!apiKey.isNullOrBlank()) {
                    fetchPreviewViaApi(cleanVoice, languageCode, apiKey)
                } else {
                    fetchPreviewViaAiStudio(cleanVoice, languageCode)
                }
                if (fetched.isEmpty()) {
                    return Result.failure(IllegalStateException("Không nhận được âm thanh nghe thử cho giọng $cleanVoice"))
                }
                runCatching { cacheFile.writeBytes(fetched) }
                fetched
            }
            if (cancelled.get()) return Result.success(Unit)
            return runCatching { playPcm24k(pcm) }
        }

        private fun cacheFileFor(voiceId: String, languageCode: String): File {
            val safeVoice = voiceId.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val safeLang = languageCode.replace(Regex("[^A-Za-z0-9._-]"), "_")
            return File(cacheDir, "${safeVoice}_${safeLang}.pcm")
        }

        private fun fetchPreviewViaApi(voiceId: String, languageCode: String, apiKey: String): ByteArray {
            val sample = sampleTextFor(languageCode)
            val pcmOut = ByteArrayOutputStream()
            val done = CountDownLatch(1)
            val url = HttpUrl.Builder()
                .scheme("https")
                .host(HOST)
                .addPathSegments("ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent")
                .addQueryParameter("key", apiKey.trim())
                .build()
            val setup = JSONObject().put(
                "setup",
                JSONObject()
                    .put("model", "models/${GeminiScreenDescriptionLiveClient.MODEL}")
                    .put(
                        "generationConfig",
                        JSONObject()
                            .put("responseModalities", JSONArray().put("AUDIO"))
                            .put(
                                "speechConfig",
                                JSONObject().put(
                                    "voiceConfig",
                                    JSONObject().put(
                                        "prebuiltVoiceConfig",
                                        JSONObject().put("voiceName", voiceId),
                                    ),
                                ),
                            ),
                    )
                    .put(
                        "systemInstruction",
                        JSONObject().put(
                            "parts",
                            JSONArray().put(
                                JSONObject().put(
                                    "text",
                                    "Read the exact sentence provided by the user aloud once, clearly and naturally, without adding any extra words.",
                                ),
                            ),
                        ),
                    ),
            ).toString()
            val trigger = JSONObject().put(
                "realtimeInput",
                JSONObject().put("text", sample),
            ).toString()

            val socket = httpClient.newWebSocket(
                Request.Builder().url(url).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(setup)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleMessage(webSocket, text)
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        handleMessage(webSocket, bytes.utf8())
                    }

                    private fun handleMessage(webSocket: WebSocket, payload: String) {
                        if (cancelled.get()) {
                            done.countDown()
                            return
                        }
                        val root = runCatching { JSONObject(payload) }.getOrNull() ?: return
                        if (root.has("setupComplete")) {
                            webSocket.send(trigger)
                            return
                        }
                        val sc = root.optJSONObject("serverContent") ?: return
                        val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts")
                        if (parts != null) {
                            for (i in 0 until parts.length()) {
                                val inline = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                                val mime = inline.optString("mimeType").lowercase()
                                val b64 = inline.optString("data")
                                if (mime.startsWith("audio/pcm") && b64.isNotBlank()) {
                                    val chunk = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
                                    if (chunk != null && chunk.isNotEmpty()) {
                                        synchronized(pcmOut) { pcmOut.write(chunk) }
                                    }
                                }
                            }
                        }
                        if (sc.optBoolean("turnComplete", false)) {
                            done.countDown()
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        done.countDown()
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        done.countDown()
                    }
                },
            )
            activeSocket = socket
            done.await(12, TimeUnit.SECONDS)
            runCatching { socket.close(1000, "preview-done") }
            if (activeSocket === socket) activeSocket = null
            return synchronized(pcmOut) { pcmOut.toByteArray() }
        }

        private fun fetchPreviewViaAiStudio(voiceId: String, languageCode: String): ByteArray {
            val sample = sampleTextFor(languageCode)
            val pcmOut = ByteArrayOutputStream()
            val done = CountDownLatch(1)
            val errorRef = AtomicReference<Throwable?>(null)
            val client = AiStudioWebRealtimeClient(
                targetLanguage = languageCode.substringBefore('-').ifBlank { "vi" },
                operationMode = GeminiLiveClient.OperationMode.TRANSLATE,
                logger = logger,
                maxQueuedWireBytes = 256L * 1024L,
                screenDescription = true,
                screenDescriptionPrompt = "Đọc to nguyên văn đúng một lần câu sau và dừng ngay, không thêm lời nào khác: $sample",
                voiceName = voiceId,
                listener = object : GeminiLiveClient.Listener {
                    override fun onSetupComplete() = Unit
                    override fun onText(text: String) = Unit
                    override fun onAudio(pcm24kMono: ByteArray) {
                        if (!cancelled.get() && pcm24kMono.isNotEmpty()) {
                            synchronized(pcmOut) { pcmOut.write(pcm24kMono) }
                        }
                    }
                    override fun onTurnComplete() {
                        if (synchronized(pcmOut) { pcmOut.size() } > 0) done.countDown()
                    }
                    override fun onError(error: Throwable) {
                        errorRef.set(error)
                        done.countDown()
                    }
                    override fun onClosed(reason: String) {
                        done.countDown()
                    }
                },
            )
            activeStudio = client
            client.connect()
            done.await(18, TimeUnit.SECONDS)
            runCatching { client.close(false) }
            if (activeStudio === client) activeStudio = null
            if (errorRef.get() != null && synchronized(pcmOut) { pcmOut.size() } == 0) {
                logger.log(1, TAG, "Nghe thử AI Studio thất bại: ${errorRef.get()?.message}")
            }
            return synchronized(pcmOut) { pcmOut.toByteArray() }
        }

        private fun playPcm24k(pcm: ByteArray) {
            val minBuf = AudioTrack.getMinBufferSize(
                24_000,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(4096)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(24_000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minBuf, pcm.size))
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            activeTrack = track
            track.write(pcm, 0, pcm.size)
            track.play()
            val durationMs = ((pcm.size / 2L) * 1000L / 24_000L).coerceIn(300L, 12_000L)
            val deadline = System.currentTimeMillis() + durationMs + 150L
            while (!cancelled.get() && System.currentTimeMillis() < deadline) {
                Thread.sleep(60L)
            }
            runCatching { track.stop() }
            runCatching { track.release() }
            if (activeTrack === track) activeTrack = null
        }
    }
}
