package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Editable
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Choosing an item's picture, from the editor's Picture row. Logos fill the top (the best guesses
 * for this item first, or whatever you search for); the search pill and the ways out sit at the
 * bottom where your thumb is: From photos (any photo or screenshot, kept inside the vault),
 * Automatic (Vault finds one on its own), and Make an icon (your own letters and colours, [BadgeSheet]).
 */
@SuppressLint("ViewConstructor")
class PictureSheet(private val host: MainActivity, private val item: Item, private val onChanged: () -> Unit,
                   private val onMake: () -> Unit, onClosed: () -> Unit) : Sheet(host, onClosed) {

    companion object {
        fun openFor(host: MainActivity, screen: Screen, item: Item, onChanged: () -> Unit, onMake: () -> Unit,
                    onClosed: () -> Unit = {}): PictureSheet {
            val s = PictureSheet(host, item, onChanged, onMake, onClosed)
            screen.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
            s.open()
            return s
        }

        /** What the tile shows now, in a few words (the editor's Picture row). */
        fun describe(ctx: Context, item: Item): String {
            if (item.picture != null) return "Your picture"
            if (item.badge != null) return "An icon you made"
            when (val l = item.logo) {
                Item.NO_LOGO -> return "Just the letter"
                null -> {}
                else -> return "${Logos.bySlug(ctx, l)?.title ?: "A"} logo"
            }
            val icon = AppIcons.forItem(ctx, item)
            val auto = AppIcons.autoLogo(ctx, item)
            return when {
                icon != null && icon !is LogoDrawable -> "The app's icon, found on its own"
                auto != null -> "${Logos.bySlug(ctx, auto)?.title ?: "A"} logo, found on its own"
                else -> "The letter · tap for a logo, a photo or an icon you make"
            }
        }
    }

    private val grid = Ui.vbox(host)
    private val hint = Ui.text(host, "", 14f, Fonts.body, Retro.DIM)
    private val query = Ui.input(host, "Search logos: Chase, Netflix, Visa…")

    init {
        body.addView(Ui.title(host, "Picture", 24f), Ui.lp(bottom = (4 * d).toInt()))
        body.addView(Ui.text(host, "Logos are built into Vault, and photos stay inside your vault: nothing is looked up online.",
            13f, Fonts.body, Retro.DIM), Ui.lp(bottom = (12 * d).toInt()))
        body.addView(grid, Ui.lp())
        hint.gravity = Gravity.CENTER
        body.addView(hint, Ui.lp(top = (6 * d).toInt(), bottom = (6 * d).toInt()))

        query.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        query.setOnEditorActionListener { _, _, _ -> host.hideKeyboard(); true }
        query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { fill() }
        })
        val sp = Ui.pill(host, null, query)
        sp.minimumHeight = (52 * d).toInt()
        body.addView(sp, Ui.lp(top = (6 * d).toInt(), bottom = (12 * d).toInt()))

        val ways = Ui.hbox(host)
        ways.addView(Ui.button(host, "From photos") { fromPhotos() }.apply { minHeight = (52 * d).toInt() },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        ways.addView(Ui.button(host, "Automatic") { choose(null) }.apply { minHeight = (52 * d).toInt() },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (8 * d).toInt() })
        body.addView(ways, Ui.lp())
        // For anything without a logo: your own letters and colours.
        body.addView(Ui.button(host, "Make an icon", filled = true) { close(); onMake() }.apply { minHeight = (52 * d).toInt() },
            Ui.lp(top = (10 * d).toInt()))
        fill()
    }

    /** For the screenshots: the sheet with something searched. */
    fun search(q: String) = query.setText(q)

    /** The logos to show: what's searched, or this item's best guesses. */
    private fun fill() {
        val q = query.text.toString().trim()
        val found = if (q.isNotEmpty()) Logos.search(host, q, 8) else guesses()
        grid.removeAllViews()
        hint.text = when {
            q.isNotEmpty() && found.isEmpty() -> "No logo called “$q”. A photo works for anything."
            q.isEmpty() && found.isEmpty() -> "Search for a logo, or pick a photo or screenshot."
            else -> ""
        }
        hint.visibility = if (hint.text.isEmpty()) View.GONE else View.VISIBLE
        Logos.want(host, found.map { it.slug })
        for (rowStart in found.indices step 4) {
            val row = Ui.hbox(host)
            for (i in rowStart until rowStart + 4) {
                val cell = if (i < found.size) LogoCell(host, found[i]) { choose(found[i].slug) } else View(host)
                row.addView(cell, LinearLayout.LayoutParams(0, (92 * d).toInt(), 1f))
            }
            grid.addView(row, Ui.lp())
        }
    }

    /** Best guesses for this item: the logo it gets on its own, then ones named like it or its site. */
    private fun guesses(): List<Logos.Logo> {
        val out = LinkedHashMap<String, Logos.Logo>()
        AppIcons.autoLogo(host, item)?.let { s -> Logos.bySlug(host, s)?.let { out[s] = it } }
        val words = ArrayList<String>()
        words.add(item.name)
        item.login?.uris?.mapNotNull { Domains.hostOf(it.value) }?.mapNotNull { Domains.registrable(it) }?.forEach { words.add(it.substringBefore('.')) }
        item.card?.brand?.let { words.add(it) }
        for (w in words) {
            val first = w.trim().split(' ').firstOrNull().orEmpty()
            if (first.length < 3) continue
            for (l in Logos.search(host, first, 8)) out.putIfAbsent(l.slug, l)
            if (out.size >= 8) break
        }
        return out.values.take(8)
    }

    private fun choose(logo: String?) {
        item.logo = logo
        item.picture = null
        item.badge = null
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        onChanged()
        close()
    }

    private fun fromPhotos() {
        host.pickPhoto { uri ->
            if (uri == null) return@pickPhoto
            val app = host.applicationContext
            Thread {
                val pic = try { Pictures.fromUri(app, uri) } catch (e: Exception) { null }
                post {
                    if (pic == null) { host.note("Couldn't read that picture"); return@post }
                    item.picture = pic
                    item.logo = null
                    item.badge = null
                    onChanged()
                    close()
                }
            }.start()
        }
    }
}

/** One logo in the picker: its tile, and its name under it. */
@SuppressLint("ViewConstructor")
class LogoCell(ctx: Context, private val logo: Logos.Logo, private val onPick: () -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val r = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val name = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.body; textSize = 11.5f * d; color = Retro.DIM; textAlign = Paint.Align.CENTER
    }
    private val clip = android.graphics.Path()

    init {
        isClickable = true
        contentDescription = "${logo.title} logo"
        Ui.pressable(this, 0.92f)
        setOnClickListener { onPick() }
    }

    override fun onDraw(c: Canvas) {
        val s = 54 * d
        r.set(width / 2f - s / 2f, 8 * d, width / 2f + s / 2f, 8 * d + s)
        val radius = IconShape.radius(s)
        val dr = Logos.drawable(context, logo.slug, this)
        if (dr != null) {
            c.save()
            clip.reset()
            clip.addRoundRect(r, radius, radius, android.graphics.Path.Direction.CW)
            c.clipPath(clip)
            dr.setBounds(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())
            dr.draw(c)
            c.restore()
        } else {
            fill.color = Retro.CHIP
            c.drawRoundRect(r, radius, radius, fill)
        }
        val label = TextUtils.ellipsize(logo.title, name, width - 8 * d, TextUtils.TruncateAt.END).toString()
        c.drawText(label, width / 2f, r.bottom + 17 * d, name)
    }
}
