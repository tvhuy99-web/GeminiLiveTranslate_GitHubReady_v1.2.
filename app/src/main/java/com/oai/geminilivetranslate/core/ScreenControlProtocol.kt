package com.oai.geminilivetranslate.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Shared protocol for real-time screen touch control across:
 * - Gemini Live BidiGenerateContent API (native tool declarations / toolCall / toolResponse)
 * - Gemini Live Interactions Duplex 1 API (native tools / tool calls)
 * - AI Studio Web Live (inline compact command tags fallback when native toolCall is unavailable)
 */
object ScreenControlProtocol {
    const val TOOL_TAP = "tap_screen"
    const val TOOL_DOUBLE_TAP = "double_tap_screen"
    const val TOOL_LONG_PRESS = "long_press_screen"
    const val TOOL_SWIPE = "swipe_screen"
    const val TOOL_SCROLL = "scroll_screen"
    const val TOOL_TYPE_TEXT = "type_text"
    const val TOOL_SYSTEM_ACTION = "system_action"

    data class InlineCommand(
        val toolName: String,
        val args: JSONObject,
        val rawTag: String,
    )

    private val INLINE_TAG_REGEX = Regex(
        """\[\[(TAP|DTAP|HOLD|SWIPE|SCROLL|BACK|HOME|RECENTS|TYPE)(?::([^\]]*))?\]\]""",
        RegexOption.IGNORE_CASE,
    )

    fun appendControlInstructions(basePrompt: String, useNativeTools: Boolean): String {
        val common = """
            CHẾ ĐỘ ĐIỀU KHIỂN MÀN HÌNH BẰNG GIỌNG NÓI (ĐANG BẬT)
            - Trên ảnh màn hình bạn nhận được có vẽ sẵn lưới tọa độ chuẩn hóa từ 0 đến 1000 (trục X từ 0 bên trái sang 1000 bên phải; trục Y từ 0 trên cùng xuống 1000 dưới cùng; các vạch 100..900 được ghi ở mép trên và mép trái).
            - Chỉ mô tả bình thường khi người dùng KHÔNG yêu cầu thao tác. TUYỆT ĐỐI không tự ý nhấn hay vuốt khi người dùng chưa yêu cầu.
            - Khi người dùng yêu cầu tương tác với màn hình (ví dụ: "nhấn vào nút Open", "bấm dấu X góc trên phải", "nhấn giữ vào đây", "vuốt xuống", "kéo sang phải", "quay lại", "về màn hình chính", "gõ ..."), hãy xác định chính xác tâm của nút/vị trí đó dựa trên lưới tọa độ 0..1000 (kể cả trên giao diện không tiếp cận, game, biểu tượng không có chữ) và thực thi ngay theo đúng ý người dùng, không cần hỏi lại xác nhận.
        """.trimIndent()

        val transportSpecific = if (useNativeTools) {
            """
            - Gọi trực tiếp các công cụ đã khai báo ($TOOL_TAP, $TOOL_DOUBLE_TAP, $TOOL_LONG_PRESS, $TOOL_SWIPE, $TOOL_SCROLL, $TOOL_TYPE_TEXT, $TOOL_SYSTEM_ACTION). Không đọc tọa độ hay JSON ra lời nói.
            - Sau khi nhận kết quả thực thi, xác nhận thật ngắn gọn (ví dụ "Đã nhấn") rồi mô tả ngắn diễn biến mới trên màn hình.
            """.trimIndent()
        } else {
            """
            - Khi người dùng yêu cầu thao tác, chèn đúng một thẻ lệnh ở cuối câu trả lời ngắn:
              [[TAP:x,y]] hoặc [[TAP:x,y,tên_nút]] | [[DTAP:x,y]] | [[HOLD:x,y]] | [[SWIPE:x1,y1,x2,y2]] | [[SCROLL:down|up|left|right]] | [[BACK]] | [[HOME]] | [[RECENTS]] | [[TYPE:x,y:nội_dung]]
            - Ví dụ: người dùng nói "nhấn nút Open" thấy ở X=520, Y=810 -> trả lời ngắn kèm [[TAP:520,810,Open]].
            """.trimIndent()
        }
        return "${basePrompt.trim()}\n\n$common\n$transportSpecific"
    }

    /**
     * Tool declarations formatted for BidiGenerateContent `setup.tools`.
     */
    fun bidiToolsJson(): JSONArray {
        val declarations = JSONArray()
        for (decl in buildFunctionDeclarations()) {
            declarations.put(decl)
        }
        return JSONArray().put(JSONObject().put("functionDeclarations", declarations))
    }

