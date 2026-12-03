package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.util.Date

/**
 * One item. The name sits up top for reading, with a soft glow behind it in the colour of its logo or
 * icon; the fields sit low, together in one pane of glass: tap one to copy it (it says "Copied" right
 * there). Hold a password to see it (it hides again after 10 seconds). A 2FA code turns in the dial.
 * The dock has Back, the main copy (the password, for a login), Edit, and More around your thumb.
 */
@SuppressLint("ViewConstructor")
class DetailScreen(host: MainActivity, private val id: String, private val from: android.graphics.RectF? = null) : Screen(host) {

    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)
    private val col get() = page.content
    private var seen = -1
    /** Keeps the header glow centred on the tile as the page's content moves (it sits low, so it shifts when it grows). */
    private var glowFollow: View.OnLayoutChangeListener? = null
    private var ring: ThumbRing? = null

    init {
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    override fun onShown() {
        if (seen == Session.version) return
        val first = seen == -1
        seen = Session.version
        build(first)
    }

    override fun onBack(): Boolean {
        ring?.let { it.close(); return true }
        return false
    }

    private fun item(): Item? = Session.data?.byId(id)

    /** Copied something from this item: it moves into "Recent". */
    private fun used() { item()?.let { Session.used(context, it) } }

    private fun build(animate: Boolean) {
        col.removeAllViews()
        page.dock.removeAllViews()
        val it = item() ?: run { post { host.pop() }; return }
        val parts = ArrayList<View>()

        // ---- Reading: the name ----
        val head = Ui.hbox(context)
        head.setPadding((4 * d).toInt(), (36 * d).toInt(), 0, (18 * d).toInt())
        val tile = TileView(context, it)
        head.addView(tile, LinearLayout.LayoutParams((56 * d).toInt(), (56 * d).toInt()).apply { rightMargin = (16 * d).toInt() })
        val words = Ui.vbox(context)
        val title = Ui.title(context, it.name.ifEmpty { "Untitled" }, 30f).apply { isSingleLine = false; maxLines = 3 }
        words.addView(title)
        val kindWord = when (it.kind) { Kind.LOGIN -> "Login"; Kind.CARD -> "Card"; Kind.NOTE -> "Note"; Kind.IDENTITY -> "Identity" }
        val sub = listOf(kindWord, it.folder, if (it.favorite) "★ Favorite" else "").filter { s -> s.isNotEmpty() }.joinToString(" · ")
        val subText = Ui.text(context, sub, 14f, Fonts.body, Retro.DIM)
        words.addView(subText, Ui.lp(top = (2 * d).toInt()))
        head.addView(words, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        col.addView(head, Ui.lp())
        // Light through tinted glass: the tile's own colour, glowing softly behind the header.
        val tone = AppIcons.tone(context, it)
        if (tone != null) {
            val glow = (page.backdrop as? Glow) ?: Glow(d).also { g -> page.backdrop = g; if (animate) g.fadeIn() }
            glow.color = tone
            glowFollow?.let { l -> col.removeOnLayoutChangeListener(l) }
            glowFollow = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> val (x, y) = page.centreOf(tile); glow.centre(x, y) }
                .also { l -> col.addOnLayoutChangeListener(l) }
        } else {
            page.backdrop = null
            glowFollow?.let { l -> col.removeOnLayoutChangeListener(l) }
            glowFollow = null
        }
        if (animate && from != null) {
            // Just before the first frame (once sizes are known), start the header where the row was.
            tile.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    tile.viewTreeObserver.removeOnPreDrawListener(this)
                    if (tile.width > 0 && title.width > 0) growFrom(from, tile, title, subText)
                    return true
                }
            })
        } else parts.add(head)

        fun add(v: View) { col.addView(v, Ui.lp(bottom = (10 * d).toInt())); parts.add(v) }
        // Fields go into panes of glass, one row each with a fine line between.
        var group: LinearLayout? = null
        fun row(v: View) {
            val g = group ?: panel().also { p -> group = p; add(p) }
            if (g.childCount > 0) g.addView(divider(), LinearLayout.LayoutParams(Ui.MATCH, 1).apply {
                leftMargin = (18 * d).toInt(); rightMargin = (18 * d).toInt()
            })
            g.addView(v, Ui.lp())
        }
        fun endGroup() { group = null }

        // ---- The fields ----
        it.login?.let { l ->
            if (l.username.isNotEmpty()) row(field("Username", l.username, sensitive = false))
            if (l.password.isNotEmpty()) row(secretField("Password", l.password))
            Totp.parse(l.totp)?.let { t -> row(totp(t)) } ?: run {
                if (l.totp.isNotEmpty()) row(field("2FA", "Saved, but not a code Vault can make", copy = false))
            }
            for (u in l.uris) {
                val app = Domains.appPackage(u.value)
                // An address that can't be a real site says so, in orange, right under it.
                val problem = Domains.addressProblem(u.value)
                row(when {
                    app != null -> field("App", app, sensitive = false)
                    problem == null && Domains.isWeb(u.value) ->
                        field("Website", u.value, sensitive = false, extra = Ui.link(context, "Open", Retro.MUSTARD) { QuickActions.openSite(host, u.value) })
                    else -> field(if (problem != null) "Address · not a website" else "Address", u.value, sensitive = false, note = problem)
                })
            }
        }
        it.card?.let { c ->
            if (c.holder.isNotEmpty()) row(field("Cardholder", c.holder, sensitive = false))
            if (c.number.isNotEmpty()) row(secretField("Number", c.number, display = { s -> s.chunked(4).joinToString(" ") }))
            val exp = listOfNotNull(c.expMonth.padStart(2, '0').takeIf { c.expMonth.isNotEmpty() }, c.expYear.takeIf { y -> y.isNotEmpty() }).joinToString(" / ")
            if (exp.isNotEmpty()) row(field("Expires", exp, sensitive = false))
            if (c.code.isNotEmpty()) row(secretField("Security code", c.code))
            if (c.brand.isNotEmpty()) row(field("Brand", c.brand, sensitive = false))
        }
        it.identity?.let { o ->
            for (k in o.keys()) {
                val v = o.optString(k)
                if (v.isNotEmpty()) row(field(k.replace(Regex("([a-z])([A-Z])"), "$1 $2").replaceFirstChar { ch -> ch.uppercase() }, v, sensitive = false))
            }
        }
        endGroup()
        for (f in it.fields) {
            when (f.type) {
                FieldType.HIDDEN -> row(secretField(f.name.ifEmpty { "Field" }, f.value))
                FieldType.BOOLEAN -> row(field(f.name.ifEmpty { "Field" }, if (f.value == "true") "Yes" else "No", copy = false))
                FieldType.TEXT -> row(field(f.name.ifEmpty { "Field" }, f.value, sensitive = false))
            }
        }
        endGroup()
        if (it.notes.isNotEmpty()) row(field("Notes", it.notes, sensitive = it.kind == Kind.NOTE, multiline = true))
        endGroup()

        if (it.history.isNotEmpty()) {
            val box = panel()
            box.visibility = View.GONE
            for (h in it.history) {
                val when_ = if (h.date > 0) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(h.date)) else "Earlier"
                if (box.childCount > 0) box.addView(divider(), LinearLayout.LayoutParams(Ui.MATCH, 1).apply {
                    leftMargin = (18 * d).toInt(); rightMargin = (18 * d).toInt()
                })
                box.addView(secretField("Used until $when_", h.password), Ui.lp())
            }
            val toggle = Ui.link(context, "Password history (${it.history.size})", Retro.DIM) { v ->
                box.visibility = if (box.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                (v as TextView).text = if (box.visibility == View.VISIBLE) "Hide password history" else "Password history (${it.history.size})"
            }
            col.addView(toggle, Ui.lp(Ui.WRAP)); parts.add(toggle)
            col.addView(box, Ui.lp())
        }

        val updated = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it.updated))
        val changed = Ui.text(context, "Changed $updated", 12f, Fonts.body, Retro.FAINT)
        changed.setPadding((6 * d).toInt(), (10 * d).toInt(), 0, (14 * d).toInt())
        col.addView(changed, Ui.lp()); parts.add(changed)
        val trash = HoldPill(context, "Hold to move to Trash", Retro.BRICK, 700L, { host.note(it) }) { trash() }
        col.addView(trash, Ui.lp(bottom = (6 * d).toInt())); parts.add(trash)

        // ---- The dock ----
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        val (label, action) = primary(it)
        if (label != null) {
            val main = Ui.button(context, label, filled = true) { action() }
            main.minHeight = (52 * d).toInt()
            bar.addView(main, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt(); rightMargin = (10 * d).toInt() })
        } else bar.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        val kindNow = it.kind
        bar.addView(RoundButton(context, Glyphs.G.EDIT) { host.push(EditorScreen(host, id, kindNow)) }, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { rightMargin = (10 * d).toInt() })
        val more = RoundButton(context, Glyphs.G.MORE) { v -> openMore(v) }
        Hold.attach(more) { x, y -> moreRing(x, y) }
        bar.addView(more)
        page.dock.addView(bar, Ui.lp())

        if (animate) Motion.enter(parts.reversed(), step = 28L)
        if (animate) page.scroll.post { page.scroll.fullScroll(View.FOCUS_DOWN) }
    }

    /**
     * The tapped row's tile and name glide up into this header (and grow to size), so it reads as the
     * same thing opening rather than a new page sliding in.
     */
    private fun growFrom(r: android.graphics.RectF, tile: View, title: TextView, sub: View) {
        val loc = IntArray(2)
        tile.getLocationOnScreen(loc)
        val s = r.width() / tile.width.coerceAtLeast(1)
        tile.pivotX = 0f; tile.pivotY = 0f
        tile.scaleX = s; tile.scaleY = s
        tile.translationX = r.left - loc[0]
        tile.translationY = r.top - loc[1]
        title.getLocationOnScreen(loc)
        val ts = 16.5f / 30f
        title.pivotX = 0f; title.pivotY = 0f
        title.scaleX = ts; title.scaleY = ts
        title.translationX = r.right + 14 * d - loc[0]
        title.translationY = r.top + 4 * d - loc[1]
        sub.alpha = 0f
        val ease = android.view.animation.DecelerateInterpolator(2.4f)
        for (v in listOf(tile, title)) v.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(380).setStartDelay(0).setInterpolator(ease).start()
        sub.animate().alpha(1f).setDuration(260).setStartDelay(200).start()
    }

    /** The dock's filled button: the thing you most often want from this kind of item. */
    private fun primary(it: Item): Pair<String?, () -> Unit> {
        it.login?.let { l ->
            if (l.password.isNotEmpty()) return "Copy password" to { Clip.copy(context, "Password", l.password); QuickActions.copied(host, "Password"); used() }
            if (l.username.isNotEmpty()) return "Copy username" to { Clip.copy(context, "Username", l.username, sensitive = false); host.note("Username copied"); used() }
        }
        it.card?.let { c -> if (c.number.isNotEmpty()) return "Copy number" to { Clip.copy(context, "Card number", c.number); QuickActions.copied(host, "Number"); used() } }
        if (it.kind == Kind.NOTE && it.notes.isNotEmpty()) return "Copy note" to { Clip.copy(context, "Note", it.notes); QuickActions.copied(host, "Note"); used() }
        return null to {}
    }

    private fun moreActions(it: Item): List<ThumbRing.Action> {
        val out = ArrayList<ThumbRing.Action>()
        it.login?.let { l ->
            if (l.username.isNotEmpty()) out.add(ThumbRing.Action("Copy username", Glyphs.G.USER, Retro.TEAL) { Clip.copy(context, "Username", l.username, sensitive = false); host.note("Username copied"); used() })
            Totp.parse(l.totp)?.let { t -> out.add(ThumbRing.Action("Copy code", Glyphs.G.CODE, Retro.ORANGE) { Clip.copy(context, "Code", t.code()); QuickActions.copied(host, "Code"); used() }) }
            l.uris.firstOrNull { u -> Domains.isWeb(u.value) }?.let { u -> out.add(ThumbRing.Action("Open site", Glyphs.G.GLOBE, Retro.AVOCADO) { QuickActions.openSite(host, u.value) }) }
        }
        out.add(ThumbRing.Action(if (it.favorite) "Unfavorite" else "Favorite", if (it.favorite) Glyphs.G.STAR else Glyphs.G.STAR_FILLED) {
            it.favorite = !it.favorite
            it.updated = System.currentTimeMillis()
            Session.save(context)
            host.note(if (it.favorite) "Added to favorites" else "Removed from favorites")
        })
        out.add(ThumbRing.Action("Move to Trash", Glyphs.G.TRASH, Retro.BRICK, armMs = 700L) { trash() })
        return out
    }

    private fun moreRing(x: Float, y: Float): ThumbRing {
        ring?.close()
        val it = item()!!
        lateinit var r: ThumbRing
        r = ThumbRing(context, it.name.ifEmpty { "Untitled" }, moreActions(it)) {
            if (ring === r) { ring = null; Motion.blurBehind(page, false) }
        }
        ring = r
        addView(r)
        Motion.blurBehind(page, true)
        Buzz.buzz(this, Buzz.Kind.LONG)
        r.openAt(x, y)
        return r
    }

    /** A tap on More opens the ring around the button, ready for a tap. */
    private fun openMore(v: View) {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        moreRing(loc[0] + v.width / 2f, loc[1] + v.height / 2f)
    }

    private fun trash() {
        val it = item() ?: return
        it.deleted = System.currentTimeMillis()
        Session.save(context)
        host.pop()
        host.undo.show("Moved to Trash") {
            Session.data?.byId(id)?.let { back -> back.deleted = null; Session.save(context) }
        }
    }

    /** For the screenshots: copy the first field, to show "Copied" where it was. */
    fun demoCopy() {
        for (i in 0 until col.childCount) {
            val g = col.getChildAt(i) as? LinearLayout ?: continue
            if (g.background !is Glass) continue
            (0 until g.childCount).map { g.getChildAt(it) }.firstOrNull { it.hasOnClickListeners() }?.performClick()
            return
        }
    }

    /** A pane of glass for a group of fields; rows' press washes are kept inside its round corners. */
    private fun panel(): LinearLayout {
        val g = Ui.vbox(context)
        g.background = Glass(22 * d, d)
        g.clipToOutline = true
        g.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, 22 * d)
        }
        return g
    }

    private fun divider() = View(context).apply { setBackgroundColor(Retro.withAlpha(Retro.INK, 0.07f)) }

    /** One field in a pane: its caption, the value under it (and a note), something on the right. */
    private fun rowView(caption: String, content: View, extra: View? = null, note: String? = null, h: Int = Ui.WRAP): Pair<LinearLayout, TextView> {
        val r = Ui.hbox(context)
        r.setPadding((18 * d).toInt(), (11 * d).toInt(), (10 * d).toInt(), (11 * d).toInt())
        r.minimumHeight = (62 * d).toInt()
        val words = Ui.vbox(context)
        val cap = Ui.label(context, caption)
        words.addView(cap)
        words.addView(content, Ui.lp(h = h, top = (2 * d).toInt()))
        if (note != null) words.addView(Ui.text(context, note, 13f, Fonts.body, Retro.ORANGE), Ui.lp(top = (4 * d).toInt()))
        r.addView(words, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        if (extra != null) { Ui.detach(extra); r.addView(extra) }
        // Pressing a row lights it softly (the pane keeps the light inside its corners).
        r.background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.ColorDrawable(Retro.withAlpha(Retro.INK, 0.06f)))
            setEnterFadeDuration(60)
            setExitFadeDuration(240)
        }
        return r to cap
    }

    /**
     * Copied: the row's caption says so for a moment (and when the clipboard clears, for a secret),
     * and the row glows mustard and fades back. No note at the bottom: it's said where you looked.
     */
    private fun copiedHere(r: View, cap: TextView, caption: String, sensitive: Boolean) {
        val secs = VaultApp.prefs(context).clipboardClearSec
        (cap.tag as? Runnable)?.let { cap.removeCallbacks(it) }
        cap.text = (if (sensitive && secs > 0) "Copied · clears in $secs s" else "Copied").uppercase()
        cap.setTextColor(Retro.MUSTARD)
        val back = Runnable { cap.text = caption.uppercase(); cap.setTextColor(Retro.DIM) }
        cap.tag = back
        cap.postDelayed(back, 1800)
        val glow = android.graphics.drawable.ColorDrawable(Retro.withAlpha(Retro.MUSTARD, 0.16f))
        r.foreground = glow
        android.animation.ObjectAnimator.ofInt(glow, "alpha", 255, 0).apply { duration = 700; startDelay = 120 }.start()
    }

    private fun field(caption: String, value: String, sensitive: Boolean = true, copy: Boolean = true, multiline: Boolean = false,
                      extra: View? = null, note: String? = null): View {
        val t = Ui.text(context, value, 16.5f, Fonts.body)
        if (!multiline) { t.isSingleLine = true; t.ellipsize = android.text.TextUtils.TruncateAt.END }
        val (r, cap) = rowView(caption, t, extra, note)
        if (copy) {
            r.isClickable = true
            r.setOnClickListener { v ->
                Buzz.buzz(v, Buzz.Kind.CONFIRM)
                Clip.copy(context, caption, value, sensitive)
                copiedHere(r, cap, caption, sensitive)
                used()
            }
        }
        return r
    }

    /** Dots until you hold it; tap copies. It hides itself again after 10 seconds. */
    @SuppressLint("ClickableViewAccessibility")
    private fun secretField(caption: String, value: String, display: (String) -> String = { it }): View {
        val dots = "•".repeat(value.length.coerceIn(8, 14))
        val t = Ui.text(context, dots, 17f, Fonts.mono)
        t.isSingleLine = true
        t.ellipsize = android.text.TextUtils.TruncateAt.END
        val label = "$caption · hold to see"
        val (p, cap) = rowView(label, t)
        val hide = Runnable { t.text = dots }
        var revealed = false
        val reveal = Runnable {
            revealed = true
            Buzz.buzz(p, Buzz.Kind.LONG)
            t.text = display(value)
            t.removeCallbacks(hide)
            t.postDelayed(hide, 10_000)
        }
        p.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    revealed = false
                    v.isPressed = true
                    v.postDelayed(reveal, 420)
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(reveal)
                    v.isPressed = false
                    if (!revealed) {
                        Buzz.buzz(v, Buzz.Kind.CONFIRM)
                        Clip.copy(context, caption, value)
                        copiedHere(p, cap, label, true)
                        used()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(reveal)
                    v.isPressed = false
                }
            }
            true
        }
        return p
    }

    /** The 2FA code: big monospace digits, and the dial draining beside them. Tap to copy. */
    private fun totp(t: Totp): View {
        val (r, cap) = rowView("2FA code", CodeText(context, t), h = (44 * d).toInt())
        val dial = Dial(context).apply { mode = Dial.Mode.TOTP; totp = t; tickCount = 30 }
        r.addView(dial, LinearLayout.LayoutParams((56 * d).toInt(), (56 * d).toInt()))
        r.isClickable = true
        r.setOnClickListener { v ->
            Buzz.buzz(v, Buzz.Kind.CONFIRM)
            Clip.copy(context, "Code", t.code())
            copiedHere(r, cap, "2FA code", true)
            used()
        }
        return r
    }
}

/** The code itself, redrawn when it changes. */
class CodeText(ctx: Context, private val totp: Totp) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.mono; textSize = 32f * d; color = Retro.INK; letterSpacing = 0.06f }
    override fun onDraw(c: Canvas) {
        val code = totp.code()
        val shown = if (code.length == 6) code.substring(0, 3) + " " + code.substring(3) else code
        p.color = if (totp.remaining() < 6) Retro.blend(Retro.INK, Retro.BRICK, 0.5f) else Retro.INK
        c.drawText(shown, 0f, height / 2f + p.textSize * 0.36f, p)
        if (isShown) postInvalidateDelayed(500)
    }
}
