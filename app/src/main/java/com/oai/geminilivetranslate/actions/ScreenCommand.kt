package com.oai.geminilivetranslate.actions

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/** Coordinates are fractions of the full shared display, in thousandths. */
internal data class ScreenCommand(
    val name: String,
    val x: Int = 0,
    val y: Int = 0,
    val x2: Int = x,
    val y2: Int = y,
    val duration: Long = 65,
    val sensitive: Boolean = false,
) {
    val navigation get() = name == "back" || name == "home"
    val readOnly get() = name == "get_screen_map" || name == "refresh_screen"
    fun sameTarget(other: ScreenCommand) = name == other.name && duration == other.duration &&
        abs(x - other.x) <= 5 && abs(y - other.y) <= 5 && abs(x2 - other.x2) <= 5 && abs(y2 - other.y2) <= 5

    companion object {
        fun pixel(value: Int, size: Int) = value / 1000f * (size - 1)
        private val privateText = Regex("mật khẩu|mã xác thực|mã bảo mật|password|verification code|\\botp\\b|passcode")
        private val risky = Regex("thanh toán|chuyển tiền|xác nhận giao dịch|xóa|xoá|gửi|mua ngay|đặt hàng|cho phép|payment|pay now|delete|bank transfer|send|purchase|allow|subscribe")
        fun privateScreen(text: String) = privateText.containsMatchIn(text.lowercase(Locale.ROOT))
        fun needsConfirmation(text: String) = risky.containsMatchIn(text.lowercase(Locale.ROOT))
    }
}

/** Compare the display and the requested area even when there are no OCR results. */
internal class ScreenSnapshot(val width: Int, val height: Int, private val rgb: IntArray) {
    companion object { const val SIDE = 96 }
    fun matches(other: ScreenSnapshot, command: ScreenCommand): Boolean {
        if (abs(width.toDouble() * other.height / (height.toDouble() * other.width) - 1.0) > .008) return false
        var changed = 0
        var visible = false
        val diff = BooleanArray(rgb.size)
        for (i in rgb.indices) {
            val a = rgb[i]
            val b = other.rgb[i]
            if (b and 0x00f0f0f0 != 0 && i / SIDE in 4 until SIDE - 4) visible = true
            val delta = abs((a and 255) - (b and 255)) +
                abs((a shr 8 and 255) - (b shr 8 and 255)) +
                abs((a shr 16 and 255) - (b shr 16 and 255))
            if (delta > 135) { changed++; diff[i] = true }
        }
        if (!visible || changed > rgb.size / 5) return false
        fun stable(x: Int, y: Int): Boolean {
            val cx = x * (SIDE - 1) / 1000
            val cy = y * (SIDE - 1) / 1000
            var count = 0
            var mismatch = 0
            for (j in max(0, cy - 2)..minOf(SIDE - 1, cy + 2)) {
                for (i in max(0, cx - 3)..minOf(SIDE - 1, cx + 3)) {
                    count++
                    if (diff[j * SIDE + i]) mismatch++
                }
            }
            return mismatch * 5 <= count
        }
        return command.navigation || (stable(command.x, command.y) && stable(command.x2, command.y2))
    }
}

/** Gemini interprets free-form speech. Only stop and sensitive confirmation have local semantics. */
internal class VoiceTurn {
    private var lastAt: Long? = null
    private var words = ""
    private var window = 0L
    fun available(now: Long) = lastAt?.let { now - it in 0L..10000L } == true
    fun clear() { words = ""; lastAt = null }
    fun fromWindow(epoch: Long) = window == epoch
    fun hear(chunk: String, now: Long, epoch: Long = 0L): Boolean {
        if (chunk.isBlank()) return false
        if (lastAt == null || now - (lastAt ?: 0) > 1600) {
            words = ""
            window = epoch
        }
        lastAt = now
        words = (words + chunk).takeLast(100)
        val cancel = setOf("dừng", "dừng lại", "hủy", "huỷ", "stop", "cancel")
        if (normalized(chunk) in cancel || normalized(words) in cancel) {
            clear()
            return true
        }
        return false
    }
    fun consume(): Boolean {
        val confirmed = normalized(words) in setOf("xác nhận", "tôi xác nhận", "confirm", "i confirm")
        clear()
        return confirmed
    }
    private fun normalized(text: String) = text.lowercase(Locale.ROOT).trim().trimEnd('.', '!', ',')
}

/** A model cannot bypass a pending confirmation by changing its sensitive flag or target. */
internal data class PendingGesture(
    val command: ScreenCommand, val epoch: Long, val pixels: ScreenSnapshot, val until: Long,
) {
    fun accepts(next: ScreenCommand, currentEpoch: Long, current: ScreenSnapshot, now: Long, confirmed: Boolean) =
        confirmed && now <= until && epoch == currentEpoch &&
            command.sameTarget(next) && pixels.matches(current, command)
}
