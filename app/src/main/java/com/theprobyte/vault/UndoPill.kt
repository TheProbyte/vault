package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView

/** Bloom's bottom pill: "Moved to Trash    UNDO", or a short note like "Copied · clears in 60 s". */
@SuppressLint("ViewConstructor")
class UndoPill(ctx: Context) : TextView(ctx) {

    private val d = resources.displayMetrics.density
    private var onUndo: (() -> Unit)? = null
    private val hideLater = Runnable { dismiss() }
    /** It's coming up (the clipboard pill makes room). */
    var onAppear: (() -> Unit)? = null

    /** The keyboard or gesture bar at the bottom: sit above it. */
    var bottomInset = 0
        set(v) { field = v; reposition() }

    init {
        typeface = Fonts.bodyMedium
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(Retro.INK)
        gravity = Gravity.CENTER
        isSingleLine = true
        setPadding((22 * d).toInt(), (13 * d).toInt(), (22 * d).toInt(), (13 * d).toInt())
        background = Glass(40f * d, d, null, Glass.Depth.FLOAT)
        elevation = 10f * d
        visibility = GONE
        setOnClickListener {
            val cb = onUndo ?: return@setOnClickListener
            onUndo = null
            Buzz.buzz(this, Buzz.Kind.CONFIRM)
            cb()
            dismiss()
        }
    }

