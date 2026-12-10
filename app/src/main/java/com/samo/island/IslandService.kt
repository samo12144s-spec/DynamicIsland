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

    // ---------------- what's on the island ----------------

    /**
     * Everything that can be on the island at once. The one with [focusKey] is in the island,
     * the next one sits in the bubble beside it; tapping opens them all as a stack of cards.
     */
    private sealed class Item(val key: String) {
        class Note(val n: IslandEvent.Notif) : Item("n:${n.pkg}:${n.title}")
        class Charge(val c: IslandEvent.Charging) : Item("charge")
        class InCall(val c: IslandEvent.Call) : Item("call")
        class Navi(val n: IslandEvent.Nav) : Item("nav")
        object Torch : Item("torch")
        class Music(val m: IslandEvent.Media) : Item("media")
    }

    private var media: IslandEvent.Media? = null
    private val notifs = ArrayList<IslandEvent.Notif>()   // recent notifications, newest first
    private var charge: IslandEvent.Charging? = null       // shown for a few seconds after plugging in
    private var call: IslandEvent.Call? = null
    private var nav: IslandEvent.Nav? = null
    private var focusKey: String? = null
    private var open = false                 // expanded into cards
    private var receiverOn = false
    private var foreground: String? = null   // package of the app on screen
    private val activities = HashMap<String, Boolean>()

    private val torches = HashMap<String, Boolean>()
    private var torchOn = false
    /** Swiped away: music / maps / call / flashlight stay as a dot until swiped back. */
    private var hidden = false
    private var torchId: String? = null
    private var torchMax = 1          // brightness levels the flash supports (1 = on/off only)
    private var torchLevel = 1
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

    /** Redraws the call timer every second while a call is in progress. */
    /** Seconds in a row that no app has held the audio in call mode. */
    private var callQuiet = 0
    /** A call we decided is over although its notification stayed: don't bring it back on its updates. */
    private var endedCall: String? = null

    private val callTick = object : Runnable {
        override fun run() {
            val c = call ?: return
            if (c.ringing) return
            // Safety net: some apps leave their call notification behind after hanging up.
            // During any call (phone or app) the audio is in call mode; 8 s without it means it's over.
            val mode = (getSystemService(AUDIO_SERVICE) as android.media.AudioManager).mode
            callQuiet = if (mode == android.media.AudioManager.MODE_NORMAL) callQuiet + 1 else 0
            if (callQuiet >= 8) {
                endedCall = c.key
                call = null
                callQuiet = 0
                if (focusKey == "call") focusKey = null
                open = false
                render()
                return
            }
            render(); h.postDelayed(this, 1000)
        }
    }

    private val clearNotifs = Runnable {
        notifs.clear()
        if (focusKey?.startsWith("n:") == true) { focusKey = null; open = false }
        render()
    }
    private val clearCharge = Runnable {
        charge = null
        if (focusKey == "charge") focusKey = null
        render()
    }
    private val closeCards = Runnable {
        open = false
        if (notifs.isNotEmpty()) restartNotifTimer()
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
        v.longAction = { openFocus() }
        v.bubbleAction = { moveFocus(1) }
        v.torchOffAction = {
            setTorch(false)
            torchOn = false
            if (focusKey == "torch") { open = false; focusKey = null }
            render()
        }
        v.torchLevelAction = { l ->
            setTorchLevel(l)
            keepOpen()
        }
        v.outsideAction = { if (open) { h.removeCallbacks(closeCards); closeCards.run() } }
        // Expanded: up / down flips through the stack. Small: up puts the island away.
        v.swipeUpAction = { if (open) moveFocus(1, anim = 0) else swipeUp() }
        v.swipeDownAction = { if (open) moveFocus(-1, anim = 2) else onTap() }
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
                keepOpen()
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
        if (call != null || nav != null || media != null) render()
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
                focusKey = Item.Note(e).key
                open = false
                h.removeCallbacks(closeCards)
                restartNotifTimer()
                render()
            }
            is IslandEvent.Charging -> if (p.getBoolean(Prefs.CHARGE, true)) {
                charge = e
                focusKey = "charge"
                open = false
                h.removeCallbacks(clearCharge)
                h.postDelayed(clearCharge, 4000)
                render()
            }
            is IslandEvent.Media -> {
                media = if (p.getBoolean(Prefs.MEDIA, true)) e else null
                render()
            }
            IslandEvent.MediaGone -> {
                media = null
                render()
            }
            is IslandEvent.Call -> if (e.ringing || e.key != endedCall) {
                if (e.ringing) endedCall = null
                val wasRinging = call?.ringing == true
                call = e
                if (!e.ringing && (wasRinging || focusKey == null)) focusKey = "call"   // just answered
                h.removeCallbacks(callTick)
                callQuiet = 0
                if (!e.ringing) h.post(callTick) else render()
            }
            is IslandEvent.CallGone -> if (call?.key == e.key) {
                call = null
                h.removeCallbacks(callTick)
                render()
            }
            is IslandEvent.Torch -> {
                torchOn = e.on && p.getBoolean(Prefs.TORCH, true)
                if (torchOn) {
                    focusKey = "torch"
                    if (e.demoMax > 0) { torchMax = e.demoMax; torchLevel = (e.demoMax + 1) / 2 } else readTorch()
                }
                render()
            }
            is IslandEvent.Nav -> {
                if (nav == null) focusKey = "nav"   // navigation just started
                nav = if (p.getBoolean(Prefs.NAV, true)) e else null
                render()
            }
            is IslandEvent.NavGone -> if (nav?.key == e.key) {
                nav = null
                render()
            }
        }
    }

    /** Lasting things (not passing notifications), whether or not they're swiped away. */
    private fun hasLasting() =
        shownCall()?.ringing == false || visibleNav() != null || torchOn || visibleMedia() != null

    /** What's on the island now, in order: notifications, charging, call, maps, flashlight, music. */
    private fun items(): List<Item> {
        val list = ArrayList<Item>()
        notifs.forEach { list.add(Item.Note(it)) }
        charge?.let { list.add(Item.Charge(it)) }
        if (!hidden) {
            shownCall()?.takeIf { !it.ringing }?.let { list.add(Item.InCall(it)) }
            visibleNav()?.let { list.add(Item.Navi(it)) }
            if (torchOn) list.add(Item.Torch)
            visibleMedia()?.let { list.add(Item.Music(it)) }
        }
        return list
    }

    private fun focusIndex(list: List<Item>): Int =
        list.indexOfFirst { it.key == focusKey }.takeIf { it >= 0 } ?: 0

    /** Next (+1) / previous (-1) thing in front; [anim] = slide direction (see IslandView.slide). */
    private fun moveFocus(dir: Int, anim: Int = dir) {
        val list = items()
        if (list.size < 2) return
        val i = (focusIndex(list) + dir + list.size) % list.size
        focusKey = list[i].key
        if (open) keepOpen() else if (notifs.isNotEmpty()) restartNotifTimer()
        render()
        island?.slide(anim)
    }

    private fun onTap() {
        val ringing = shownCall()?.takeIf { it.ringing }
        if (ringing != null) { openCall(ringing); return }
        if (hidden && notifs.isEmpty() && charge == null) {
            hidden = false; render(); island?.slide(-1); return
        }
        val list = items()
        if (list.isEmpty()) return
        if (!open) {
            open = true
            h.removeCallbacks(clearNotifs)   // notifications wait while you read them
            keepOpen()
            render()
            return
        }
        // Tapping an open card: messages and maps open their app, the rest just close.
        when (val f = list[focusIndex(list)]) {
            is Item.Note -> openNote(f.n)
            is Item.Navi -> openNav(f.n)
            else -> { h.removeCallbacks(closeCards); closeCards.run() }
        }
    }

    /** Closes the cards after a while without touching them. */
    private fun keepOpen() {
        h.removeCallbacks(closeCards)
        h.postDelayed(closeCards, 9000)
    }

    private fun restartNotifTimer() {
        h.removeCallbacks(clearNotifs)
        val ms = notifs.firstOrNull()?.let { notifMs(it) } ?: NOTIF_MS
        h.postDelayed(clearNotifs, ms)
    }

    /**
     * Sideways. Several things: flip which one is in the island (they stay small).
     * Just one: left puts the island away, right brings it back.
     */
    private fun onSwipeSide(dir: Int) {
        if (shownCall()?.ringing == true) return
        // Left (+1) steps to the next thing; once it's put away, left brings it all back.
        // Right (-1) steps back; from the first one, right puts everything away.
        if (dir == 1 && hidden) {
            hidden = false
            render()
            island?.slide(dir)
            return
        }
        val list = items()
        if (dir == 1) { if (list.size > 1) moveFocus(1); return }
        if (list.size > 1 && focusIndex(list) > 0) moveFocus(-1) else putAway()
    }

    /** Swipe up on the small island: drop the notification in front, or put the island away. */
    private fun swipeUp() {
        val list = items()
        val f = list.getOrNull(focusIndex(list))
        if (f is Item.Note) {
            notifs.remove(f.n)
            focusKey = null
            if (notifs.isNotEmpty()) restartNotifTimer() else h.removeCallbacks(clearNotifs)
            render()
            island?.slide(0)
        } else putAway()
    }

    private fun putAway() {
        if (notifs.isEmpty() && charge == null && (hidden || !hasLasting())) return
        island?.slideAway()
        notifs.clear(); charge = null
        h.removeCallbacks(clearNotifs); h.removeCallbacks(clearCharge)
        open = false
        hidden = hasLasting()
        render()
    }

    /** Long press: open the app behind what's in front. */
    private fun openFocus() {
        shownCall()?.takeIf { it.ringing }?.let { openCall(it); return }
        val list = items()
        when (val f = list.getOrNull(focusIndex(list))) {
            is Item.Note -> openNote(f.n)
            is Item.Navi -> openNav(f.n)
            is Item.InCall -> openCall(f.c)
            is Item.Music -> try { launch(f.m.pkg) } catch (e: Exception) { }
            else -> {}
        }
    }

    private fun openNote(n: IslandEvent.Notif) {
        try {
            val pi = n.intent
            if (pi != null) sendPending(pi) else launch(n.pkg)
        } catch (e: Exception) {
        }
        notifs.remove(n)
        focusKey = null
        open = false
        render()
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
        if (hidden && !hasLasting()) hidden = false
        val ringing = shownCall()?.takeIf { it.ringing }
        if (ringing != null) {
            v.setStacked(0); v.setBubble(null); v.setTouchPad(false)
            v.showCallCard(ringing.icon, ringing.name, "مكالمة واردة")
            return
        }
        val list = items()
        if (list.isEmpty()) {
            open = false
            v.setStacked(0); v.setBubble(null)
            v.setTouchPad(hidden)
            if (p.getBoolean(Prefs.IDLE, true) || hidden) v.showIdle() else v.hideAll()
            return
        }
        v.setTouchPad(false)
        val fi = focusIndex(list)
        val f = list[fi]
        focusKey = f.key
        val counter = if (list.size > 1) "${fi + 1}/${list.size}" else null
        if (open) {
            // All of them as cards, the focused one in front and the rest stacked behind.
            v.setBubble(null)
            v.setStacked(list.size)
            showCard(v, f, counter)
        } else {
            v.setStacked(0)
            val next = list.getOrNull((fi + 1) % list.size)?.takeIf { list.size > 1 }
            v.setBubble(next?.let { bubbleOf(it) })
            showSmall(v, f)
        }
    }

    /** The bubble beside the island: a round picture of the next thing. */
    private fun bubbleOf(i: Item): IslandView.Bubble = when (i) {
        is Item.Note -> IslandView.Bubble(i.n.appIcon ?: i.n.icon, round = i.n.appIcon == null, tint = null)
        is Item.Charge -> IslandView.Bubble(getDrawable(R.drawable.ic_bolt), round = false, tint = GREEN)
        is Item.InCall -> IslandView.Bubble(getDrawable(R.drawable.ic_call), round = false, tint = GREEN)
        is Item.Navi -> IslandView.Bubble(i.n.icon ?: getDrawable(R.drawable.ic_nav_arrow), round = false, tint = null)
        Item.Torch -> IslandView.Bubble(getDrawable(R.drawable.ic_flashlight), round = false, tint = Color.WHITE)
        is Item.Music -> IslandView.Bubble(artOf(i.m), round = true, tint = null)
    }

    private fun showSmall(v: IslandView, f: Item) {
        when (f) {
            is Item.Note -> {
                val t = f.n
                // App logo + sender left of the camera, the message right of it.
                v.showSplit(t.appIcon ?: t.icon, shape = if (t.appIcon != null) IconShape.PLAIN else IconShape.CIRCLE,
                    iconTint = null, left = t.title, right = t.text, rightColor = Color.parseColor("#E6FFFFFF"),
                    bars = null, barColor = Color.WHITE, sideDp = 96f, capDp = 112f)
            }
            is Item.Charge -> {
                val t = f.c
                val color = when {
                    t.plugged -> GREEN
                    t.level <= 20 -> RED
                    else -> GREY
                }
                v.showSplit(getDrawable(R.drawable.ic_bolt), shape = IconShape.PLAIN, iconTint = color,
                    right = "${t.level}%", rightColor = color, bars = null, barColor = color, sideDp = 52f,
                    fill = if (t.plugged) t.level / 100f else null)
            }
            is Item.InCall ->
                v.showSplit(getDrawable(R.drawable.ic_call), shape = IconShape.PLAIN, iconTint = GREEN,
                    right = callTime(f.c), rightColor = GREEN, bars = null, barColor = GREEN, sideDp = 52f)
            is Item.Navi -> {
                // Turn arrow (+ distance) left of the camera, arrival time right of it.
                val n = f.n
                v.showSplit(n.icon ?: getDrawable(R.drawable.ic_nav_arrow), shape = IconShape.PLAIN, iconTint = null,
                    left = n.distance.ifEmpty { null }, right = n.eta.ifEmpty { n.text.ifEmpty { n.title } },
                    rightColor = Color.parseColor("#E6FFFFFF"), bars = null, barColor = Color.WHITE, sideDp = 88f)
            }
            Item.Torch ->
                v.showSplit(getDrawable(R.drawable.ic_flashlight), shape = IconShape.PLAIN, iconTint = Color.WHITE,
                    right = "الكشاف", rightColor = Color.WHITE, bars = null, barColor = Color.WHITE, sideDp = 64f)
            is Item.Music ->
                v.showSplit(artOf(f.m), shape = IconShape.DISC, iconTint = null, right = null, rightColor = Color.WHITE,
                    bars = f.m.playing, barColor = f.m.color, sideDp = 44f)
        }
    }

    private fun showCard(v: IslandView, f: Item, counter: String?) {
        when (f) {
            is Item.Note -> v.showNotifCard(f.n.icon ?: f.n.appIcon, f.n.app, f.n.title, f.n.text, counter, tint = f.n.color)
            is Item.Charge -> v.showNotifCard(getDrawable(R.drawable.ic_bolt)?.mutate()?.apply { setTint(GREEN) },
                "الشحن", "${f.c.level}%", if (f.c.plugged) "يتم الشحن" else "تم فصل الشاحن", counter, round = false,
                tint = if (f.c.plugged) GREEN else GREY)
            is Item.InCall ->
                v.showInCallCard(f.c.icon, f.c.name, "مكالمة جارية · " + callTime(f.c),
                    f.c.actions.map { callIcon(it.title) to it.title } + (R.drawable.ic_dialpad to "لوحة الأرقام"))
            is Item.Navi -> {
                val n = f.n
                val head = listOf(n.app, n.eta, counter.orEmpty()).filter { it.isNotEmpty() }.joinToString("  ·  ")
                v.showNotifCard(n.icon ?: getDrawable(R.drawable.ic_nav_arrow), head,
                    n.distance.ifEmpty { n.title }, n.instruction.ifEmpty { n.text }, null, round = false, tint = n.color)
            }
            Item.Torch -> v.showTorchCard(torchLevel, torchMax,
                (if (torchMax > 1) "الكشاف  ·  ${(torchLevel * 100) / torchMax}%" else "الكشاف شغّال") +
                    (counter?.let { "  ·  $it" } ?: ""))
            is Item.Music -> v.showMediaCard(artOf(f.m), f.m)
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
        open = false
        try {
            val pi = n.open
            if (pi != null) sendPending(pi) else launch(n.pkg)
        } catch (e: Exception) {
        }
        render()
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
