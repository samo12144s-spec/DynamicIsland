package com.samo.island

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.roundToInt

/**
 * Flashlight brightness: a wide rounded bar that fills with white light.
 * Drag (or tap) along it to pick a level from 1 to [max].
 */
@SuppressLint("ClickableViewAccessibility")
class BrightnessBar(context: Context) : View(context) {

    var max = 1
        set(v) { field = v.coerceAtLeast(1); invalidate() }

    /** Called with the new level (1..max) when the user changes it. */
    var onLevel: (Int) -> Unit = {}

    private var level = 1
    private var shown = 0f      // animated fill, 0..1

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2C2C2E") }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#55000000") }
    private val rect = RectF()
    private val clip = Path()
    private var anim: ValueAnimator? = null

    fun setLevel(l: Int, animate: Boolean = true) {
        level = l.coerceIn(1, max)
        val target = level.toFloat() / max
        anim?.cancel()
        if (!animate) { shown = target; invalidate(); return }
        anim = ValueAnimator.ofFloat(shown, target).apply {
            duration = 260
            interpolator = DecelerateInterpolator()
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                // Left to right in every language: more light to the right.
                val f = (e.x / width).coerceIn(0f, 1f)
                val l = (f * max).roundToInt().coerceIn(1, max)
                if (l != level) { setLevel(l); onLevel(l) }
                return true
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, track)

        clip.reset()
        clip.addRoundRect(rect, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clip)
        val end = w * shown
        fill.shader = LinearGradient(0f, 0f, end.coerceAtLeast(1f), 0f,
            Color.parseColor("#99FFFFFF"), Color.WHITE, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, end, h, fill)
        // Faint marks between the levels.
        if (max in 2..10) for (i in 1 until max) {
            val x = w * i / max
            canvas.drawRect(x - 1f, h * 0.35f, x + 1f, h * 0.65f, tick)
        }
        canvas.restore()
    }
}
