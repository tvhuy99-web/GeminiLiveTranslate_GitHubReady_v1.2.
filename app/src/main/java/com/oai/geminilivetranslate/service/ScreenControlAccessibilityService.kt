package com.oai.geminilivetranslate.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.oai.geminilivetranslate.core.AppPreferences
import com.oai.geminilivetranslate.core.SessionLogger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot
import kotlin.math.roundToInt

class ScreenControlAccessibilityService : AccessibilityService() {
    data class ActionResult(
        val ok: Boolean,
        val detail: String,
        val pixelX: Int? = null,
        val pixelY: Int? = null,
    )

    private lateinit var logger: SessionLogger
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        logger = SessionLogger(this, AppPreferences(this))
        activeInstance = this
        logger.log(2, TAG, "Dịch vụ trợ năng điều khiển màn hình đã kết nối")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Lightweight passive service; actions are triggered on demand by Gemini Live commands.
    }

    override fun onInterrupt() {
        if (::logger.isInitialized) {
            logger.log(2, TAG, "Dịch vụ trợ năng điều khiển màn hình bị ngắt tạm thời")
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (activeInstance === this) activeInstance = null
        if (::logger.isInitialized) {
            logger.log(2, TAG, "Dịch vụ trợ năng điều khiển màn hình đã ngắt kết nối")
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        super.onDestroy()
    }

    fun currentScreenBounds(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(WindowManager::class.java)
            val bounds = wm.maximumWindowMetrics.bounds
            bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
        } else {
            val dm = resources.displayMetrics
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    fun tapNormalized(xNorm: Int, yNorm: Int, label: String? = null): ActionResult {
        val (w, h) = currentScreenBounds()
        val hasCoords = xNorm in 0..1000 && yNorm in 0..1000
        val cleanLabel = label?.trim()?.takeIf(String::isNotBlank)

        if (!hasCoords && cleanLabel != null) {
            val node = findBestMatchingNode(cleanLabel, null, null, w, h)
            if (node != null) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val cx = rect.centerX().coerceIn(1, (w - 2).coerceAtLeast(1))
                val cy = rect.centerY().coerceIn(1, (h - 2).coerceAtLeast(1))
                val clicked = runCatching { clickNodeOrAncestor(node) }.getOrDefault(false)
                node.recycle()
                if (clicked) {
                    logAction("tap-node label=$cleanLabel px=${cx}x$cy screen=${w}x$h ok=true")
                    return ActionResult(true, "Đã nhấn '$cleanLabel' qua phần tử giao diện", cx, cy)
                }
                val gestureOk = dispatchTapPixels(cx.toFloat(), cy.toFloat(), TAP_DURATION_MS)
                logAction("tap-node-gesture label=$cleanLabel px=${cx}x$cy screen=${w}x$h ok=$gestureOk")
                return ActionResult(gestureOk, if (gestureOk) "Đã chạm vào '$cleanLabel'" else "Không gửi được cử chỉ chạm", cx, cy)
            }
            return ActionResult(false, "Không tìm thấy phần tử '$cleanLabel' và không có tọa độ")
        }

        if (!hasCoords) {
            return ActionResult(false, "Tọa độ không hợp lệ: ($xNorm, $yNorm)")
        }

        var px = normToPixel(xNorm, w)
        var py = normToPixel(yNorm, h)

        // Hybrid precision snap: if an interactive accessibility node matching `label` sits right
        // near the visual coordinate (within 12% of screen diagonal), snap to its exact center.
        // On inaccessible UIs (games, canvas, unlabeled icons), no node matches so we tap exact (px, py).
        if (cleanLabel != null) {
            val nearby = findBestMatchingNode(cleanLabel, px.toFloat(), py.toFloat(), w, h)
            if (nearby != null) {
                val rect = Rect()
                nearby.getBoundsInScreen(rect)
                nearby.recycle()
                if (!rect.isEmpty) {
                    px = rect.centerX().coerceIn(1, (w - 2).coerceAtLeast(1))
                    py = rect.centerY().coerceIn(1, (h - 2).coerceAtLeast(1))
                }
            }
        }

        val ok = dispatchTapPixels(px.toFloat(), py.toFloat(), TAP_DURATION_MS)
        logAction("tap norm=($xNorm,$yNorm) px=($px,$py) screen=${w}x$h label=${cleanLabel ?: "-"} ok=$ok")
        return ActionResult(
            ok = ok,
            detail = if (ok) "Đã chạm tại ($xNorm, $yNorm)" else "Hệ thống từ chối cử chỉ chạm tại ($xNorm, $yNorm)",
            pixelX = px,
            pixelY = py,
        )
    }

    fun doubleTapNormalized(xNorm: Int, yNorm: Int): ActionResult {
        if (xNorm !in 0..1000 || yNorm !in 0..1000) {
            return ActionResult(false, "Tọa độ chạm đúp không hợp lệ: ($xNorm, $yNorm)")
        }
        val (w, h) = currentScreenBounds()
        val px = normToPixel(xNorm, w)
        val py = normToPixel(yNorm, h)
        val firstOk = dispatchTapPixels(px.toFloat(), py.toFloat(), DOUBLE_TAP_STROKE_MS)
        if (!firstOk) {
            logAction("double-tap-first-failed norm=($xNorm,$yNorm) px=($px,$py)")
            return ActionResult(false, "Không gửi được nhịp chạm đầu tiên", px, py)
        }
        runCatching { Thread.sleep(DOUBLE_TAP_GAP_MS) }
        val secondOk = dispatchTapPixels(px.toFloat(), py.toFloat(), DOUBLE_TAP_STROKE_MS)
        logAction("double-tap norm=($xNorm,$yNorm) px=($px,$py) screen=${w}x$h ok=$secondOk")
        return ActionResult(
            ok = secondOk,
            detail = if (secondOk) "Đã chạm đúp tại ($xNorm, $yNorm)" else "Nhịp chạm thứ hai thất bại",
            pixelX = px,
            pixelY = py,
        )
    }

    fun longPressNormalized(xNorm: Int, yNorm: Int, durationMs: Long = DEFAULT_LONG_PRESS_MS): ActionResult {
        if (xNorm !in 0..1000 || yNorm !in 0..1000) {
            return ActionResult(false, "Tọa độ nhấn giữ không hợp lệ: ($xNorm, $yNorm)")
        }
        val (w, h) = currentScreenBounds()
        val px = normToPixel(xNorm, w)
        val py = normToPixel(yNorm, h)
        val safeDuration = durationMs.coerceIn(450L, 2_500L)
        val ok = dispatchTapPixels(px.toFloat(), py.toFloat(), safeDuration)
        logAction("long-press norm=($xNorm,$yNorm) px=($px,$py) durationMs=$safeDuration ok=$ok")
        return ActionResult(
            ok = ok,
            detail = if (ok) "Đã nhấn giữ tại ($xNorm, $yNorm)" else "Không gửi được cử chỉ nhấn giữ",
            pixelX = px,
            pixelY = py,
        )
    }

    fun swipeNormalized(
        x1Norm: Int,
        y1Norm: Int,
        x2Norm: Int,
        y2Norm: Int,
        durationMs: Long = DEFAULT_SWIPE_MS,
    ): ActionResult {
        if (x1Norm !in 0..1000 || y1Norm !in 0..1000 || x2Norm !in 0..1000 || y2Norm !in 0..1000) {
            return ActionResult(false, "Tọa độ vuốt không hợp lệ")
        }
        val (w, h) = currentScreenBounds()
        val px1 = normToPixel(x1Norm, w)
        val py1 = normToPixel(y1Norm, h)
        val px2 = normToPixel(x2Norm, w)
        val py2 = normToPixel(y2Norm, h)
        val safeDuration = durationMs.coerceIn(120L, 1_500L)
        val path = Path().apply {
            moveTo(px1.toFloat(), py1.toFloat())
            lineTo(px2.toFloat(), py2.toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, safeDuration))
            .build()
        val ok = dispatchGestureSync(gesture, safeDuration + 1_200L)
        logAction("swipe norm=($x1Norm,$y1Norm)->($x2Norm,$y2Norm) px=($px1,$py1)->($px2,$py2) durationMs=$safeDuration ok=$ok")
        return ActionResult(
            ok = ok,
            detail = if (ok) "Đã vuốt từ ($x1Norm, $y1Norm) đến ($x2Norm, $y2Norm)" else "Không gửi được cử chỉ vuốt",
            pixelX = px2,
            pixelY = py2,
        )
    }

    fun scrollDirection(direction: String): ActionResult {
        return when (direction.trim().lowercase()) {
            "down", "xuong", "xuống" -> swipeNormalized(500, 780, 500, 240, 340L)
            "up", "len", "lên" -> swipeNormalized(500, 240, 500, 780, 340L)
            "right", "phai", "phải" -> swipeNormalized(820, 500, 180, 500, 320L)
            "left", "trai", "trái" -> swipeNormalized(180, 500, 820, 500, 320L)
            else -> ActionResult(false, "Hướng cuộn không hợp lệ: $direction")
        }
    }

    fun typeText(text: String, xNorm: Int? = null, yNorm: Int? = null): ActionResult {
        if (text.isEmpty()) return ActionResult(false, "Nội dung cần nhập đang trống")
        if (xNorm != null && yNorm != null && xNorm in 0..1000 && yNorm in 0..1000) {
            tapNormalized(xNorm, yNorm)
            runCatching { Thread.sleep(280L) }
        }
        val target = findInputFocusNode()
        if (target != null) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val setOk = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
            if (setOk) {
                target.recycle()
                logAction("type-text method=ACTION_SET_TEXT chars=${text.length} ok=true")
                return ActionResult(true, "Đã nhập văn bản (${text.length} ký tự)")
            }
            val pasteOk = copyAndPasteInto(target, text)
            target.recycle()
            if (pasteOk) {
                logAction("type-text method=ACTION_PASTE chars=${text.length} ok=true")
                return ActionResult(true, "Đã dán văn bản (${text.length} ký tự)")
            }
        }
        // Fallback: copy to clipboard so user or IME can paste directly even on non-accessible canvas inputs.
        copyToClipboard(text)
        logAction("type-text method=clipboard-only chars=${text.length} ok=false")
        return ActionResult(false, "Không tìm thấy ô nhập liệu chuẩn; đã sao chép nội dung vào khay nhớ tạm")
    }

    fun performSystemAction(action: String): ActionResult {
        val globalAction = when (action.trim().lowercase()) {
            "back", "quay_lai", "quay lại" -> GLOBAL_ACTION_BACK
            "home", "man_hinh_chinh", "màn hình chính" -> GLOBAL_ACTION_HOME
            "recents", "recent", "overview", "gan_day", "gần đây" -> GLOBAL_ACTION_RECENTS
            "notifications", "thong_bao", "thông báo" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> return ActionResult(false, "Lệnh hệ thống không hỗ trợ: $action")
        }
        val ok = runCatching { performGlobalAction(globalAction) }.getOrDefault(false)
        logAction("system-action action=$action ok=$ok")
        return ActionResult(ok, if (ok) "Đã thực hiện lệnh $action" else "Không thực hiện được lệnh $action")
    }

    private fun dispatchTapPixels(px: Float, py: Float, durationMs: Long): Boolean {
        val path = Path().apply { moveTo(px, py) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        return dispatchGestureSync(gesture, durationMs + 1_200L)
    }

    private fun dispatchGestureSync(gesture: GestureDescription, timeoutMs: Long): Boolean {
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        mainHandler.post {
            val dispatched = runCatching {
                dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            completed.set(true)
                            latch.countDown()
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            completed.set(false)
                            latch.countDown()
                        }
                    },
                    null,
                )
            }.getOrDefault(false)
            if (!dispatched) {
                completed.set(false)
                latch.countDown()
            }
        }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return completed.get()
    }

    private fun findInputFocusNode(): AccessibilityNodeInfo? {
        runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()?.let { return it }
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        return findFirstEditable(root)
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isVisibleToUser) return AccessibilityNodeInfo.obtain(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirstEditable(child)
            child.recycle()
            if (found != null) return found
        }
        return null
    }

    private fun copyToClipboard(text: String) {
        val latch = CountDownLatch(1)
        mainHandler.post {
            runCatching {
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("GeminiLiveControl", text))
            }
            latch.countDown()
        }
        latch.await(500L, TimeUnit.MILLISECONDS)
    }

    private fun copyAndPasteInto(target: AccessibilityNodeInfo, text: String): Boolean {
        copyToClipboard(text)
        return runCatching { target.performAction(AccessibilityNodeInfo.ACTION_PASTE) }.getOrDefault(false)
    }

    private fun clickNodeOrAncestor(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain(node)
        var hops = 0
        while (current != null && hops < 6) {
            if (current.isClickable) {
                val ok = current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                current.recycle()
                return ok
            }
            val parent = current.parent
            current.recycle()
            current = parent
            hops++
        }
        current?.recycle()
        return false
    }

    private fun findBestMatchingNode(
        query: String,
        nearPx: Float?,
        nearPy: Float?,
        screenW: Int,
        screenH: Int,
    ): AccessibilityNodeInfo? {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        val qLower = query.lowercase()
        val maxSnapDist = hypot(screenW.toDouble(), screenH.toDouble()) * 0.12
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = Double.NEGATIVE_INFINITY
        val rect = Rect()

        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 24) return
            if (node.isVisibleToUser) {
                val txt = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val matchExact = txt.equals(query, ignoreCase = true) || desc.equals(query, ignoreCase = true)
                val matchContains = !matchExact && (
                    txt.lowercase().contains(qLower) || desc.lowercase().contains(qLower)
                )
                if (matchExact || matchContains) {
                    node.getBoundsInScreen(rect)
                    if (!rect.isEmpty && rect.width() > 4 && rect.height() > 4) {
                        var score = if (matchExact) 100.0 else 50.0
                        if (node.isClickable) score += 20.0
                        if (nearPx != null && nearPy != null) {
                            val dist = hypot(
                                (rect.centerX() - nearPx).toDouble(),
                                (rect.centerY() - nearPy).toDouble(),
                            )
                            if (dist > maxSnapDist) {
                                score = Double.NEGATIVE_INFINITY
                            } else {
                                score -= (dist / maxSnapDist) * 40.0
                            }
                        }
                        if (score > bestScore) {
                            bestScore = score
                            bestNode?.recycle()
                            bestNode = AccessibilityNodeInfo.obtain(node)
                        }
                    }
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child, depth + 1)
                child.recycle()
            }
        }

        visit(root, 0)
        root.recycle()
        return bestNode
    }

    private fun logAction(detail: String) {
        if (::logger.isInitialized) {
            logger.log(2, TAG, "ACTION $detail")
        }
    }

    companion object {
        private const val TAG = "ScreenControlA11y"
        private const val TAP_DURATION_MS = 65L
        private const val DOUBLE_TAP_STROKE_MS = 55L
        private const val DOUBLE_TAP_GAP_MS = 85L
        private const val DEFAULT_LONG_PRESS_MS = 750L
        private const val DEFAULT_SWIPE_MS = 320L

        @Volatile
        private var activeInstance: ScreenControlAccessibilityService? = null

        fun current(): ScreenControlAccessibilityService? = activeInstance

        fun isEnabled(context: Context): Boolean {
            if (activeInstance != null) return true
            val enabledServices = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                )
            }.getOrNull().orEmpty()
            if (enabledServices.isBlank()) return false
            val expected = ComponentName(context, ScreenControlAccessibilityService::class.java)
            val full = expected.flattenToString()
            val short = expected.flattenToShortString()
            return enabledServices.split(':').any {
                it.equals(full, ignoreCase = true) || it.equals(short, ignoreCase = true)
            }
        }

        fun openAccessibilitySettings(context: Context) {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }

        internal fun normToPixel(norm: Int, dimensionPx: Int): Int {
            val safeDim = dimensionPx.coerceAtLeast(1)
            val clamped = norm.coerceIn(0, 1000)
            val raw = ((clamped / 1000.0) * safeDim).roundToInt()
            return raw.coerceIn(1, (safeDim - 2).coerceAtLeast(1))
        }
    }
}
