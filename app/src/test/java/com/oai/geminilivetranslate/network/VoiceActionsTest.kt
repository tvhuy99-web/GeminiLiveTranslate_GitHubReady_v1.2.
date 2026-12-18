package com.oai.geminilivetranslate.network

import com.oai.geminilivetranslate.actions.PendingGesture
import com.oai.geminilivetranslate.actions.ScreenCommand
import com.oai.geminilivetranslate.actions.ScreenSnapshot
import com.oai.geminilivetranslate.actions.VoiceTurn
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VoiceActionsTest {
    private val names = setOf("tap", "double_tap", "long_press", "swipe", "back", "home",
        "get_screen_map", "refresh_screen")
    private fun action(name: String, args: String = "{}") = VoiceTool.command(
        JSONObject().put("name", name).put("arguments", args), true)

    @Test fun noToolsInDefaultSessions() {
        val bidi = JSONObject(GeminiScreenDescriptionLiveClient.createSetupMessage("vi")).getJSONObject("setup")
        val live = JSONObject(GeminiLiveDuplexScreenClient.createInteractionMessage("vi"))
        assertFalse(bidi.has("tools"))
        assertFalse(bidi.has("inputAudioTranscription"))
        assertFalse(live.has("tools"))
    }

    @Test fun bothProtocolsDeclareEightToolsWithIndependentInstruction() {
        val custom = "Lời nhắc mô tả riêng"
        val duplex = JSONObject(GeminiLiveDuplexScreenClient.createInteractionMessage(
            "vi", customPrompt = custom, controls = true))
        assertEquals(VoiceTool.GUIDE, duplex.getString("system_instruction"))
        assertFalse(duplex.toString().contains(custom))
        val live = duplex.getJSONArray("tools")
        assertEquals(names, (0 until live.length()).map { live.getJSONObject(it).getString("name") }.toSet())
        for (model in listOf("gemini-live-1", "gemini-4-live")) {
            for (proactive in listOf(true, false)) {
                val setup = JSONObject(GeminiScreenDescriptionLiveClient.createSetupMessage(
                    "vi", customPrompt = custom, model = model, proactiveVideo = proactive, controls = true,
                )).getJSONObject("setup")
                assertFalse(setup.has("proactivity"))
                assertTrue(setup.has("inputAudioTranscription"))
                assertEquals(VoiceTool.GUIDE, setup.getJSONObject("systemInstruction")
                    .getJSONArray("parts").getJSONObject(0).getString("text"))
                assertFalse(setup.toString().contains(custom))
                val fns = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
                assertEquals(names, (0 until fns.length()).map { fns.getJSONObject(it).getString("name") }.toSet())
            }
        }
    }

    @Test fun savedPromptSurvivesOutsideControls() {
        val saved = "Mô tả bằng tiếng Việt"
        val duplex = JSONObject(GeminiLiveDuplexScreenClient.createInteractionMessage("vi", customPrompt = saved))
        assertEquals(saved, duplex.getString("system_instruction"))
        val setup = JSONObject(GeminiScreenDescriptionLiveClient.createSetupMessage(
            "vi", customPrompt = saved, proactiveVideo = true)).getJSONObject("setup")
        assertEquals(saved, setup.getJSONObject("systemInstruction")
            .getJSONArray("parts").getJSONObject(0).getString("text"))
        assertTrue(setup.getJSONObject("proactivity").getBoolean("proactiveVideo"))
    }

    @Test fun bothWireEncodingsAndToolNames() {
        val point = JSONObject().put("x", 127).put("y", 987)
        for (name in listOf("tap", "double_tap", "long_press")) {
            val cmd = action(name, point.toString())
            assertEquals(name, cmd?.name)
            assertEquals(cmd, VoiceTool.command(JSONObject().put("name", name).put("args", point), false))
            assertEquals(127, cmd!!.x)
            assertEquals(987, cmd.y)
        }
        for (name in listOf("home", "back", "refresh_screen", "get_screen_map")) {
            assertEquals(name, VoiceTool.command(JSONObject().put("name", name), true)?.name)
        }
    }

    @Test fun responseKeepsActualNameAndId() {
        val result = JSONObject().put("status", "ok")
        val d = JSONObject(VoiceTool.respond(true, "42", "tap", result))
        assertEquals("tap", d.getString("name"))
        assertEquals("42", d.getString("call_id"))
        val b = JSONObject(VoiceTool.respond(false, "p", "swipe", result))
            .getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("swipe", b.getString("name"))
        assertEquals("p", b.getString("id"))
    }

    @Test fun scaledScreenEndpointsAndDrag() {
        assertEquals(0f, ScreenCommand.pixel(0, 1080), .01f)
        assertEquals(1079f, ScreenCommand.pixel(1000, 1080), .01f)
        assertEquals(1206.5f, ScreenCommand.pixel(500, 2414), .01f)
        val cmd = action("swipe", """{"x1":100,"y1":950,"x2":750,"y2":200,"duration":560}""")
        assertEquals(ScreenCommand("swipe",100,950,750,200,560L), cmd)
    }

    @Test fun invalidArgumentsCannotBecomeGestures() {
        for (args in listOf("{}","{","""{"x":-1,"y":22}""","""{"x":1001,"y":22}""",
            """{"x":"3","y":100}""","""{"x":1.5,"y":45}""","""{"x":50,"y":null}""",
            """{"x":10,"y":400,"command":"other"}""")) assertNull(action("tap", args))
        assertNull(action("long_press", """{"x":10,"y":20,"duration":40000}"""))
        assertNull(action("swipe", """{"x1":100,"y1":50}"""))
        assertNull(action("screen_action"))
        assertNull(action("home", """{"x":10}"""))
    }

    @Test fun speechCanBeFreeFormButIsConsumedOnce() {
        val v = VoiceTurn()
        assertFalse(v.available(0))
        for (speech in listOf("Cái hình bên cạnh đấy, chạm vào giúp mình", "その絵を押して", "Slide the red dot left")) {
            v.hear(speech, 2000)
            assertTrue(v.available(2001))
            assertFalse(v.consume())
            assertFalse(v.available(2002))
        }
        v.hear("hello", 4000)
        assertFalse(v.available(20000))
        assertTrue(v.hear("Dừng lại!", 20001))
        assertFalse(v.available(20001))
    }

    @Test fun sensitiveConfirmationCannotMoveToAnotherTarget() {
        val v = VoiceTurn()
        v.hear("Xác nhận.", 5000)
        assertTrue(v.consume())
        assertFalse(v.consume())
        val a = ScreenCommand("tap", 120, 400)
        assertTrue(a.sameTarget(ScreenCommand("tap", 121, 399)))
        assertFalse(a.sameTarget(ScreenCommand("tap", 221, 400)))
        assertFalse(a.sameTarget(ScreenCommand("double_tap", 120, 400)))
        assertTrue(ScreenCommand.privateScreen("Nhập MẬT KHẨU"))
        assertTrue(ScreenCommand.needsConfirmation("Thanh toán"))
    }

    @Test fun pendingActionRequiresSameDisplayAndExplicitConfirmation() {
        val scene = ScreenSnapshot(1080, 2414, IntArray(ScreenSnapshot.SIDE * ScreenSnapshot.SIDE) { 0x445566 })
        val cmd = ScreenCommand("tap", 125, 700, sensitive = true)
        val pending = PendingGesture(cmd, 12L, scene, 30000L)
        val unflagged = cmd.copy(sensitive = false)
        assertFalse(pending.accepts(unflagged, 12, scene, 29000, false))
        assertFalse(pending.accepts(cmd.copy(name = "home"), 12, scene, 29000, true))
        assertFalse(pending.accepts(cmd.copy(x = 300), 12, scene, 29000, true))
        assertFalse(pending.accepts(cmd, 13, scene, 29000, true))
        assertFalse(pending.accepts(cmd, 12, scene, 30001, true))
        assertTrue(pending.accepts(cmd, 12, scene, 29000, true))
    }

    @Test fun userSpeechCannotCarryAcrossWindows() {
        val voice = VoiceTurn()
        voice.hear("Chạm biểu tượng", 200, 4)
        voice.hear(" màu xanh", 400, 5)
        assertFalse(voice.fromWindow(5))
        voice.consume()
        voice.hear("Hãy quay lại", 600, 5)
        assertTrue(voice.fromWindow(5))
    }

    @Test fun imageOnlyWithNoOcrCanPassButMovedTargetAndRotationFail() {
        val n = ScreenSnapshot.SIDE
        val data = IntArray(n * n) { 0x888888 }
        val a = ScreenSnapshot(573, 1280, data)
        val tap = ScreenCommand("tap", 500, 500)
        assertTrue(a.matches(ScreenSnapshot(1080, 2414, data), tap))
        assertFalse(a.matches(ScreenSnapshot(2414, 1080, data), tap))
        val changed = data.copyOf()
        for (i in 43..53) for (j in 43..53) changed[i*n+j] = 0
        assertFalse(a.matches(ScreenSnapshot(1080, 2414, changed), tap))
        assertTrue(a.matches(ScreenSnapshot(1080, 2414, changed), ScreenCommand("tap", 75, 95)))
        assertFalse(a.matches(ScreenSnapshot(1080, 2414, IntArray(n*n)), tap))
    }
}
