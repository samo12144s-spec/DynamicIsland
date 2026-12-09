package com.samo.island

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * Charging animation: liquid that flows in from the left up to the battery level,
 * with a gently moving wavy edge, like water filling the island.
 */
class LiquidFill(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var color = Color.GREEN
    private var target = 0f      // battery level, 0..1
    private var level = 0f       // current fill, animates 0 -> target
    private var phase = 0f       // wave movement
    private var running = false

    private val fill = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1400
        interpolator = DecelerateInterpolator(1.4f)
        addUpdateListener { level = target * (it.animatedValue as Float); invalidate() }
    }

    private val wave = ValueAnimator.ofFloat(0f, (2 * PI).toFloat()).apply {
        duration = 1600
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { phase = it.animatedValue as Float; invalidate() }
    }

    /** Starts filling from empty; does nothing if already filling to the same level. */
    fun start(fraction: Float, c: Int) {
        val f = fraction.coerceIn(0f, 1f)
        if (running && f == target && c == color) return
        target = f
        color = c
        running = true
        visibility = VISIBLE
        fill.cancel(); fill.start()
        if (!wave.isStarted) wave.start()
    }

    fun stop() {
        if (!running) return
        running = false
        fill.cancel(); wave.cancel()
        level = 0f
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        fill.cancel(); wave.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (level <= 0f) return
        val w = width.toFloat()
        val h = height.toFloat()
        val edge = w * level
        val amp = h * 0.12f

        // Brighter towards the moving edge, fading into the black on the left.
        paint.shader = LinearGradient(
            0f, 0f, edge + amp, 0f,
            Color.argb(40, Color.red(color), Color.green(color), Color.blue(color)),
            Color.argb(150, Color.red(color), Color.green(color), Color.blue(color)),
            Shader.TileMode.CLAMP,
        )

        path.reset()
        path.moveTo(0f, 0f)
        val steps = 16
        for (i in 0..steps) {
            val y = h * i / steps
            val x = edge + amp * sin(phase + 2f * PI.toFloat() * i / steps)
            path.lineTo(x.coerceAtLeast(0f), y)
        }
        path.lineTo(0f, h)
        path.close()
        canvas.drawPath(path, paint)
    }
}
