package com.samo.island

import android.animation.ObjectAnimator
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.BidiFormatter
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

/** DISC = album art as a spinning record, sized to sit concentric in the island's rounded end. */
enum class IconShape { CIRCLE, ROUNDED, PLAIN, DISC }

/**
 * The black island, styled after the HyperOS look:
 *  - idle:  a small pill hugging the camera
 *  - split: the pill grows sideways around the camera, info on the left and right of it
 *  - card:  a large rounded card (notification or media player)
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class IslandView(context: Context) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private fun px(v: Float): Int = (v * density).toInt()

    /** Window offset from the top of the screen, in px (set by IslandService). */
    var offsetY: Int = 0

    var idleW: Int = px(Prefs.DEF_IW.toFloat())
    var idleH: Int = px(Prefs.DEF_IH.toFloat())

    /** The bubble beside the island: what's next, as a round picture. */
    data class Bubble(val icon: Drawable?, val round: Boolean, val tint: Int?)

    var tapAction: () -> Unit = {}
    var bubbleAction: () -> Unit = {}
    var longAction: () -> Unit = {}
    var outsideAction: () -> Unit = {}
    var swipeUpAction: () -> Unit = {}
    var swipeDownAction: () -> Unit = { tapAction() }
    /** +1 = swiped left (next), -1 = swiped right (previous). */
    var swipeSideAction: (Int) -> Unit = {}
    var prevAction: () -> Unit = {}
    var playAction: () -> Unit = {}
    var nextAction: () -> Unit = {}
    var answerAction: () -> Unit = {}
    var declineAction: () -> Unit = {}
    var torchOffAction: () -> Unit = {}
    var torchLevelAction: (Int) -> Unit = {}
    /** In-call card button pressed: index into the list given to showInCallCard. */
    var callButtonAction: (Int) -> Unit = {}
    /** "Reply" tapped on a message card: the service makes the window take the keyboard, then calls startReply(). */
    var replyAction: () -> Unit = {}
    var sendAction: (String) -> Unit = {}

    /** The island's own colour (black by default); cards glow from it. */
    var islandColor: Int = Color.BLACK
        set(c) {
            field = c
            bg.setColor(c)
            (bubble.background as? GradientDrawable)?.setColor(c)
        }

    private val bg = GradientDrawable().apply {
        setColor(Color.BLACK)
        cornerRadius = 14f * density
    }

    /** Media card background, lit by the album-art colour. Separate from [bg] so black stays black. */
    private val glowBg = GradientDrawable().apply { orientation = GradientDrawable.Orientation.TOP_BOTTOM }

    private val pill = FrameLayout(context).apply {
        background = bg
        clipToOutline = true
        layoutDirection = View.LAYOUT_DIRECTION_LTR
    }

    // ---------- split: [left of camera] (camera) [right of camera] ----------
    private val sIcon = ImageView(context)
    /** Spins the album art like a CD while music plays. */
    private val spin = ObjectAnimator.ofFloat(sIcon, View.ROTATION, 0f, 360f).apply {
        duration = 6000
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
    }
    private val sBadge = text(11f, Color.parseColor("#99FFFFFF"), true)
    private val sLeft = text(14f, Color.WHITE, true).apply { marquee(this) }
    private val sText = text(14f, Color.WHITE, true).apply {
        textAlignment = View.TEXT_ALIGNMENT_VIEW_END
        marquee(this)
    }
    private val sBars = WaveBars(context)
    private val sGap = View(context)
    private val liquid = ChargeRing(context).apply { visibility = View.GONE }

    private val split = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        alpha = 0f
        visibility = View.GONE
        // left of the camera: [icon] [name]      right of the camera: [text] [1/3] [bars]
        clipChildren = false   // the disc reaches into the rounded end, past the padding
        clipToPadding = false
        val left = LinearLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            addView(sIcon, LinearLayout.LayoutParams(px(24f), px(24f)))
            addView(sLeft, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = px(7f) })
        }
        val right = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            addView(sText, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(sBadge, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = px(6f) })
            addView(sBars, LinearLayout.LayoutParams(px(28f), px(14f)))
        }
        addView(left, LinearLayout.LayoutParams(0, MATCH, 1f))
        addView(sGap, LinearLayout.LayoutParams(0, MATCH))
        addView(right, LinearLayout.LayoutParams(0, MATCH, 1f))
    }

    // ---------- card ----------
    private val cIcon = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val cApp = text(12f, Color.parseColor("#8CFFFFFF"), false)
    private val cTitle = text(16f, Color.WHITE, true)
    private val cSub = text(14f, Color.parseColor("#B3FFFFFF"), false)
    private val cBars = WaveBars(context)

    private val progress = MediaProgress(context)
    private val tElapsed = text(11f, Color.parseColor("#80FFFFFF"), false)
    private val tLeft = text(11f, Color.parseColor("#80FFFFFF"), false)
    private val times = FrameLayout(context).apply {
        addView(tElapsed, LayoutParams(WRAP, WRAP, Gravity.START))
        addView(tLeft, LayoutParams(WRAP, WRAP, Gravity.END))
    }
    private val progressBox = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        addView(progress, LinearLayout.LayoutParams(MATCH, px(4f)))
        addView(times, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = px(6f) })
    }

    private val btnPrev = button(R.drawable.ic_prev, 30f) { prevAction() }
    private val btnPlay = button(R.drawable.ic_pause, 40f) { playAction() }
    private val btnNext = button(R.drawable.ic_next, 30f) { nextAction() }

    private val controls = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        listOf(btnPrev, btnPlay, btnNext).forEach {
            addView(it, LinearLayout.LayoutParams(px(64f), px(52f)).apply {
                marginStart = px(14f); marginEnd = px(14f)
            })
        }
    }

    // Call buttons sit on the same row as the caller: [photo  name]  (red) (green)
    private val btnDecline = roundButton(R.drawable.ic_call_end, RED) { declineAction() }
    private val btnAnswer = roundButton(R.drawable.ic_call, GREEN) { answerAction() }
    /** Flashlight card, centred: "Flashlight · 60%", a big white off button in the middle, brightness bar below. */
    private val torchLabel = text(13f, Color.parseColor("#CCFFFFFF"), true).apply {
        textAlignment = View.TEXT_ALIGNMENT_CENTER
    }
    private val btnTorchOff = ImageButton(context).apply {
        setImageResource(R.drawable.ic_power)
        setColorFilter(Color.BLACK)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = px(17f)
        setPadding(pad, pad, pad, pad)
        elevation = px(6f).toFloat()
        setOnClickListener { torchOffAction() }
    }
    private val torchBar = BrightnessBar(context).apply { onLevel = { torchLevelAction(it) } }
    private val torchPanel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        visibility = View.GONE
        addView(torchLabel, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(btnTorchOff, LinearLayout.LayoutParams(px(64f), px(64f)).apply { topMargin = px(12f) })
        addView(torchBar, LinearLayout.LayoutParams(MATCH, px(40f)).apply { topMargin = px(16f) })
    }

    /** In-call: the dialer's buttons (speaker, ...) and keypad, as rounded chips under the caller. */
    private val callChips = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
    }
    private var chipTitles: List<Pair<Int, String>> = emptyList()

    /** A dimmer pill peeking out under the island when more notifications are waiting behind. */
    private val stackBg = GradientDrawable().apply { setColor(Color.parseColor("#3A3A3C")) }
    private val stack = View(context).apply {
        background = stackBg
        visibility = View.GONE
    }
    private val bubbleIcon = ImageView(context)
    private val bubble = FrameLayout(context).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.BLACK) }
        visibility = View.GONE
        addView(bubbleIcon, LayoutParams(MATCH, MATCH))
        setOnClickListener { bubbleAction() }
    }
    private var bubbleOn = false

    /** A second, dimmer layer when 3 or more are waiting. */
    private val stack2Bg = GradientDrawable().apply { setColor(Color.parseColor("#232325")) }
    private val stack2 = View(context).apply {
        background = stack2Bg
        visibility = View.GONE
    }

    // ---------- quick reply: [Reply] chip, then a text box with a send button ----------
    private val replyBtn = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { setColor(Color.parseColor("#2C2C2E")); cornerRadius = px(18f).toFloat() }
        setPadding(px(16f), 0, px(18f), 0)
        addView(ImageView(context).apply { setImageResource(R.drawable.ic_reply) }, LinearLayout.LayoutParams(px(18f), px(18f)))
        addView(text(14f, Color.WHITE, true).apply { text = "رد" }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = px(8f) })
        setOnClickListener { replyAction() }
    }
    private val replyEdit = EditText(context).apply {
        textSize = 15f
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#80FFFFFF"))
        hint = "اكتب ردّك…"
        background = GradientDrawable().apply { setColor(Color.parseColor("#2C2C2E")); cornerRadius = px(20f).toFloat() }
        setPadding(px(16f), px(10f), px(16f), px(10f))
        maxLines = 3
        imeOptions = EditorInfo.IME_ACTION_SEND
        inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE
        setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEND) { send(); true } else false
        }
    }
    private val btnSend = ImageButton(context).apply {
        setImageResource(R.drawable.ic_send)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#0A84FF")) }
        scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = px(11f)
        setPadding(pad, pad, pad, pad)
        setOnClickListener { send() }
    }
    private val replyBox = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        addView(replyEdit, LinearLayout.LayoutParams(0, WRAP, 1f))
        addView(btnSend, LinearLayout.LayoutParams(px(42f), px(42f)).apply { marginStart = px(8f) })
    }
    var replying = false
        private set

    private fun send() {
        val t = replyEdit.text?.toString()?.trim().orEmpty()
        if (t.isNotEmpty()) sendAction(t)
    }

    private val cardTop = LinearLayout(context)
    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(20f), px(18f), px(20f), px(16f))
        alpha = 0f
        visibility = View.GONE

        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(cApp)
            addView(cTitle)
            addView(cSub)
        }
        cardTop.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(cIcon, LinearLayout.LayoutParams(px(56f), px(56f)))
            addView(col, LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                marginStart = px(14f); marginEnd = px(10f)
            })
            addView(cBars, LinearLayout.LayoutParams(px(32f), px(16f)))
            addView(btnDecline, LinearLayout.LayoutParams(px(46f), px(46f)).apply { marginStart = px(6f) })
            addView(btnAnswer, LinearLayout.LayoutParams(px(46f), px(46f)).apply { marginStart = px(12f) })
        }
        addView(cardTop, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(progressBox, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = px(16f) })
        addView(controls, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = px(4f) })
        addView(callChips, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = px(14f) })
        addView(torchPanel, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(replyBtn, LinearLayout.LayoutParams(WRAP, px(36f)).apply { topMargin = px(12f) })
        addView(replyBox, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = px(12f) })
    }

    // ---------- privacy dot: camera (green) or microphone (orange) in use ----------
    private val dot = View(context).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.GREEN) }
        visibility = View.GONE
    }
    private var dotColor: Int? = null

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            tapAction(); return true
        }
        override fun onLongPress(e: MotionEvent) {
            longAction()
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (abs(velocityX) > abs(velocityY)) {
                if (abs(velocityX) > 500) swipeSideAction(if (velocityX < 0) 1 else -1)
            } else if (velocityY < -500) swipeUpAction() else if (velocityY > 500) swipeDownAction()
            return true
        }
    })

    private var anim: ValueAnimator? = null
    private var media: IslandEvent.Media? = null

    /** Moves the progress bar while the media card is open. */
    private val ticker = object : Runnable {
        override fun run() {
            val m = media ?: return
            if (m.duration <= 0) return
            var pos = m.position
            if (m.playing) pos += ((SystemClock.elapsedRealtime() - m.positionAt) * m.speed).toLong()
            pos = pos.coerceIn(0, m.duration)
            progress.fraction = pos.toFloat() / m.duration
            tElapsed.text = time(pos)
            tLeft.text = "-" + time(m.duration - pos)
            if (m.playing) postDelayed(this, 500)
        }
    }

    init {
        pill.addView(liquid, LayoutParams(MATCH, MATCH))
        pill.addView(split, LayoutParams(idleW, idleH, Gravity.CENTER))
        pill.addView(card, LayoutParams(idleW, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        addView(stack2, LayoutParams(idleW, idleH, Gravity.CENTER_HORIZONTAL))
        addView(stack, LayoutParams(idleW, idleH, Gravity.CENTER_HORIZONTAL))
        addView(pill, LayoutParams(idleW, idleH, Gravity.CENTER_HORIZONTAL))
        addView(bubble, LayoutParams(px(34f), px(34f), Gravity.TOP or Gravity.END))
        addView(dot, LayoutParams(px(7f), px(7f), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        clipToPadding = false   // the bubble sits in the padding beside the island
        clipChildren = false
        pill.setOnTouchListener { _, e -> gestures.onTouchEvent(e) }
        // Swipes around the dot (the widened touch area) count too.
        setOnTouchListener { _, e -> gestures.onTouchEvent(e) }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            outsideAction()
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    // ================= public states =================

    fun showIdle() {
        stopReply()
        ensureVisible()
        stopMedia()
        liquid.stop()
        fade(split, false)
        fade(card, false)
        sBars.playing = false
        morph(idleW, idleH, idleH / 2f, top = 0, expand = false)
    }

    /**
     * Grows the pill sideways around the camera.
     * @param shape  how the left icon is clipped: circle (people / app icons), rounded square (album art), or as-is
     * @param bars   null = no equalizer, true = moving, false = still
     * @param sideDp width of each side next to the camera
     */
    fun showSplit(
        icon: Drawable?,
        shape: IconShape,
        iconTint: Int?,
        right: CharSequence?,
        badge: CharSequence? = null,
        /** Text next to the icon, left of the camera (e.g. the sender). */
        left: CharSequence? = null,
        rightColor: Int,
        /** Charging: a ring around the island this far round (0..1); null = none. */
        fill: Float? = null,
        bars: Boolean?,
        barColor: Int,
        sideDp: Float,
        /** Widest each side may grow; past it the text is cut with "…" (0 = up to the screen, scrolling). */
        capDp: Float = 0f,
    ) {
        ensureVisible()
        stopMedia()
        stopReply()
        sIcon.setImageDrawable(icon?.mutate())
        sIcon.scaleType =
            if (shape == IconShape.PLAIN) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        if (iconTint != null) sIcon.setColorFilter(iconTint) else sIcon.clearColorFilter()
        when (shape) {
            IconShape.CIRCLE, IconShape.DISC -> circle(sIcon)
            IconShape.ROUNDED -> rounded(sIcon, 7f * density)
            IconShape.PLAIN -> sIcon.clipToOutline = false
        }
        sIcon.visibility = if (icon != null) View.VISIBLE else View.INVISIBLE

        if (fill != null) liquid.start(fill, rightColor) else liquid.stop()
        sLeft.text = left ?: ""
        sLeft.visibility = if (left.isNullOrEmpty()) View.GONE else View.VISIBLE
        sBadge.text = badge ?: ""
        sBadge.visibility = if (badge.isNullOrEmpty()) View.GONE else View.VISIBLE
        sText.text = right ?: ""
        sText.setTextColor(rightColor)
        sText.visibility = if (right.isNullOrEmpty()) View.GONE else View.VISIBLE
        val cut = if (capDp > 0f) TextUtils.TruncateAt.END else TextUtils.TruncateAt.MARQUEE
        sText.ellipsize = cut; sLeft.ellipsize = cut
        sBars.visibility = if (bars == null) View.GONE else View.VISIBLE
        sBars.color = barColor
        sBars.playing = bars == true
        cBars.playing = false

        val h = max(idleH, px(34f))
        val pad = px(10f)

        // The disc fills the rounded end with an even ring of black around it.
        val iconLp = sIcon.layoutParams as LinearLayout.LayoutParams
        if (shape == IconShape.DISC) {
            val size = h - px(8f)
            iconLp.width = size; iconLp.height = size
            iconLp.marginStart = (h - size) / 2 - pad
            if (bars == true) { if (!spin.isStarted) spin.start() else spin.resume() } else spin.pause()
        } else {
            iconLp.width = px(24f); iconLp.height = px(24f)
            iconLp.marginStart = 0
            spin.cancel(); sIcon.rotation = 0f
        }
        sIcon.layoutParams = iconLp
        // Empty middle over the camera: never less than the camera hole plus a margin,
        // so no text or picture ever sits behind it, however small the idle dot is set.
        val gap = max(idleW - 2 * pad, px(30f))
        // Each side grows to fit its text (both sides equal, so the camera stays in the middle),
        // up to the screen width; anything still too long scrolls.
        val leftNeed = iconLp.width + max(0, iconLp.marginStart) +
            (if (left.isNullOrEmpty()) 0 else px(7f) + sLeft.paint.measureText(left.toString()).toInt())
        val rightNeed = (if (right.isNullOrEmpty()) 0 else sText.paint.measureText(right.toString()).toInt()) +
            (if (badge.isNullOrEmpty()) 0 else px(6f) + sBadge.paint.measureText(badge.toString()).toInt()) +
            (if (bars == null) 0 else px(28f))
        var maxSide = (maxWidth() - gap - 2 * pad) / 2
        if (capDp > 0f) maxSide = min(maxSide, px(capDp))
        val side = (max(leftNeed, rightNeed) + px(6f)).coerceIn(min(px(sideDp), maxSide), maxSide)
        val w = gap + 2 * pad + 2 * side
        split.setPadding(pad, 0, pad, 0)
        sGap.layoutParams = (sGap.layoutParams as LinearLayout.LayoutParams).apply { width = gap }
        split.layoutParams = (split.layoutParams as LayoutParams).apply { width = w; height = h }

        fade(card, false)
        fade(split, true)
        morph(w, h, h / 2f, top = 0, expand = true)
    }

    fun showNotifCard(
        icon: Drawable?, app: CharSequence, title: CharSequence, text: CharSequence, counter: CharSequence? = null,
        round: Boolean = true,
        /** The app's colour: the card glows with it. */
        tint: Int? = null,
        /** Progress 0..1 shown as a bar under the text; null = none. */
        bar: Float? = null,
        canReply: Boolean = false,
    ) {
        ensureVisible()
        stopMedia()
        liquid.stop()
        glow(tint, subtle = true)
        setIcon(icon, 44f, oval = round)
        if (!round) cIcon.clipToOutline = false
        cApp.text = listOf(app, counter ?: "").filter { it.isNotEmpty() }.joinToString("  ·  ")
        cApp.visibility = if (cApp.text.isEmpty()) View.GONE else View.VISIBLE
        cTitle.text = title
        cSub.text = text
        cSub.maxLines = 3
        cSub.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        cBars.visibility = View.GONE
        progressBox.visibility = if (bar != null) View.VISIBLE else View.GONE
        times.visibility = View.GONE
        if (bar != null) { progress.fraction = bar; progress.color = tint ?: Color.WHITE }
        controls.visibility = View.GONE
        callMode(ringing = false, inCall = false)
        replyMode(canReply)
        card.layoutDirection = dirOf(title, text)
        openCard()
    }

    /** Shows the Reply chip (or the open text box while typing) on a message card. */
    private fun replyMode(canReply: Boolean) {
        if (!canReply && replying) stopReply()
        replyBtn.visibility = if (canReply && !replying) View.VISIBLE else View.GONE
        replyBox.visibility = if (canReply && replying) View.VISIBLE else View.GONE
    }

    /** Opens the text box and the keyboard (the window must already be focusable). */
    fun startReply() {
        replying = true
        replyBtn.visibility = View.GONE
        replyBox.visibility = View.VISIBLE
        openCard()
        replyEdit.requestFocus()
        replyEdit.postDelayed({
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(replyEdit, InputMethodManager.SHOW_IMPLICIT)
        }, 150)
    }

    fun stopReply() {
        if (!replying) return
        replying = false
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(replyEdit.windowToken, 0)
        replyEdit.setText("")
        replyEdit.clearFocus()
        replyBox.visibility = View.GONE
    }

    fun showMediaCard(art: Drawable?, m: IslandEvent.Media) {
        ensureVisible()
        liquid.stop()
        setIcon(art, 56f, oval = false)
        cApp.visibility = View.GONE
        cTitle.text = m.title
        cSub.text = m.artist
        cSub.maxLines = 1
        cSub.visibility = if (m.artist.isEmpty()) View.GONE else View.VISIBLE
        cBars.visibility = View.VISIBLE
        cBars.color = m.color
        cBars.playing = m.playing
        sBars.playing = false
        progress.color = m.color
        progressBox.visibility = if (m.duration > 0) View.VISIBLE else View.GONE
        times.visibility = View.VISIBLE
        controls.visibility = View.VISIBLE
        callMode(ringing = false, inCall = false)
        replyMode(false)
        btnPlay.setImageResource(if (m.playing) R.drawable.ic_pause else R.drawable.ic_play)
        card.layoutDirection = dirOf(m.title, m.artist)
        glow(m.color)

        media = m
        removeCallbacks(ticker)
        ticker.run()
        openCard()
    }

    /** Incoming call, all on one row: photo, name, red (decline), green (answer). */
    fun showCallCard(icon: Drawable?, name: CharSequence, label: CharSequence) {
        callHeader(icon, name, label)
        glow(GREEN, subtle = true)
        callMode(ringing = true, inCall = false)
        card.setPadding(px(14f), px(12f), px(14f), px(12f))
        openCard()
    }

    /**
     * Call in progress: photo, name and timer, a red hang-up button on the same row,
     * and the [buttons] (speaker, keypad, ...) as chips underneath.
     */
    fun showInCallCard(icon: Drawable?, name: CharSequence, label: CharSequence, buttons: List<Pair<Int, String>>) {
        callHeader(icon, name, label)
        glow(GREEN, subtle = true)
        callMode(ringing = false, inCall = true)
        if (buttons != chipTitles) {
            chipTitles = buttons
            callChips.removeAllViews()
            buttons.forEachIndexed { i, (res, t) ->
                // Round icon button; the label only if we have no icon for it.
                val b: View = if (res != 0) iconChip(res, t) { callButtonAction(i) } else chip(t) { callButtonAction(i) }
                val w = if (res != 0) px(50f) else WRAP
                callChips.addView(b, LinearLayout.LayoutParams(w, px(50f)).apply {
                    marginStart = px(12f); marginEnd = px(12f)
                })
            }
        }
        callChips.visibility = if (buttons.isEmpty()) View.GONE else View.VISIBLE
        card.setPadding(px(14f), px(12f), px(14f), px(14f))
        openCard()
    }

    private fun callHeader(icon: Drawable?, name: CharSequence, label: CharSequence) {
        ensureVisible()
        stopMedia()
        liquid.stop()
        setIcon(icon ?: context.getDrawable(R.drawable.ic_call)?.mutate()?.apply { setTint(Color.WHITE) }, 44f, oval = true)
        cIcon.setBackgroundColor(if (icon == null) Color.parseColor("#3A3A3C") else Color.TRANSPARENT)
        cApp.text = label
        cApp.visibility = View.VISIBLE
        cTitle.text = name
        cSub.visibility = View.GONE
        cBars.visibility = View.GONE
        progressBox.visibility = View.GONE
        controls.visibility = View.GONE
        replyMode(false)
        card.layoutDirection = View.LAYOUT_DIRECTION_LTR
    }

    /**
     * Flashlight card: lamp, brightness and an off button; the card glows brighter with the light.
     * [max] = 1 means the phone can't dim its flash, so there's no bar.
     */
    fun showTorchCard(level: Int, max: Int, label: CharSequence) {
        ensureVisible()
        stopMedia()
        liquid.stop()
        callMode(ringing = false, inCall = false, torch = true)
        progressBox.visibility = View.GONE
        controls.visibility = View.GONE
        replyMode(false)
        torchLabel.text = label
        torchBar.visibility = if (max > 1) View.VISIBLE else View.GONE
        torchBar.max = max
        torchBar.setLevel(level)
        card.layoutDirection = View.LAYOUT_DIRECTION_LTR
        card.setPadding(px(18f), px(16f), px(18f), px(18f))
        torchGlow(level.toFloat() / max.coerceAtLeast(1))
        openCard()
    }

    /** Soft white light rising from the bottom of the card; stronger at higher brightness. */
    private fun torchGlow(f: Float) {
        glowBg.colors = intArrayOf(
            mix(Color.WHITE, 0.08f + 0.04f * f),
            mix(Color.WHITE, 0.11f + 0.07f * f),
            mix(Color.WHITE, 0.20f + 0.22f * f),
        )
        glowBg.cornerRadius = bg.cornerRadius
        pill.background = glowBg
    }

    /** Shows the call buttons that belong to the current card, hides the rest. */
    private fun callMode(ringing: Boolean, inCall: Boolean, torch: Boolean = false) {
        // The flashlight card has its own centred layout instead of the usual header row.
        torchPanel.visibility = if (torch) View.VISIBLE else View.GONE
        cardTop.visibility = if (torch) View.GONE else View.VISIBLE
        btnAnswer.visibility = if (ringing) View.VISIBLE else View.GONE
        btnDecline.visibility = if (ringing || inCall) View.VISIBLE else View.GONE
        callChips.visibility = if (inCall) View.VISIBLE else View.GONE
        if (!ringing && !inCall) card.setPadding(px(20f), px(18f), px(20f), px(16f))
    }

    /** How many notifications are waiting; 2+ shows the stacked pill underneath. */
    fun setStacked(count: Int) {
        val one = if (count > 1) View.VISIBLE else View.GONE
        val two = if (count > 2) View.VISIBLE else View.GONE
        if (one == stack.visibility && two == stack2.visibility) return
        stack.visibility = one
        stack2.visibility = two
        updatePadding()
        syncStack()
    }

    private var touchPad = false

    /** While the island is swiped away, widen the touch area around the dot so it's easy to swipe back. */
    fun setTouchPad(on: Boolean) {
        if (on == touchPad) return
        touchPad = on
        updatePadding()
    }

    /** A small dot left of the island while the camera (green) or microphone (orange) is in use; null hides it. */
    fun setPrivacy(color: Int?) {
        if (color == dotColor) return
        dotColor = color
        if (color != null) {
            (dot.background as GradientDrawable).setColor(color)
            if (dot.visibility != View.VISIBLE) {
                dot.visibility = View.VISIBLE
                dot.scaleX = 0f; dot.scaleY = 0f
                dot.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(2f)).start()
            }
        } else {
            dot.animate().scaleX(0f).scaleY(0f).setDuration(160).withEndAction {
                if (dotColor == null) dot.visibility = View.GONE
            }.start()
        }
        updatePadding()
        syncDot()
    }

    private fun syncDot() {
        if (dot.visibility != View.VISIBLE) return
        val p = pill.layoutParams as LayoutParams
        val big = card.visibility == View.VISIBLE
        dot.alpha = if (big) 0f else 1f
        val lp = dot.layoutParams as LayoutParams
        lp.topMargin = p.topMargin + (p.height - lp.height) / 2
        dot.layoutParams = lp
        dot.translationX = -(p.width / 2f + px(9f))
    }

    /** Shows [b] in the bubble beside the island (null hides it), popping in and out. */
    fun setBubble(b: Bubble?) {
        if (b == null) {
            if (!bubbleOn) return
            bubbleOn = false
            bubble.animate().cancel()
            bubble.animate().scaleX(0f).scaleY(0f).alpha(0f).setDuration(160).withEndAction {
                if (!bubbleOn) { bubble.visibility = View.GONE; updatePadding() }
            }.start()
            return
        }
        val size = max(idleH, px(34f))
        val lp = bubble.layoutParams as LayoutParams
        lp.width = size; lp.height = size
        lp.marginEnd = -(size + px(6f))
        bubble.layoutParams = lp
        bubbleIcon.setImageDrawable(b.icon?.mutate())
        if (b.tint != null) bubbleIcon.setColorFilter(b.tint) else bubbleIcon.clearColorFilter()
        if (b.round) {
            bubbleIcon.scaleType = ImageView.ScaleType.CENTER_CROP
            val pad = px(4f)
            bubbleIcon.setPadding(pad, pad, pad, pad)
            bubbleIcon.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(pad, pad, view.width - pad, view.height - pad)
                }
            }
            bubbleIcon.clipToOutline = true
        } else {
            bubbleIcon.scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = px(8f)
            bubbleIcon.setPadding(pad, pad, pad, pad)
            bubbleIcon.clipToOutline = false
        }
        if (!bubbleOn) {
            bubbleOn = true
            bubble.visibility = View.VISIBLE
            bubble.scaleX = 0.3f; bubble.scaleY = 0.3f; bubble.alpha = 0f
            bubble.animate().cancel()
            bubble.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(120).setDuration(320)
                .setInterpolator(OvershootInterpolator(1.6f)).start()
            updatePadding()
        }
    }

    private fun updatePadding() {
        val size = max(idleH, px(34f))
        val side = maxOf(if (touchPad) px(44f) else 0, if (bubbleOn || bubble.visibility == View.VISIBLE) size + px(6f) else 0,
            if (dotColor != null) px(18f) else 0)
        val layers = when {
            stack2.visibility == View.VISIBLE -> px(14f)
            stack.visibility == View.VISIBLE -> px(7f)
            else -> 0
        }
        val bottom = max(layers, if (touchPad) px(16f) else 0)
        setPadding(side, 0, side, bottom)
    }

    /** Swiped left: the content slides off to the left while the island shrinks back to the camera. */
    fun slideAway() {
        val v = if (card.visibility == View.VISIBLE) card else split
        v.animate().cancel()
        v.animate().translationX(px(90f).toFloat()).alpha(0f).setStartDelay(0).setDuration(220)
            .setInterpolator(DecelerateInterpolator()).withEndAction {
                v.translationX = 0f
                if (v.alpha == 0f) v.visibility = View.GONE
            }.start()
        pill.animate().cancel()
        pill.translationX = 0f
        pill.animate().translationX(-px(14f).toFloat()).setDuration(140).withEndAction {
            pill.animate().translationX(0f).setDuration(260).setInterpolator(OvershootInterpolator(2f)).start()
        }.start()
    }

    private fun syncStack() {
        if (stack.visibility != View.VISIBLE) return
        val p = pill.layoutParams as LayoutParams
        val lp = stack.layoutParams as LayoutParams
        lp.width = max(1, p.width - px(28f))
        lp.height = p.height
        lp.topMargin = p.topMargin + px(7f)
        stack.layoutParams = lp
        stackBg.cornerRadius = bg.cornerRadius
        if (stack2.visibility == View.VISIBLE) {
            val lp2 = stack2.layoutParams as LayoutParams
            lp2.width = max(1, p.width - px(56f))
            lp2.height = p.height
            lp2.topMargin = p.topMargin + px(14f)
            stack2.layoutParams = lp2
            stack2Bg.cornerRadius = bg.cornerRadius
        }
    }

    /**
     * Slides the content in after flipping to another notification.
     * dir: +1 / -1 = from the right / left, 0 = up from below.
     */
    fun slide(dir: Int) {
        val v = if (card.visibility == View.VISIBLE) card else split
        v.animate().cancel()
        when (dir) {
            0 -> v.translationY = px(22f).toFloat()        // up from below
            2 -> v.translationY = -px(22f).toFloat()       // down from above
            else -> v.translationX = dir * px(36f).toFloat()
        }
        v.alpha = 0.2f
        v.animate().translationX(0f).translationY(0f).alpha(1f).setStartDelay(0).setDuration(240)
            .setInterpolator(DecelerateInterpolator()).start()
    }

    fun hideAll() {
        anim?.cancel()
        spin.pause()
        setStacked(0)
        setBubble(null)
        stopMedia()
        liquid.stop()
        sBars.playing = false
        cBars.playing = false
        pill.animate().alpha(0f).setDuration(150).withEndAction {
            if (pill.alpha == 0f) pill.visibility = View.GONE
        }.start()
    }

    // ================= internals =================

    private fun openCard() {
        spin.pause()
        val w = maxWidth()
        card.layoutParams = (card.layoutParams as LayoutParams).apply { width = w }
        card.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        val h = card.measuredHeight
        fade(split, false)
        fade(card, true)
        morph(w, h, 32f * density, top = cardTop(), expand = true)
    }

    /** Cards open just below the status bar instead of covering it. */
    private fun cardTop(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val bar = if (id > 0) resources.getDimensionPixelSize(id) else px(28f)
        return max(0, bar + px(6f) - offsetY)
    }

    /** Leaving the media card: back to a plain black island. */
    private fun stopMedia() {
        spin.pause()
        media = null
        removeCallbacks(ticker)
        glow(null)
    }

    /** Dark card lit from below by the album-art colour; null = plain black. */
    /**
     * Card background lit by [color]. Subtle = black with just a breath of the app's colour
     * rising from the bottom (notifications, maps, calls); otherwise the stronger music glow.
     */
    private fun glow(color: Int?, subtle: Boolean = false) {
        if (color == null) {
            pill.background = bg
            return
        }
        glowBg.colors = if (subtle) intArrayOf(
            islandColor,
            mix(color, 0.025f),
            mix(color, 0.07f),
            mix(color, 0.17f),
        ) else intArrayOf(
            mix(color, 0.10f),
            mix(color, 0.16f),
            mix(color, 0.42f),
        )
        glowBg.cornerRadius = bg.cornerRadius
        pill.background = glowBg
    }

    /** [amount] of [color] over the island colour. */
    private fun mix(color: Int, amount: Float): Int {
        val b = islandColor
        return Color.rgb(
            (Color.red(b) + (Color.red(color) - Color.red(b)) * amount).toInt(),
            (Color.green(b) + (Color.green(color) - Color.green(b)) * amount).toInt(),
            (Color.blue(b) + (Color.blue(color) - Color.blue(b)) * amount).toInt(),
        )
    }

    private fun setIcon(d: Drawable?, sizeDp: Float, oval: Boolean) {
        cIcon.setBackgroundColor(Color.TRANSPARENT)
        cIcon.scaleType = ImageView.ScaleType.CENTER_CROP
        cIcon.setPadding(0, 0, 0, 0)
        cIcon.setImageDrawable(d)
        cIcon.visibility = if (d != null) View.VISIBLE else View.GONE
        cIcon.layoutParams = cIcon.layoutParams.apply { width = px(sizeDp); height = px(sizeDp) }
        if (oval) circle(cIcon) else rounded(cIcon, 14f * density)
    }

    private fun dirOf(vararg s: CharSequence): Int {
        val first = s.firstOrNull { it.isNotEmpty() } ?: return View.LAYOUT_DIRECTION_LTR
        return if (BidiFormatter.getInstance().isRtl(first.toString())) View.LAYOUT_DIRECTION_RTL
        else View.LAYOUT_DIRECTION_LTR
    }

    private fun maxWidth(): Int =
        min(resources.displayMetrics.widthPixels - px(16f), px(420f))

    private fun ensureVisible() {
        if (pill.visibility != View.VISIBLE || pill.alpha < 1f) {
            pill.visibility = View.VISIBLE
            pill.animate().alpha(1f).setDuration(150).start()
        }
    }

    private fun morph(w: Int, h: Int, radius: Float, top: Int, expand: Boolean) {
        val lp = pill.layoutParams as LayoutParams
        val w0 = lp.width
        val h0 = lp.height
        val t0 = lp.topMargin
        val r0 = bg.cornerRadius
        if (w0 == w && h0 == h && t0 == top && r0 == radius) return
        anim?.cancel()
        val growing = expand && (w > w0 || h > h0)
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (growing) 520 else 380
            interpolator = if (growing) SPRING else SETTLE
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                lp.width = max(1, (w0 + (w - w0) * f).toInt())
                lp.height = max(1, (h0 + (h - h0) * f).toInt())
                lp.topMargin = max(0, (t0 + (top - t0) * f).toInt())
                val r = r0 + (radius - r0) * f.coerceIn(0f, 1f)
                bg.cornerRadius = r
                glowBg.cornerRadius = r
                pill.layoutParams = lp
                syncStack()
                syncDot()
            }
            start()
        }
    }

    private fun fade(v: View, show: Boolean) {
        if (show) {
            if (v.visibility == View.VISIBLE && v.alpha == 1f) return   // already showing
            v.visibility = View.VISIBLE
            v.scaleX = 0.94f; v.scaleY = 0.94f
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(120).setDuration(260).start()
        } else {
            if (v.visibility != View.VISIBLE) return
            v.animate().alpha(0f).setStartDelay(0).setDuration(90).withEndAction {
                if (v.alpha == 0f) v.visibility = View.GONE
            }.start()
        }
    }

    private fun circle(v: View) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        v.clipToOutline = true
    }

    private fun rounded(v: View, r: Float) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
        v.clipToOutline = true
    }

    /** Long text slides along instead of being cut off with "…". */
    private fun marquee(t: TextView) {
        t.isSingleLine = true
        t.ellipsize = TextUtils.TruncateAt.MARQUEE
        t.marqueeRepeatLimit = -1
        t.isSelected = true
    }

    private fun text(size: Float, color: Int, bold: Boolean) = TextView(context).apply {
        // Line up with the layout (icon side), whatever language the text is in.
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        textSize = size
        setTextColor(color)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun button(res: Int, iconDp: Float, click: () -> Unit) = ImageButton(context).apply {
        setImageResource(res)
        background = null
        scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = max(0, (px(52f) - px(iconDp)) / 2)
        setPadding(pad, pad, pad, pad)
        setOnClickListener { click() }
    }

    private fun iconChip(res: Int, label: String, click: () -> Unit) = ImageButton(context).apply {
        setImageResource(res)
        contentDescription = label
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#2C2C2E")) }
        scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = px(13f)
        setPadding(pad, pad, pad, pad)
        setOnClickListener { click() }
    }

    private fun chip(title: String, click: () -> Unit) = TextView(context).apply {
        text = title
        textSize = 13f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(px(16f), 0, px(16f), 0)
        background = GradientDrawable().apply { setColor(Color.parseColor("#2C2C2E")); cornerRadius = px(20f).toFloat() }
        setOnClickListener { click() }
    }

    private fun roundButton(res: Int, color: Int, click: () -> Unit) = ImageButton(context).apply {
        setImageResource(res)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = px(12f)
        setPadding(pad, pad, pad, pad)
        setOnClickListener { click() }
    }

    private fun time(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    companion object {
        private val SPRING: TimeInterpolator = OvershootInterpolator(0.9f)
        private val SETTLE: TimeInterpolator = DecelerateInterpolator(1.6f)
        private val RED = Color.parseColor("#FF3B30")
        private val GREEN = Color.parseColor("#30D158")
    }
}
