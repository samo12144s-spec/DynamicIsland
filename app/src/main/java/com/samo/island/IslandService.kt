package com.samo.island

import android.accessibilityservice.AccessibilityService
import android.Manifest
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.telecom.TelecomManager
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * Accessibility service used only to draw the island over every app and the status bar
 * (TYPE_ACCESSIBILITY_OVERLAY works on Samsung without "draw over other apps").
 */
class IslandService : AccessibilityService() {

    private var wm: WindowManager? = null
    private var island: IslandView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var prefs: SharedPreferences? = null
    private val h = Handler(Looper.getMainLooper())

    private var media: IslandEvent.Media? = null
    private var temp: IslandEvent? = null      // notification / charging shown for a few seconds
    private var expanded = false
    private var receiverOn = false
    private var foreground: String? = null    // package of the app on screen
    private val activities = HashMap<String, Boolean>()
    private val notifs = ArrayList<IslandEvent.Notif>()   // recent notifications, newest first
    private var idx = 0                                   // which one is on the island
    private var call: IslandEvent.Call? = null
    private var callOpen = false     // in-call card expanded

    private val closeCall = Runnable { callOpen = false; render() }

    /** Redraws the call timer every second while a call is in progress. */
    private val callTick = object : Runnable {
        override fun run() {
            if (call?.ringing == false) { render(); h.postDelayed(this, 1000) }
        }
    }

