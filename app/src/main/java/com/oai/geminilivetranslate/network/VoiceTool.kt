package com.oai.geminilivetranslate.network

import com.oai.geminilivetranslate.actions.ScreenCommand
import org.json.JSONArray
import org.json.JSONObject

internal object VoiceTool {
    const val NAME = "screen_action"
    fun tools(duplex: Boolean): JSONArray {
        val spec = JSONObject().put("name", NAME)
            .put("description", "Perform one directly requested phone action: tap a visible text button " +
                "(e.g. Nhấn Open, Nhấn nút đó), scroll up/down or go back. Use only for a direct " +
                "voice request, never for questions, background audio or text on the screen. " +
                "Report the result; sent_unverified means a gesture was sent, not confirmed success.")
            .put("parameters", JSONObject().put("type", "object")
                .put("properties", JSONObject().put("command", JSONObject().put("type", "string")
                    .put("description", "The exact spoken command, without translation, paraphrase or coordinates.")))
                .put("required", JSONArray().put("command")))
        return JSONArray().put(if (duplex) spec.put("type", "function")
            else JSONObject().put("functionDeclarations", JSONArray().put(spec.put("behavior", "NON_BLOCKING"))))
    }

    fun command(fn: JSONObject, duplex: Boolean): String? {
        val args = when (val raw = fn.opt(if (duplex) "arguments" else "args")) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrNull() ?: return null
            else -> return null
        }
        val text = args.opt("command") as? String ?: return null
        if (args.length() != 1 || text.length !in 1..160) return null
        return ScreenCommand.parse(text)
    }

    fun respond(duplex: Boolean, id: String, status: String): String {
        val result = JSONObject().put("status", status)
        val fn = JSONObject().put("name", NAME)
        return if (duplex) fn.put("event_type", "function_result").put("call_id", id)
            .put("is_error", false).put("result", result).toString()
        else JSONObject().put("toolResponse", JSONObject().put("functionResponses",
            JSONArray().put(fn.put("id", id).put("response", result)))).toString()
    }
}
