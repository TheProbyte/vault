package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/** Small builders for Vault's views, so every screen reads like a list of what's on it. */
object Ui {
    const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    fun dp(ctx: Context, v: Float) = (v * ctx.resources.displayMetrics.density).roundToInt()
    fun View.dp(v: Float) = Ui.dp(context, v)

    fun text(ctx: Context, s: CharSequence, sp: Float = 15f, face: android.graphics.Typeface = Fonts.body, color: Int = Retro.INK) =
        TextView(ctx).apply {
            text = s
            typeface = face
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            setLineSpacing(0f, 1.15f)
        }

    fun title(ctx: Context, s: CharSequence, sp: Float = 30f) = text(ctx, s, sp, Fonts.display).apply {
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    /** A small spaced-out caption in capitals, like Bloom's section labels. */
    fun label(ctx: Context, s: String) = text(ctx, s.uppercase(), 11f, Fonts.bodyMedium, Retro.DIM).apply {
        letterSpacing = 0.16f
    }

    fun vbox(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    fun hbox(ctx: Context) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun lp(w: Int = MATCH, h: Int = WRAP, top: Int = 0, bottom: Int = 0, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = top; bottomMargin = bottom }

    /** Taps press to about 0.92× and bounce back, as everywhere in Bloom. */
    @SuppressLint("ClickableViewAccessibility")
    fun pressable(v: View, scale: Float = 0.93f) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(scale).scaleY(scale).setDuration(90).setStartDelay(0).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(260).setStartDelay(0).setInterpolator(OvershootInterpolator(3f)).start()
            }
            false
        }
    }

    /**
     * A pill button of the search bar's glass. [filled] is a main action: its edge and words take the
     * accent (mustard, or the wallpaper's strongest colour), with only a breath of it in the glass.
     * With a [glyph], the line drawing takes the accent and the words stay plain.
     */
    fun button(ctx: Context, s: String, filled: Boolean = false, accent: Int = Retro.MUSTARD, glyph: Glyphs.G? = null,
               onClick: (View) -> Unit): LensButton {
        val t = LensButton(ctx)
        t.text = s
        t.typeface = Fonts.bodyMedium
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        t.setTextColor(if (filled && glyph == null) Lens.on(accent) else Retro.INK)
        t.gravity = Gravity.CENTER
        t.isSingleLine = true
        t.glyphColor = if (filled) Lens.on(accent) else Retro.INK
        t.glyph = glyph
        t.background = Lens(ctx.resources.displayMetrics.density, if (filled) accent else null).apply { tint = 0.32f }
        pressable(t)
        t.setOnClickListener {
            Buzz.buzz(it, Buzz.Kind.TICK)
            onClick(it)
        }
        return t
    }

    /** A plain word that acts as a button ("Edit", "Cancel"). */
    fun link(ctx: Context, s: String, color: Int = Retro.INK, onClick: (View) -> Unit): TextView {
        val t = text(ctx, s, 15f, Fonts.bodyMedium, color)
        t.setPadding(dp(ctx, 12f), dp(ctx, 10f), dp(ctx, 12f), dp(ctx, 10f))
        pressable(t)
        t.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onClick(it) }
        return t
    }

    /**
     * A real EditText (so the keyboard works) with no background, laid in a glass pill by [pill].
     * Gboard is told never to learn what's typed, and nothing typed in Vault is offered to autofill.
     */
    fun input(ctx: Context, hint: String, secret: Boolean = false, mono: Boolean = false, multiline: Boolean = false): EditText {
        val e = EditText(ctx)
        e.background = null
        e.hint = hint
        e.setHintTextColor(Retro.FAINT)
        e.setTextColor(Retro.INK)
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (mono) 15.5f else 16.5f)
        e.setPadding(0, dp(ctx, 4f), 0, dp(ctx, 4f))
        e.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            (if (multiline) 0 else EditorInfo.IME_ACTION_NEXT)
        // Single line first: set after a password type, it swaps the dots for plain text.
        if (!multiline) e.isSingleLine = true
        e.inputType = when {
            secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        // After the input type: setting a password type swaps in a monospace font of its own.
        e.typeface = if (mono) Fonts.mono else Fonts.body
        e.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        e.highlightColor = Retro.withAlpha(Retro.MUSTARD, 0.4f)
        return e
    }

    /** Shows or hides what's typed in a secret field, keeping the cursor where it was. */
    fun reveal(e: EditText, show: Boolean) {
        val sel = e.selectionEnd
        e.inputType = InputType.TYPE_CLASS_TEXT or
            if (show) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
        e.typeface = Fonts.mono
        if (sel >= 0) e.setSelection(sel.coerceAtMost(e.text.length))
    }

    /** A glass pill holding a caption, then [content], then optional small buttons on the right. */
    fun pill(ctx: Context, caption: String?, content: View, vararg trailing: View): LinearLayout {
        detach(content)
        val row = hbox(ctx)
        // Sunk into the surface: it's somewhere to type (or a value to read and copy).
        row.background = Glass(dp(ctx, 22f).toFloat(), ctx.resources.displayMetrics.density, null, Glass.Depth.WELL)
        row.setPadding(dp(ctx, 18f), dp(ctx, 10f), dp(ctx, 8f), dp(ctx, 10f))
        val col = vbox(ctx)
        if (caption != null) col.addView(label(ctx, caption))
        col.addView(content, lp())
        row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
        for (t in trailing) row.addView(t)
        return row
    }

    /** A captioned row for Settings: a title, a quieter line under it, and an optional control on the right. */
    fun row(ctx: Context, title: String, sub: String? = null, right: View? = null, onClick: ((View) -> Unit)? = null): LinearLayout {
        val r = hbox(ctx)
        r.setPadding(0, dp(ctx, 12f), 0, dp(ctx, 12f))
        val col = vbox(ctx)
        col.addView(text(ctx, title, 16f))
        if (sub != null) col.addView(text(ctx, sub, 13f, Fonts.body, Retro.DIM), lp(top = dp(ctx, 2f)))
        r.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (right != null) { detach(right); r.addView(right) }
        if (onClick != null) {
            r.isClickable = true
            r.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onClick(it) }
        }
        return r
    }

    /** A pill-shaped choice: plain glass when it's not chosen, glass tinted mustard when [on]. */
    fun paintPill(t: TextView, on: Boolean, accent: Int = Retro.MUSTARD) {
        val d = t.resources.displayMetrics.density
        t.typeface = if (on) Fonts.bodyMedium else Fonts.body
        t.setTextColor(if (on) Lens.on(accent) else Retro.withAlpha(Retro.INK, 0.86f))
        val lens = t.background as? Lens ?: Lens(d).also { t.background = it }
        lens.accent = if (on) accent else null
    }

    /** Redraws [v] and everything in it (after a change to how things look, like icon colours). */
    fun redrawAll(v: View) {
        v.invalidate()
        if (v is ViewGroup) for (i in 0 until v.childCount) redrawAll(v.getChildAt(i))
    }

    /** Takes a view out of wherever it was, so a rebuilt form can reuse it. */
    fun detach(v: View) { (v.parent as? ViewGroup)?.removeView(v) }

    /** A row of pills, one chosen; scrolls sideways when it doesn't fit. */
    fun pills(ctx: Context, options: List<String>, current: Int, faces: ((Int) -> android.graphics.Typeface)? = null,
              onPick: (Int) -> Unit): HorizontalScrollView {
        val hs = HorizontalScrollView(ctx)
        hs.isHorizontalScrollBarEnabled = false
        hs.overScrollMode = View.OVER_SCROLL_NEVER
        // Choices that run past the edge fade out there, so it reads as "more this way".
        hs.isHorizontalFadingEdgeEnabled = true
        hs.setFadingEdgeLength(dp(ctx, 28f))
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        var cur = current
        // With [faces], each choice is written in its own typeface (Settings › Look › Font).
        fun paint() {
            for (i in 0 until row.childCount) {
                val t = row.getChildAt(i) as TextView
                paintPill(t, i == cur)
                if (faces != null) t.typeface = faces(i)
            }
        }
        options.forEachIndexed { i, o ->
            val t = TextView(ctx)
            t.text = o
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            t.setPadding(dp(ctx, 14f), dp(ctx, 7f), dp(ctx, 14f), dp(ctx, 7f))
            pressable(t)
            t.setOnClickListener {
                if (cur == i) return@setOnClickListener
                Buzz.buzz(it, Buzz.Kind.SOFT)
                cur = i
                paint()
                onPick(i)
            }
            row.addView(t, LinearLayout.LayoutParams(WRAP, WRAP).apply { rightMargin = dp(ctx, 8f) })
        }
        paint()
        hs.addView(row)
        return hs
    }

    /** Captioned pills. */
    fun pillsRow(ctx: Context, name: String, options: List<String>, current: Int, faces: ((Int) -> android.graphics.Typeface)? = null,
                 onPick: (Int) -> Unit): View {
        val box = vbox(ctx)
        box.setPadding(0, dp(ctx, 12f), 0, dp(ctx, 4f))
        box.addView(label(ctx, name))
        box.addView(pills(ctx, options, current, faces, onPick), lp(top = dp(ctx, 8f)))
        return box
    }

    /** Captioned slider with its value on the right. */
    fun sliderRow(ctx: Context, name: String, min: Int, max: Int, current: Int, format: (Int) -> String, onChange: (Int, Boolean) -> Unit): View {
        val box = vbox(ctx)
        box.setPadding(0, dp(ctx, 12f), 0, 0)
        val head = hbox(ctx)
        head.addView(label(ctx, name), LinearLayout.LayoutParams(0, WRAP, 1f))
        val value = text(ctx, format(current), 13f, Fonts.bodyMedium)
        head.addView(value)
        box.addView(head)
        box.addView(GlassSlider(ctx, min, max, current) { v, final ->
            value.text = format(v)
            onChange(v, final)
        }, lp(h = dp(ctx, 36f)))
        return box
    }

    /** A scrolling column with room at the bottom. */
    fun scroller(ctx: Context, content: View): ScrollView = ScrollView(ctx).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        isFillViewport = true
        addView(content, FrameLayout.LayoutParams(MATCH, WRAP))
    }

    /** The left-right shake for "that's not it", with one buzz. */
    fun shake(v: View) {
        Buzz.buzz(v, Buzz.Kind.REJECT)
        val d = v.resources.displayMetrics.density
        v.animate().cancel()
        val a = android.animation.ObjectAnimator.ofFloat(v, View.TRANSLATION_X, 0f, -14 * d, 12 * d, -9 * d, 6 * d, -3 * d, 0f)
        a.duration = 420
        a.start()
    }
}

