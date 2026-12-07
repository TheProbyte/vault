package com.theprobyte.vault

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * A secret shown big, to type it on something else (a TV, a console, another computer). It opens when
 * you tap a secret on the item page twice: its characters fly out of the field into groups of 4, in
 * Space Mono, letters in cream, numbers in mustard and symbols in burnt orange (always Bloom's own, even
 * with the wallpaper's colours, so they always mean the same thing), so 0 and O or 1 and l can't be
 * mixed up. Under each group is where it starts. "4 at a time" lights one group after another, or tap
 * a group, so you keep your place. The screen stays on while it's open; back sends the characters home.
 */
@SuppressLint("ViewConstructor")
class BigTypeScreen(host: MainActivity, name: String, caption: String, value: String,
                    private val from: BigType.From?) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val big = BigType(context, name, caption, value)
    private val dock = Ui.hbox(context)
    private val main: LensButton
    private val open = Motion.sheet(0f)
    private var openRun: Motion.Runner? = null
    private var begun = false
    private var pullRun: Motion.Runner? = null
    private val pull = Motion.settle(0f)

    override val glass: Boolean get() = true

    init {
        // Nothing of its own behind it: the item page shows through, frosted, under a dark veil.
        background = null
        isClickable = true
        keepScreenOn = true
        addView(big, LayoutParams(Ui.MATCH, Ui.MATCH))
        dock.setPadding((14 * d).toInt(), 0, (14 * d).toInt(), (12 * d).toInt())
        dock.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        main = Ui.button(context, big.stepLabel(), filled = true) { step() }
        main.minHeight = (52 * d).toInt()
        dock.addView(main, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        addView(dock, LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.BOTTOM))
        dock.alpha = 0f
        big.onTap = { g -> big.focus(if (big.at == g) -1 else g); Buzz.buzz(big, Buzz.Kind.TICK); relabel() }
        big.onLaidOut = { if (!begun) begin() }
        big.dockHeight = { dock.measuredHeight }
    }

    private fun relabel() = main.swap(big.stepLabel(), null)

    /** The main button: the next group (from all of it, the first), and after the last, all of it again. */
    private fun step() {
        if (big.groups <= 1) { host.pop(); return }
        big.focus(if (big.at >= big.groups - 1) -1 else big.at + 1)
        relabel()
    }

    override fun onShown() {
        if (begun || !big.isLaidOut) return
        begin()
    }

    /** Laid out: the characters leave the field, the page behind frosts over, the dock comes up. */
    private fun begin() {
        begun = true
        val at = IntArray(2)
        getLocationInWindow(at)
        big.fly(from, at[0].toFloat(), at[1].toFloat())
        drive(1f, Motion.sheet(open.value))
    }

    private fun drive(to: Float, s: Spring, done: () -> Unit = {}) {
        openRun?.cancel()
        s.snap(open.value)
        s.to(to)
        openRun = Motion.run(this, s, { k ->
            open.snap(k)
            big.veil = k.coerceIn(0f, 1f)
            under?.let { Motion.frost(it, k) }
            dock.alpha = ((k - 0.3f) / 0.7f).coerceIn(0f, 1f)
            dock.translationY = 24 * d * (1f - k)
        }, done)
    }

    override fun leave(done: () -> Unit) {
        pullRun?.cancel()
        var flown = false
        var faded = false
        val both = { if (flown && faded) done() }
        big.home { flown = true; both() }
        drive(0f, Motion.settle()) { faded = true; both() }
    }

    override fun backPull(p: Float, fromLeft: Boolean) {
        pullRun?.cancel()
        pull.snap(p)
        lean(p)
    }

    override fun backSettle() {
        pull.to(0f)
        pullRun?.cancel()
        pullRun = Motion.run(this, pull, { k -> lean(k) })
    }

    /** A back gesture pulling: the groups shrink back a little, as the item page starts to clear. */
    private fun lean(p: Float) {
        big.pivotX = big.width / 2f
        big.pivotY = big.height / 2f
        big.scaleX = 1f - 0.08f * p
        big.scaleY = 1f - 0.08f * p
        under?.let { Motion.frost(it, 1f - 0.35f * p) }
    }

    /** For the screenshots: group [g] lit. */
    fun demoStep(g: Int) { big.focus(g); relabel() }
}

/** The characters, their groups and the words around them, drawn. */
@SuppressLint("ViewConstructor")
class BigType(ctx: android.content.Context, private val name: String, caption: String, private val value: String) : View(ctx), Bleed {
    /** Where a secret's characters sat in its field (window pixels): each one's left edge, the baseline and the size. */
    class From(val xs: FloatArray, val base: Float, val size: Float)

