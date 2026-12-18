package com.oai.geminilivetranslate.core

import com.oai.geminilivetranslate.network.GeminiLiveDuplexScreenClient
import com.oai.geminilivetranslate.network.GeminiScreenDescriptionLiveClient
import com.oai.geminilivetranslate.service.ScreenControlAccessibilityService
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenControlProtocolTest {

    @Test
    fun bidiAndInteractionsDeclareAllScreenControlTools() {
        val bidiTools = ScreenControlProtocol.bidiToolsJson()
        assertEquals(1, bidiTools.length())
        val decls = bidiTools.getJSONObject(0).getJSONArray("functionDeclarations")
        val bidiNames = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }.toSet()

        val expected = setOf(
            ScreenControlProtocol.TOOL_TAP,
            ScreenControlProtocol.TOOL_DOUBLE_TAP,
            ScreenControlProtocol.TOOL_LONG_PRESS,
            ScreenControlProtocol.TOOL_SWIPE,
            ScreenControlProtocol.TOOL_SCROLL,
            ScreenControlProtocol.TOOL_TYPE_TEXT,
            ScreenControlProtocol.TOOL_SYSTEM_ACTION,
        )
        assertEquals(expected, bidiNames)

        val interTools = ScreenControlProtocol.interactionsToolsJson()
        val interNames = (0 until interTools.length()).map { interTools.getJSONObject(it).getString("name") }.toSet()
        assertEquals(expected, interNames)
    }

    @Test
    fun parseAndStripInlineCommands() {
        val sample = "Đã nhấn nút Open [[TAP:520,810,Open]] rồi cuộn xuống [[SCROLL:down]] và quay lại [[BACK]]"
        val cmds = ScreenControlProtocol.parseInlineCommands(sample)
        assertEquals(3, cmds.size)

        assertEquals(ScreenControlProtocol.TOOL_TAP, cmds[0].toolName)
        assertEquals(520, cmds[0].args.getInt("x"))
        assertEquals(810, cmds[0].args.getInt("y"))
        assertEquals("Open", cmds[0].args.getString("label"))

        assertEquals(ScreenControlProtocol.TOOL_SCROLL, cmds[1].toolName)
        assertEquals("down", cmds[1].args.getString("direction"))

        assertEquals(ScreenControlProtocol.TOOL_SYSTEM_ACTION, cmds[2].toolName)
        assertEquals("back", cmds[2].args.getString("action"))

        assertEquals("Đã nhấn nút Open rồi cuộn xuống và quay lại", ScreenControlProtocol.stripInlineCommands(sample))
    }

    @Test
    fun parseSwipeAndTypeInlineCommands() {
        val sample = "[[SWIPE:500,800,500,250,400]] [[TYPE:480,320:Xin chào: bạn]] [[DTAP:120,90]] [[HOLD:300,600,900]]"
        val cmds = ScreenControlProtocol.parseInlineCommands(sample)
        assertEquals(4, cmds.size)

        assertEquals(ScreenControlProtocol.TOOL_SWIPE, cmds[0].toolName)
        assertEquals(500, cmds[0].args.getInt("x1"))
        assertEquals(800, cmds[0].args.getInt("y1"))
        assertEquals(500, cmds[0].args.getInt("x2"))
        assertEquals(250, cmds[0].args.getInt("y2"))
        assertEquals(400L, cmds[0].args.getLong("duration_ms"))

        assertEquals(ScreenControlProtocol.TOOL_TYPE_TEXT, cmds[1].toolName)
        assertEquals(480, cmds[1].args.getInt("x"))
        assertEquals(320, cmds[1].args.getInt("y"))
        assertEquals("Xin chào: bạn", cmds[1].args.getString("text"))

        assertEquals(ScreenControlProtocol.TOOL_DOUBLE_TAP, cmds[2].toolName)
        assertEquals(ScreenControlProtocol.TOOL_LONG_PRESS, cmds[3].toolName)
        assertEquals(900L, cmds[3].args.getLong("duration_ms"))
    }

    @Test
    fun normToPixelClampsSafelyWithinPhysicalBounds() {
        assertEquals(1, ScreenControlAccessibilityService.normToPixel(0, 1080))
        assertEquals(540, ScreenControlAccessibilityService.normToPixel(500, 1080))
        assertEquals(1078, ScreenControlAccessibilityService.normToPixel(1000, 1080))
        assertEquals(1, ScreenControlAccessibilityService.normToPixel(-50, 1080))
        assertEquals(1078, ScreenControlAccessibilityService.normToPixel(1500, 1080))
    }

    @Test
    fun liveClientsIncludeToolsOnlyWhenScreenControlEnabled() {
        val bidiOff = JSONObject(
            GeminiScreenDescriptionLiveClient.createSetupMessage(
                outputLanguage = "tiếng Việt",
                screenControlEnabled = false,
            ),
        ).getJSONObject("setup")
        assertFalse(bidiOff.has("tools"))

        val bidiOn = JSONObject(
            GeminiScreenDescriptionLiveClient.createSetupMessage(
                outputLanguage = "tiếng Việt",
                screenControlEnabled = true,
            ),
        ).getJSONObject("setup")
        assertTrue(bidiOn.has("tools"))

        val duplexOff = JSONObject(
            GeminiLiveDuplexScreenClient.createInteractionMessage(
                outputLanguage = "tiếng Việt",
                screenControlEnabled = false,
            ),
        )
        assertFalse(duplexOff.has("tools"))

        val duplexOn = JSONObject(
            GeminiLiveDuplexScreenClient.createInteractionMessage(
                outputLanguage = "tiếng Việt",
                screenControlEnabled = true,
            ),
        )
        assertTrue(duplexOn.has("tools"))
    }

    @Test
    fun screenControlReplacesCustomPromptWithDedicatedCommandsPrompt() {
        val conflictingCustomPrompt = "LỜI NHẮC TỰ CHỈNH: Bạn chỉ được mô tả, tuyệt đối không thao tác."

        val bidiOn = JSONObject(
            GeminiScreenDescriptionLiveClient.createSetupMessage(
                outputLanguage = "tiếng Việt",
                customPrompt = conflictingCustomPrompt,
                screenControlEnabled = true,
            ),
        ).getJSONObject("setup")
        val bidiInstruction = bidiOn
            .getJSONObject("systemInstruction")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertFalse(bidiInstruction.contains(conflictingCustomPrompt))
        assertTrue(bidiInstruction.contains(ScreenControlProtocol.TOOL_TAP))
        assertTrue(bidiInstruction.contains(ScreenControlProtocol.TOOL_SWIPE))
        assertTrue(bidiInstruction.contains(ScreenControlProtocol.TOOL_SYSTEM_ACTION))

        val duplexOn = JSONObject(
            GeminiLiveDuplexScreenClient.createInteractionMessage(
                outputLanguage = "tiếng Việt",
                customPrompt = conflictingCustomPrompt,
                screenControlEnabled = true,
            ),
        )
        val duplexInstruction = duplexOn.getString("system_instruction")
        assertFalse(duplexInstruction.contains(conflictingCustomPrompt))
        assertTrue(duplexInstruction.contains(ScreenControlProtocol.TOOL_TAP))
        assertTrue(duplexInstruction.contains(ScreenControlProtocol.TOOL_TYPE_TEXT))

        val studioInstruction = ScreenControlProtocol.controlSystemInstruction("tiếng Việt", useNativeTools = false)
        assertTrue(studioInstruction.contains("[[TAP:x,y]]"))
        assertTrue(studioInstruction.contains("[[SCROLL:down|up|left|right]]"))
        assertTrue(studioInstruction.contains("[[BACK]]"))
    }
}
