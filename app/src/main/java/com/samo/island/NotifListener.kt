package com.samo.island

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Feeds notifications and the currently playing media into the island. */
class NotifListener : NotificationListenerService() {

    private val main = Handler(Looper.getMainLooper())
    private var sessions: MediaSessionManager? = null
    private var controller: MediaController? = null
    private val lastShown = HashMap<String, String>()
    private var callKey: String? = null
    private var navKey: String? = null
    /** Notifications we're showing as a live timer / progress. */
    private val liveKeys = HashSet<String>()

    private val mediaCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = pushMedia()
        override fun onMetadataChanged(metadata: MediaMetadata?) = pushMedia()
        override fun onSessionDestroyed() = attach(null)
    }

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        pick(list)
    }

    // ---------------- media ----------------

    override fun onListenerConnected() {
        super.onListenerConnected()
        val msm = getSystemService(MediaSessionManager::class.java) ?: return
        sessions = msm
        val me = ComponentName(this, NotifListener::class.java)
        try {
            msm.addOnActiveSessionsChangedListener(sessionsChanged, me, main)
            pick(msm.getActiveSessions(me))
        } catch (e: SecurityException) {
        }
        // A call or navigation that was already running when we connected.
        try {
            activeNotifications?.forEach {
                val c = it.notification?.category
                if (c == Notification.CATEGORY_CALL || c == Notification.CATEGORY_NAVIGATION) onNotificationPosted(it)
                // Timers and downloads already running (only those: old messages aren't shown again).
                else if (it.packageName != packageName && !Prefs.blocked(this, it.packageName)) postLive(it, it.notification)
            }
        } catch (e: Exception) {
        }
    }

    override fun onListenerDisconnected() {
        try {
            sessions?.removeOnActiveSessionsChangedListener(sessionsChanged)
        } catch (e: Exception) {
        }
        attach(null)
        super.onListenerDisconnected()
    }

    private fun pick(list: List<MediaController>?) {
        val playing = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        attach(playing ?: list?.firstOrNull())
    }

    private fun attach(c: MediaController?) {
        if (c != null && controller?.sessionToken == c.sessionToken) {
            pushMedia(); return
        }
        try {
            controller?.unregisterCallback(mediaCallback)
        } catch (e: Exception) {
        }
        controller = c
        c?.registerCallback(mediaCallback, main)
        IslandBus.controller = c
        pushMedia()
    }

    private fun pushMedia() {
        val c = controller
        val md = c?.metadata
        val state = c?.playbackState?.state
        if (c == null || md == null || state == null ||
            state == PlaybackState.STATE_STOPPED || state == PlaybackState.STATE_NONE ||
            state == PlaybackState.STATE_ERROR
        ) {
            IslandBus.post(IslandEvent.MediaGone)
            return
        }
        val art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: ""
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        val ps = c.playbackState
        IslandBus.post(
            IslandEvent.Media(
                title = title,
                artist = artist,
                art = art,
                color = accent(art),
                playing = state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING,
                pkg = c.packageName,
                duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0),
                position = ps?.position?.coerceAtLeast(0) ?: 0,
                positionAt = ps?.lastPositionUpdateTime ?: 0,
                speed = ps?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            )
        )
    }

    /** Brightened average colour of the album art, used for the equalizer bars. */
    private fun accent(b: Bitmap?): Int {
        if (b == null) return Color.WHITE
        return try {
            val p = Bitmap.createScaledBitmap(b, 1, 1, true).getPixel(0, 0)
            val hsv = FloatArray(3)
            Color.colorToHSV(p, hsv)
            hsv[1] = (hsv[1] * 1.3f).coerceAtMost(1f)
            hsv[2] = hsv[2].coerceAtLeast(0.85f)
            Color.HSVToColor(hsv)
        } catch (e: Exception) {
            Color.WHITE
        }
    }

    // ---------------- notifications ----------------

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        if (n.category == Notification.CATEGORY_CALL) {
            postCall(sbn, n); return
        }
        // Some apps (Instagram, WhatsApp…) end a call by turning its notification into "Call ended".
        if (sbn.key == callKey) callEnded(sbn.key)
        // Apps switched off in settings never reach the island.
        if (Prefs.blocked(this, sbn.packageName)) {
            if (sbn.key in liveKeys) liveGone(sbn.key)
            return
        }
        if (n.category == Notification.CATEGORY_NAVIGATION) {
            postNav(sbn, n); return
        }
        if (postLive(sbn, n)) return
        if (sbn.key in liveKeys) liveGone(sbn.key)   // its timer / bar finished
        if (sbn.isOngoing) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.category == Notification.CATEGORY_TRANSPORT) return

        // Skip silent / low-priority notifications
        val ranking = NotificationListenerService.Ranking()
        if (currentRanking?.getRanking(sbn.key, ranking) == true &&
            ranking.importance < NotificationManager.IMPORTANCE_DEFAULT
        ) return

        val ex = n.extras ?: return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        if (title.isNullOrEmpty()) return
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim() ?: ""

        // Don't re-show the same notification when the app just updates it
        val sig = "$title|$text"
        if (lastShown[sbn.key] == sig) return
        if (lastShown.size > 300) lastShown.clear()
        lastShown[sbn.key] = sig

        val icon = try {
            n.getLargeIcon()?.loadDrawable(this)
        } catch (e: Exception) {
            null
        } ?: try {
            packageManager.getApplicationIcon(sbn.packageName)
        } catch (e: Exception) {
            null
        }

        val app = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (e: Exception) {
            ""
        }

        val appIcon = try {
            packageManager.getApplicationIcon(sbn.packageName)
        } catch (e: Exception) {
            null
        }
        // Quick reply: the app's own reply action (WhatsApp, Instagram, Messages…).
        val replyAction = if (Prefs.get(this).getBoolean(Prefs.REPLY, true)) {
            n.actions?.filter { a -> a.actionIntent != null && a.remoteInputs?.any { it.allowFreeFormInput } == true }
                ?.maxByOrNull { if (it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY) 1 else 0 }
        } else null
        IslandBus.post(
            IslandEvent.Notif(title, text, icon, n.contentIntent, sbn.packageName, app, appIcon, Accent.of(n, appIcon),
                reply = replyAction?.actionIntent,
                replyInput = replyAction?.remoteInputs?.firstOrNull { it.allowFreeFormInput })
        )
    }

    /** Ringing or in-progress call, read from the dialer's call notification. */
    private fun postCall(sbn: StatusBarNotification, n: Notification) {
        val ex = n.extras ?: return
        val name = (ex.getCharSequence(Notification.EXTRA_TITLE)
            ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        // CallStyle (Android 12+) says the call type; otherwise a full-screen intent means it's ringing.
        val type = ex.getInt("android.callType", 0)
        val ringing = if (type != 0) type == CALL_INCOMING || type == CALL_SCREENING else n.fullScreenIntent != null
        @Suppress("DEPRECATION")
        fun intent(key: String) = ex.getParcelable<PendingIntent>(key)
        val icon = try {
            n.getLargeIcon()?.loadDrawable(this)
        } catch (e: Exception) {
            null
        }
        val answer = intent("android.answerIntent")
        val decline = intent("android.declineIntent") ?: intent("android.hangUpIntent")
        val actions = n.actions.orEmpty().mapNotNull { a ->
            val pi = a.actionIntent ?: return@mapNotNull null
            if (pi == answer || pi == decline) null
            else IslandEvent.CallAction(a.title?.toString().orEmpty(), pi)
        }
        callKey = sbn.key
        IslandBus.post(
            IslandEvent.Call(
                key = sbn.key,
                name = name,
                icon = icon,
                pkg = sbn.packageName,
                ringing = ringing,
                since = if (n.`when` > 0) n.`when` else System.currentTimeMillis(),
                open = n.contentIntent ?: n.fullScreenIntent,
                answer = answer,
                decline = decline,
                actions = actions,
            )
        )
    }

    /** Turn-by-turn navigation: the app's ongoing notification carries distance, street and turn arrow. */
    private fun postNav(sbn: StatusBarNotification, n: Notification) {
        val ex = n.extras ?: return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_TEXT)
            ?: ex.getCharSequence(Notification.EXTRA_SUB_TEXT))?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return
        val icon = try {
            n.getLargeIcon()?.loadDrawable(this) ?: n.smallIcon?.loadDrawable(this)
        } catch (e: Exception) {
            null
        }
        // Maps apps put distance, arrival time and street in different fields: sort them by what they look like.
        val texts = listOf(
            Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT,
            Notification.EXTRA_BIG_TEXT, Notification.EXTRA_INFO_TEXT, Notification.EXTRA_SUMMARY_TEXT,
            Notification.EXTRA_TITLE_BIG,
        ).mapNotNull { ex.getCharSequence(it)?.toString()?.trim() }.filter { it.isNotEmpty() }.distinct()
        val eta = texts.firstOrNull { ETA.containsMatchIn(it) }.orEmpty()
        val distance = texts.firstNotNullOfOrNull { DISTANCE.find(it)?.value?.trim() }.orEmpty()
        val instruction = texts.firstOrNull { it != eta && it.trim() != distance && !ETA.containsMatchIn(it) }
            ?.let { if (distance.isNotEmpty()) it.removePrefix(distance).trim(' ', '·', '-', '–') else it }.orEmpty()
        navKey = sbn.key
        IslandBus.post(
            IslandEvent.Nav(
                sbn.key, appName(sbn.packageName), title, text, icon, sbn.packageName, n.contentIntent,
                distance = distance, eta = eta, instruction = instruction,
                color = Accent.of(n, try { packageManager.getApplicationIcon(sbn.packageName) } catch (e: Exception) { null }),
            )
        )
    }

    /** The call notification we were showing is gone: show another call that's still up, or drop the call. */
    private fun callEnded(key: String) {
        callKey = null
        IslandBus.post(IslandEvent.CallGone(key))
        try {
            activeNotifications?.firstOrNull {
                it.key != key && it.packageName != packageName && it.notification?.category == Notification.CATEGORY_CALL
            }?.let { postCall(it, it.notification) }
        } catch (e: Exception) {
        }
    }

    /**
     * Timers, stopwatches and recordings (a running clock) and downloads / deliveries (a progress bar).
     * Returns false when the notification is neither, so it's handled as a plain one.
     */
    private fun postLive(sbn: StatusBarNotification, n: Notification): Boolean {
        val ex = n.extras ?: return false
        if (n.category == Notification.CATEGORY_TRANSPORT || ex.containsKey(Notification.EXTRA_MEDIA_SESSION)) return false
        val p = Prefs.get(this)
        val timers = p.getBoolean(Prefs.TIMER, true)
        var clock = sbn.isOngoing && ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) && n.`when` > 0 && timers
        var clockAt = n.`when`
        var countDown = ex.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
        // Clock apps often draw their own layout with a running clock in it (Google Clock, Samsung Clock):
        // build that layout here and read the clock straight out of it.
        if (!clock && timers && ex.getBoolean("android.contains.customView")) {
            customClock(n)?.let { (at, down) -> clock = true; clockAt = at; countDown = down }
        }
        val max = ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val cur = ex.getInt(Notification.EXTRA_PROGRESS, 0)
        val busy = ex.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
        val bar = ((max > 0 && cur < max) || (busy && sbn.isOngoing)) && p.getBoolean(Prefs.PROGRESS, true)
        if (!clock && !bar) return false
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()?.ifEmpty { null }
            ?: if (clock) (if (countDown) "مؤقت" else "ساعة إيقاف") else ""
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val appIcon = try { packageManager.getApplicationIcon(sbn.packageName) } catch (e: Exception) { null }
        liveKeys.add(sbn.key)
        IslandBus.post(
            IslandEvent.Live(
                key = sbn.key, app = appName(sbn.packageName), title = title, text = text, icon = appIcon,
                pkg = sbn.packageName, open = n.contentIntent,
                clock = if (clock) clockAt else 0,
                countDown = clock && countDown,
                progress = when {
                    !bar -> -1f
                    max > 0 -> cur.toFloat() / max
                    else -> -2f
                },
                color = Accent.of(n, appIcon),
            )
        )
        return true
    }

    /** A running clock inside the app's own notification layout: (wall-clock time it counts from/to, counts down). */
    @Suppress("DEPRECATION")
    private fun customClock(n: Notification): Pair<Long, Boolean>? {
        val rv = n.contentView ?: n.bigContentView ?: return null
        return try {
            val v = rv.apply(applicationContext, android.widget.FrameLayout(this))
            val c = findChronometer(v) ?: return null
            val at = System.currentTimeMillis() + (c.base - android.os.SystemClock.elapsedRealtime())
            at to c.isCountDown
        } catch (e: Exception) {
            null
        }
    }

    private fun findChronometer(v: android.view.View): android.widget.Chronometer? {
        if (v is android.widget.Chronometer && v.visibility == android.view.View.VISIBLE) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findChronometer(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun liveGone(key: String) {
        liveKeys.remove(key)
        IslandBus.post(IslandEvent.LiveGone(key))
    }

    private fun appName(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        ""
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.key == navKey) {
            navKey = null
            IslandBus.post(IslandEvent.NavGone(sbn.key))
        }
        if (sbn.key == callKey) callEnded(sbn.key)
        if (sbn.key in liveKeys) liveGone(sbn.key)
        lastShown.remove(sbn.key)
    }

    companion object {
        /** "200 m", "1.2 km", "500 ft", "0.3 mi", "200 م", "1٫2 كم" at the start of a text. */
        private val DISTANCE = Regex("""^\s*[\d٠-٩]+(?:[.,٫][\d٠-٩]+)?\s*(?:km|m|ft|mi|yd|كم|م|متر|ميل)(?![\p{L}])""",
            RegexOption.IGNORE_CASE)
        /** Arrival time: "Arrive 11:15", "ETA 11:15", "الوصول 11:15", "11:15 وصول". */
        private val ETA = Regex("""arriv|\beta\b|وصول|الوصول|ankunft|llegada|arrivée|varış""", RegexOption.IGNORE_CASE)
        // Notification.CallStyle call types (EXTRA_CALL_TYPE)
        private const val CALL_INCOMING = 1
        private const val CALL_SCREENING = 3
    }
}
