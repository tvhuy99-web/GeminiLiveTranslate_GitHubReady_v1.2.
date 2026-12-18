package com.oai.geminilivetranslate.network

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.oai.geminilivetranslate.GeminiTranslateApp
import com.oai.geminilivetranslate.core.AiStudioWebSessionExecutor
import com.oai.geminilivetranslate.core.SessionLogger
import com.oai.geminilivetranslate.core.SubtitleStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

internal class AiStudioSubtitleTranslationClient(
    context: Context,
    private val logger: SessionLogger,
    private val includeOutputInLogs: Boolean,
    private val model: String,
    private val requestTimeoutMs: Int,
) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var cancelled = false
    @Volatile private var executor: AiStudioWebSessionExecutor? = null

    fun translate(cues: List<SubtitleStore.Cue>): SubtitleTranslationClient.Result {
        require(cues.isNotEmpty()) { "Không có phụ đề để dịch" }
        throwIfCancelled()
        val startedAt = SystemClock.elapsedRealtime()
        val payload = SubtitleTranslationClient.buildCuesPayload(cues)
        val schema = SubtitleTranslationClient.buildSchemaStatic()
        val prompt = buildWebPrompt(payload.toString(), schema.toString())
        val sourceChars = cues.sumOf { it.text.length }

        logger.log(
            2,
            TAG,
            "Bắt đầu dịch toàn bộ phụ đề provider=AI Studio (Web) model=$model cues=${cues.size} sourceChars=$sourceChars promptChars=${prompt.length}",
        )

        val exec = createAndAwaitReady()
        throwIfCancelled()
        selectModel(exec)
        throwIfCancelled()

        val webResult = generateAndAwait(exec, prompt)
        val output = webResult.modelText.trim()
        if (output.isBlank()) error("AI Studio không trả nội dung bản dịch phụ đề")
        if (includeOutputInLogs) {
            logger.log(3, TAG, "AI Studio subtitle output preview=${output.replace('\n', ' ').take(1500)}")
        }

        val items = SubtitleTranslationClient.parseAndValidateStatic(output, cues, logger)
        val elapsedMs = SystemClock.elapsedRealtime() - startedAt
        logger.log(
            2,
            TAG,
            "Dịch phụ đề hợp lệ provider=AI Studio (Web) model=$model cues=${items.size}/${cues.size} translatedChars=${items.sumOf { it.text.length }} totalElapsedMs=$elapsedMs",
        )
        return SubtitleTranslationClient.Result(
            items = items,
            interactionId = "aistudio-web-session",
            attempts = 1,
            elapsedMs = elapsedMs,
            inputTokens = 0,
            outputTokens = 0,
            thoughtTokens = 0,
            totalTokens = 0,
        )
    }

    fun cancel() {
        cancelled = true
        val current = executor
        executor = null
        main.post { current?.destroy() }
    }

    fun close() = cancel()

    private fun createAndAwaitReady(): AiStudioWebSessionExecutor {
        val ready = CountDownLatch(1)
        val failure = AtomicReference<String?>(null)
        val holder = AtomicReference<AiStudioWebSessionExecutor?>()
        main.post {
            if (cancelled) {
                failure.set("CANCELLED")
                ready.countDown()
                return@post
            }
            val context = GeminiTranslateApp.currentActivity() ?: appContext
            val created = AiStudioWebSessionExecutor(
                context,
                object : AiStudioWebSessionExecutor.Events {
                    override fun onStateChanged(state: AiStudioWebSessionExecutor.State, detail: String) {
                        logger.log(3, TAG, "AI_STUDIO_EXECUTOR state=$state detail=${detail.take(500)}")
                        when (state) {
                            AiStudioWebSessionExecutor.State.READY -> ready.countDown()
                            AiStudioWebSessionExecutor.State.ERROR,
                            AiStudioWebSessionExecutor.State.DESTROYED -> {
                                failure.compareAndSet(null, "$state: $detail")
                                ready.countDown()
                            }
                            else -> Unit
                        }
                    }

                    override fun onLog(name: String, detail: String) {
                        val level = when {
                            name.startsWith("R23_") || name.startsWith("R22_") || name.startsWith("R19_") ||
                                name.startsWith("R36_") || name == "R12_TERMINAL_RESULT" ||
                                name == "R12_NATIVE_SUBMIT_ACK" || name == "R12_NATIVE_SUBMIT_RETRY" -> 2
                            name.contains("ERROR") || name.contains("TIMEOUT") -> 1
                            else -> 3
                        }
                        logger.log(level, "AiStudioSubtitleWeb", "$name ${detail.take(2000)}")
                    }
                },
            )
            holder.set(created)
            executor = created
            created.start()
        }
        if (!ready.await(45, TimeUnit.SECONDS)) error("AI Studio chưa sẵn sàng sau 45 giây")
        throwIfCancelled()
        failure.get()?.let { error(it) }
        return holder.get() ?: error("Không tạo được AI Studio Web Session")
    }

    private fun selectModel(exec: AiStudioWebSessionExecutor) {
        var last = ""
        repeat(12) { attempt ->
            throwIfCancelled()
            val latch = CountDownLatch(1)
            val okRef = AtomicReference(false)
            val detailRef = AtomicReference("")
            exec.selectModel(model) { ok, detail ->
                okRef.set(ok)
                detailRef.set(detail)
                latch.countDown()
            }
            if (!latch.await(4, TimeUnit.SECONDS)) {
                last = "MODEL_SELECT_TIMEOUT"
            } else {
                last = detailRef.get()
                if (okRef.get()) {
                    logger.log(2, TAG, "AI Studio subtitle model selected model=$model attempt=${attempt + 1}")
                    return
                }
            }
            Thread.sleep(500)
        }
        error("Không chọn được model $model trên AI Studio: ${last.take(500)}")
    }

    private fun generateAndAwait(
        exec: AiStudioWebSessionExecutor,
        prompt: String,
    ): AiStudioWebSessionExecutor.Result {
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<AiStudioWebSessionExecutor.Result?>()
        main.post {
            val accepted = exec.generateAttachmentNativeOnly(
                prompt = prompt,
                onPartial = { },
                completionValidator = { raw -> isCompleteSubtitleJson(raw) },
                allowTextOnly = true,
            ) { result ->
                resultRef.set(result)
                latch.countDown()
            }
            if (!accepted && resultRef.get() == null) {
                resultRef.set(AiStudioWebSessionExecutor.Result(ok = false, error = "AUTO_GENERATE_NOT_ARMED"))
                latch.countDown()
            }
        }
        val waitMs = requestTimeoutMs.toLong().coerceIn(60_000L, 900_000L)
        if (!latch.await(waitMs, TimeUnit.MILLISECONDS)) error("Hết thời gian chờ AI Studio dịch phụ đề")
        throwIfCancelled()
        val result = resultRef.get() ?: error("AI Studio không trả trạng thái dịch phụ đề")
        if (!result.ok) {
            error("AI Studio dịch phụ đề thất bại: ${result.error.ifBlank { "HTTP ${result.status}" }}")
        }
        return result
    }

    private fun buildWebPrompt(payloadJson: String, schemaJson: String): String = """
Bạn là một biên dịch viên phụ đề chuyên nghiệp.
Dịch TOÀN BỘ phụ đề dưới đây sang tiếng Việt tự nhiên, chính xác theo ngữ cảnh toàn bộ cuộc hội thoại.

QUY TẮC:
1. Giữ nguyên số lượng mục và chính xác từng "id". Không gộp, không tách, không đổi, không bỏ ID nào.
2. Chỉ dịch trường "text". Giữ đúng sắc thái, tên riêng, con số, đơn vị, nhãn người nói (nếu có).
3. Không tóm tắt, không lược bỏ, không giải thích ngoài JSON.

YÊU CẦU ĐỊNH DẠNG BẮT BUỘC:
Chỉ trả về MỘT JSON object hợp lệ duy nhất, không dùng Markdown, không dùng ```json, không văn bản nào ngoài JSON.
Cấu trúc JSON Schema:
$schemaJson

DỮ LIỆU PHỤ ĐỀ:
$payloadJson
    """.trimIndent()

    private fun throwIfCancelled() {
        if (cancelled) throw java.util.concurrent.CancellationException("Đã hủy dịch phụ đề AI Studio")
    }

    companion object {
        private const val TAG = "SubtitleTranslate"

        internal fun isCompleteSubtitleJson(raw: String): Boolean {
            val text = raw.trim()
            val start = text.indexOf('{')
            if (start < 0) return false
            var depth = 0
            var inString = false
            var escaped = false
            var end = -1
            for (i in start until text.length) {
                val ch = text[i]
                if (inString) {
                    if (escaped) escaped = false
                    else if (ch == '\\') escaped = true
                    else if (ch == '"') inString = false
                    continue
                }
                when (ch) {
                    '"' -> inString = true
                    '{', '[' -> depth += 1
                    '}', ']' -> {
                        depth -= 1
                        if (depth < 0) return false
                        if (depth == 0) {
                            end = i
                            break
                        }
                    }
                }
            }
            if (inString || depth != 0 || end < 0) return false
            return runCatching {
                val obj = JSONObject(text.substring(start, end + 1))
                obj.optJSONArray("items") != null
            }.getOrDefault(false)
        }
    }
}
