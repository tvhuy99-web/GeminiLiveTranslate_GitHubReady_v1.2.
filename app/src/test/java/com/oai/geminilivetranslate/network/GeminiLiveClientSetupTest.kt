package com.oai.geminilivetranslate.network

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveClientSetupTest {
    @Test
    fun translationSetupMatchesWorkingLuaPayload() {
        val root = JSONObject(
            GeminiLiveClient.createSetupMessage(
                model = "gemini-4-live-translate",
                targetLanguage = "vi",
                echoTargetLanguage = false,
                resumeHandle = "resume-token",
            )
        )
        val setup = root.getJSONObject("setup")
        val generationConfig = setup.getJSONObject("generationConfig")
        val translationConfig = generationConfig.getJSONObject("translationConfig")

        assertEquals("models/gemini-4-live-translate", setup.getString("model"))
        assertEquals("AUDIO", generationConfig.getJSONArray("responseModalities").getString(0))
        assertEquals("vi", translationConfig.getString("targetLanguageCode"))
        assertFalse(translationConfig.getBoolean("echoTargetLanguage"))

        assertFalse(generationConfig.has("inputAudioTranscription"))
        assertFalse(generationConfig.has("outputAudioTranscription"))
        assertFalse(setup.has("inputAudioTranscription"))
        assertFalse(setup.has("outputAudioTranscription"))

        assertFalse(generationConfig.has("contextWindowCompression"))
        val compression = setup.getJSONObject("contextWindowCompression")
        assertTrue(compression.has("slidingWindow"))
        assertEquals(0, compression.getJSONObject("slidingWindow").length())

        assertTrue(setup.has("sessionResumption"))
        assertEquals("resume-token", setup.getJSONObject("sessionResumption").getString("handle"))
    }

    @Test
    fun transcriptionSetupUsesTextAndInputTranscription() {
        val setup = JSONObject(
            GeminiLiveClient.createSetupMessage(
                model = "gemini-3.5-transcribe-live",
                targetLanguage = "vi",
                echoTargetLanguage = false,
                operationMode = GeminiLiveClient.OperationMode.TRANSCRIBE,
            )
        ).getJSONObject("setup")
        val generationConfig = setup.getJSONObject("generationConfig")

        assertEquals("models/gemini-3.5-transcribe-live", setup.getString("model"))
        assertEquals("TEXT", generationConfig.getJSONArray("responseModalities").getString(0))
        assertTrue(setup.has("inputAudioTranscription"))
        assertEquals(0, setup.getJSONObject("inputAudioTranscription").getJSONArray("languageCodes").length())
        assertFalse(generationConfig.has("translationConfig"))
        assertFalse(setup.has("contextWindowCompression"))
        assertFalse(setup.has("sessionResumption"))
    }

    @Test
    fun newSessionOmitsEmptySessionResumptionObject() {
        val setup = JSONObject(
            GeminiLiveClient.createSetupMessage(
                model = "gemini-4-live-translate",
                targetLanguage = "vi",
                echoTargetLanguage = true,
                resumeHandle = null,
            )
        ).getJSONObject("setup")

        assertFalse(setup.has("sessionResumption"))
        assertFalse(setup.getJSONObject("generationConfig").has("speechConfig"))
        assertFalse(setup.has("systemInstruction"))
        assertTrue(setup.getJSONObject("contextWindowCompression").has("slidingWindow"))
    }

    @Test
    fun translationSetupIncludesPresetVoiceAndInstructionWhenProvided() {
        val setup = JSONObject(
            GeminiLiveClient.createSetupMessage(
                model = "gemini-4-live-translate",
                targetLanguage = "vi",
                echoTargetLanguage = false,
                voiceName = "Aoede",
                systemInstruction = "Giữ nguyên tên riêng Gemini.",
            )
        ).getJSONObject("setup")
        val generationConfig = setup.getJSONObject("generationConfig")
        val voiceName = generationConfig
            .getJSONObject("speechConfig")
            .getJSONObject("voiceConfig")
            .getJSONObject("prebuiltVoiceConfig")
            .getString("voiceName")
        assertEquals("Aoede", voiceName)
        val instruction = setup.getJSONObject("systemInstruction")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertEquals("Giữ nguyên tên riêng Gemini.", instruction)
    }
}
