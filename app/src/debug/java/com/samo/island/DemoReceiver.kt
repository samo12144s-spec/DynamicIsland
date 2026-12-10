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
                    appIcon = logo(c, i),
                    color = Accent.fromIcon(logo(c, i)),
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
            "torch" -> IslandBus.post(IslandEvent.Torch(i.getBooleanExtra("on", true), i.getIntExtra("max", 0)))
            "nav" -> IslandBus.post(
                IslandEvent.Nav(
                    key = "demo-nav",
                    app = "Google Maps",
                    title = i.getStringExtra("title") ?: "200 م",
                    text = i.getStringExtra("text") ?: "انعطف يميناً نحو شارع الملك فيصل",
                    icon = c.getDrawable(R.drawable.ic_nav_arrow),
                    pkg = i.getStringExtra("pkg") ?: "com.google.android.apps.maps",
                    open = null,
                    distance = i.getStringExtra("distance") ?: "200 m",
                    eta = i.getStringExtra("eta") ?: "Arrive 11:15",
                    instruction = i.getStringExtra("instruction") ?: "toward Flyebovägen",
                )
            )
            "navgone" -> IslandBus.post(IslandEvent.NavGone("demo-nav"))
            // Message with a working quick-reply action; the reply text is logged by ReplyLog.
            "reply" -> {
                val pi = android.app.PendingIntent.getBroadcast(c, 7, Intent(c, ReplyLog::class.java),
                    android.app.PendingIntent.FLAG_MUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
                IslandBus.post(
                    IslandEvent.Notif(
                        title = "سارة", text = "شو رأيك نطلع بكرا؟",
                        icon = c.applicationInfo.loadIcon(c.packageManager), intent = null, pkg = "demo.chat",
                        app = "واتساب", appIcon = logo(c, i), color = Accent.fromIcon(logo(c, i)),
                        reply = pi, replyInput = android.app.RemoteInput.Builder("text").setLabel("رد").build(),
                    )
                )
            }
            "timer" -> IslandBus.post(
                IslandEvent.Live(
                    key = "demo-timer", app = "الساعة", title = "مؤقت", text = "البيتزا", icon = logo(c, i),
                    pkg = "com.google.android.deskclock", open = null,
                    clock = System.currentTimeMillis() + i.getIntExtra("secs", 300) * 1000L, countDown = true,
                )
            )
            "progress" -> IslandBus.post(
                IslandEvent.Live(
                    key = "demo-dl", app = "Chrome", title = "video.mp4", text = "12 MB من 30 MB", icon = logo(c, i),
                    pkg = "com.android.chrome", open = null, progress = i.getIntExtra("pct", 40) / 100f,
                    color = android.graphics.Color.parseColor("#4285F4"),
                )
            )
            "livegone" -> IslandBus.post(IslandEvent.LiveGone(i.getStringExtra("key") ?: "demo-timer"))
            "alert" -> IslandBus.post(IslandEvent.Alert(R.drawable.ic_headphones, android.graphics.Color.WHITE,
                i.getStringExtra("title") ?: "Galaxy Buds2 Pro", i.getStringExtra("value") ?: "85%"))
        }
    }

    private fun logo(c: Context, i: Intent) = try {
        c.packageManager.getApplicationIcon(i.getStringExtra("logo") ?: "com.google.android.apps.messaging")
    } catch (e: Exception) {
        null
    }

    private fun art(a: Int, b: Int): Bitmap {
        val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val p = Paint().apply { shader = LinearGradient(0f, 0f, 256f, 256f, a, b, Shader.TileMode.CLAMP) }
        Canvas(bmp).drawRect(0f, 0f, 256f, 256f, p)
        return bmp
    }
}
