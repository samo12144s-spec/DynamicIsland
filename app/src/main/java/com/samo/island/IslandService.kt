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
import android.hardware.camera2.CameraManager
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
    private var nav: IslandEvent.Nav? = null
    private var navOpen = false
    private val closeNav = Runnable { navOpen = false; render() }

    private val torches = HashMap<String, Boolean>()
    private var torchOn = false
    /** Swiped away to the left: music / maps / call / flashlight stay as a dot until swiped back. */
    private var hidden = false
    private var torchOpen = false
    private var torchId: String? = null
    private var torchMax = 1          // brightness levels the flash supports (1 = on/off only)
    private var torchLevel = 1
    private val closeTorch = Runnable { torchOpen = false; render() }
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            torches[cameraId] = enabled
            if (enabled) torchId = cameraId
            val on = torches.values.any { it }
            if (on != torchOn) onEvent(IslandEvent.Torch(on))
        }

        override fun onTorchStrengthLevelChanged(cameraId: String, newStrengthLevel: Int) {
            torchLevel = newStrengthLevel
            if (torchOn) render()
        }
    }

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
        v.torchOffAction = {
            setTorch(false)
            torchOpen = false; torchOn = false
            h.removeCallbacks(closeTorch)
            render()
        }
        v.torchLevelAction = { l ->
            setTorchLevel(l)
            keepTorchOpen()
        }
        v.outsideAction = {
            if (torchOpen) {
                h.removeCallbacks(closeTorch); closeTorch.run()
            } else if (navOpen) {
                h.removeCallbacks(closeNav); closeNav.run()
            } else if (callOpen) {
                h.removeCallbacks(closeCall); closeCall.run()
            } else if (expanded) {
                h.removeCallbacks(collapse)
                collapse.run()
            }
        }
        // With several notifications open as a card: up / down flips through them.
        v.swipeUpAction = { if (expanded && notifs.size > 1 && temp is IslandEvent.Notif) switchNotif(1, 0) else dismiss() }
        v.swipeDownAction = { if (expanded && notifs.size > 1 && temp is IslandEvent.Notif) switchNotif(-1, 2) else onTap() }
        v.swipeSideAction = { dir -> onSwipeSide(dir) }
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

        try {
            (getSystemService(CAMERA_SERVICE) as CameraManager).registerTorchCallback(torchCallback, h)
        } catch (e: Exception) {
        }

        IslandBus.listener = { onEvent(it) }
        media = IslandBus.lastMedia
        render()
    }

    override fun onDestroy() {
        IslandBus.listener = null
        try {
            (getSystemService(CAMERA_SERVICE) as CameraManager).unregisterTorchCallback(torchCallback)
        } catch (e: Exception) {
        }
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
        if (call != null || nav != null) {
            if (visibleNav() == null) navOpen = false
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
                showTemp(e, notifMs(e))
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
            is IslandEvent.Torch -> {
                torchOn = e.on && p.getBoolean(Prefs.TORCH, true)
                if (!torchOn) torchOpen = false
                else if (e.demoMax > 0) { torchMax = e.demoMax; torchLevel = (e.demoMax + 1) / 2 }
                else readTorch()
                render()
            }
            is IslandEvent.Nav -> {
                nav = if (p.getBoolean(Prefs.NAV, true)) e else null
                render()
            }
            is IslandEvent.NavGone -> if (nav?.key == e.key) {
                nav = null
                navOpen = false
                h.removeCallbacks(closeNav)
                render()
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
        if (hidden && temp == null && shownCall()?.ringing != true) {
            hidden = false; render(); island?.slide(-1); return
        }
        val c = shownCall()
        if (c != null && c.ringing) { openCall(c); return }
        if (temp == null && c == null) {
            val n = visibleNav()
            if (n != null) {
                // Navigation: tap shows the street, tap again opens the map.
                if (navOpen) { openNav(n); return }
                navOpen = true
                h.removeCallbacks(closeNav); h.postDelayed(closeNav, 8000)
                render()
                return
            }
            if (torchOn) {
                // Flashlight: tap opens the card with brightness and off; tap again closes it.
                torchOpen = !torchOpen
                if (torchOpen) keepTorchOpen() else h.removeCallbacks(closeTorch)
                render()
                return
            }
        }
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
    /** Something lasting is on the island (not counting a ringing call or a passing notification). */
    private fun hasLasting() =
        shownCall()?.ringing == false || visibleNav() != null || torchOn || visibleMedia() != null

    /** Swipe left: put the island away with an animation. Swipe right on the dot: bring it back. */
    private fun onSwipeSide(dir: Int) {
        if (shownCall()?.ringing == true) return
        if (dir == 1) {
            if (temp == null && (hidden || !hasLasting())) return
            island?.slideAway()
            if (temp != null) {
                notifs.clear(); temp = null
                h.removeCallbacks(clearTemp); h.removeCallbacks(collapse)
            }
            expanded = false; callOpen = false; navOpen = false
            hidden = hasLasting()
            render()
        } else if (hidden) {
            hidden = false
            render()
            island?.slide(-1)
        }
    }

    /** Flip to the next (+1) / previous (-1) notification; [anim] = slide direction (see IslandView.slide). */
    private fun switchNotif(dir: Int, anim: Int = dir) {
        if (temp !is IslandEvent.Notif || notifs.size < 2) return
        idx = (idx + dir + notifs.size) % notifs.size
        temp = notifs[idx]
        restartTimer()
        render()
        island?.slide(anim)
    }

    private fun restartTimer() {
        h.removeCallbacks(clearTemp)
        if (expanded) keepOpen() else h.postDelayed(clearTemp, (temp as? IslandEvent.Notif)?.let { notifMs(it) } ?: NOTIF_MS)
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
        if (temp == null) visibleNav()?.let { openNav(it); return }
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
        val n = visibleNav()
        if (hidden && !hasLasting()) hidden = false
        v.setStacked(if (t is IslandEvent.Notif && c?.ringing != true) notifs.size else 0)
        v.setTouchPad(hidden && temp == null)
        when {
            c != null && c.ringing ->
                v.showCallCard(c.icon, c.name, "مكالمة واردة")

            t is IslandEvent.Notif && expanded ->
                v.showNotifCard(t.icon, t.app, t.title, t.text, counter())

            t is IslandEvent.Notif ->
                // App logo + sender left of the camera, the message right of it.
                v.showSplit(t.appIcon ?: t.icon, shape = if (t.appIcon != null) IconShape.PLAIN else IconShape.CIRCLE,
                    iconTint = null, left = t.title, right = t.text, badge = counter(), rightColor = Color.parseColor("#E6FFFFFF"),
                    bars = null, barColor = Color.WHITE, sideDp = 112f)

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

            hidden -> v.showIdle()

            c != null && callOpen ->
                v.showInCallCard(c.icon, c.name, "مكالمة جارية · " + callTime(c),
                    c.actions.map { callIcon(it.title) to it.title } + (R.drawable.ic_dialpad to "لوحة الأرقام"))

            c != null ->
                v.showSplit(getDrawable(R.drawable.ic_call), shape = IconShape.PLAIN, iconTint = GREEN,
                    right = callTime(c), rightColor = GREEN, bars = null, barColor = GREEN, sideDp = 52f)

            n != null && navOpen ->
                v.showNotifCard(n.icon ?: getDrawable(R.drawable.ic_nav_arrow), n.app, n.title, n.text, round = false)

            n != null ->
                // Arrow + distance left of the camera, the instruction / street right of it.
                v.showSplit(n.icon ?: getDrawable(R.drawable.ic_nav_arrow), shape = IconShape.PLAIN, iconTint = null,
                    left = n.title, right = n.text.ifEmpty { null }, rightColor = Color.parseColor("#E6FFFFFF"),
                    bars = null, barColor = Color.WHITE, sideDp = 88f)

            torchOn && torchOpen ->
                v.showTorchCard(torchLevel, torchMax,
                    if (torchMax > 1) "الكشاف  ·  ${(torchLevel * 100) / torchMax}%" else "الكشاف شغّال")

            torchOn ->
                v.showSplit(getDrawable(R.drawable.ic_flashlight), shape = IconShape.PLAIN, iconTint = Color.WHITE,
                    right = "الكشاف", rightColor = Color.WHITE, bars = null, barColor = Color.WHITE, sideDp = 64f)

            m != null && expanded ->
                v.showMediaCard(artOf(m), m)

            m != null ->
                v.showSplit(artOf(m), shape = IconShape.DISC, iconTint = null, right = null, rightColor = Color.WHITE,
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

    // ---------------- navigation & flashlight ----------------

    /** Navigation to show, unless its own app (the map) is open. */
    private fun visibleNav(): IslandEvent.Nav? = nav?.takeUnless { it.pkg == foreground }

    private fun openNav(n: IslandEvent.Nav) {
        navOpen = false
        try {
            val pi = n.open
            if (pi != null) sendPending(pi) else launch(n.pkg)
        } catch (e: Exception) {
        }
        render()
    }

    private fun keepTorchOpen() {
        h.removeCallbacks(closeTorch)
        h.postDelayed(closeTorch, 8000)
    }

    /** How bright the flash can go and how bright it is now (Android 13+; older phones: on/off only). */
    private fun readTorch() {
        if (Build.VERSION.SDK_INT < 33) { torchMax = 1; torchLevel = 1; return }
        try {
            val cm = getSystemService(CAMERA_SERVICE) as CameraManager
            val id = torchId ?: cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return
            torchId = id
            torchMax = cm.getCameraCharacteristics(id)
                .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
            torchLevel = cm.getTorchStrengthLevel(id)
        } catch (e: Exception) {
            torchMax = 1
        }
    }

    private fun setTorchLevel(level: Int) {
        torchLevel = level
        val id = torchId
        if (Build.VERSION.SDK_INT >= 33 && id != null) {
            try {
                (getSystemService(CAMERA_SERVICE) as CameraManager).turnOnTorchWithStrengthLevel(id, level)
            } catch (e: Exception) {
            }
        }
        render()   // always, so the label and glow follow the bar
    }

    private fun setTorch(on: Boolean) {
        try {
            val cm = getSystemService(CAMERA_SERVICE) as CameraManager
            val id = torches.filterValues { it }.keys.firstOrNull() ?: cm.cameraIdList.firstOrNull() ?: return
            cm.setTorchMode(id, on)
        } catch (e: Exception) {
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

    /** Long messages stay a little longer, so the sliding text has time to go by. */
    private fun notifMs(n: IslandEvent.Notif): Long =
        (NOTIF_MS + 60L * (n.title.length + n.text.length)).coerceAtMost(10_000L)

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
        private val YELLOW = Color.parseColor("#FFD60A")
        private val GREY = Color.parseColor("#B3FFFFFF")
    }
}