    private val d = resources.displayMetrics.density
    private val n = value.length
    val groups = (n + 3) / 4
    /** The lit group, or -1 for all of them. */
    var at = -1
        private set
    var onTap: (Int) -> Unit = {}
    var onLaidOut: () -> Unit = {}
    var dockHeight: () -> Int = { 0 }
    /** How dark the veil over the item page is (0 to 1); the words at the top come with it. */
    var veil = 0f
        set(v) { if (v != field) { field = v; invalidate() } }

    private val caption = caption.uppercase()
    private val letters = Retro.INK
    private val numbers = Retro.RETRO_RING[1]
    private val symbols = Retro.RETRO_RING[0]

    private val glyph = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.mono }
    private val place = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.mono; textSize = 11f * d; color = Retro.DIM }
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.display; textSize = 28f * d; color = Retro.INK }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 11f * d; color = Retro.DIM; letterSpacing = 0.12f }
    private val legend = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 13f * d }
    private val hint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 13.5f * d; color = Retro.DIM; textAlign = Paint.Align.CENTER }
    private val veilPaint = Paint()
    private val well = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d }
    private val gap = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val gapPath = Path()
    private val one = CharArray(1)
    private val r = RectF()

    /** Space Mono's shape, per pixel of size: a character's width, and how far ink goes above and below the baseline. */
    private val cellK: Float
    private val inkTop: Float
    private val inkBottom: Float

    init {
        glyph.textSize = 100f
        cellK = glyph.measureText("M") / 100f
        val b = Rect()
        glyph.getTextBounds("Hgjy0|", 0, 6, b)
        inkTop = b.top / 100f
        inkBottom = b.bottom / 100f
    }

    // Where everything sits once laid out.
    private var size = 0f
    private var cw = 0f
    private val toX = FloatArray(n)
    private val toBase = FloatArray(n)
    private val fromX = FloatArray(n)
    private val fromBase = FloatArray(n)
    private val fromSize = FloatArray(n)
    private val wells = Array(groups) { RectF() }
    private var nameLine: CharSequence = ""
    private var titleBase = 0f
    private var captionBase = 0f
    private var legendBase = 0f
    private var hintBase = 0f
    private val kinds = ArrayList<Pair<String, Int>>()

    // What moves: each character on its way out (1) or home (0), each group's light, the well behind the lit one.
    private val flights = Array(n) { Motion.sheet(0f) }
    private val lights = Array(groups) { Motion.text(1f) }
    private val wellL = Motion.sheet(0f)
    private val wellT = Motion.sheet(0f)
    private val wellR = Motion.sheet(0f)
    private val wellB = Motion.sheet(0f)
    private val wellA = Motion.text(0f)
    private val hintK = Motion.text(1f)
    private var hintNow = ""
    private var hintWas = ""
    private val clock = Motion.Clock()
    private var homeDone: (() -> Unit)? = null

    init {
        val hasL = value.any { it.isLetter() }
        val hasN = value.any { it.isDigit() }
        val hasS = value.any { !it.isLetterOrDigit() && it != ' ' }
        val count = listOf(hasL, hasN, hasS).count { it }
        // The key to the colours, only when there's more than one kind to tell apart.
        if (count > 1) {
            if (hasL) kinds.add("letters" to letters)
            if (hasN) kinds.add("numbers" to numbers)
            if (hasS) kinds.add("symbols" to symbols)
        }
        if (value.contains(' ')) kinds.add("spaces ␣" to Retro.DIM)
        hintNow = say()
    }

    private fun colorOf(ch: Char) = when {
        ch.isDigit() -> numbers
        ch.isLetter() -> letters
        else -> symbols
    }

    /** What the line above the dock says: how long it is, or where the lit group sits in it. */
    private fun say(): String =
        if (at < 0) (if (n == 1) "1 character" else "$n characters") + (if (groups > 1) ", in groups of 4" else "")
        else "Characters ${at * 4 + 1} to ${minOf(n, at * 4 + 4)} of $n"

    /** What the dock's main button says now. */
    fun stepLabel(): String = when {
        groups <= 1 -> "Done"
        at < 0 -> "4 at a time"
        at >= groups - 1 -> "Show all"
        else -> "Next " + minOf(4, n - (at + 1) * 4)
    }

    /** Lights group [g] (the rest go dim), or all of them with -1. */
    fun focus(g: Int) {
        at = g.coerceIn(-1, groups - 1)
        for (i in 0 until groups) lights[i].to(if (at < 0 || i == at) 1f else 0.26f)
        if (at >= 0) {
            val w = wells[at]
            // From nothing, the well appears where the group is; after that it slides from group to group.
            if (wellA.value < 0.05f) { wellL.snap(w.left); wellT.snap(w.top); wellR.snap(w.right); wellB.snap(w.bottom) }
            wellL.to(w.left); wellT.to(w.top); wellR.to(w.right); wellB.to(w.bottom)
            wellA.to(1f)
        } else wellA.to(0f)
        val now = say()
        if (now != hintNow) { hintWas = hintNow; hintNow = now; hintK.snap(0f); hintK.to(1f) }
        clock.rest()
        invalidate()
    }

    /**
     * Out of the field: each character leaves where it sat ([from], window pixels; this view's own
     * corner at [ox], [oy]) a beat after the one before, and grows into its place. With nowhere to come
     * from, they rise in.
     */
    fun fly(from: From?, ox: Float, oy: Float) {
        for (i in 0 until n) {
            if (from != null && i < from.xs.size) {
                fromX[i] = from.xs[i] - ox
                fromBase[i] = from.base - oy
                fromSize[i] = from.size
            } else {
                fromX[i] = toX[i]
                fromBase[i] = toBase[i] + 28 * d
                fromSize[i] = size * 0.9f
            }
        }
        val now = clock.nowMs
        val step = minOf(22L, 320L / n.coerceAtLeast(1))
        for (i in 0 until n) { flights[i].snap(0f); flights[i].to(1f, i * step, now) }
        clock.rest()
        invalidate()
    }

    /** Back into the field, quickly, the last ones first; then [done]. */
    fun home(done: () -> Unit) {
        homeDone = done
        val now = clock.nowMs
        val step = minOf(8L, 120L / n.coerceAtLeast(1))
        for (i in 0 until n) {
            val s = flights[i]
            val v = s.value
            flights[i] = Motion.settle(v).also { it.to(0f, (n - 1 - i) * step, now) }
        }
        wellA.to(0f)
        clock.rest()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        lay(w, h)
        if (at >= 0) {
            val r = wells[at]
            wellL.snap(r.left); wellT.snap(r.top); wellR.snap(r.right); wellB.snap(r.bottom)
        }
        post { onLaidOut() }
    }

    /** Works out the biggest size the groups fit at, and how many go on a line. */
    private fun lay(w: Int, h: Int) {
        val side = 24 * d
        val top = ((parent as? View)?.paddingTop ?: 0) + 22 * d
        captionBase = top + 12 * d
        titleBase = captionBase + 36 * d
        nameLine = TextUtils.ellipsize(name, title, w - 2 * side, TextUtils.TruncateAt.END)
        legendBase = titleBase + 28 * d
        val gridTop = (if (kinds.isEmpty()) titleBase else legendBase) + 34 * d
        val dockH = dockHeight()
        hintBase = h - dockH - 22 * d
        val gridBottom = hintBase - 40 * d
        val availW = w - 2 * side
        val availH = (gridBottom - gridTop).coerceAtLeast(80 * d)
        val gapK = 0.7f
        val numberRoom = 20 * d
        val rowGap = 18 * d
        val inkK = inkBottom - inkTop + 0.14f
        var best = 0f
        var bestPer = 1
        for (per in 1..groups.coerceAtLeast(1)) {
            val rows = (groups + per - 1) / per
            val cells = minOf(per * 4, n).toFloat() + (per - 1) * gapK
            val byW = availW / (cells * cellK)
            val byH = (availH - rows * numberRoom - (rows - 1) * rowGap) / (rows * inkK)
            val s = minOf(96 * d, byW, byH)
            if (s > best + 0.5f) { best = s; bestPer = per }
        }
        size = best.coerceAtLeast(14 * d)
        cw = size * cellK
        val per = bestPer
        val rows = (groups + per - 1) / per
        val rowW = minOf(per * 4, n) * cw + (per - 1) * gapK * cw
        val rowH = inkK * size + numberRoom
        val blockH = rows * rowH + (rows - 1) * rowGap
        val left = (w - rowW) / 2f
        val y0 = gridTop + ((gridBottom - gridTop) - blockH).coerceAtLeast(0f) / 2f
        for (g in 0 until groups) {
            val row = g / per
            val colm = g % per
            val gx = left + colm * (4 + gapK) * cw
            val base = y0 + row * (rowH + rowGap) - inkTop * size
            val len = minOf(4, n - g * 4)
            for (j in 0 until len) {
                val i = g * 4 + j
                toX[i] = gx + j * cw
                toBase[i] = base
            }
            val pad = 0.22f * cw
            wells[g].set(gx - pad, base + inkTop * size - 0.16f * size, gx + len * cw + pad, base + inkBottom * size + 0.14f * size + numberRoom - 2 * d)
        }
    }

    private fun numberBase(g: Int) = toBase[g * 4] + inkBottom * size + 0.14f * size + 12 * d

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP && groups > 1) {
            for (g in 0 until groups) {
                r.set(wells[g]); r.inset(-8 * d, -8 * d)
                if (r.contains(e.x, e.y)) { onTap(g); break }
            }
        }
        // Everything under it is the item page's; none of it is reached through here.
        return true
    }

    private fun mix(a: Float, b: Float, k: Float) = a + (b - a) * k

    override fun onDraw(c: Canvas) {
        val dt = clock.dt()
        val now = clock.nowMs
        var moving = false
        for (s in flights) if (s.step(dt, now)) moving = true
        for (s in lights) if (s.step(dt, now)) moving = true
        for (s in arrayOf(wellL, wellT, wellR, wellB, wellA, hintK)) if (s.step(dt, now)) moving = true

        // The veil over the item page (frosted under it).
        veilPaint.color = Retro.withAlpha(Retro.BG, 0.86f * veil)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), veilPaint)
        val words = ((veil - 0.25f) / 0.75f).coerceIn(0f, 1f)

        // The top is for reading: what it is, and whose.
        if (words > 0f) {
            small.alpha = (255 * words).toInt()
            c.drawText(caption, 24 * d, captionBase, small)
            title.alpha = (255 * words).toInt()
            c.drawText(nameLine, 0, nameLine.length, 24 * d, titleBase, title)
            var x = 24 * d
            for ((word, col) in kinds) {
                legend.color = Retro.withAlpha(col, words)
                c.drawText(word, x, legendBase, legend)
                x += legend.measureText(word) + 16 * d
            }
        }

        // The lit group's well, sliding between groups.
        val wa = wellA.value.coerceIn(0f, 1f) * words
        if (wa > 0.01f) {
            r.set(wellL.value, wellT.value, wellR.value, wellB.value)
            val rad = minOf(18 * d, size * 0.22f)
            well.color = Retro.withAlpha(Color.BLACK, 0.34f * wa)
            c.drawRoundRect(r, rad, rad, well)
            rim.color = Retro.withAlpha(Retro.INK, 0.09f * wa)
            c.drawRoundRect(r, rad, rad, rim)
        }

        // Where each group starts, under it.
        for (g in 0 until groups) {
            val k = flights[g * 4].value.coerceIn(0f, 1f)
            if (k <= 0f) continue
            place.alpha = (255 * k * k * lights[g].value.coerceIn(0f, 1f) * 0.9f).toInt()
            c.drawText((g * 4 + 1).toString(), toX[g * 4], numberBase(g), place)
        }

        // The characters, each on its way between the field and its place.
        for (i in 0 until n) {
            val k = flights[i].value
            if (k <= 0.001f) continue
            val a = (k * 2.5f).coerceIn(0f, 1f) * lights[i / 4].value.coerceIn(0f, 1f)
            val x = mix(fromX[i], toX[i], k)
            val base = mix(fromBase[i], toBase[i], k)
            val s = mix(fromSize[i], size, k).coerceAtLeast(1f)
            val ch = value[i]
            if (ch == ' ') {
                // A space can't be seen, so it's marked: a little open box on the line.
                val cell = s * cellK
                gap.color = Retro.withAlpha(Retro.DIM, a)
                gap.strokeWidth = maxOf(1.5f * d, s * 0.035f)
                gapPath.rewind()
                gapPath.moveTo(x + 0.2f * cell, base - 0.14f * s)
                gapPath.lineTo(x + 0.2f * cell, base)
                gapPath.lineTo(x + 0.8f * cell, base)
                gapPath.lineTo(x + 0.8f * cell, base - 0.14f * s)
                c.drawPath(gapPath, gap)
                continue
            }
            glyph.textSize = s
            glyph.color = Retro.withAlpha(colorOf(ch), a)
            one[0] = ch
            c.drawText(one, 0, 1, x, base, glyph)
        }

        // Above the dock: how long it is, or where you are; the old words lift away as new ones rise.
        if (words > 0f) {
            val hk = hintK.value.coerceIn(0f, 1f)
            if (hk < 1f && hintWas.isNotEmpty()) {
                hint.alpha = (255 * words * (1f - hk)).toInt()
                c.drawText(hintWas, width / 2f, hintBase - 8 * d * hk, hint)
            }
            hint.alpha = (255 * words * hk).toInt()
            c.drawText(hintNow, width / 2f, hintBase + 8 * d * (1f - hk), hint)
        }

        if (moving) postInvalidateOnAnimation()
        else {
            clock.rest()
            homeDone?.let { homeDone = null; it() }
        }
    }
}
