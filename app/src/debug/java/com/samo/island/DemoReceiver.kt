package com.samo.island

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader

/**
 * Debug-only test hook. Examples:
 *   adb shell am broadcast -a com.samo.island.DEMO -p com.samo.island --es type notif
 *   adb shell am broadcast -a com.samo.island.DEMO -p com.samo.island --es type media [--es pkg <music app>]
 *   adb shell am broadcast -a com.samo.island.DEMO -p com.samo.island --es type charge
 *   adb shell am broadcast -a com.samo.island.DEMO -p com.samo.island --es type clear
 */
class DemoReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getStringExtra("type")) {
            "notif" -> IslandBus.post(
                IslandEvent.Notif(
                    title = i.getStringExtra("title") ?: "أحمد",
                    text = i.getStringExtra("text") ?: "وصلت؟ أنا ناطرك قدام الباب 👋",
                    icon = c.applicationInfo.loadIcon(c.packageManager),
                    intent = null,
                    pkg = c.packageName,
                    app = i.getStringExtra("app") ?: "الرسائل",
                )
            )
            "media" -> {
                val art = art(Color.parseColor("#FF6B3D"), Color.parseColor("#8E2DE2"))
                IslandBus.post(
                    IslandEvent.Media(
                        title = i.getStringExtra("title") ?: "Midnight Drive",
                        artist = i.getStringExtra("artist") ?: "Nova Lights",
                        art = art,
                        color = Color.parseColor("#FF8A5C"),
                        playing = i.getBooleanExtra("playing", true),
                        pkg = i.getStringExtra("pkg") ?: c.packageName,
                        duration = 214_000,
                        position = 83_000,
                        positionAt = android.os.SystemClock.elapsedRealtime(),
                    )
                )
            }
            "charge" -> IslandBus.post(
                IslandEvent.Charging(i.getIntExtra("level", 64), i.getBooleanExtra("plugged", true))
            )
            "clear" -> IslandBus.post(IslandEvent.MediaGone)
        }
    }

    private fun art(a: Int, b: Int): Bitmap {
        val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val p = Paint().apply { shader = LinearGradient(0f, 0f, 256f, 256f, a, b, Shader.TileMode.CLAMP) }
        Canvas(bmp).drawRect(0f, 0f, 256f, 256f, p)
        return bmp
    }
}
