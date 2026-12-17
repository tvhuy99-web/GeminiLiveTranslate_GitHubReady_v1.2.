package com.oai.geminilivetranslate.network

import com.oai.geminilivetranslate.core.GeminiSentences
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiStudioWordTimingTest {
    @Test fun studioWordsFeedTheSameSentenceClockAsApiWords() {
        val words = studioWordTimes(JSONArray("""[["Xin",25000,25200],["chào",25300,26000],["Bạn",30000,30400],["khỏe",30500,30900],["không",31000,32000]]"""))
        val sentences = GeminiSentences.align("Xin chào. Bạn khỏe không?", words)
        assertEquals(2, sentences.size)
        assertEquals(25000L, sentences[0].startMs)
        assertEquals(26000L, sentences[0].endMs)
        assertEquals(30000L, sentences[1].startMs)
        assertEquals(32000L, sentences[1].endMs)
        assertEquals("Bạn khỏe không?", sentences[1].text)
    }

    @Test fun noSyntheticTimesOrPartialCaptions() {
        assertTrue(studioWordTimes(null).isEmpty())
        assertTrue(studioWordTimes(JSONArray("""[["A",0,100],["B",100]]""")).isEmpty())
        val partial = studioWordTimes(JSONArray("""[["A",0,100]]"""))
        assertTrue(GeminiSentences.align("A. B.", partial).isEmpty())
    }
}
