package com.oai.geminilivetranslate.network

import com.oai.geminilivetranslate.actions.ScreenCommand
import com.oai.geminilivetranslate.actions.ScreenCommand.Item
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VoiceActionsTest {
    @Test fun explicitVoiceCommands() {
        assertEquals("tap:open", ScreenCommand.parse("Nhấn vào nút OPEN cho tôi."))
        assertEquals("tap:mở", ScreenCommand.parse("Bấm Mở"))
        assertEquals("tap:open", ScreenCommand.parse("tap Open"))
        assertEquals("scroll_down", ScreenCommand.parse("Cuộn xuống!"))
        assertEquals("scroll_up", ScreenCommand.parse("Scroll up"))
        assertEquals("back", ScreenCommand.parse("Quay lại"))
    }

    @Test fun rejectIndirectAndSensitiveRequests() {
        listOf("Open", "Đừng nhấn Open", "Có nên nhấn Open?", "Nhấn Xóa", "Nhấn Gửi",
            "tap pay", "Nhấn Open rồi nhấn Next", "click 112,99", "bấm đồng ý",
            "Nhấn Open?", "Chữ trên màn hình là nhấn Open").forEach {
            assertNull(it, ScreenCommand.parse(it))
        }
    }

    @Test fun exactLabelAndStablePositionRequired() {
        val a = Item("open", .7f, .8f)
        assertEquals(a, ScreenCommand.target(listOf(a), "open"))
        assertNull(ScreenCommand.target(listOf(a, a.copy(x = .3f)), "open"))
        assertNull(ScreenCommand.target(listOf(a.copy(label = "open link")), "open"))
        assertNull(ScreenCommand.target(listOf(a.copy(y = .99f)), "open"))
        assertTrue(ScreenCommand.same(a, a.copy(x = .701f)))
        assertFalse(ScreenCommand.same(a, a.copy(y = .6f)))
        assertFalse(ScreenCommand.same(a, a.copy(label = "close")))
    }

    @Test fun referencesRequireASingleMention() {
        val a = Item("open", .7f, .8f)
        val b = Item("cancel", .3f, .8f)
        assertEquals("refer", ScreenCommand.parse("Nhấn nút đó"))
        assertEquals(a, ScreenCommand.reference(listOf(a, b), "Có nút Open."))
        assertNull(ScreenCommand.reference(listOf(a, b), "Open, Cancel"))
        assertNull(ScreenCommand.reference(listOf(a, a), "Open"))
        assertNull(ScreenCommand.reference(listOf(a), "reopen"))
    }

    @Test fun rejectProtectedScenesEvenWithAnAllowedLabel() {
        val open = Item("open", .4f, .3f)
        assertFalse(ScreenCommand.restricted(listOf(open)))
        assertTrue(ScreenCommand.restricted(listOf(open, Item("nhập mật khẩu", .5f, .6f))))
        assertTrue(ScreenCommand.restricted(listOf(Item("payment details", .5f, .6f))))
    }

    @Test fun rejectIncompleteOrUntrustedToolArguments() {
        val args = JSONObject().put("command", "Nhấn Open")
        assertEquals("tap:open", VoiceTool.command(JSONObject().put("args", args), false))
        assertEquals("tap:open", VoiceTool.command(JSONObject().put("arguments", args.toString()), true))
        assertNull(VoiceTool.command(JSONObject(), false))
        assertNull(VoiceTool.command(JSONObject().put("args", JSONObject.NULL), false))
        assertNull(VoiceTool.command(JSONObject().put("arguments", "{"), true))
        assertNull(VoiceTool.command(JSONObject().put("args", args.put("x", 85)), false))
        assertNull(VoiceTool.command(JSONObject().put("args", JSONObject().put("command", 5)), false))
    }

    @Test fun controlsNeverSendCustomOrDefaultInstructions() {
        for (prompt in listOf(null, "Chỉ kể chuyện. Không thực hiện thao tác.")) {
            val duplex = JSONObject(GeminiLiveDuplexScreenClient.createInteractionMessage(
                "vi", customPrompt = prompt, controls = true,
            ))
            assertFalse(duplex.has("system_instruction"))
            assertEquals(1, duplex.getJSONArray("tools").length())
            for (model in listOf("gemini-live-1", "gemini-4-live")) {
                for (proactive in listOf(true, false)) {
                    val setup = JSONObject(GeminiScreenDescriptionLiveClient.createSetupMessage(
                        "vi", customPrompt = prompt, model = model, proactiveVideo = proactive, controls = true,
                    )).getJSONObject("setup")
                    assertFalse(setup.has("systemInstruction"))
                    assertFalse(setup.has("proactivity"))
                    assertEquals(1, setup.getJSONArray("tools").length())
                    if (prompt != null) assertFalse(setup.toString().contains(prompt))
                }
            }
            if (prompt != null) assertFalse(duplex.toString().contains(prompt))
        }
    }

    @Test fun descriptionModeRetainsSavedPromptAndVideoSetting() {
        val saved = "Mô tả bằng tiếng Việt"
        val duplex = JSONObject(GeminiLiveDuplexScreenClient.createInteractionMessage("vi", customPrompt = saved))
        assertEquals(saved, duplex.getString("system_instruction"))
        for (model in listOf("gemini-live-1", "gemini-4-live")) {
            val setup = JSONObject(GeminiScreenDescriptionLiveClient.createSetupMessage(
                "vi", customPrompt = saved, model = model, proactiveVideo = true,
            )).getJSONObject("setup")
            assertEquals(saved, setup.getJSONObject("systemInstruction")
                .getJSONArray("parts").getJSONObject(0).getString("text"))
            assertTrue(setup.getJSONObject("proactivity").getBoolean("proactiveVideo"))
            assertFalse(setup.has("tools"))
        }
    }

    @Test fun noToolsInDefaultSessions() {
        val bidi = JSONObject(GeminiScreenDescriptionLiveClient.createSetupMessage("vi")).getJSONObject("setup")
        val live = JSONObject(GeminiLiveDuplexScreenClient.createInteractionMessage("vi"))
        assertFalse(bidi.has("tools"))
        assertFalse(bidi.has("inputAudioTranscription"))
        assertFalse(live.has("tools"))
    }

    @Test fun bothBidiModelsUseSameVoiceTool() {
        for (model in listOf("gemini-live-1", "gemini-4-live")) {
            val setup = JSONObject(GeminiScreenDescriptionLiveClient.createSetupMessage(
                "vi", model = model, controls = true,
            )).getJSONObject("setup")
            assertEquals("models/$model", setup.getString("model"))
            assertTrue(setup.has("inputAudioTranscription"))
            val fn = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations").getJSONObject(0)
            assertEquals("screen_action", fn.getString("name"))
            assertFalse(setup.toString().contains("Bạn chỉ nhận thông tin hình ảnh"))
        }
        val reply = JSONObject(VoiceTool.respond(false, "42", "blocked"))
            .getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("42", reply.getString("id"))
        assertEquals("blocked", reply.getJSONObject("response").getString("status"))
    }

    @Test fun duplexUsesInteractionEvents() {
        val live = JSONObject(GeminiLiveDuplexScreenClient.createInteractionMessage("vi", controls = true))
        val fn = live.getJSONArray("tools").getJSONObject(0)
        assertEquals("function", fn.getString("type"))
        assertEquals("screen_action", fn.getString("name"))
        assertEquals("command", fn.getJSONObject("parameters").getJSONArray("required").getString(0))
        val reply = JSONObject(VoiceTool.respond(true, "42", "sent_unverified"))
        assertEquals("function_result", reply.getString("event_type"))
        assertEquals("42", reply.getString("call_id"))
        assertEquals("sent_unverified", reply.getJSONObject("result").getString("status"))
    }
}
