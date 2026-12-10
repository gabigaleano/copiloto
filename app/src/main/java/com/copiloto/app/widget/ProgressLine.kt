package com.copiloto.app.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Thin song-progress line: a rounded track with a gold fill, centered in the view's height. */
class ProgressLine(context: Context, private val lineDp: Float) : View(context) {
    var fraction = 0f
        set(v) { val c = v.coerceIn(0f, 1f); if (c != field) { field = c; invalidate() } }

    private val d = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2F3036") }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E3B341") }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val h = lineDp * d
        val top = (height - h) / 2f
        val r = h / 2f
        rect.set(0f, top, width.toFloat(), top + h); canvas.drawRoundRect(rect, r, r, track)
        if (fraction > 0f) { rect.set(0f, top, width * fraction, top + h); canvas.drawRoundRect(rect, r, r, fill) }
    }
}
