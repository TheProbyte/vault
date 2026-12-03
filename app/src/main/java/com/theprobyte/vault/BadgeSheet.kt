package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Editable
import android.text.InputFilter
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Making an icon for an item that has no logo: the words (its first letter, initials, the whole name
 * or your own), a colour, filled, soft or outlined, and serif, sans or mono type. The big preview
 * and the list-sized one beside it change as you go; "Use this icon" is at the bottom, under your thumb.
 */
@SuppressLint("ViewConstructor")
class BadgeSheet(private val host: MainActivity, private val item: Item, private val onChanged: () -> Unit,
                 onClosed: () -> Unit) : Sheet(host, onClosed) {

    companion object {
        fun openFor(host: MainActivity, screen: Screen, item: Item, onChanged: () -> Unit, onClosed: () -> Unit = {}): BadgeSheet {
            val s = BadgeSheet(host, item, onChanged, onClosed)
            screen.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
            s.open()
            return s
        }

        private const val LETTER = 0
        private const val INITIALS = 1
        private const val NAME = 2
        private const val OWN = 3
        private val LOOKS = listOf(Badge.FILL, Badge.SOFT, Badge.LINE)
        private val FONTS = listOf(Badge.SERIF, Badge.SANS, Badge.MONO)
    }

    // What's being made (declared above init: it reads them).
    private val name = item.name.trim().ifEmpty { "?" }
    private var words = LETTER
    private var color = Badge.COLORS[0]
    private var look = Badge.FILL
    private var font = Badge.SERIF
    private val own = Ui.input(host, "Up to ${Badge.MAX} letters")
    private val ownPill: LinearLayout
    private val big = BadgePreview(host)
    private val small = BadgePreview(host)
    private val tools = Ui.vbox(host)
    private val swatches: Swatches
    private val wordChoice: Choice
    private val lookChoice: Choice
    private val fontChoice: Choice

    init {
        val had = item.badge
        if (had != null) {
            color = had.color; look = had.look; font = had.font
            words = when (had.text) {
                Badge.letter(name) -> LETTER
                Badge.initials(name) -> INITIALS
                name.take(Badge.MAX) -> NAME
                else -> OWN
            }
            if (words == OWN) own.setText(had.text)
        } else {
            // Start from a colour picked from its name, so different items start different.
            val accent = Retro.accentFor(item.site.ifEmpty { item.name })
            color = Badge.COLORS.firstOrNull { it == accent } ?: Badge.COLORS[0]
        }

        body.addView(Ui.title(host, "Make an icon", 24f), Ui.lp(bottom = (12 * d).toInt()))

        // The preview: big, and at the size it'll be in the list, next to the name.
        val pv = Ui.hbox(host)
        pv.addView(big, LinearLayout.LayoutParams((88 * d).toInt(), (88 * d).toInt()))
        val mini = Ui.hbox(host)
        mini.addView(small, LinearLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt()))
        val miniText = Ui.vbox(host)
        miniText.addView(Ui.text(host, name, 16f).apply { isSingleLine = true; ellipsize = TextUtils.TruncateAt.END })
        miniText.addView(Ui.text(host, "In the list", 13f, Fonts.body, Retro.DIM))
        mini.addView(miniText, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (12 * d).toInt() })
        pv.addView(mini, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (18 * d).toInt() })
        body.addView(pv, Ui.lp(bottom = (14 * d).toInt()))

        own.filters = arrayOf(InputFilter.LengthFilter(Badge.MAX))
        own.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { redraw() }
        })
        own.setOnEditorActionListener { _, _, _ -> host.hideKeyboard(); true }
        ownPill = Ui.pill(host, null, own)
        ownPill.minimumHeight = (48 * d).toInt()
        ownPill.visibility = if (words == OWN) View.VISIBLE else View.GONE
        body.addView(Ui.label(host, "Words"), Ui.lp(bottom = (6 * d).toInt()))
        wordChoice = Choice(host, listOf("Letter", "Initials", "Name", "Your own"), words) { i ->
            words = i
            ownPill.visibility = if (i == OWN) View.VISIBLE else View.GONE
            if (i == OWN) { own.requestFocus(); own.setSelection(own.text.length) } else host.hideKeyboard()
            redraw()
        }
        body.addView(wordChoice, Ui.lp(bottom = (8 * d).toInt()))
        body.addView(ownPill, Ui.lp(bottom = (8 * d).toInt()))

        // Colour, look and type step aside while you type your own words, so the preview stays in sight.
        body.addView(tools, Ui.lp())
        tools.addView(Ui.label(host, "Colour"), Ui.lp(top = (6 * d).toInt(), bottom = (4 * d).toInt()))
        swatches = Swatches(host, Badge.COLORS, color) { c -> color = c; redraw() }
        tools.addView(swatches, Ui.lp(h = (96 * d).toInt()))

        tools.addView(Ui.label(host, "Look"), Ui.lp(top = (8 * d).toInt(), bottom = (6 * d).toInt()))
        lookChoice = Choice(host, listOf("Filled", "Soft", "Outline"), LOOKS.indexOf(look).coerceAtLeast(0)) { i ->
            look = LOOKS[i]; redraw()
        }
        tools.addView(lookChoice, Ui.lp())
        tools.addView(Ui.label(host, "Type"), Ui.lp(top = (12 * d).toInt(), bottom = (6 * d).toInt()))
        fontChoice = Choice(host, listOf("Serif", "Sans", "Mono"), FONTS.indexOf(font).coerceAtLeast(0)) { i ->
            font = FONTS[i]; redraw()
        }
        tools.addView(fontChoice, Ui.lp())
        setOnApplyWindowInsetsListener { _, ins ->
            tools.visibility = if (ins.isVisible(android.view.WindowInsets.Type.ime())) View.GONE else View.VISIBLE
            ins
        }

        body.addView(Ui.button(host, "Use this icon", filled = true) { use() }.apply { minHeight = (52 * d).toInt() },
            Ui.lp(top = (18 * d).toInt()))
        redraw()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestApplyInsets()
    }

    /** For the screenshots: the whole name, teal, soft, in serif. */
    fun demo() {
        color = Badge.COLORS[2]
        swatches.select(color)
        lookChoice.pick(LOOKS.indexOf(Badge.SOFT))
        fontChoice.pick(FONTS.indexOf(Badge.SERIF))
        wordChoice.pick(NAME)
    }

    private fun text(): String = when (words) {
        LETTER -> Badge.letter(name)
        INITIALS -> Badge.initials(name)
        NAME -> name.take(Badge.MAX)
        else -> own.text.toString().trim().ifEmpty { Badge.letter(name) }
    }

    private fun current() = Badge(text(), color, look, font)

    private fun redraw() {
        val dr = BadgeDrawable(current())
        big.art = dr
        small.art = dr
    }

    private fun use() {
        item.badge = current()
        item.picture = null
        item.logo = null
        host.hideKeyboard()
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        onChanged()
        close()
    }

    /** A tile showing the icon as it is now. */
    private inner class BadgePreview(ctx: Context) : View(ctx) {
        private val r = RectF()
        var art: BadgeDrawable? = null
            set(v) { field = v; invalidate() }

        override fun onDraw(c: Canvas) {
            r.set(0f, 0f, width.toFloat(), height.toFloat())
            TileArt.draw(c, r, item, art, resources.displayMetrics.density, styled = false)
        }
    }
}