/** On/off, drawn: a small track and a knob that springs across. Mustard when on. */
@SuppressLint("ViewConstructor")
class Toggle(ctx: Context, on: Boolean, private val onChange: (Boolean) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val spring = Spring(if (on) 1f else 0f)
    private var last = 0L
    var on = on
        private set

    init {
        isClickable = true
        setOnClickListener { set(!this.on, true) }
    }

    fun set(v: Boolean, fromUser: Boolean = false) {
        if (v == on) return
        on = v
        spring.to(if (v) 1f else 0f)
        last = 0L
        if (fromUser) {
            Buzz.buzz(this, Buzz.Kind.SOFT)
            onChange(v)
        }
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((52 * d).toInt(), (32 * d).toInt())

    override fun onDraw(c: Canvas) {
        val now = System.nanoTime()
        val dt = if (last == 0L) 1f / 60f else ((now - last) / 1e9f).coerceAtMost(0.05f)
        last = now
        val moving = spring.step(dt, now / 1_000_000)
        val f = spring.value.coerceIn(-0.1f, 1.1f)
        val h = 26 * d
        r.set(3 * d, (height - h) / 2f, width - 3 * d, (height + h) / 2f)
        p.style = Paint.Style.FILL
        p.color = Retro.blend(Retro.withAlpha(Retro.INK, 0.14f), Retro.MUSTARD, f.coerceIn(0f, 1f))
        c.drawRoundRect(r, h / 2, h / 2, p)
        val kr = h / 2 - 3 * d
        val x = r.left + h / 2 + (r.width() - h) * f
        p.color = if (f > 0.5f) Retro.BG else Retro.INK
        c.drawCircle(x, r.centerY(), kr, p)
        if (moving) postInvalidateOnAnimation() else last = 0L
    }
}

/** A plain slider: cream knob on a thin track, mustard fill. Ticks lightly every tenth of the way. */
@SuppressLint("ViewConstructor")
class GlassSlider(
    ctx: Context,
    private val min: Int,
    private val max: Int,
    start: Int,
    private val onChange: (Int, Boolean) -> Unit,
) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var v = start.coerceIn(min, max)
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeWidth = 4f * d }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
    private var lastTick = v
    private var pressed = 0f
    private val pad get() = 12f * d
    private fun frac() = (v - min) / (max - min).toFloat()

    fun set(value: Int) {
        v = value.coerceIn(min, max)
        lastTick = v
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val cy = height / 2f
        val x0 = pad
        val x1 = width - pad
        val xv = x0 + (x1 - x0) * frac()
        track.color = Retro.withAlpha(Retro.INK, 0.18f)
        c.drawLine(x0, cy, x1, cy, track)
        track.color = Retro.MUSTARD
        c.drawLine(x0, cy, xv, cy, track)
        knob.color = Retro.INK
        c.drawCircle(xv, cy, (10f + 2f * pressed) * d, knob)
    }

    private fun press(on: Boolean) {
        val a = android.animation.ValueAnimator.ofFloat(pressed, if (on) 1f else 0f)
        a.duration = 160L
        a.addUpdateListener { pressed = it.animatedValue as Float; invalidate() }
        a.start()
    }

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    private fun inScroller(): Boolean {
        var p = parent
        while (p is View) {
            if (p is ScrollView && (p.canScrollVertically(1) || p.canScrollVertically(-1))) return true
            p = p.parent
        }
        return false
    }

    private fun startDrag(x: Float) {
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        press(true)
        move(x, false)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                dragging = false
                // In a scrolling list it waits to see which way you're going; otherwise it's yours at once.
                if (!inScroller()) startDrag(e.x)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) {
                    val dx = abs(e.x - downX)
                    val dy = abs(e.y - downY)
                    if (dx > slop && dx > dy) startDrag(e.x) else return true
                }
                move(e.x, false)
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) startDrag(e.x)
                move(e.x, true)
                press(false)
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) { move(e.x, true); press(false) }
                dragging = false
            }
        }
        return true
    }

    private fun move(x: Float, final: Boolean) {
        val f = ((x - pad) / (width - 2 * pad)).coerceIn(0f, 1f)
        val nv = (min + f * (max - min)).roundToInt()
        if (nv != v || final) {
            v = nv
            val step = maxOf(1, (max - min) / 10)
            if (nv / step != lastTick / step) { Buzz.buzz(this, Buzz.Kind.SOFT); lastTick = nv }
            invalidate()
            onChange(v, final)
        }
    }
}

