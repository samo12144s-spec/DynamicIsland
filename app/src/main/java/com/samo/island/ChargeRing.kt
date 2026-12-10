package com.samo.island

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Charging: a thin coloured line running around the edge of the island, as far round as the battery is full.
 * Only the outline is drawn, so nothing sits over the middle (where the camera is).
 */
class ChargeRing(context: Context) : View(context) {

    private val d = resources.displayMetrics.density
    private val stroke = 2.5f * d
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()
    private val part = Path()
    private val measure = PathMeasure()
    private var level = 0f
    private var shown = 0f      // animated share of the outline
    private var glow = 1f       // slow breathing of the line
    private var grow: ValueAnimator? = null
    private val breathe = ValueAnimator.ofFloat(0.55f, 1f).apply {
        duration = 1400
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { glow = it.animatedValue as Float; invalidate() }
    }

    fun start(fraction: Float, c: Int) {
        level = fraction.coerceIn(0.03f, 1f)
        line.color = c
        track.color = Color.argb(60, Color.red(c), Color.green(c), Color.blue(c))
        if (visibility != VISIBLE) { visibility = VISIBLE; shown = 0f }
        grow?.cancel()
        grow = ValueAnimator.ofFloat(shown, level).apply {
            duration = 1100
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
        if (!breathe.isStarted) breathe.start()
    }

    fun stop() {
        grow?.cancel()
        breathe.cancel()
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val i = stroke / 2f
        val r = (h - stroke) / 2f
        val rect = RectF(i, i, w - i, h - i)
        // Outline starting at the top centre, going clockwise.
        path.reset()
        path.moveTo(w / 2f, i)
        path.lineTo(rect.right - r, i)
        path.arcTo(RectF(rect.right - 2 * r, rect.top, rect.right, rect.bottom), -90f, 180f)
        path.lineTo(rect.left + r, rect.bottom)
        path.arcTo(RectF(rect.left, rect.top, rect.left + 2 * r, rect.bottom), 90f, 180f)
        path.close()
        canvas.drawPath(path, track)
        measure.setPath(path, false)
        part.reset()
        measure.getSegment(0f, measure.length * shown, part, true)
        line.alpha = (255 * glow).toInt()
        canvas.drawPath(part, line)
    }
}
