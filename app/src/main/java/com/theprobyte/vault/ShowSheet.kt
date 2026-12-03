package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * "Show", from the start of the list's search pill: every kind and folder as a big row with how much
 * is in it, so narrowing the list is one tap on something you can read, not a hunt along a strip of
 * small chips. The one showing now is lit. Under them, how the list is sorted (name, newest added,
 * last changed or most used), then Manage folders, low where your thumb is.
 */
@SuppressLint("ViewConstructor")
class ShowSheet(host: MainActivity, options: List<Option>, current: String, sort: Int, onPick: (String) -> Unit,
                onSort: (Int) -> Unit, onFolders: () -> Unit, onClosed: () -> Unit) : Sheet(host, onClosed) {

    /** One way to narrow the list: its name, its glyph and how many items it holds; [warn] is for things to fix. */
    data class Option(val name: String, val glyph: Glyphs.G, val count: Int, val folder: Boolean = false, val warn: Boolean = false)

    init {
        body.addView(Ui.title(host, "Show", 24f), Ui.lp(bottom = (8 * d).toInt()))
        val col = Ui.vbox(host)
        val kinds = options.filter { !it.folder }
        val folders = options.filter { it.folder }
        fun add(o: Option) {
            col.addView(ShowRow(host, o, o.name == current) {
                Buzz.buzz(this, Buzz.Kind.SOFT)
                if (o.name != current) onPick(o.name)
                close()
            }, Ui.lp(h = (54 * d).toInt()))
        }
        kinds.forEach { add(it) }
        if (folders.isNotEmpty()) {
            col.addView(Ui.label(host, "Folders"), Ui.lp(top = (14 * d).toInt(), bottom = (4 * d).toInt()).apply { leftMargin = (4 * d).toInt() })
            folders.forEach { add(it) }
        }
        // Long folder lists scroll, so Sort and Manage folders always stay in reach.
        val cap = (host.resources.displayMetrics.heightPixels * 0.56f).toInt()
        val scroll = object : ScrollView(host) {
            override fun onMeasure(w: Int, h: Int) =
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
        }
        scroll.isVerticalScrollBarEnabled = false
        // The last rows fade out when there's more below, so it's clear the list goes on.
        scroll.isVerticalFadingEdgeEnabled = true
        scroll.setFadingEdgeLength((40 * d).toInt())
        scroll.overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
        scroll.addView(col, LayoutParams(Ui.MATCH, Ui.WRAP))
        body.addView(scroll, Ui.lp())
        body.addView(Ui.label(host, "Sort by"), Ui.lp(top = (14 * d).toInt(), bottom = (6 * d).toInt()).apply { leftMargin = (4 * d).toInt() })
        body.addView(Choice(host, ListOrder.CHOICES, sort) { o ->
            onSort(o)
            close()
        }, Ui.lp())
        body.addView(Ui.button(host, if (folders.isEmpty()) "Make folders" else "Manage folders") {
            close()
            onFolders()
        }.apply { minHeight = (52 * d).toInt() }, Ui.lp(top = (14 * d).toInt()))
    }
}

/** A row in the Show sheet: glyph in a round chip, the name, and the count on the right. */
@SuppressLint("ViewConstructor")
class ShowRow(ctx: Context, private val o: ShowSheet.Option, private val on: Boolean, onTap: () -> Unit) :
    android.view.View(ctx) {
    private val d = resources.displayMetrics.density
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bg = RectF()
    private val name = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = if (on) Fonts.bodyMedium else Fonts.body; textSize = 16.5f * d
        color = if (on) (if (o.warn) Retro.ORANGE else Retro.MUSTARD) else Retro.INK
    }
    private val num = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.mono; textSize = 13f * d; color = Retro.DIM; textAlign = Paint.Align.RIGHT
    }

    init {
        isClickable = true
        contentDescription = "${o.name}, ${o.count}" + if (on) ", showing" else ""
        Ui.pressable(this, 0.97f)
        setOnClickListener { onTap() }
    }

    override fun onDraw(c: Canvas) {
        val cy = height / 2f
        if (on) {
            // The one showing now: a soft mustard wash behind the whole row.
            wash.color = Retro.withAlpha(if (o.warn) Retro.ORANGE else Retro.MUSTARD, 0.10f)
            bg.set(0f, 3 * d, width.toFloat(), height - 3 * d)
            c.drawRoundRect(bg, 16 * d, 16 * d, wash)
        }
        val cx = 8 * d + 18 * d
        val accent = if (o.warn) Retro.ORANGE else Retro.MUSTARD
        chip.color = if (on) accent else if (o.warn) Retro.withAlpha(Retro.ORANGE, 0.2f) else Retro.CHIP
        c.drawCircle(cx, cy, 18 * d, chip)
        glyph.color = if (on) Retro.BG else if (o.warn) Retro.ORANGE else Retro.INK
        glyph.strokeWidth = 0f
        Glyphs.draw(c, o.glyph, cx, cy, 19 * d, glyph)
        val right = width - 12 * d
        val n = o.count.toString()
        c.drawText(n, right, cy + num.textSize * 0.36f, num)
        val left = cx + 18 * d + 14 * d
        val room = right - num.measureText(n) - 12 * d - left
        val label = TextUtils.ellipsize(o.name, name, room, TextUtils.TruncateAt.END).toString()
        c.drawText(label, left, cy + name.textSize * 0.34f, name)
    }
}