/** A thin ring: fills to [progress] (0..1), or spins when [spinning], in [color]. */
class RingView(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val r = RectF()
    var stroke = 3f
    var color = Retro.MUSTARD
    var track = Retro.withAlpha(Retro.INK, 0.12f)
    var progress = 0f
        set(v) { field = v; invalidate() }
    var spinning = false
        set(v) { field = v; invalidate() }

    override fun onDraw(c: Canvas) {
        val s = stroke * d
        r.set(s, s, width - s, height - s)
        p.strokeWidth = s
        p.color = track
        c.drawOval(r, p)
        p.color = color
        if (spinning) {
            val t = (System.nanoTime() / 1_000_000L % 1100L) / 1100f
            c.drawArc(r, t * 360f - 90f, 100f, false, p)
            postInvalidateOnAnimation()
        } else {
            c.drawArc(r, -90f, 360f * progress.coerceIn(0f, 1f), false, p)
        }
    }
}

/** A glass button, with a line drawing before its words when it has a [glyph] (Copy password's two sheets). */
class LensButton(ctx: Context) : TextView(ctx) {
    private val d = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    var glyph: Glyphs.G? = null
        set(v) { field = v; pad(); invalidate() }
    var glyphColor = Retro.INK
        set(v) { field = v; invalidate() }

    init { pad() }

    private fun pad() {
        val g = if (glyph != null) 26 * d else 0f
        setPadding((20 * d + g).toInt(), (12 * d).toInt(), (20 * d).toInt(), (12 * d).toInt())
    }

    override fun onDraw(c: Canvas) {
        glyph?.let { g ->
            val tw = paint.measureText(text, 0, text.length)
            // A single line scrolls its canvas sideways to centre the words: follow it.
            val left = scrollX + paddingLeft + (width - paddingLeft - paddingRight - tw) / 2f
            ink.color = glyphColor
            ink.strokeWidth = 1.9f * d
            Glyphs.draw(c, g, left - 15 * d, scrollY + height / 2f, 18 * d, ink)
        }
        super.onDraw(c)
    }
}
