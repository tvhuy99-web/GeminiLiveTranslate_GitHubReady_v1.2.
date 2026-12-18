package com.oai.geminilivetranslate.service

import android.content.Context
import android.os.SystemClock
import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.core.SessionLogger
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class ScreenControlExecutor(
    context: Context,
    private val logger: SessionLogger,
    private val captureLumaSnapshot: () -> ByteArray? = { null },
    private val hasScreenChangedSince: (ByteArray?) -> Boolean? = { null },
    private val requestImmediateFrame: () -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ScreenControlExecutor").apply { isDaemon = true }
    }

    @Volatile private var lastInlineKey: String = ""
    @Volatile private var lastInlineAtMs: Long = 0L

    fun executeToolCallAsync(
        callId: String,
        toolName: String,
        args: JSONObject,
        onCompleted: (JSONObject) -> Unit = {},
    ) {
        if (closed.get()) return
        worker.execute {
            if (closed.get()) return@execute
            val response = executeToolCallSync(callId, toolName, args)
            if (!closed.get()) {
                runCatching { onCompleted(response) }
            }
        }
    }

    fun executeInlineCommandsAsync(text: String) {
        if (closed.get() || text.isBlank()) return
        val commands = ScreenControlProtocol.parseInlineCommands(text)
        if (commands.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        for (cmd in commands) {
            val dedupeKey = "${cmd.toolName}:${cmd.args}"
            if (dedupeKey == lastInlineKey && now - lastInlineAtMs < INLINE_DEDUPE_MS) {
                logger.log(3, TAG, "Bỏ qua lệnh trùng lặp trong cửa sổ ${INLINE_DEDUPE_MS}ms: $dedupeKey")
                continue
            }
            lastInlineKey = dedupeKey
            lastInlineAtMs = now
            executeToolCallAsync(
                callId = "inline-$now",
                toolName = cmd.toolName,
                args = cmd.args,
            )
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        worker.shutdownNow()
    }

    private fun executeToolCallSync(
        callId: String,
        toolName: String,
        args: JSONObject,
    ): JSONObject {
        val service = ScreenControlAccessibilityService.current()
        if (service == null) {
            val enabledInSettings = ScreenControlAccessibilityService.isEnabled(appContext)
            val msg = if (enabledInSettings) {
                "Dịch vụ trợ năng điều khiển màn hình đang khởi động lại, vui lòng thử lại sau giây lát."
            } else {
                "Chưa bật dịch vụ trợ năng điều khiển màn hình trong Cài đặt Trợ năng của Android."
            }
            logger.log(1, TAG, "TOOL_BLOCKED callId=$callId tool=$toolName reason=accessibility-not-connected enabledInSettings=$enabledInSettings")
            return JSONObject()
                .put("ok", false)
                .put("error", "accessibility_service_not_ready")
                .put("message", msg)
        }

        val beforeLuma = runCatching { captureLumaSnapshot() }.getOrNull()
        val actionResult = when (toolName) {
            ScreenControlProtocol.TOOL_TAP -> {
                val x = args.optInt("x", -1)
                val y = args.optInt("y", -1)
                val label = args.optString("label", "").takeIf(String::isNotBlank)
                service.tapNormalized(x, y, label)
            }
            ScreenControlProtocol.TOOL_DOUBLE_TAP -> {
                service.doubleTapNormalized(args.optInt("x", -1), args.optInt("y", -1))
            }
            ScreenControlProtocol.TOOL_LONG_PRESS -> {
                val duration = args.optLong("duration_ms", 750L)
                service.longPressNormalized(args.optInt("x", -1), args.optInt("y", -1), duration)
            }
            ScreenControlProtocol.TOOL_SWIPE -> {
                val duration = args.optLong("duration_ms", 320L)
                service.swipeNormalized(
                    args.optInt("x1", -1),
                    args.optInt("y1", -1),
                    args.optInt("x2", -1),
                    args.optInt("y2", -1),
                    duration,
                )
            }
            ScreenControlProtocol.TOOL_SCROLL -> {
                service.scrollDirection(args.optString("direction", "down"))
            }
            ScreenControlProtocol.TOOL_TYPE_TEXT -> {
                val text = args.optString("text", "")
                val x = if (args.has("x") && !args.isNull("x")) args.optInt("x", -1) else null
                val y = if (args.has("y") && !args.isNull("y")) args.optInt("y", -1) else null
                service.typeText(text, x, y)
            }
            ScreenControlProtocol.TOOL_SYSTEM_ACTION -> {
                service.performSystemAction(args.optString("action", ""))
            }
            else -> {
                ScreenControlAccessibilityService.ActionResult(false, "Công cụ không hỗ trợ: $toolName")
            }
        }

        var screenChanged: Boolean? = null
        if (actionResult.ok) {
            runCatching { Thread.sleep(POST_ACTION_SETTLE_MS) }
            runCatching { requestImmediateFrame() }
            screenChanged = runCatching { hasScreenChangedSince(beforeLuma) }.getOrNull()
        }

        logger.log(
            if (actionResult.ok) 2 else 1,
            TAG,
            "TOOL_RESULT callId=$callId tool=$toolName ok=${actionResult.ok} screenChanged=${screenChanged ?: "unknown"} detail=${actionResult.detail}",
        )

        return JSONObject()
            .put("ok", actionResult.ok)
            .put("message", actionResult.detail)
            .apply {
                if (screenChanged != null) {
                    put("screen_changed", screenChanged)
                }
            }
    }

    companion object {
        private const val TAG = "ScreenControlExec"
        private const val POST_ACTION_SETTLE_MS = 380L
        private const val INLINE_DEDUPE_MS = 1_200L
    }
}
