package com.samo.island

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/** Thin rounded song-progress bar. */
class MediaProgress(context: Context) : View(context) {

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#33FFFFFF") }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    var fraction: Float = 0f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }

    var color: Int = Color.WHITE
        set(v) {
            field = v
            fill.color = v
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val r = h / 2f
        canvas.drawRoundRect(0f, 0f, width.toFloat(), h, r, r, track)
        val end = width * fraction
        if (end > 0f) canvas.drawRoundRect(0f, 0f, max(end, h), h, r, r, fill)
    }

    private fun max(a: Float, b: Float) = if (a > b) a else b
}
