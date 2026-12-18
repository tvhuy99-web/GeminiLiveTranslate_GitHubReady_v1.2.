package com.oai.geminilivetranslate.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

/**
 * Draws a subtle, high-contrast 0..1000 coordinate reference grid directly onto outbound
 * screenshots sent to Gemini Live when voice screen control is enabled.
 *
 * The user's real screen is never modified; only the JPEG frame transmitted to the model
 * includes these anchor lines and edge tick labels so the model can localize small buttons
 * on inaccessible UIs (games, canvas, unlabeled icons) accurately.
 */
object ScreenCoordinateGrid {
    private val STEP_MARKS = intArrayOf(100, 200, 300, 400, 500, 600, 700, 800, 900)

    fun drawOnto(bitmap: Bitmap) {
        if (!bitmap.isMutable || bitmap.width < 64 || bitmap.height < 64) return
        val canvas = Canvas(bitmap)
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        val minDim = minOf(w, h)

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(115, 0, 0, 0)
            strokeWidth = (minDim * 0.0032f).coerceIn(1.5f, 3.0f)
            style = Paint.Style.STROKE
        }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(135, 255, 255, 255)
            strokeWidth = (minDim * 0.0016f).coerceIn(0.9f, 1.8f)
            style = Paint.Style.STROKE
        }
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(165, 0, 0, 0)
            style = Paint.Style.FILL
        }
        val textSize = (minDim * 0.024f).coerceIn(11f, 20f)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 255, 255, 255)
            this.textSize = textSize
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.CENTER
        }
        val leftTextPaint = Paint(textPaint).apply {
            textAlign = Paint.Align.LEFT
        }
        val pillPadX = textSize * 0.25f
        val pillPadY = textSize * 0.16f
        val pillRect = RectF()

        for (mark in STEP_MARKS) {
            val frac = mark / 1000f
            val x = w * frac
            val y = h * frac

            // Vertical line
            canvas.drawLine(x, 0f, x, h, shadowPaint)
            canvas.drawLine(x, 0f, x, h, linePaint)

            // Horizontal line
            canvas.drawLine(0f, y, w, y, shadowPaint)
            canvas.drawLine(0f, y, w, y, linePaint)

            val label = mark.toString()
            val tw = textPaint.measureText(label)

            // Top X tick pill
            val topBaseline = textSize + pillPadY
            pillRect.set(
                (x - tw / 2f - pillPadX).coerceAtLeast(1f),
                1f,
                (x + tw / 2f + pillPadX).coerceAtMost(w - 1f),
                topBaseline + pillPadY,
            )
            canvas.drawRoundRect(pillRect, 3f, 3f, pillPaint)
            canvas.drawText(label, pillRect.centerX(), topBaseline - pillPadY * 0.3f, textPaint)

            // Left Y tick pill
            val leftBaseline = (y + textSize * 0.35f).coerceIn(textSize + 2f, h - 2f)
            pillRect.set(
                1f,
                (leftBaseline - textSize - pillPadY * 0.4f).coerceAtLeast(1f),
                (tw + pillPadX * 2f + 2f).coerceAtMost(w - 1f),
                (leftBaseline + pillPadY).coerceAtMost(h - 1f),
            )
            canvas.drawRoundRect(pillRect, 3f, 3f, pillPaint)
            canvas.drawText(label, pillRect.left + pillPadX, leftBaseline - pillPadY * 0.2f, leftTextPaint)
        }
    }
}
