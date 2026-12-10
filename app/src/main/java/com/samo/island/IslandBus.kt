package com.samo.island

import android.app.PendingIntent
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper

/** Everything the island can show. */
sealed class IslandEvent {
    data class Notif(
        val title: String,
        val text: String,
        val icon: Drawable?,
        val intent: PendingIntent?,
        val pkg: String,
        val app: String = "",
        /** The app's own logo (the [icon] is often the sender's photo). */
        val appIcon: Drawable? = null,
        /** The app's colour, for the glow behind the open card. */
        val color: Int = android.graphics.Color.WHITE,
        /** Quick reply: the app's reply action, if it has one. */
        val reply: PendingIntent? = null,
        val replyInput: android.app.RemoteInput? = null,
    ) : IslandEvent()

    /** Something running with a clock or a progress bar: timer, stopwatch, recording, download, delivery… */
    data class Live(
        val key: String,
        val app: String,
        val title: String,
        val text: String,
        val icon: Drawable?,
        val pkg: String,
        val open: PendingIntent?,
        /** Clock: wall-clock time it counts from (stopwatch) or to (timer); 0 = no clock. */
        val clock: Long = 0,
        val countDown: Boolean = false,
        /** Progress 0..1, -1 = no bar, -2 = busy without a known amount. */
        val progress: Float = -1f,
        val color: Int = android.graphics.Color.WHITE,
    ) : IslandEvent()

    data class LiveGone(val key: String) : IslandEvent()

    /** A short heads-up drawn by the service itself: ringer mode, earbuds, battery. */
    data class Alert(val icon: Int, val tint: Int, val title: String, val value: String = "") : IslandEvent()

    data class Charging(val level: Int, val plugged: Boolean) : IslandEvent()

    data class Media(
        val title: String,
        val artist: String,
        val art: Bitmap?,
        val color: Int,
        val playing: Boolean,
        val pkg: String,
        /** Song length in ms, 0 if the app doesn't say. */
        val duration: Long = 0,
        /** Playback position in ms, measured at [positionAt] (SystemClock.elapsedRealtime). */
        val position: Long = 0,
        val positionAt: Long = 0,
        val speed: Float = 1f,
    ) : IslandEvent()

    object MediaGone : IslandEvent()

    /** A phone call (from the dialer's call notification). */
    data class Call(
        val key: String,
        val name: String,
        val icon: Drawable?,
        val pkg: String,
        /** true = ringing, false = in progress. */
        val ringing: Boolean,
        /** When the call started (System.currentTimeMillis), for the timer. */
        val since: Long,
        val open: PendingIntent?,
        val answer: PendingIntent?,
        val decline: PendingIntent?,
        /** The dialer's own buttons on its call notification (e.g. Speaker), minus answer / hang up. */
        val actions: List<CallAction> = emptyList(),
    ) : IslandEvent()

    data class CallAction(val title: String, val intent: PendingIntent)

    data class CallGone(val key: String) : IslandEvent()

    /** Flashlight on / off. */
    data class Torch(val on: Boolean, /** debug only: pretend the flash has this many levels */ val demoMax: Int = 0) : IslandEvent()

    /** Turn-by-turn navigation (Google Maps, Waze, ...), from the app's ongoing notification. */
    data class Nav(
        val key: String,
        val app: String,
        /** Usually the distance, e.g. "200 m". */
        val title: String,
        /** Usually the instruction / street. */
        val text: String,
        /** The turn arrow the app draws. */
        val icon: Drawable?,
        val pkg: String,
        val open: PendingIntent?,
        /** Picked out of the texts above: "200 m", "Arrive 11:15", "toward Main St". */
        val distance: String = "",
        val eta: String = "",
        val instruction: String = "",
        val color: Int = android.graphics.Color.WHITE,
    ) : IslandEvent()

    data class NavGone(val key: String) : IslandEvent()
}

/** In-process bridge between the notification listener, the overlay service and the settings screen. */
object IslandBus {
    private val main = Handler(Looper.getMainLooper())

    /** Set by IslandService while it is running. */
    var listener: ((IslandEvent) -> Unit)? = null

    /** Active media session, used for play / pause / skip buttons. */
    var controller: MediaController? = null

    var lastMedia: IslandEvent.Media? = null
        private set

    val serviceRunning: Boolean get() = listener != null

    fun post(e: IslandEvent) {
        main.post {
            when (e) {
                is IslandEvent.Media -> lastMedia = e
                IslandEvent.MediaGone -> lastMedia = null
                else -> Unit
            }
            listener?.invoke(e)
        }
    }
}

object Prefs {
    const val Y = "y"          // dp from top of screen
    const val X = "x"          // dp horizontal offset
    const val IW = "iw"        // idle width dp
    const val IH = "ih"        // idle height dp
    const val IDLE = "idle"
    const val NOTIF = "notif"
    const val MEDIA = "media"
    const val CHARGE = "charge"
    const val TORCH = "torch"
    const val NAV = "nav"
    const val THEME = "theme"  // 0 = follow the phone, 1 = day, 2 = night
    const val COLOR = "color"  // island colour (ARGB)
    const val CALLS = "calls"
    const val REPLY = "reply"
    const val NOTIF_SECS = "notif_secs"
    const val TIMER = "timer"
    const val PROGRESS = "progress"
    const val PRIVACY = "privacy"
    const val BUDS = "buds"
    const val RINGER = "ringer"
    const val BATT_LOW = "batt_low"
    const val BATT_LOW_AT = "batt_low_at"
    const val BATT_FULL = "batt_full"
    const val BATT_FULL_AT = "batt_full_at"
    /** Apps whose things never show on the island. */
    const val BLOCKED = "blocked"

    const val DEF_NOTIF_SECS = 5
    const val DEF_LOW_AT = 15
    const val DEF_FULL_AT = 100

    const val DEF_Y = 6
    const val DEF_X = 0
    const val DEF_IW = 90
    const val DEF_IH = 28

    fun get(c: Context): SharedPreferences =
        c.getSharedPreferences("island", Context.MODE_PRIVATE)

    fun blocked(c: Context, pkg: String): Boolean =
        get(c).getStringSet(BLOCKED, emptySet())?.contains(pkg) == true

    /** Island colours to pick from: deep tones so white text stays readable. */
    val COLORS = intArrayOf(
        0xFF000000.toInt(), 0xFF1C1C1E.toInt(), 0xFF0E1A2E.toInt(), 0xFF1B1433.toInt(),
        0xFF2A0F1A.toInt(), 0xFF0F2620.toInt(), 0xFF2B1D10.toInt(), 0xFF102A33.toInt(),
    )
    val COLOR_NAMES = arrayOf("أسود", "رمادي فحمي", "كحلي", "بنفسجي", "عنّابي", "زيتي", "بنّي", "فيروزي")
}
