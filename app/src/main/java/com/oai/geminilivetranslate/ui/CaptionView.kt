package com.oai.geminilivetranslate.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.view.View
import com.oai.geminilivetranslate.core.SubtitleStore

internal fun List<SubtitleStore.Cue>.indexAt(ms: Long): Int {
    var low = 0
    var high = size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (this[mid].startMs <= ms) low = mid + 1 else high = mid
    }
    return if (low > 0 && ms < this[low - 1].endMs) low - 1 else -1
}

class CaptionView(context: Context, attrs: AttributeSet) : View(context, attrs) {
    private val painter = CaptionPainter()
    var caption: String = ""
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        painter.draw(canvas, caption)
    }
}

internal class CaptionPainter {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        bgColor = 0xAA000000.toInt()
    }
    private var layout: StaticLayout? = null
    private var height = 0

    fun draw(canvas: Canvas, text: String) {
        if (text.isBlank()) return
        val width = (canvas.width * .92f).toInt().coerceAtLeast(1)
        if (layout?.text != text || layout?.width != width || height != canvas.height) {
            height = canvas.height
            paint.textSize = minOf(height * .058f, width * .052f)
            layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
        }
        val lines = layout ?: return
        canvas.save()
        canvas.translate((canvas.width - width) / 2f, (height * .93f - lines.height).coerceAtLeast(0f))
        lines.draw(canvas)
        canvas.restore()
    }
}
