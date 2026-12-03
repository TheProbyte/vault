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
 * One item. The name sits up top for reading; the fields sit low, each its own pill: tap one to copy
 * it. Hold a password to see it (it hides again after 10 seconds). A 2FA code turns in the dial.
 * The dock has Back, the main copy (the password, for a login), Edit, and More around your thumb.
 */
@SuppressLint("ViewConstructor")
class DetailScreen(host: MainActivity, private val id: String, private val from: android.graphics.RectF? = null) : Screen(host) {

    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)
    private val col get() = page.content
    private var seen = -1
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

        // ---- The fields ----
        it.login?.let { l ->
            if (l.username.isNotEmpty()) add(field("Username", l.username, sensitive = false))
            if (l.password.isNotEmpty()) add(secretField("Password", l.password))
            Totp.parse(l.totp)?.let { t -> add(totp(t)) } ?: run {
                if (l.totp.isNotEmpty()) add(field("2FA", "Saved, but not a code Vault can make", copy = false))
            }
            for (u in l.uris) {
                val app = Domains.appPackage(u.value)
                // An address that can't be a real site says so, in orange, right under it.
                val problem = Domains.addressProblem(u.value)
                val f = when {
                    app != null -> field("App", app, sensitive = false)
                    problem == null && Domains.isWeb(u.value) ->
                        field("Website", u.value, sensitive = false, extra = Ui.link(context, "Open", Retro.MUSTARD) { QuickActions.openSite(host, u.value) })
                    else -> field(if (problem != null) "Address · not a website" else "Address", u.value, sensitive = false)
                }
                if (problem == null) add(f)
                else {
                    val box = Ui.vbox(context)
                    box.addView(f, Ui.lp())
                    box.addView(Ui.text(context, problem, 13f, Fonts.body, Retro.ORANGE).apply {
                        setPadding((18 * d).toInt(), (6 * d).toInt(), (18 * d).toInt(), 0)
                    }, Ui.lp())
                    add(box)
                }
            }
        }
        it.card?.let { c ->
            if (c.holder.isNotEmpty()) add(field("Cardholder", c.holder, sensitive = false))
            if (c.number.isNotEmpty()) add(secretField("Number", c.number, display = { s -> s.chunked(4).joinToString(" ") }))
            val exp = listOfNotNull(c.expMonth.padStart(2, '0').takeIf { c.expMonth.isNotEmpty() }, c.expYear.takeIf { y -> y.isNotEmpty() }).joinToString(" / ")
            if (exp.isNotEmpty()) add(field("Expires", exp, sensitive = false))
            if (c.code.isNotEmpty()) add(secretField("Security code", c.code))
            if (c.brand.isNotEmpty()) add(field("Brand", c.brand, sensitive = false))
        }
        it.identity?.let { o ->
            for (k in o.keys()) {
                val v = o.optString(k)
                if (v.isNotEmpty()) add(field(k.replace(Regex("([a-z])([A-Z])"), "$1 $2").replaceFirstChar { ch -> ch.uppercase() }, v, sensitive = false))
            }
        }
        for (f in it.fields) {
            when (f.type) {
                FieldType.HIDDEN -> add(secretField(f.name.ifEmpty { "Field" }, f.value))
                FieldType.BOOLEAN -> add(field(f.name.ifEmpty { "Field" }, if (f.value == "true") "Yes" else "No", copy = false))
                FieldType.TEXT -> add(field(f.name.ifEmpty { "Field" }, f.value, sensitive = false))
            }
        }
        if (it.notes.isNotEmpty()) add(field("Notes", it.notes, sensitive = it.kind == Kind.NOTE, multiline = true))

        if (it.history.isNotEmpty()) {
            val box = Ui.vbox(context)
            box.visibility = View.GONE
            for (h in it.history) {
                val when_ = if (h.date > 0) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(h.date)) else "Earlier"
                box.addView(secretField("Used until $when_", h.password), Ui.lp(bottom = (8 * d).toInt()))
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

    private fun flash(p: View) {
        val g = p.background as? Glass ?: return
        g.fill = Retro.withAlpha(Retro.MUSTARD, 0.22f)
        p.postDelayed({ g.fill = Retro.withAlpha(Retro.SHEET, 0.97f) }, 220)
    }

    private fun field(caption: String, value: String, sensitive: Boolean = true, copy: Boolean = true, multiline: Boolean = false, extra: View? = null): View {
        val t = Ui.text(context, value, 16.5f, Fonts.body)
        if (!multiline) { t.isSingleLine = true; t.ellipsize = android.text.TextUtils.TruncateAt.END }
        val p = if (extra != null) Ui.pill(context, caption, t, extra) else Ui.pill(context, caption, t)
        p.minimumHeight = (62 * d).toInt()
        if (copy) {
            Ui.pressable(p, 0.97f)
            p.setOnClickListener { v ->
                Buzz.buzz(v, Buzz.Kind.CONFIRM); flash(p)
                Clip.copy(context, caption, value, sensitive)
                if (sensitive) QuickActions.copied(host, caption) else host.note("$caption copied")
                used()
            }
        }
        return p
    }

    /** Dots until you hold it; tap copies. It hides itself again after 10 seconds. */
    @SuppressLint("ClickableViewAccessibility")
    private fun secretField(caption: String, value: String, display: (String) -> String = { it }): View {
        val dots = "•".repeat(value.length.coerceIn(8, 14))
        val t = Ui.text(context, dots, 17f, Fonts.mono)
        t.isSingleLine = true
        t.ellipsize = android.text.TextUtils.TruncateAt.END
        val p = Ui.pill(context, "$caption · hold to see", t)
        p.minimumHeight = (62 * d).toInt()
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
                    v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).setStartDelay(0).start()
                    v.postDelayed(reveal, 420)
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(reveal)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(240).setStartDelay(0).setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
                    if (!revealed) {
                        Buzz.buzz(v, Buzz.Kind.CONFIRM); flash(p)
                        Clip.copy(context, caption, value)
                        QuickActions.copied(host, caption)
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(reveal)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(200).setStartDelay(0).start()
                }
            }
            true
        }
        return p
    }

    /** The 2FA code: big monospace digits, and the dial draining beside them. Tap to copy. */
    private fun totp(t: Totp): View {
        val box = Ui.hbox(context)
        box.background = Glass(22 * d, d)
        box.setPadding((18 * d).toInt(), (12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt())
        val left = Ui.vbox(context)
        left.addView(Ui.label(context, "2FA code"))
        left.addView(CodeText(context, t), Ui.lp(h = (44 * d).toInt(), top = (4 * d).toInt()))
        box.addView(left, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        val dial = Dial(context).apply { mode = Dial.Mode.TOTP; totp = t; tickCount = 30 }
        box.addView(dial, LinearLayout.LayoutParams((64 * d).toInt(), (64 * d).toInt()))
        Ui.pressable(box, 0.97f)
        box.setOnClickListener { v -> Buzz.buzz(v, Buzz.Kind.CONFIRM); flash(box); Clip.copy(context, "Code", t.code()); QuickActions.copied(host, "Code"); used() }
        return box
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
