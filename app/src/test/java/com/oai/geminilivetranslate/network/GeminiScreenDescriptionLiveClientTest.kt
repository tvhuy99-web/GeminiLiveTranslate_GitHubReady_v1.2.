package com.oai.geminilivetranslate.network

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class GeminiScreenDescriptionLiveClientTest {
    @Test
    fun setupKeepsAudioOutputWithoutAudioInputConfiguration() {
        val setup = JSONObject(
            GeminiScreenDescriptionLiveClient.createSetupMessage("Tiếng Việt (vi)"),
        ).getJSONObject("setup")

        assertEquals("models/gemini-live-1", setup.getString("model"))
        assertFalse(setup.has("responseModalities"))
        val generationConfig = setup.getJSONObject("generationConfig")
        assertEquals("AUDIO", generationConfig.getJSONArray("responseModalities").getString(0))
        assertTrue(setup.has("systemInstruction"))
        assertTrue(setup.has("outputAudioTranscription"))
        assertFalse(setup.has("inputAudioTranscription"))
        assertTrue(setup.has("contextWindowCompression"))
        assertTrue(setup.has("sessionResumption"))
        assertFalse(setup.getJSONObject("sessionResumption").has("handle"))
    }

    @Test
    fun customPromptReplacesDefaultSystemInstruction() {
        val custom = "Chỉ mô tả hành động và chữ quan trọng trên màn hình."
        val setup = JSONObject(
            GeminiScreenDescriptionLiveClient.createSetupMessage(
                outputLanguage = "Tiếng Việt (vi)",
                customPrompt = custom,
            ),
        ).getJSONObject("setup")

        val instruction = setup.getJSONObject("systemInstruction")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertEquals(custom, instruction)
    }

    @Test
    fun presetVoiceIsIncludedInSpeechConfigWhenProvided() {
        val setup = JSONObject(
            GeminiScreenDescriptionLiveClient.createSetupMessage(
                outputLanguage = "Tiếng Việt (vi)",
                voiceName = "Puck",
            ),
        ).getJSONObject("setup")
        val voiceName = setup.getJSONObject("generationConfig")
            .getJSONObject("speechConfig")
            .getJSONObject("voiceConfig")
            .getJSONObject("prebuiltVoiceConfig")
            .getString("voiceName")
        assertEquals("Puck", voiceName)
        assertTrue(setup.has("proactivity"))
    }

    @Test
    fun proactiveVideoDisabledOmitsProactivityConfig() {
        val setup = JSONObject(
            GeminiScreenDescriptionLiveClient.createSetupMessage(
                outputLanguage = "Tiếng Việt (vi)",
                proactiveVideo = false,
            ),
        ).getJSONObject("setup")
        assertFalse(setup.has("proactivity"))
    }

    @Test
    fun proactiveVideoAddsProactivityConfigWhenEnabled() {
        val setup = JSONObject(
            GeminiScreenDescriptionLiveClient.createSetupMessage(
                outputLanguage = "Tiếng Việt (vi)",
                proactiveVideo = true,
            ),
        ).getJSONObject("setup")
        val proactivity = setup.getJSONObject("proactivity")
        assertTrue(proactivity.getBoolean("proactiveAudio"))
        assertTrue(proactivity.getBoolean("proactiveVideo"))
    }

    @Test
    fun blankCustomPromptFallsBackToDefaultSystemInstruction() {
        val setup = JSONObject(
            GeminiScreenDescriptionLiveClient.createSetupMessage(
                outputLanguage = "Tiếng Việt (vi)",
                customPrompt = "   ",
            ),
        ).getJSONObject("setup")

        val instruction = setup.getJSONObject("systemInstruction")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertTrue(instruction.contains("thuyết minh hình ảnh theo thời gian thực"))
        assertNotEquals("", instruction)
    }

    @Test
    fun resumedSetupCarriesOnlyTheProvidedSessionHandle() {
        val handle = "resume-handle-123"
        val setup = JSONObject(
            GeminiScreenDescriptionLiveClient.createSetupMessage(
                outputLanguage = "Tiếng Việt (vi)",
                resumptionHandle = handle,
            ),
        ).getJSONObject("setup")

        val resumption = setup.getJSONObject("sessionResumption")
        assertEquals(handle, resumption.getString("handle"))
        assertEquals(1, resumption.length())
        assertFalse(setup.has("inputAudioTranscription"))
        assertFalse(setup.has("responseModalities"))
        assertEquals(
            "AUDIO",
            setup.getJSONObject("generationConfig")
                .getJSONArray("responseModalities")
                .getString(0),
        )
    }

    @Test
    fun videoMessageContainsOnlyVideoRealtimeMedia() {
        val frame = byteArrayOf(1, 2, 3, 4, 5)
        val realtimeInput = JSONObject(
            GeminiScreenDescriptionLiveClient.createVideoMessage(frame),
        ).getJSONObject("realtimeInput")

        assertTrue(realtimeInput.has("video"))
        assertFalse(realtimeInput.has("audio"))
        assertFalse(realtimeInput.has("audioStreamEnd"))

        val video = realtimeInput.getJSONObject("video")
        assertEquals("image/jpeg", video.getString("mimeType"))
        assertArrayEquals(frame, Base64.getDecoder().decode(video.getString("data")))
    }

    @Test
    fun heartbeatTriggersVisualReasoningWithoutAudioInput() {
        val realtimeInput = JSONObject(
            GeminiScreenDescriptionLiveClient.createHeartbeatMessage(),
        ).getJSONObject("realtimeInput")

        assertTrue(realtimeInput.getString("text").isNotBlank())
        assertFalse(realtimeInput.has("audio"))
        assertFalse(realtimeInput.has("video"))
        assertFalse(realtimeInput.has("audioStreamEnd"))
    }

    @Test
    fun isTurnFinallyCompleteRespectsInteractionStatusForThinkingModels() {
        assertTrue(GeminiScreenDescriptionLiveClient.isTurnFinallyComplete(turnComplete = true))
        assertFalse(GeminiScreenDescriptionLiveClient.isTurnFinallyComplete(turnComplete = false))
        assertFalse(
            GeminiScreenDescriptionLiveClient.isTurnFinallyComplete(
                turnComplete = true,
                interactionStatus = "IN_PROGRESS",
            ),
        )
        assertTrue(
            GeminiScreenDescriptionLiveClient.isTurnFinallyComplete(
                turnComplete = true,
                interactionStatus = "IDLE",
            ),
        )
        assertTrue(
            GeminiScreenDescriptionLiveClient.isTurnFinallyComplete(
                turnComplete = false,
                interactionStatus = "IDLE",
            ),
        )
    }

    @Test
    fun systemInstructionOmitsHeartbeatWordingWhenProactiveVideoEnabled() {
        val proactivePrompt = GeminiScreenDescriptionLiveClient.systemInstruction(
            outputLanguage = "Tiếng Việt",
            proactiveVideo = true,
        )
        val heartbeatPrompt = GeminiScreenDescriptionLiveClient.systemInstruction(
            outputLanguage = "Tiếng Việt",
            proactiveVideo = false,
        )

        assertFalse(proactivePrompt.lowercase().contains("heartbeat"))
        assertTrue(heartbeatPrompt.lowercase().contains("heartbeat"))
    }

    @Test
    fun micEnabledAddsRealtimeInputConfigWithLowSensitivityVad() {
        val setup = JSONObject(
            GeminiScreenDescriptionLiveClient.createSetupMessage(
                outputLanguage = "Tiếng Việt (vi)",
                micEnabled = true,
            ),
        ).getJSONObject("setup")

        val realtimeInputConfig = setup.getJSONObject("realtimeInputConfig")
        assertEquals("START_OF_ACTIVITY_INTERRUPTS", realtimeInputConfig.getString("activityHandling"))
        val vad = realtimeInputConfig.getJSONObject("automaticActivityDetection")
        assertEquals("START_SENSITIVITY_LOW", vad.getString("startOfSpeechSensitivity"))
        assertEquals("END_SENSITIVITY_LOW", vad.getString("endOfSpeechSensitivity"))
        assertEquals(120, vad.getInt("prefixPaddingMs"))
        assertEquals(500, vad.getInt("silenceDurationMs"))
    }
}
