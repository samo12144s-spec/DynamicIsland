package com.samo.island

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
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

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

    var idleW: Int = px(Prefs.DEF_IW.toFloat())
    var idleH: Int = px(Prefs.DEF_IH.toFloat())

    var tapAction: () -> Unit = {}
    var longAction: () -> Unit = {}
    var outsideAction: () -> Unit = {}
    var swipeUpAction: () -> Unit = {}
    var prevAction: () -> Unit = {}
    var playAction: () -> Unit = {}
    var nextAction: () -> Unit = {}

    private val bg = GradientDrawable().apply {
        setColor(Color.BLACK)
        cornerRadius = 14f * density
    }

    private val pill = FrameLayout(context).apply {
        background = bg
        clipToOutline = true
        layoutDirection = View.LAYOUT_DIRECTION_LTR
    }

    // ---------- split: [left of camera] (camera) [right of camera] ----------
    private val sIcon = ImageView(context)
    private val sText = text(13f, Color.WHITE, true)
    private val sBars = WaveBars(context)
    private val sGap = View(context)

    private val split = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        alpha = 0f
        visibility = View.GONE
        val left = FrameLayout(context).apply {
            addView(sIcon, LayoutParams(px(24f), px(24f), Gravity.START or Gravity.CENTER_VERTICAL))
        }
        val right = FrameLayout(context).apply {
            addView(sText, LayoutParams(WRAP, WRAP, Gravity.END or Gravity.CENTER_VERTICAL))
            addView(sBars, LayoutParams(px(20f), px(14f), Gravity.END or Gravity.CENTER_VERTICAL))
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
    private val progressBox = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        addView(progress, LinearLayout.LayoutParams(MATCH, px(4f)))
        val times = FrameLayout(context).apply {
            addView(tElapsed, LayoutParams(WRAP, WRAP, Gravity.START))
            addView(tLeft, LayoutParams(WRAP, WRAP, Gravity.END))
        }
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
            addView(cBars, LinearLayout.LayoutParams(px(22f), px(16f)))
        }
        addView(cardTop, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(progressBox, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = px(16f) })
        addView(controls, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = px(4f) })
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            tapAction(); return true
        }
        override fun onLongPress(e: MotionEvent) {
            longAction()
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (velocityY < -500) swipeUpAction() else if (velocityY > 500) tapAction()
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
        pill.addView(split, LayoutParams(idleW, idleH, Gravity.CENTER))
        pill.addView(card, LayoutParams(idleW, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        addView(pill, LayoutParams(idleW, idleH, Gravity.CENTER_HORIZONTAL))
        pill.setOnTouchListener { _, e -> gestures.onTouchEvent(e) }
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
        ensureVisible()
        stopMedia()
        fade(split, false)
        fade(card, false)
        sBars.playing = false
        morph(idleW, idleH, idleH / 2f, expand = false)
    }

    /**
     * Grows the pill sideways around the camera.
     * @param round  clip the left icon to a circle (app icons, album art) instead of drawing it as-is
     * @param bars   null = no equalizer, true = moving, false = still
     * @param sideDp width of each side next to the camera
     */
    fun showSplit(
        icon: Drawable?,
        round: Boolean,
        iconTint: Int?,
        right: CharSequence?,
        rightColor: Int,
        bars: Boolean?,
        barColor: Int,
        sideDp: Float,
    ) {
        ensureVisible()
        stopMedia()
        sIcon.setImageDrawable(icon?.mutate())
        sIcon.scaleType = if (round) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
        if (iconTint != null) sIcon.setColorFilter(iconTint) else sIcon.clearColorFilter()
        if (round) circle(sIcon) else { sIcon.clipToOutline = false }
        sIcon.visibility = if (icon != null) View.VISIBLE else View.INVISIBLE

        sText.text = right ?: ""
        sText.setTextColor(rightColor)
        sText.visibility = if (right.isNullOrEmpty()) View.GONE else View.VISIBLE
        sBars.visibility = if (bars == null) View.GONE else View.VISIBLE
        sBars.color = barColor
        sBars.playing = bars == true
        cBars.playing = false

        val h = max(idleH, px(32f))
        val side = px(sideDp)
        val w = min(idleW + 2 * side, maxWidth())
        val pad = px(10f)
        split.setPadding(pad, 0, pad, 0)
        sGap.layoutParams = (sGap.layoutParams as LinearLayout.LayoutParams).apply { width = idleW - 2 * pad }
        split.layoutParams = (split.layoutParams as LayoutParams).apply { width = w; height = h }

        fade(card, false)
        fade(split, true)
        morph(w, h, h / 2f, expand = true)
    }

    fun showNotifCard(icon: Drawable?, app: CharSequence, title: CharSequence, text: CharSequence) {
        ensureVisible()
        stopMedia()
        setIcon(icon, 44f, oval = true)
        cApp.text = app
        cApp.visibility = if (app.isEmpty()) View.GONE else View.VISIBLE
        cTitle.text = title
        cSub.text = text
        cSub.maxLines = 3
        cSub.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        cBars.visibility = View.GONE
        progressBox.visibility = View.GONE
        controls.visibility = View.GONE
        card.layoutDirection = dirOf(title, text)
        openCard()
    }

    fun showMediaCard(art: Drawable?, m: IslandEvent.Media) {
        ensureVisible()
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
        controls.visibility = View.VISIBLE
        btnPlay.setImageResource(if (m.playing) R.drawable.ic_pause else R.drawable.ic_play)
        card.layoutDirection = dirOf(m.title, m.artist)

        media = m
        removeCallbacks(ticker)
        ticker.run()
        openCard()
    }

    fun hideAll() {
        anim?.cancel()
        stopMedia()
        sBars.playing = false
        cBars.playing = false
        pill.animate().alpha(0f).setDuration(150).withEndAction {
            if (pill.alpha == 0f) pill.visibility = View.GONE
        }.start()
    }

    // ================= internals =================

    private fun openCard() {
        val w = maxWidth()
        card.layoutParams = (card.layoutParams as LayoutParams).apply { width = w }
        card.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        val h = card.measuredHeight
        fade(split, false)
        fade(card, true)
        morph(w, h, 32f * density, expand = true)
    }

    private fun stopMedia() {
        media = null
        removeCallbacks(ticker)
    }

    private fun setIcon(d: Drawable?, sizeDp: Float, oval: Boolean) {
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

    private fun morph(w: Int, h: Int, radius: Float, expand: Boolean) {
        val lp = pill.layoutParams
        val w0 = lp.width
        val h0 = lp.height
        val r0 = bg.cornerRadius
        if (w0 == w && h0 == h && r0 == radius) return
        anim?.cancel()
        val growing = expand && (w > w0 || h > h0)
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (growing) 520 else 380
            interpolator = if (growing) SPRING else SETTLE
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                lp.width = max(1, (w0 + (w - w0) * f).toInt())
                lp.height = max(1, (h0 + (h - h0) * f).toInt())
                bg.cornerRadius = r0 + (radius - r0) * f.coerceIn(0f, 1f)
                pill.layoutParams = lp
            }
            start()
        }
    }

    private fun fade(v: View, show: Boolean) {
        if (show) {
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

    private fun text(size: Float, color: Int, bold: Boolean) = TextView(context).apply {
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

    private fun time(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    companion object {
        private val SPRING: TimeInterpolator = OvershootInterpolator(0.9f)
        private val SETTLE: TimeInterpolator = DecelerateInterpolator(1.6f)
    }
}
