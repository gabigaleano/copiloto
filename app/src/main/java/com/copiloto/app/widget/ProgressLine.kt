package com.copiloto.app.widget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * Thin song-progress line: a track with a gold fill, drawn centered in the view's height so the
 * view can be taller than the line (bigger touch target). With [onSeek] set, tapping or dragging
 * along it seeks; the fraction follows the finger while dragging.
 */
class ProgressLine(context: Context, private val lineDp: Float) : View(context) {
    var fraction = 0f
        set(v) { val c = v.coerceIn(0f, 1f); if (c != field && !dragging) { field = c; invalidate() } }
    var onSeek: ((Float) -> Unit)? = null

    private var dragging = false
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
        if (onSeek != null && dragging) canvas.drawCircle(width * fraction, height / 2f, h * 1.8f, fill)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val seek = onSeek ?: return false
        val f = (e.x / width).coerceIn(0f, 1f)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent.requestDisallowInterceptTouchEvent(true); dragging = true }
            MotionEvent.ACTION_UP -> { dragging = false; seek(f) }
            MotionEvent.ACTION_CANCEL -> { dragging = false; invalidate(); return true }
        }
        if (dragging || e.actionMasked == MotionEvent.ACTION_UP) { fractionUnchecked(f) }
        return true
    }

    private fun fractionUnchecked(f: Float) {
        val wasDragging = dragging; dragging = false; fraction = f; dragging = wasDragging; invalidate()
    }
}