    /**
     * Tool declarations formatted for Live Interactions (`interaction.create.tools`).
     */
    fun interactionsToolsJson(): JSONArray {
        val tools = JSONArray()
        for (decl in buildFunctionDeclarations()) {
            val wrapped = JSONObject()
                .put("type", "function")
                .put("name", decl.getString("name"))
                .put("description", decl.getString("description"))
                .put("parameters", decl.getJSONObject("parameters"))
            tools.put(wrapped)
        }
        return tools
    }

    private fun buildFunctionDeclarations(): List<JSONObject> = listOf(
        JSONObject()
            .put("name", TOOL_TAP)
            .put("description", "Chạm 1 lần vào vị trí (x, y) theo lưới tọa độ 0..1000 trên màn hình hiện tại.")
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put(
                        "properties",
                        JSONObject()
                            .put("x", intProp("Tọa độ X chuẩn hóa từ 0 (mép trái) đến 1000 (mép phải)."))
                            .put("y", intProp("Tọa độ Y chuẩn hóa từ 0 (mép trên) đến 1000 (mép dưới)."))
                            .put("label", stringProp("Tên chữ hoặc nhãn nút nhìn thấy (nếu có, để hỗ trợ căn tâm).")),
                    )
                    .put("required", JSONArray().put("x").put("y")),
            ),
        JSONObject()
            .put("name", TOOL_DOUBLE_TAP)
            .put("description", "Chạm đúp 2 lần liên tiếp vào vị trí (x, y) theo lưới tọa độ 0..1000.")
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put(
                        "properties",
                        JSONObject()
                            .put("x", intProp("Tọa độ X chuẩn hóa 0..1000."))
                            .put("y", intProp("Tọa độ Y chuẩn hóa 0..1000.")),
                    )
                    .put("required", JSONArray().put("x").put("y")),
            ),
        JSONObject()
            .put("name", TOOL_LONG_PRESS)
            .put("description", "Nhấn giữ tại vị trí (x, y) theo lưới tọa độ 0..1000.")
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put(
                        "properties",
                        JSONObject()
                            .put("x", intProp("Tọa độ X chuẩn hóa 0..1000."))
                            .put("y", intProp("Tọa độ Y chuẩn hóa 0..1000."))
                            .put("duration_ms", intProp("Thời gian giữ tính bằng mili giây (mặc định 750).")),
                    )
                    .put("required", JSONArray().put("x").put("y")),
            ),
        JSONObject()
            .put("name", TOOL_SWIPE)
            .put("description", "Vuốt hoặc kéo từ điểm (x1, y1) đến điểm (x2, y2) theo lưới tọa độ 0..1000.")
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put(
                        "properties",
                        JSONObject()
                            .put("x1", intProp("Tọa độ X điểm bắt đầu 0..1000."))
                            .put("y1", intProp("Tọa độ Y điểm bắt đầu 0..1000."))
                            .put("x2", intProp("Tọa độ X điểm kết thúc 0..1000."))
                            .put("y2", intProp("Tọa độ Y điểm kết thúc 0..1000."))
                            .put("duration_ms", intProp("Thời gian vuốt mili giây (mặc định 320).")),
                    )
                    .put("required", JSONArray().put("x1").put("y1").put("x2").put("y2")),
            ),
        JSONObject()
            .put("name", TOOL_SCROLL)
            .put("description", "Cuộn màn hình theo hướng up, down, left hoặc right.")
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put(
                        "properties",
                        JSONObject().put("direction", stringProp("Hướng cuộn: down, up, left hoặc right.")),
                    )
                    .put("required", JSONArray().put("direction")),
            ),
        JSONObject()
            .put("name", TOOL_TYPE_TEXT)
            .put("description", "Nhập văn bản vào ô nhập liệu (tùy chọn chạm tọa độ x, y trước khi nhập).")
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put(
                        "properties",
                        JSONObject()
                            .put("text", stringProp("Nội dung văn bản cần nhập."))
                            .put("x", intProp("Tọa độ X của ô nhập liệu (0..1000), có thể bỏ trống."))
                            .put("y", intProp("Tọa độ Y của ô nhập liệu (0..1000), có thể bỏ trống.")),
                    )
                    .put("required", JSONArray().put("text")),
            ),
        JSONObject()
            .put("name", TOOL_SYSTEM_ACTION)
            .put("description", "Thực hiện nút điều hướng hệ thống Android: back, home hoặc recents.")
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put(
                        "properties",
                        JSONObject().put("action", stringProp("Lệnh hệ thống: back, home hoặc recents.")),
                    )
                    .put("required", JSONArray().put("action")),
            ),
    )

    private fun intProp(desc: String): JSONObject = JSONObject()
        .put("type", "INTEGER")
        .put("description", desc)

    private fun stringProp(desc: String): JSONObject = JSONObject()
        .put("type", "STRING")
        .put("description", desc)

    fun parseInlineCommands(text: String): List<InlineCommand> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<InlineCommand>()
        for (match in INLINE_TAG_REGEX.findAll(text)) {
            val verb = match.groupValues[1].uppercase()
            val payload = match.groupValues.getOrElse(2) { "" }.trim()
            val parsed = when (verb) {
                "TAP" -> {
                    val parts = payload.split(',', limit = 3).map { it.trim() }
                    val x = parts.getOrNull(0)?.toIntOrNull()
                    val y = parts.getOrNull(1)?.toIntOrNull()
                    if (x != null && y != null) {
                        val args = JSONObject().put("x", x).put("y", y)
                        parts.getOrNull(2)?.takeIf(String::isNotBlank)?.let { args.put("label", it) }
                        InlineCommand(TOOL_TAP, args, match.value)
                    } else null
                }
                "DTAP" -> {
                    val parts = payload.split(',').map { it.trim() }
                    val x = parts.getOrNull(0)?.toIntOrNull()
                    val y = parts.getOrNull(1)?.toIntOrNull()
                    if (x != null && y != null) {
                        InlineCommand(TOOL_DOUBLE_TAP, JSONObject().put("x", x).put("y", y), match.value)
                    } else null
                }
                "HOLD" -> {
                    val parts = payload.split(',').map { it.trim() }
                    val x = parts.getOrNull(0)?.toIntOrNull()
                    val y = parts.getOrNull(1)?.toIntOrNull()
                    if (x != null && y != null) {
                        val args = JSONObject().put("x", x).put("y", y)
                        parts.getOrNull(2)?.toLongOrNull()?.let { args.put("duration_ms", it) }
                        InlineCommand(TOOL_LONG_PRESS, args, match.value)
                    } else null
                }
                "SWIPE" -> {
                    val parts = payload.split(',').map { it.trim() }
                    val x1 = parts.getOrNull(0)?.toIntOrNull()
                    val y1 = parts.getOrNull(1)?.toIntOrNull()
                    val x2 = parts.getOrNull(2)?.toIntOrNull()
                    val y2 = parts.getOrNull(3)?.toIntOrNull()
                    if (x1 != null && y1 != null && x2 != null && y2 != null) {
                        val args = JSONObject().put("x1", x1).put("y1", y1).put("x2", x2).put("y2", y2)
                        parts.getOrNull(4)?.toLongOrNull()?.let { args.put("duration_ms", it) }
                        InlineCommand(TOOL_SWIPE, args, match.value)
                    } else null
                }
                "SCROLL" -> {
                    if (payload.isNotBlank()) {
                        InlineCommand(TOOL_SCROLL, JSONObject().put("direction", payload), match.value)
                    } else null
                }
                "BACK" -> InlineCommand(TOOL_SYSTEM_ACTION, JSONObject().put("action", "back"), match.value)
                "HOME" -> InlineCommand(TOOL_SYSTEM_ACTION, JSONObject().put("action", "home"), match.value)
                "RECENTS" -> InlineCommand(TOOL_SYSTEM_ACTION, JSONObject().put("action", "recents"), match.value)
                "TYPE" -> {
                    val colonIdx = payload.indexOf(':')
                    if (colonIdx > 0) {
                        val coords = payload.substring(0, colonIdx).split(',').map { it.trim() }
                        val content = payload.substring(colonIdx + 1)
                        val x = coords.getOrNull(0)?.toIntOrNull()
                        val y = coords.getOrNull(1)?.toIntOrNull()
                        if (content.isNotEmpty()) {
                            val args = JSONObject().put("text", content)
                            if (x != null && y != null) {
                                args.put("x", x).put("y", y)
                            }
                            InlineCommand(TOOL_TYPE_TEXT, args, match.value)
                        } else null
                    } else if (payload.isNotEmpty()) {
                        InlineCommand(TOOL_TYPE_TEXT, JSONObject().put("text", payload), match.value)
                    } else null
                }
                else -> null
            }
            if (parsed != null) out.add(parsed)
        }
        return out
    }

    fun stripInlineCommands(text: String): String =
        INLINE_TAG_REGEX.replace(text, "").replace(Regex("\\s{2,}"), " ").trim()
}
