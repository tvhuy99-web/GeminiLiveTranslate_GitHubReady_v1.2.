package com.oai.geminilivetranslate.actions

import java.text.Normalizer
import java.util.Locale

/** Only literal, low-risk navigation commands. Neither OCR nor tool arguments authorize a gesture. */
internal object ScreenCommand {
    private val labels = setOf(
        "open", "mở", "close", "đóng", "cancel", "hủy", "huỷ", "back", "quay lại",
        "play", "phát", "pause", "tạm dừng", "search", "tìm kiếm", "settings", "cài đặt",
        "help", "trợ giúp", "home", "trang chủ", "menu", "xem thêm", "show more",
        "chi tiết", "details", "previous", "trước", "next", "tiếp theo",
    )
    private val tap = Regex("(?:(?:hãy|giúp tôi) )?(?:nhấn|ấn|bấm|chạm|tap|click|press) (?:vào )?(?:nút |button )?(.+?)(?: cho tôi| giúp tôi| please)?")
    private val spaces = Regex("\\s+")
    fun clean(text: String) = Normalizer.normalize(text, Normalizer.Form.NFC)
        .lowercase(Locale.ROOT).trim().trimEnd('.', '!', ',').trim().replace(spaces, " ")

    fun parse(voice: String): String? {
        val line = clean(voice)
        return when (line) {
            "nhấn vào đó", "nhấn nút đó", "bấm nút đó", "nhấn vào đấy", "tap it" -> "refer"
            "cuộn xuống", "scroll down" -> "scroll_down"
            "cuộn lên", "scroll up" -> "scroll_up"
            "quay lại", "go back" -> "back"
            else -> {
                val label = tap.matchEntire(line)?.groupValues?.get(1) ?: return null
                if (label in labels) "tap:$label" else null
            }
        }
    }

    data class Item(val label: String, val x: Float, val y: Float)
    fun target(items: List<Item>, label: String) =
        items.singleOrNull { it.label == label }?.takeIf { it.x in 0.01f..0.99f && it.y in 0.04f..0.96f }

    // A pronoun is only unambiguous if the last description names one visible, unique control.
    fun reference(items: List<Item>, description: String): Item? {
        val words = " " + clean(description).replace(Regex("[^\\p{L}\\p{N}]+"), " ") + " "
        return items.filter { it.label in labels && words.contains(" ${it.label} ") }.singleOrNull()
    }

    private val sensitive = Regex("thanh toán|chuyển tiền|mật khẩu|mã xác thực|xác nhận giao dịch|xóa vĩnh viễn|payment|password|verification code|delete permanently|bank transfer")
    fun restricted(items: List<Item>) = items.any { sensitive.containsMatchIn(it.label) }

    fun same(a: Item, b: Item) = a.label == b.label &&
        kotlin.math.abs(a.x - b.x) < 0.015f && kotlin.math.abs(a.y - b.y) < 0.015f
}
