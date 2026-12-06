package com.oai.geminilivetranslate.video

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenFrameCaptureTest {
    @Test
    fun identicalFramesAreDetectedAsStatic() {
        val a = ByteArray(576) { 100 }
        val b = ByteArray(576) { 100 }
        assertTrue(ScreenFrameCapture.isStaticFrame(a, b))
    }

    @Test
    fun localizedVisualChangeIsNotStatic() {
        val a = ByteArray(576) { 100 }
        val b = ByteArray(576) { 100 }
        b[120] = 160.toByte()
        assertFalse(ScreenFrameCapture.isStaticFrame(a, b))
    }

    @Test
    fun sampleLumaGridComputesExpectedLuminance() {
        val width = 4
        val height = 4
        val buffer = ByteBuffer.allocate(width * height * 4)
        for (i in 0 until width * height) {
            buffer.put(200.toByte())
            buffer.put(100.toByte())
            buffer.put(50.toByte())
            buffer.put(255.toByte())
        }
        buffer.flip()
        val grid = ScreenFrameCapture.sampleLumaGrid(buffer, width, height, 4, width * 4, gridSide = 2)
        assertNotNull(grid)
        assertEquals(4, grid!!.size)
        val expected = ((200 * 77 + 100 * 150 + 50 * 29) ushr 8).toByte()
        assertTrue(grid.all { it == expected })
    }
}
