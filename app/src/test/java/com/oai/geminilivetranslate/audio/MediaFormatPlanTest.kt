package com.oai.geminilivetranslate.audio

import org.junit.Assert.*
import org.junit.Test

class MediaFormatPlanTest {
    @Test fun suffixControlsContainerAndMime() {
        for (plan in MediaFormatPlan.entries) {
            assertEquals(plan, MediaFormatPlan.fromName("Tên tệp.v1.${plan.name.lowercase()}"))
            assertEquals(plan.video, plan.mime.startsWith("video/"))
            assertTrue(plan.audioArgs.contains(plan.encoder))
        }
        assertEquals(MediaFormatPlan.MKV, MediaFormatPlan.fromName("test.MkV"))
        assertEquals("libmp3lame", MediaFormatPlan.fromName("a.mp3")?.encoder)
        assertNull(MediaFormatPlan.fromName("unknown.bin"))
        assertNull(MediaFormatPlan.fromName("mp4"))
    }

    @Test fun readerLimitsAndDefaults() {
        val original = TtsSelection(voiceName = "Lan")
        assertEquals(1f, original.rate, 0f)
        assertEquals(1f, original.pitch, 0f)
        val safe = TtsPreferences.sanitize(original.copy(rate = 10f, pitch = -1f))
        assertEquals(3f, safe.rate, 0f)
        assertEquals(.5f, safe.pitch, 0f)
        assertEquals(original, TtsPreferences.sanitize(original.copy(rate = Float.NaN, pitch = Float.POSITIVE_INFINITY)))
    }
}