    fun show(message: String, action: String = "UNDO", color: Int = Retro.MUSTARD, forMs: Long = HIDE_MS, undo: () -> Unit) {
        onUndo = undo
        val s = SpannableStringBuilder(message).append("    ")
        val start = s.length
        s.append(action)
        s.setSpan(ForegroundColorSpan(color), start, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        appear(s, forMs)
    }

    /** A note with nothing to undo. */
    fun note(message: String, forMs: Long = 2200L) {
        onUndo = null
        appear(message, forMs)
    }

    private fun appear(s: CharSequence, forMs: Long) {
        onAppear?.invoke()
        text = s
        reposition()
        removeCallbacks(hideLater)
        animate().cancel()
        if (visibility != VISIBLE) {
            alpha = 0f
            translationY = 18f * d
            visibility = VISIBLE
        }
        // Up into place on a spring; a quick flash when it's already showing, so a second copy still feels like it happened.
        Motion.squeeze(this, 1f, from = 0.94f)
        slide(1f)
        postDelayed(hideLater, forMs)
    }

    private fun reposition() {
        (layoutParams as? FrameLayout.LayoutParams)?.let {
            val want = bottomInset + (24 * d).toInt()
            if (it.bottomMargin != want) { it.bottomMargin = want; layoutParams = it }
        }
    }

    val showing get() = visibility == VISIBLE && onUndo != null

    /** 1 is in place, 0 is gone (a little lower, faded). */
    private val shown = Motion.arrive(0f)
    private var slider: Motion.Runner? = null

    private fun slide(to: Float, done: () -> Unit = {}) {
        shown.snap(if (to > 0f) (1f - translationY / (18f * d)).coerceIn(0f, 1f) * alpha else alpha)
        shown.to(to)
        slider?.cancel()
        val s = if (to > 0f) shown else Motion.leave(shown.value).also { it.to(0f) }
        slider = Motion.run(this, s, { k ->
            alpha = k.coerceIn(0f, 1f)
            translationY = (1f - k) * (if (to > 0f) 18f else 14f) * d
        }, done)
    }

    fun dismiss() {
        removeCallbacks(hideLater)
        onUndo = null
        if (visibility != VISIBLE) return
        slide(0f) { visibility = GONE }
    }

    companion object {
        const val HIDE_MS = 5000L
    }
}

/**
 * A secret copied: "Password copied · Tap to clear" with a ring beside it that drains until the
 * clipboard is cleared, warming to red in its last seconds. After a moment it folds into the ring
 * alone, just above the dock on the right, so it never sits over the dock's buttons while it counts
 * down. Tap either to clear the clipboard now. [onCleared] says so.
 */
@SuppressLint("ViewConstructor")
class ClipPill(ctx: Context, private val onCleared: () -> Unit) : android.view.View(ctx) {
    private val d = resources.displayMetrics.density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)
    private val glass = Glass(40f * d, d, null, Glass.Depth.FLOAT)
    private val track = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE; strokeWidth = 2.4f * d
    }
    private val arc = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE; strokeWidth = 2.4f * d; strokeCap = android.graphics.Paint.Cap.ROUND
    }
    private val big = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = sp(15f) }
    private val small = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = sp(13f) }
    private val count = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.mono; textSize = sp(10f); textAlign = android.graphics.Paint.Align.CENTER
    }
    private val box = android.graphics.RectF()
    private val ring = android.graphics.RectF()
    private val clock = Motion.Clock()
    /** 0 gone (a little lower), 1 here. */
    private val shown = Motion.arrive(0f)
    /** 0 the whole pill, 1 folded into the ring above the dock. */
    private val fold = Motion.sheet(0f)
    private val press = Motion.press(1f)
    private var label = ""
    private var until = 0L
    private var total = 1L
    private var leaving = true
    private val foldLater = Runnable { makeRoom() }

    /** The keyboard or gesture bar at the bottom: sit above it. */
    var bottomInset = 0
        set(v) { field = v; invalidate() }

    init {
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /**
     * [what] was copied. [inPlace]: the place it was copied from already says so (a field, the dock's
     * button), so it starts folded, as just the ring.
     */
    fun copied(what: String, inPlace: Boolean) {
        val at = Clip.clearsAt
        val now = android.os.SystemClock.elapsedRealtime()
        if (at <= now) return
        until = at
        total = (at - now).coerceAtLeast(1L)
        label = "$what copied"
        val fresh = leaving || visibility != VISIBLE
        leaving = false
        removeCallbacks(foldLater)
        if (inPlace) { if (fresh) fold.snap(1f) else fold.to(1f) }
        else {
            if (fresh) fold.snap(0f) else fold.to(0f)
            postDelayed(foldLater, 3200)
        }
        if (fresh) shown.snap(0f)
        shown.to(1f)
        visibility = VISIBLE
        contentDescription = "$label. Clears in ${total / 1000} seconds. Tap to clear now."
        clock.rest()
        invalidate()
    }

    /** Something else wants the pill's spot (a note, an undo): fold into the ring now. */
    fun makeRoom() {
        removeCallbacks(foldLater)
        if (visibility != VISIBLE || leaving) return
        fold.to(1f)
        clock.rest()
        invalidate()
    }

    private fun leave() {
        if (leaving) return
        leaving = true
        removeCallbacks(foldLater)
        shown.to(0f)
        clock.rest()
        invalidate()
    }

    /** Where it is drawn: between the pill over the dock and the ring above it, as far as [k]. */
    private fun place(k: Float) {
        val pillH = 48 * d
        val pillW = (48 * d + big.measureText(label) + 10 * d + small.measureText(TAP) + 22 * d)
            .coerceAtMost(width - 32 * d)
        val pillB = height - bottomInset - 24 * d
        val chip = 42 * d
        val chipR = width - 52 * d
        val chipB = height - bottomInset - 104 * d
        val w = pillW + (chip - pillW) * k
        val h = pillH + (chip - pillH) * k
        val cx = width / 2f + (chipR - chip / 2f - width / 2f) * k
        val b = pillB + (chipB - pillB) * k
        box.set(cx - w / 2f, b - h, cx + w / 2f, b)
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val dt = clock.dt()
        val nowMs = clock.nowMs
        var moving = shown.step(dt, nowMs)
        moving = fold.step(dt, nowMs) || moving
        moving = press.step(dt, nowMs) || moving
        val t = android.os.SystemClock.elapsedRealtime()
        if (!leaving) {
            // Copied again from somewhere that didn't say, cleared by locking or the screen going off, or its time is up.
            val at = Clip.clearsAt
            if (at > t && at != until) { until = at; total = (at - t).coerceAtLeast(1L) }
            if (at == 0L || t >= until) { leave(); moving = true }
        }
        val a = shown.value.coerceIn(0f, 1f)
        if (leaving && !moving && a <= 0.01f) { visibility = GONE; clock.rest(); return }
        val k = fold.value.coerceIn(0f, 1f)
        place(k)
        c.save()
        c.translate(0f, (1f - a) * 16 * d)
        val s = (0.94f + 0.06f * a) * press.value
        c.scale(s, s, box.centerX(), box.centerY())
        val layered = a < 0.99f
        if (layered) c.saveLayerAlpha(box.left - 8 * d, box.top - 8 * d, box.right + 8 * d, box.bottom + 8 * d, (a * 255).toInt())
        glass.setBounds(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt())
        glass.draw(c)
        // The ring: at the pill's start, then the whole of the folded chip.
        val left = ((until - t).coerceAtLeast(0L)).toFloat() / total
        val rr = 10.5f * d + 3.5f * d * k
        val rcx = box.left + 24 * d + (box.width() / 2f - 24 * d) * k
        val rcy = box.centerY()
        ring.set(rcx - rr, rcy - rr, rcx + rr, rcy + rr)
        val warm = ((5000f - (until - t)) / 5000f).coerceIn(0f, 1f)
        val col = Retro.blend(Retro.MUSTARD, Retro.BRICK, warm)
        track.color = Retro.withAlpha(Retro.INK, 0.14f)
        c.drawOval(ring, track)
        arc.color = col
        c.drawArc(ring, -90f, -360f * left, false, arc)
        count.color = Retro.withAlpha(Retro.INK, 0.85f)
        val secs = ((until - t + 999) / 1000).coerceAtLeast(0L)
        c.drawText(secs.toString(), rcx, rcy - (count.descent() + count.ascent()) / 2f, count)
        // The words fade as it folds.
        val wa = (1f - k * 2.2f).coerceIn(0f, 1f)
        if (wa > 0f) {
            c.save()
            c.clipRect(box)
            val baseline = box.centerY() - (big.descent() + big.ascent()) / 2f
            val x = box.left + 48 * d
            big.color = Retro.withAlpha(Retro.INK, wa)
            c.drawText(label, x, baseline, big)
            small.color = Retro.withAlpha(Retro.DIM, wa)
            c.drawText(TAP, x + big.measureText(label) + 10 * d, baseline, small)
            c.restore()
        }
        if (layered) c.restore()
        c.restore()
        // A ring this slow only needs a new frame now and then.
        if (moving) postInvalidateOnAnimation() else { clock.rest(); postInvalidateDelayed(if (until - t < 1500) 33L else 90L) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        // Only the pill (or ring) itself takes a touch; everything else goes through to the screen.
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                if (leaving || !box.contains(e.x, e.y)) return false
                press.to(0.94f); clock.rest(); invalidate()
            }
            android.view.MotionEvent.ACTION_UP -> {
                press.to(1f)
                if (box.contains(e.x, e.y)) clear()
                invalidate()
            }
            android.view.MotionEvent.ACTION_CANCEL -> { press.to(1f); invalidate() }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); clear(); return true }

    private fun clear() {
        if (leaving) return
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        Clip.wipe(context)
        leave()
        onCleared()
    }

    private companion object { const val TAP = "Tap to clear" }
}