/** A row of pill choices, one lit; [pick] lights another from outside. */
@SuppressLint("ViewConstructor")
class Choice(ctx: Context, names: List<String>, private var current: Int, private val onPick: (Int) -> Unit) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density

    init {
        orientation = HORIZONTAL
        names.forEachIndexed { i, n ->
            val t = TextView(ctx)
            t.text = n
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            t.isSingleLine = true
            t.gravity = android.view.Gravity.CENTER
            t.setPadding((12 * d).toInt(), (9 * d).toInt(), (12 * d).toInt(), (9 * d).toInt())
            Ui.pressable(t)
            t.setOnClickListener {
                if (current == i) return@setOnClickListener
                Buzz.buzz(it, Buzz.Kind.SOFT)
                pick(i)
            }
            addView(t, LayoutParams(0, Ui.WRAP, 1f).apply { if (i > 0) leftMargin = (6 * d).toInt() })
        }
        paint()
    }

    fun pick(i: Int) {
        current = i
        paint()
        onPick(i)
    }

    private fun paint() {
        for (i in 0 until childCount) Ui.paintPill(getChildAt(i) as TextView, i == current)
    }
}

/** The colour swatches, two rows of round dots; the chosen one wears a ring. */
@SuppressLint("ViewConstructor")
class Swatches(ctx: Context, private val colors: IntArray, private var chosen: Int, private val onPick: (Int) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val perRow = 5
    private val names = listOf("Orange", "Mustard", "Teal", "Brick", "Avocado", "Denim", "Plum", "Rose", "Cream", "Cocoa")

    init {
        isClickable = true
        contentDescription = "Colour"
    }

    fun select(c: Int) { chosen = c; invalidate() }

    private fun centre(i: Int, out: FloatArray) {
        val cell = width / perRow.toFloat()
        val rows = (colors.size + perRow - 1) / perRow
        val rowH = height / rows.toFloat()
        out[0] = cell * (i % perRow) + cell / 2f
        out[1] = rowH * (i / perRow) + rowH / 2f
    }

    private val at = FloatArray(2)

    override fun onDraw(c: Canvas) {
        val r = minOf(width / perRow.toFloat(), height / 2f) * 0.3f
        for (i in colors.indices) {
            centre(i, at)
            dot.color = colors[i]
            c.drawCircle(at[0], at[1], r, dot)
            if (colors[i] == chosen) {
                ring.strokeWidth = 2.2f * d
                ring.color = Retro.INK
                c.drawCircle(at[0], at[1], r + 5 * d, ring)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_UP) return true
        val cell = width / perRow.toFloat()
        val rows = (colors.size + perRow - 1) / perRow
        val col = (e.x / cell).toInt().coerceIn(0, perRow - 1)
        val row = (e.y / (height / rows.toFloat())).toInt().coerceIn(0, rows - 1)
        val i = row * perRow + col
        if (i in colors.indices && colors[i] != chosen) {
            chosen = colors[i]
            Buzz.buzz(this, Buzz.Kind.SOFT)
            contentDescription = "Colour: ${names.getOrElse(i) { "" }}"
            invalidate()
            onPick(chosen)
        }
        return true
    }
}
