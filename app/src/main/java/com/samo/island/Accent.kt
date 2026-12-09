package com.samo.island

import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable

/** Colours for the glow behind an open card, so each one carries a bit of its app. */
object Accent {

    /** The app's notification colour if it set one, otherwise the main colour of its logo. */
    fun of(n: Notification?, icon: Drawable?): Int {
        val c = n?.color ?: 0
        if (c != 0 && c != Notification.COLOR_DEFAULT && saturation(c) > 0.25f) return brighten(c)
        return fromIcon(icon)
    }

    /** Average of the logo's colourful pixels (white backgrounds and black outlines don't count). */
    fun fromIcon(d: Drawable?): Int {
        if (d == null) return Color.WHITE
        return try {
            val size = 24
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val old = d.copyBounds()
            d.setBounds(0, 0, size, size)
            d.draw(Canvas(bmp))
            d.bounds = old
            var r = 0L; var g = 0L; var b = 0L; var n = 0
            val hsv = FloatArray(3)
            for (x in 0 until size) for (y in 0 until size) {
                val p = bmp.getPixel(x, y)
                if (Color.alpha(p) < 128) continue
                Color.colorToHSV(p, hsv)
                if (hsv[1] < 0.3f || hsv[2] < 0.25f) continue
                r += Color.red(p); g += Color.green(p); b += Color.blue(p); n++
            }
            if (n == 0) Color.WHITE else brighten(Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt()))
        } catch (e: Exception) {
            Color.WHITE
        }
    }

    private fun saturation(c: Int): Float {
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        return hsv[1]
    }

    private fun brighten(c: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        hsv[1] = (hsv[1] * 1.15f).coerceAtMost(1f)
        hsv[2] = hsv[2].coerceAtLeast(0.85f)
        return Color.HSVToColor(hsv)
    }
}
