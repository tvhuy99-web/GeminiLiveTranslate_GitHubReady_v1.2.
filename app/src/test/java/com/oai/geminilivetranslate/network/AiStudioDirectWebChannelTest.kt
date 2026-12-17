package com.oai.geminilivetranslate.network

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class AiStudioDirectWebChannelTest {

    @Test
    fun buildsScreenDescriptionSetupWithProactiveVideoAndCompression() {
        val spec = AiStudioBidiJspbCodec.SetupSpec(
            profile = AiStudioBidiJspbCodec.LiveProfile.SCREEN_DESCRIPTION,
            modelId = "gemini-live-1",
            targetLanguage = "vi",
            systemInstruction = "Mô tả màn hình bằng tiếng Việt",
            voiceName = "Zephyr",
            proactiveVideo = true,
            timezone = "Asia/Ho_Chi_Minh",
        )
        val setup = AiStudioBidiJspbCodec.buildSetupArray(spec)
        assertEquals("models/gemini-live-1", setup.getString(0))

        val genCfg = setup.getJSONArray(1)
        assertEquals(3, genCfg.getJSONArray(14).getInt(0)) // AUDIO
        assertEquals("Zephyr", genCfg.getJSONArray(15).getJSONArray(0).getJSONArray(0).getString(0))
        assertEquals(4, genCfg.getJSONArray(16).getInt(3)) // MINIMAL thinking
        assertEquals(2, genCfg.getInt(17)) // MEDIUM MediaResolution

        assertEquals("Mô tả màn hình bằng tiếng Việt", setup.getJSONArray(2).getJSONArray(0).getJSONArray(0).getString(1))
        assertEquals(104857, setup.getJSONArray(7).getInt(0)) // contextWindowCompression
        assertEquals(1, setup.getJSONArray(11).getInt(1)) // proactiveVideo
        assertEquals("Asia/Ho_Chi_Minh", setup.getJSONArray(15).getJSONArray(4).getString(0))

        val binding = AiStudioBidiJspbCodec.buildSetupBindingPrompt(spec)
        assertEquals("models/gemini-live-1 Mô tả màn hình bằng tiếng Việt", binding)

        val wire = JSONArray(AiStudioBidiJspbCodec.encodeSetupWire(setup, "!PROOF_SETUP"))
        assertEquals("!PROOF_SETUP", wire.getString(5))
        assertEquals("models/gemini-live-1", wire.getJSONArray(6).getString(0))
    }

    @Test
    fun buildsLiveTranslateSetupWith31SlotTranslationConfigAndNoCompression() {
        val spec = AiStudioBidiJspbCodec.SetupSpec(
            profile = AiStudioBidiJspbCodec.LiveProfile.TRANSLATE,
            modelId = "gemini-4-live-translate",
            targetLanguage = "vi",
            voiceName = "Kore",
            timezone = "Asia/Ho_Chi_Minh",
        )
        val setup = AiStudioBidiJspbCodec.buildSetupArray(spec)
        assertEquals("models/gemini-4-live-translate", setup.getString(0))
        assertTrue(setup.isNull(6)) // Live Translate omits sessionResumption when no token
        assertTrue(setup.isNull(7)) // Live Translate omits contextWindowCompression

        val genCfg = setup.getJSONArray(1)
        assertEquals(31, genCfg.length())
        assertEquals(0, genCfg.getInt(13))
        assertEquals(3, genCfg.getJSONArray(14).getInt(0)) // AUDIO
        assertEquals("vi", genCfg.getJSONArray(15).getString(1))
        assertTrue(genCfg.isNull(16)) // no thinking
        assertTrue(genCfg.isNull(17)) // no MediaResolution
        val translationCfg = genCfg.getJSONArray(30)
        assertEquals(0, translationCfg.getInt(0))
        assertEquals("vi", translationCfg.getString(1))
    }

    @Test
    fun buildsLiveTranscribeSetupWithTextModalityOnly() {
        val spec = AiStudioBidiJspbCodec.SetupSpec(
            profile = AiStudioBidiJspbCodec.LiveProfile.TRANSCRIBE,
            modelId = "gemini-transcribe-live-1",
            targetLanguage = "vi",
            timezone = "Asia/Ho_Chi_Minh",
        )
        val setup = AiStudioBidiJspbCodec.buildSetupArray(spec)
        assertEquals("models/gemini-transcribe-live-1", setup.getString(0))
        val genCfg = setup.getJSONArray(1)
        assertEquals(15, genCfg.length())
        assertEquals(1, genCfg.getJSONArray(14).getInt(0)) // TEXT only
    }

    @Test
    fun encodesRealtimeMediaFramesWithWaaProofAtField6() {
        val imgWire = JSONArray(AiStudioBidiJspbCodec.encodeRealtimeImageWire("AAEC", "!IMG_PROOF"))
        assertEquals("!IMG_PROOF", imgWire.getString(5))
        val imgPair = imgWire.getJSONArray(2).getJSONArray(3)
        assertEquals("image/jpeg", imgPair.getString(0))
        assertEquals("AAEC", imgPair.getString(1))

        val audioWire = JSONArray(AiStudioBidiJspbCodec.encodeRealtimeAudioWire("AAAA", "!AUD_PROOF"))
        assertEquals("!AUD_PROOF", audioWire.getString(5))
        val audioPair = audioWire.getJSONArray(2).getJSONArray(1)
        assertEquals("audio/pcm;rate=16000", audioPair.getString(0))
        assertEquals("AAAA", audioPair.getString(1))

        val endWire = JSONArray(AiStudioBidiJspbCodec.encodeMediaEndWire("!END_PROOF"))
        assertEquals("!END_PROOF", endWire.getString(5))
        assertEquals(1, endWire.getJSONArray(2).getInt(2))
    }

    @Test
    fun normalizesSparseJsonAndParsesLengthPrefixedFrames() {
        val sparse = """[,1,,"hello,,world",]"""
        val normalized = AiStudioBidiJspbCodec.normalizeSparseJson(sparse)
        val arr = JSONArray(normalized)
        assertTrue(arr.isNull(0))
        assertEquals(1, arr.getInt(1))
        assertTrue(arr.isNull(2))
        assertEquals("hello,,world", arr.getString(3))
        assertTrue(arr.isNull(4))

        val f1 = """[[1,["noop"]]]"""
        val f2 = """[[2,[null,[]]]]"""
        val stream = "${f1.length}\n$f1${f2.length}\n$f2" + "99\n[[3"
        val parsed = AiStudioBidiJspbCodec.parseLengthPrefixedFrames(stream)
        assertEquals(2, parsed.frames.size)
        assertEquals(f1, parsed.frames[0])
        assertEquals(f2, parsed.frames[1])
        assertEquals("99\n[[3", parsed.remaining)
    }

    @Test
    fun parsesHandshakeSidAndForwardAck() {
        val hsFrame = """[[0,["c","SID_ABC123","",8]]]"""
        val hsBody = "${hsFrame.length}\n$hsFrame"
        assertEquals("SID_ABC123", AiStudioBidiJspbCodec.parseHandshakeSid(hsBody))
        val realHsBody = "51\n[[0,[\"c\",\"JdYLnYr4aQswpvlex86fdg\",\"\",8,15,30000]]]\n"
        assertEquals("JdYLnYr4aQswpvlex86fdg", AiStudioBidiJspbCodec.parseHandshakeSid(realHsBody))
        assertTrue(AiStudioBidiJspbCodec.isValidForwardAck("[1, 42, 0]"))
        assertTrue(AiStudioBidiJspbCodec.isValidForwardAck("8\n[0,0,7]\n"))
        assertFalse(AiStudioBidiJspbCodec.isValidForwardAck("[1, 2]"))
        assertFalse(AiStudioBidiJspbCodec.isValidForwardAck("{\"error\":true}"))
    }

    @Test
    fun decodesServerEventsIncludingAudioTranscriptionsAndRpcError() {
        val setupFrame = """[[1,[[null,[]]]]]"""
        val setupEnvs = AiStudioBidiJspbCodec.decodeBackchannelFrame(setupFrame)
        assertEquals(1, setupEnvs.size)
        assertEquals(1L, setupEnvs[0].serverAid)
        assertTrue(setupEnvs[0].events.any { it is AiStudioBidiJspbCodec.ServerEvent.SetupComplete })

        val contentFrame =
            """[[2,[null,null,[[[[null,"Xin chào",["audio/pcm;rate=24000","AQID"]]]],1,null,null,1,["hello",1],["Xin chào",1],null,null,null,["hel"]]]]]"""
        val contentEnvs = AiStudioBidiJspbCodec.decodeBackchannelFrame(contentFrame)
        val events = contentEnvs.single().events
        assertTrue(events.any { it is AiStudioBidiJspbCodec.ServerEvent.ModelText && it.text == "Xin chào" })
        assertTrue(events.any { it is AiStudioBidiJspbCodec.ServerEvent.ModelAudio && it.base64Data == "AQID" })
        assertTrue(events.any { it is AiStudioBidiJspbCodec.ServerEvent.InputTranscription && it.text == "hello" })
        assertTrue(events.any { it is AiStudioBidiJspbCodec.ServerEvent.OutputTranscription && it.text == "Xin chào" })
        assertTrue(events.any { it is AiStudioBidiJspbCodec.ServerEvent.InterimInputTranscription && it.text == "hel" })
        assertTrue(events.any { it is AiStudioBidiJspbCodec.ServerEvent.TurnComplete })

        val errFrame = """[[3,{"__sm__":{"status":[[[7,"The caller does not have permission"]]]}}]]"""
        val errEvent = AiStudioBidiJspbCodec.decodeBackchannelFrame(errFrame).single().events.single()
            as AiStudioBidiJspbCodec.ServerEvent.RpcError
        assertEquals(7, errEvent.code)
        assertEquals(403, errEvent.httpStatus)
        assertTrue(errEvent.message.contains("permission"))
        assertTrue(errEvent.rawJson.contains("__sm__"))

        val strWrappedErr = """[[1,{"__sm__":{"status":["[3,\"Invalid argument\"]"]}}]]"""
        val strErrEvent = AiStudioBidiJspbCodec.decodeBackchannelFrame(strWrappedErr).single().events.single()
            as AiStudioBidiJspbCodec.ServerEvent.RpcError
        assertEquals(3, strErrEvent.code)
        assertEquals(400, strErrEvent.httpStatus)
        assertTrue(strErrEvent.message.contains("Invalid argument"))

        val objWrappedErr = """[[1,{"__sm__":{"status":[{"code":16,"message":"Unauthenticated"}]}}]]"""
        val objErrEvent = AiStudioBidiJspbCodec.decodeBackchannelFrame(objWrappedErr).single().events.single()
            as AiStudioBidiJspbCodec.ServerEvent.RpcError
        assertEquals(16, objErrEvent.code)
        assertEquals(401, objErrEvent.httpStatus)
        assertTrue(objErrEvent.message.contains("Unauthenticated"))
    }

    @Test
    fun buildsSapisidAuthorizationAndParsesBenefitTier() {
        val auth = AiStudioSessionAuthProvider.buildSapisidAuthorization(
            sapisid = "s0",
            sapisid1p = "s1",
            sapisid3p = "s3",
            unixSeconds = 1_700_000_000L,
        )
        assertTrue(auth.contains("SAPISIDHASH 1700000000_"))
        assertTrue(auth.contains("SAPISID1PHASH 1700000000_"))
        assertTrue(auth.contains("SAPISID3PHASH 1700000000_"))

        val snapshot = AiStudioSessionAuthProvider.AuthSnapshot(
            cookieHeader = "SAPISID=s0",
            sapisid = "s0",
            sapisid1p = "s1",
            sapisid3p = "s3",
            apiKey = "AIzaSyTestKey123456",
            authUser = "0",
            visitId = "visit-1",
            g1Tier = "TIER1",
            userAgent = "Mozilla/5.0",
        )
        val freshAuth = snapshot.freshAuthorizationHeader()
        assertTrue(freshAuth.contains("SAPISIDHASH "))
        assertTrue(freshAuth.contains("SAPISID1PHASH "))
        assertTrue(freshAuth.contains("SAPISID3PHASH "))

        assertEquals("TIER1", AiStudioSessionAuthProvider.parseBenefitTierResponse("[1]"))
        assertEquals("TIER2", AiStudioSessionAuthProvider.parseBenefitTierResponse("[2]"))
        assertNull(AiStudioSessionAuthProvider.parseBenefitTierResponse("[0]"))
        assertNull(AiStudioSessionAuthProvider.parseBenefitTierResponse("[]"))
        assertNotNull(AiStudioSessionAuthProvider.sha256LowerHex(""))
        assertEquals(64, AiStudioSessionAuthProvider.sha256LowerHex("").length)
    }

    @Test
    fun decodesPlus97ObfuscatedWaaChallenge() {
        val fakeProgram = "P".repeat(180)
        val innerArray = JSONArray()
            .put("meta")
            .put(JSONArray().put("//www.google.com/js/bg/AbCdEf1234567890.js"))
            .put(JSONArray())
            .put("AbCdEf1234567890")
            .put(fakeProgram)
            .put("bgGlobalVm")
        val plainBytes = innerArray.toString().toByteArray(Charsets.UTF_8)
        val obfuscatedBytes = ByteArray(plainBytes.size) { i ->
            ((plainBytes[i].toInt() - 97) and 0xFF).toByte()
        }
        val b64 = Base64.getEncoder().encodeToString(obfuscatedBytes)
        val rawCreateResp = JSONArray().put("ok").put(b64).toString()

        val decoded = AiStudioWaaWebViewHost.decodeWaaChallenge(rawCreateResp)
        assertEquals("https://www.google.com/js/bg/AbCdEf1234567890.js", decoded.interpreterUrl)
        assertEquals("AbCdEf1234567890", decoded.interpreterHash)
        assertEquals(fakeProgram, decoded.program)
        assertEquals("bgGlobalVm", decoded.globalName)
        assertTrue(decoded.slotShape.contains("4:str(180)"))
    }
}