    private val clearTemp = Runnable {
        temp = null; expanded = false; notifs.clear(); render()
    }
    private val collapse = Runnable {
        expanded = false
        if (temp != null) h.postDelayed(clearTemp, 1500)
        render()
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        applyPrefs(); render()
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val plugged = i.action == Intent.ACTION_POWER_CONNECTED
            onEvent(IslandEvent.Charging(batteryLevel(), plugged))
        }
    }

    // ---------------- lifecycle ----------------

    override fun onServiceConnected() {
        super.onServiceConnected()
        val w = getSystemService(WINDOW_SERVICE) as WindowManager
        wm = w
        val p = Prefs.get(this)
        prefs = p

        val v = IslandView(this)
        v.tapAction = { onTap() }
        v.longAction = { openCurrent() }
        v.outsideAction = {
            if (callOpen) {
                h.removeCallbacks(closeCall); closeCall.run()
            } else if (expanded) {
                h.removeCallbacks(collapse)
                collapse.run()
            }
        }
        v.swipeUpAction = { dismiss() }
        v.swipeSideAction = { dir -> switchNotif(dir) }
        v.answerAction = { answerCall() }
        v.declineAction = { declineCall() }
        v.callButtonAction = { i ->
            val c = call
            if (c != null) {
                val a = c.actions.getOrNull(i)
                try {
                    if (a != null) sendPending(a.intent) else openCall(c)   // last button = keypad
                } catch (e: Exception) {
                    openCall(c)
                }
                keepCallOpen()
            }
        }
        v.prevAction = {
            IslandBus.controller?.transportControls?.skipToPrevious()
            keepOpen()
        }
        v.nextAction = {
            IslandBus.controller?.transportControls?.skipToNext()
            keepOpen()
        }
        v.playAction = {
            val c = IslandBus.controller
            if (c != null) {
                if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
                else c.transportControls.play()
            }
            keepOpen()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        w.addView(v, params)
        island = v
        lp = params
        applyPrefs()
        p.registerOnSharedPreferenceChangeListener(prefListener)

        val f = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(powerReceiver, f, Context.RECEIVER_EXPORTED)
        else registerReceiver(powerReceiver, f)
        receiverOn = true

        IslandBus.listener = { onEvent(it) }
        media = IslandBus.lastMedia
        render()
    }

    override fun onDestroy() {
        IslandBus.listener = null
        h.removeCallbacksAndMessages(null)
        prefs?.unregisterOnSharedPreferenceChangeListener(prefListener)
        if (receiverOn) {
            try { unregisterReceiver(powerReceiver) } catch (e: Exception) { }
            receiverOn = false
        }
        island?.let { v -> try { wm?.removeViewImmediate(v) } catch (e: Exception) { } }
        island = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        render()
    }

    /** Hides the music island while its own app is on screen, like HyperOS does. */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        // Only full-screen app switches count; keyboards, dialogs and the notification shade don't.
        if (!isActivity(pkg, cls)) return
        if (pkg == foreground) return
        foreground = pkg
        if (call != null) {
            render()
        } else if (media != null && temp == null) {
            if (visibleMedia() == null) expanded = false
            render()
        }
    }

    override fun onInterrupt() {}

    private fun isActivity(pkg: String, cls: String): Boolean = activities.getOrPut("$pkg/$cls") {
        try {
            packageManager.getActivityInfo(ComponentName(pkg, cls), 0); true
        } catch (e: Exception) {
            false
        }
    }

    /** The playing media, unless its app is the one currently open. */
    private fun visibleMedia(): IslandEvent.Media? = media?.takeUnless { it.pkg == foreground }

    // ---------------- logic ----------------

    private fun onEvent(e: IslandEvent) {
        val p = prefs ?: return
        when (e) {
            is IslandEvent.Notif -> if (p.getBoolean(Prefs.NOTIF, true)) {
                notifs.removeAll { it.pkg == e.pkg && it.title == e.title }
                notifs.add(0, e)
                while (notifs.size > MAX_NOTIFS) notifs.removeAt(notifs.size - 1)
                idx = 0
                showTemp(e, NOTIF_MS)
            }
            is IslandEvent.Charging -> if (p.getBoolean(Prefs.CHARGE, true)) showTemp(e, 4000)
            is IslandEvent.Media -> {
                media = if (p.getBoolean(Prefs.MEDIA, true)) e else null
                if (media == null && temp == null) expanded = false
                render()
            }
            IslandEvent.MediaGone -> {
                media = null
                if (temp == null) expanded = false
                render()
            }
            is IslandEvent.Call -> {
                call = e
                h.removeCallbacks(callTick)
                if (!e.ringing) h.post(callTick) else render()
            }
            is IslandEvent.CallGone -> if (call?.key == e.key) {
                call = null
                callOpen = false
                h.removeCallbacks(closeCall)
                h.removeCallbacks(callTick)
                render()
            }
        }
    }

    private fun showTemp(e: IslandEvent, ms: Long) {
        temp = e
        expanded = false
        h.removeCallbacks(clearTemp)
        h.removeCallbacks(collapse)
        h.postDelayed(clearTemp, ms)
        render()
    }

    private fun onTap() {
        val c = shownCall()
        if (c != null && c.ringing) { openCall(c); return }
        if (c != null && temp == null) {
            // In a call: tap opens the card with speaker / keypad / hang up, tap again closes it.
            callOpen = !callOpen
            if (callOpen) keepCallOpen() else h.removeCallbacks(closeCall)
            render()
            return
        }
        val t = temp
        if (expanded) {
            if (t is IslandEvent.Notif) { openCurrent(); return }
            h.removeCallbacks(collapse); collapse.run()
            return
        }
        if (t is IslandEvent.Notif || (t == null && visibleMedia() != null)) {
            expanded = true
            h.removeCallbacks(clearTemp)
            keepOpen()
            render()
        }
    }

    private fun keepOpen() {
        h.removeCallbacks(collapse)
        h.postDelayed(collapse, 7000)
    }

    /** Swipe left / right on the island to flip through the recent notifications. */
    private fun switchNotif(dir: Int) {
        if (temp !is IslandEvent.Notif || notifs.size < 2) return
        idx = (idx + dir + notifs.size) % notifs.size
        temp = notifs[idx]
        restartTimer()
        render()
        island?.slide(dir)
    }

    private fun restartTimer() {
        h.removeCallbacks(clearTemp)
        if (expanded) keepOpen() else h.postDelayed(clearTemp, NOTIF_MS)
    }

    private fun dismiss() {
        // Swiping one notification away shows the next one, if there is one.
        val t = temp
        if (t is IslandEvent.Notif && notifs.size > 1) {
            notifs.remove(t)
            idx %= notifs.size
            temp = notifs[idx]
            expanded = false
            restartTimer()
            render()
            island?.slide(0)
            return
        }
        notifs.clear()
        h.removeCallbacks(clearTemp)
        h.removeCallbacks(collapse)
        temp = null
        expanded = false
        render()
    }

    private fun openCurrent() {
        shownCall()?.let { openCall(it); return }
        val t = temp
        try {
            if (t is IslandEvent.Notif) {
                val pi = t.intent
                if (pi != null) sendPending(pi) else launch(t.pkg)
            } else {
                media?.let { launch(it.pkg) }
            }
        } catch (e: Exception) {
        }
        notifs.clear()
        dismiss()
    }

    private fun sendPending(pi: PendingIntent) {
        val opts = if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                .toBundle()
        } else null
        pi.send(this, 0, null, null, null, null, opts)
    }

    private fun launch(pkg: String) {
        packageManager.getLaunchIntentForPackage(pkg)?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(it)
        }
    }

    private fun batteryLevel(): Int {
        val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }

    private fun applyPrefs() {
        val p = prefs ?: return
        val v = island ?: return
        val params = lp ?: return
        val d = resources.displayMetrics.density
        params.y = (p.getInt(Prefs.Y, Prefs.DEF_Y) * d).toInt()
        params.x = (p.getInt(Prefs.X, Prefs.DEF_X) * d).toInt()
        v.idleW = (p.getInt(Prefs.IW, Prefs.DEF_IW) * d).toInt()
        v.idleH = (p.getInt(Prefs.IH, Prefs.DEF_IH) * d).toInt()
        v.offsetY = params.y
        try { wm?.updateViewLayout(v, params) } catch (e: Exception) { }
    }

    private fun render() {
        val v = island ?: return
        val p = prefs ?: return
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            v.hideAll(); return
        }
        val t = temp
        val m = visibleMedia()
        val c = shownCall()
        v.setStacked(if (t is IslandEvent.Notif && c?.ringing != true) notifs.size else 0)
        when {
            c != null && c.ringing ->
                v.showCallCard(c.icon, c.name, "مكالمة واردة")

            t is IslandEvent.Notif && expanded ->
                v.showNotifCard(t.icon, t.app, t.title, t.text, counter())

            t is IslandEvent.Notif ->
                v.showSplit(t.icon, shape = IconShape.CIRCLE, iconTint = null, right = t.title, badge = counter(), rightColor = Color.WHITE,
                    bars = null, barColor = Color.WHITE, sideDp = 104f)

            t is IslandEvent.Charging -> {
                val color = when {
                    t.plugged -> GREEN
                    t.level <= 20 -> RED
                    else -> GREY
                }
                v.showSplit(getDrawable(R.drawable.ic_bolt), shape = IconShape.PLAIN, iconTint = color,
                    right = "${t.level}%", rightColor = color, bars = null, barColor = color, sideDp = 52f,
                    fill = if (t.plugged) t.level / 100f else null)
            }

            c != null && callOpen ->
                v.showInCallCard(c.icon, c.name, "مكالمة جارية · " + callTime(c),
                    c.actions.map { callIcon(it.title) to it.title } + (R.drawable.ic_dialpad to "لوحة الأرقام"))

            c != null ->
                v.showSplit(getDrawable(R.drawable.ic_call), shape = IconShape.PLAIN, iconTint = GREEN,
                    right = callTime(c), rightColor = GREEN, bars = null, barColor = GREEN, sideDp = 52f)

            m != null && expanded ->
                v.showMediaCard(artOf(m), m)

            m != null ->
                v.showSplit(artOf(m), shape = IconShape.ROUNDED, iconTint = null, right = null, rightColor = Color.WHITE,
                    bars = m.playing, barColor = m.color, sideDp = 44f)

            p.getBoolean(Prefs.IDLE, true) -> v.showIdle()

            else -> v.hideAll()
        }
    }

    // ---------------- calls ----------------

    /**
     * The call to show on the island, or null. A ringing call only shows while the phone is in use
     * (unlocked, screen on); otherwise the phone's own call screen is left alone.
     * Nothing shows while the dialer itself is on screen.
     */
    private fun shownCall(): IslandEvent.Call? {
        val c = call ?: return null
        if (c.pkg == foreground) return null
        if (c.ringing && !inUse()) return null
        return c
    }

    /** Our icon for a dialer button, recognised by its label; 0 = none (the label is shown instead). */
    private fun callIcon(title: String): Int {
        val t = title.lowercase()
        return when {
            listOf("speaker", "مكبر", "سماعة خارجية", "haut-parleur", "lautsprecher", "hoparlör").any { it in t } ->
                R.drawable.ic_speaker
            listOf("mute", "كتم", "silencier", "stumm", "sessiz").any { it in t } -> R.drawable.ic_mic_off
            listOf("keypad", "dialpad", "لوحة").any { it in t } -> R.drawable.ic_dialpad
            else -> 0
        }
    }

    private fun callTime(c: IslandEvent.Call): String {
        val secs = ((System.currentTimeMillis() - c.since) / 1000).coerceAtLeast(0)
        return "%d:%02d".format(secs / 60, secs % 60)
    }

    private fun keepCallOpen() {
        h.removeCallbacks(closeCall)
        h.postDelayed(closeCall, 10_000)
    }

    private fun inUse(): Boolean {
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isInteractive && !km.isKeyguardLocked
    }

    private fun canControlCalls() =
        checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION", "MissingPermission")
    private fun answerCall() {
        val c = call ?: return
        try {
            when {
                canControlCalls() -> (getSystemService(TELECOM_SERVICE) as TelecomManager).acceptRingingCall()
                c.answer != null -> sendPending(c.answer)
                else -> openCall(c)
            }
        } catch (e: Exception) {
            openCall(c)
        }
    }

    @Suppress("DEPRECATION", "MissingPermission")
    private fun declineCall() {
        val c = call ?: return
        try {
            // The dialer's own decline / hang-up button first: Android 10+ ignores endCall() from other apps.
            val ended = when {
                c.decline != null -> { sendPending(c.decline); true }
                canControlCalls() && Build.VERSION.SDK_INT >= 28 ->
                    (getSystemService(TELECOM_SERVICE) as TelecomManager).endCall()
                else -> false
            }
            if (!ended) openCall(c)
        } catch (e: Exception) {
            openCall(c)
        }
    }

    private fun openCall(c: IslandEvent.Call) {
        try {
            val pi = c.open
            if (pi != null) sendPending(pi) else launch(c.pkg)
        } catch (e: Exception) {
        }
    }

    /** "2/3" when there is more than one notification to flip through. */
    private fun counter(): String? = if (notifs.size > 1) "${idx + 1}/${notifs.size}" else null

    private fun artOf(m: IslandEvent.Media): Drawable? =
        m.art?.let { BitmapDrawable(resources, it) }
            ?: try { packageManager.getApplicationIcon(m.pkg) } catch (e: Exception) { null }

    companion object {
        private val GREEN = Color.parseColor("#30D158")
        private val RED = Color.parseColor("#FF453A")
        private const val NOTIF_MS = 4500L
        private const val MAX_NOTIFS = 8
        private val GREY = Color.parseColor("#B3FFFFFF")
    }
}
