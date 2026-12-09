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
        if (n.category == Notification.CATEGORY_NAVIGATION) {
            postNav(sbn, n); return
        }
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
        IslandBus.post(IslandEvent.Notif(title, text, icon, n.contentIntent, sbn.packageName, app, appIcon))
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
        navKey = sbn.key
        IslandBus.post(IslandEvent.Nav(sbn.key, appName(sbn.packageName), title, text, icon, sbn.packageName, n.contentIntent))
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
        if (sbn.key == callKey) {
            callKey = null
            IslandBus.post(IslandEvent.CallGone(sbn.key))
        }
        lastShown.remove(sbn.key)
    }

    companion object {
        // Notification.CallStyle call types (EXTRA_CALL_TYPE)
        private const val CALL_INCOMING = 1
        private const val CALL_SCREENING = 3
    }
}
