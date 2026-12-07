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
import kotlin.math.abs

/**
 * One item. The name sits up top for reading, with a soft glow behind it in the colour of its logo or
 * icon; the fields sit low, together in one pane of glass: tap one to copy it (it says "Copied" right
 * there). Hold a password to see it (it hides again after 10 seconds). A 2FA code turns in the dial.
 * The dock has Back, the main copy (the password, for a login), Edit, and More around your thumb.
 *
 * Opened from a row it's glass over the list: the list blurs and sets back, the tile and name glide
 * up out of the row and the rest comes closer as it fades in. Tap above the name, swipe down, or go
 * back, and it all flows back into the row as the list sharpens.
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
    /** Puts the dock's button back from "Copied". */
    private var copiedBack: Runnable? = null
    /** More's menu, while it's open. */
    private var menu: MenuPop? = null

    // ---- Glass (opened from a row) ----
    override val glass: Boolean get() = from != null
    /** How open it is: 0 = still in its row, 1 = in place. */
    private var presence = Motion.sheet(0f)
    private var presenceRun: Motion.Runner? = null
    /** How far a back gesture or a swipe down has pulled it (0 to 1), and the lean and drag that go with it. */
    private var pull = 0f
    private var lean = 0f
    private var drag = 0f
    private var pullRun: Motion.Runner? = null
    private var leaving = false
    private var heroTile: View? = null
    private var heroTitle: MorphWords? = null
    private var head: View? = null
    private var glow: Glow? = null
    /** Everything but the header, top to bottom (the dock last): it comes closer as it fades in. */
    private val fading = ArrayList<View>()
    /** The tile's and the name's way back to the row: x, y and scale, from where they sit at rest. */
    private val tileAt = FloatArray(3)
    private val titleAt = FloatArray(3)
    private val rest = android.graphics.Rect()
    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var dragging = false
    /** Swiping up: the editor grows out of this page under your thumb. */
    private var raising: EditorScreen? = null
    private var raisingNow = false
    /** How far the page's words have lifted toward where the editor has them (as it turns into the editor). */
    var rise = 0f
        set(v) { if (v != field) { field = v; page.drift = -v } }
    /** The editor, made ahead while nothing else is happening, so swiping up or Edit never waits for it. */
    private var ready: EditorScreen? = null
    private var readyFor = Long.MIN_VALUE
    private var readying = false
    private var vt: android.view.VelocityTracker? = null

    init {
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
        if (from != null) {
            // No backdrop of its own: the list shows through, blurred.
            background = null
            isClickable = true
        }
    }

    override fun onShown() {
        // Back from the editor with nothing changed: the next one is made ahead again.
        if (seen == Session.version) { if (ready == null) readyLater(); return }
        val first = seen == -1
        seen = Session.version
        build(first)
    }

    override fun onBack(): Boolean {
        ring?.let { it.close(); return true }
        menu?.let { it.close(); return true }
        return false
    }

    private fun item(): Item? = Session.data?.byId(id)

    /** The line under the name ("Login · ★ Favorite"). */
    private var subText: TextView? = null

    /** The panes of glass, and what the page says that the editor says its own way (the line under the name, the dock). */
    private val panes = ArrayList<LinearLayout>()
    private val wording = ArrayList<View>()

    /**
     * How much of what this page says shows (0 to 1); its panes, tile and name stay. Swiping up, it
     * gives way before the editor's words come in, so the two never sit one over the other.
     */
    fun words(a: Float) {
        for (v in wording) v.alpha = a
        for (g in panes) for (i in 0 until g.childCount) g.getChildAt(i).alpha = a
    }

    /** Just starred: the star under the name pops, with a spark. */
    private fun starPop() {
        val t = subText ?: return
        val i = t.text.indexOf('★')
        val lay = t.layout ?: return
        if (i < 0) return
        val a = IntArray(2)
        val b = IntArray(2)
        t.getLocationInWindow(a)
        getLocationInWindow(b)
        val line = lay.getLineForOffset(i)
        val x = a[0] - b[0] + t.totalPaddingLeft + lay.getPrimaryHorizontal(i) + t.paint.measureText("★") / 2f
        val y = a[1] - b[1] + t.totalPaddingTop + (lay.getLineTop(line) + lay.getLineBottom(line)) / 2f
        Motion.squeeze(t, 1f, from = 1.08f)
        Motion.spark(this, x, y)
        Buzz.buzz(t, Buzz.Kind.CONFIRM)
    }

    /** Copied something from this item: it moves into "Recent". */
    private fun used() { item()?.let { Session.used(context, it) } }

    private fun build(animate: Boolean) {
        col.removeAllViews()
        page.dock.removeAllViews()
        panes.clear()
        wording.clear()
        val it = item() ?: run { post { host.pop() }; return }
        val parts = ArrayList<View>()

        // ---- Reading: the name ----
        val head = Ui.hbox(context)
        this.head = head
        head.setPadding((4 * d).toInt(), (36 * d).toInt(), 0, (18 * d).toInt())
        val tile = TileView(context, it)
        head.addView(tile, LinearLayout.LayoutParams((56 * d).toInt(), (56 * d).toInt()).apply { rightMargin = (16 * d).toInt() })
        val title = Ui.title(context, it.name.ifEmpty { "Untitled" }, 30f).apply { isSingleLine = false; maxLines = 3 }
        val kindWord = when (it.kind) { Kind.LOGIN -> "Login"; Kind.CARD -> "Card"; Kind.NOTE -> "Note"; Kind.IDENTITY -> "Identity" }
        val sub = listOf(kindWord, it.folder, if (it.favorite) "★ Favorite" else "").filter { s -> s.isNotEmpty() }.joinToString(" · ")
        val subText = Ui.text(context, sub, 14f, Fonts.body, Retro.DIM)
        this.subText = subText
        wording.add(subText)
        val words = MorphWords(context, title, subText)
        head.addView(words, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        col.addView(head, Ui.lp())
        // Light through tinted glass: the tile's own colour, glowing softly behind the header.
        val tone = AppIcons.tone(context, it)
        if (tone != null) {
            val glow = (page.backdrop as? Glow) ?: Glow(d).also { g -> page.backdrop = g; if (animate && !glass) g.fadeIn() }
            glow.color = tone
            this.glow = glow
            glowFollow?.let { l -> col.removeOnLayoutChangeListener(l) }
            glowFollow = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> val (x, y) = page.centreOf(tile); glow.centre(x, y) }
                .also { l -> col.addOnLayoutChangeListener(l) }
        } else {
            page.backdrop = null
            glow = null
            glowFollow?.let { l -> col.removeOnLayoutChangeListener(l) }
            glowFollow = null
        }
        heroTile = tile
        // The name and the line under it fly together, melting out of the row's own words.
        heroTitle = words
        if (animate && glass) {
            // Just before the first frame (once sizes are known), it starts in the row and opens.
            tile.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    tile.viewTreeObserver.removeOnPreDrawListener(this)
                    comeIn()
                    return true
                }
            })
        } else if (!glass) parts.add(head)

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
            // No website yet, but one was found on the phone: say where from, and add it with a tap.
            SiteHints.forItem(context, it)?.let { h ->
                row(field("Website · found on this phone", h.site, sensitive = false, copy = false, note = h.why, noteColor = Retro.DIM,
                    extra = Ui.link(context, "Add", Retro.MUSTARD) { SiteHints.add(host, listOf(h)) }))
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
                val when_ = if (h.date > 0) Ago.say(h.date) else "a while ago"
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
            col.addView(box, Ui.lp()); parts.add(box)
        }

        // "Changed today, 3:06 PM", "Changed 3 days ago".
        val changed = Ui.text(context, "Changed " + Ago.say(it.updated), 12f, Fonts.body, Retro.FAINT)
        changed.setPadding((6 * d).toInt(), (10 * d).toInt(), 0, (14 * d).toInt())
        col.addView(changed, Ui.lp()); parts.add(changed)

        // ---- The dock ----
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        val (label, action) = primary(it)
        if (label != null) {
            val main = Ui.button(context, label, filled = true, glyph = Glyphs.G.COPY) { v ->
                action()
                // A ring of light runs out from your thumb, and it says so in place for a moment, with a check.
                (v.background as? Lens)?.ripple()
                val b = v as LensButton
                b.swap("Copied", Glyphs.G.CHECK, Retro.TEAL)
                b.removeCallbacks(copiedBack)
                copiedBack = Runnable { b.swap(label, Glyphs.G.COPY, Lens.on(Retro.MUSTARD)) }
                b.postDelayed(copiedBack, 1600)
            }
            main.minHeight = (52 * d).toInt()
            bar.addView(main, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt(); rightMargin = (10 * d).toInt() })
        } else bar.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        val kindNow = it.kind
        // Edit grows the frosted dock up into the editor, over this page.
        bar.addView(RoundButton(context, Glyphs.G.EDIT) { edit() }, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { rightMargin = (10 * d).toInt() })
        val more = RoundButton(context, Glyphs.G.MORE) { v -> openMore(v) }
        Hold.attach(more) { x, y -> moreRing(x, y) }
        bar.addView(more)
        page.dock.addView(bar, Ui.lp())
        wording.add(bar)

        fading.clear()
        if (glass) {
            fading.addAll(parts)
            fading.add(page.dock)
            // Each fades as it is, its words and glass together, without an extra layer drawn for every frame of the fade.
            for (v in fading) v.forceHasOverlappingRendering(false)
            if (!animate) frame()
        } else if (animate) Motion.enter(parts.reversed(), step = 28L)
        if (animate) page.scroll.post { page.scroll.fullScroll(View.FOCUS_DOWN) }
        ready = null
        // Once it has settled (a glass page, once it has flown in), the editor is made ahead.
        if (!glass || !animate) readyLater()
    }

    /** Makes the editor ahead, a step at a time, when nothing is moving and the phone has nothing else to do. */
    private fun readyLater() {
        if (readying) return
        readying = true
        postDelayed({ whenQuiet { makeReady() } }, 250)
    }

    /** Runs [step] the next time the phone is idle, with nothing moving and no finger down (waiting a little while there is, 2 seconds at most). */
    private fun whenQuiet(tries: Int = 0, step: () -> Unit) {
        android.os.Looper.myQueue().addIdleHandler {
            if ((!Motion.quiet || touching) && isAttachedToWindow && tries < 16) postDelayed({ whenQuiet(tries + 1, step) }, 120) else step()
            false
        }
    }

    private fun makeReady() {
        val item = item()
        if (item == null || leaving || !isAttachedToWindow || host.top() !== this || width == 0) { readying = false; return }
        if (ready != null && readyFor == item.updated) { readying = false; return }
        val ed = Perf.time("editor made ahead") { EditorScreen(host, id, item.kind, grow = dockRect()) }
        ready = ed
        readyFor = item.updated
        // Measured and laid out ahead too, at this screen's size, one pass per quiet moment, so its
        // first frame has less to do. Off screen nothing lays out again what a layout changed (the
        // space kept under the content for the dock), so it goes round until nothing is waiting;
        // once on screen the window would skip it, and the editor sat too low, the item page following it down.
        layOutAhead(ed, 0)
    }

    private fun layOutAhead(ed: EditorScreen, pass: Int): Unit = whenQuiet {
        if (ready !== ed || ed.parent != null || width == 0) {
            // Used meanwhile, or the page changed: start again for the next time.
            readying = false
            if (ready == null) readyLater()
            return@whenQuiet
        }
        val ws = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val hs = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        Perf.time("editor laid out ahead") {
            ed.measure(ws, hs)
            ed.layout(0, 0, width, height)
        }
        when {
            !stillWaiting(ed) -> readying = false
            pass < 3 -> layOutAhead(ed, pass + 1)
            else -> {
                // Anything still waiting is laid out once it's on screen.
                Perf.report?.let { r -> r("editor still waiting: " + waiting(ed).take(6).joinToString(), 0f) }
                forceTree(ed)
                readying = false
            }
        }
    }

    /** Debug builds: the kinds of view that keep asking to be laid out again (for the slow-work log). */
    private fun waiting(v: View, out: ArrayList<String> = ArrayList()): List<String> {
        if (v.visibility == View.GONE) return out
        var below = false
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) if (v.getChildAt(i).isLayoutRequested) below = true
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) waiting(v.getChildAt(i), out)
        if (v.isLayoutRequested && !below) out.add(v.javaClass.simpleName.ifEmpty { v.javaClass.name.substringAfterLast('.') })
        return out
    }

    /** Whether anything in [v] asked to be laid out again; each one's parents are told too, so the next pass reaches it. */
    private fun stillWaiting(v: View): Boolean {
        // Hidden parts are never laid out, so they always look as if they're waiting: they're laid out when they show.
        if (v.visibility == View.GONE) return false
        var any = false
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) if (stillWaiting(v.getChildAt(i))) any = true
        if (v.isLayoutRequested) { any = true; v.requestLayout() }
        return any
    }

    private fun forceTree(v: View) {
        v.forceLayout()
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) forceTree(v.getChildAt(i))
    }

    // ---- Glass: in from the row, and back into it ----

    /** [v]'s place in this screen at rest (whatever is moving it or the page right now). */
    private fun restOf(v: View): android.graphics.Rect {
        rest.set(0, 0, v.width, v.height)
        offsetDescendantRectToMyCoords(v, rest)
        return rest
    }

    /** Where the tile and the name are in the row, as moves from where they sit at rest here. */
    private fun measureHeroes() {
        val r = from ?: return
        val me = IntArray(2)
        getLocationOnScreen(me)
        heroTile?.let { t ->
            val at = restOf(t)
            tileAt[0] = r.left - (me[0] + at.left)
            tileAt[1] = r.top - (me[1] + at.top)
            tileAt[2] = r.width() / t.width.coerceAtLeast(1)
        }
        heroTitle?.let { t ->
            val at = restOf(t)
            val row = (under as? ListScreen)?.wordsOf(id)
            t.row = row
            // Shrunk to the row's size, with the name's baseline on the row's (lower when it's alone).
            val small = 16.5f * d / t.title.textSize
            val base = r.top + (if (row?.twoLines != false) 20 else 28) * d
            titleAt[0] = r.right + 14 * d - (me[0] + at.left)
            titleAt[1] = base - t.nameBase() * small - (me[1] + at.top)
            titleAt[2] = small
        }
    }

    private fun hero(v: View, at: FloatArray, p: Float) {
        val u = 1f - p
        v.pivotX = 0f
        v.pivotY = 0f
        v.translationX = at[0] * u
        v.translationY = at[1] * u
        val s = 1f + (at[2] - 1f) * u
        v.scaleX = s
        v.scaleY = s
    }

    /** Puts everything where it is for how open it is and how far it's pulled. */
    private fun frame() {
        val p = presence.value
        val q = p.coerceIn(0f, 1f)
        under?.let { Motion.frost(it, q * (1f - 0.55f * pull)) }
        // Pulled by a back gesture or a swipe, the page shrinks a little and follows.
        val ps = 1f - 0.07f * pull
        page.pivotX = width / 2f
        page.pivotY = height * 0.6f
        page.scaleX = ps
        page.scaleY = ps
        page.translationX = lean
        page.translationY = drag
        // Everything but the header comes closer as it fades in, each a beat after the one above it.
        for ((i, v) in fading.withIndex()) {
            val a = ((q - 0.08f - 0.03f * i) / 0.6f).coerceIn(0f, 1f)
            v.alpha = a
            val s = 0.94f + 0.06f * a
            v.scaleX = s
            v.scaleY = s
            v.translationY = 16 * d * (1f - a)
        }
        page.frostAlpha(page.dock.alpha)
        heroTile?.let { hero(it, tileAt, p) }
        heroTitle?.let { hero(it, titleAt, p) }
        // The row's tile and words lift out (these are them now). On the way the words melt from the
        // row's lettering into the page's, in the same place and size, and back as they land.
        val w = ((p - 0.08f) / 0.64f).coerceIn(0f, 1f)
        heroTitle?.set(q, w * w * (3f - 2f * w), titleAt[2])
        (under as? ListScreen)?.lift(id, 1f - q)
        glow?.level = q
    }

    private fun runPresence(done: () -> Unit = {}) {
        presenceRun?.cancel()
        presenceRun = Motion.run(this, presence, { frame() }, done)
    }

    /** The tile and name fly beyond the header's own edges, so nothing on the way clips them. */
    private fun unclip(v: View?) {
        var g = v?.parent
        while (g is android.view.ViewGroup && g !== page.scroll) {
            g.clipChildren = false
            g.clipToPadding = false
            g = g.parent
        }
    }

    private fun comeIn() {
        unclip(heroTile)
        unclip(heroTitle)
        measureHeroes()
        presence.snap(0f)
        frame()
        presence.to(1f)
        runPresence { readyLater() }
    }

    override fun leave(done: () -> Unit) {
        leaving = true
        ring?.close()
        menu?.close()
        pullRun?.cancel()
        unclip(heroTile)
        unclip(heroTitle)
        measureHeroes()
        // Back into the row without a bounce; any pull lets go along the way.
        val p0 = presence.value.coerceAtLeast(0.001f)
        val pull0 = pull
        val lean0 = lean
        val drag0 = drag
        presence = Motion.settle(presence.value)
        presence.to(0f)
        presenceRun?.cancel()
        presenceRun = Motion.run(this, presence, { v ->
            val k = (v / p0).coerceIn(0f, 1f)
            pull = pull0 * k
            lean = lean0 * k
            drag = drag0 * k
            frame()
        }) { landed(); done() }
    }

    /** Back in its row: the row shows its own tile and name again. */
    private fun landed() { if (glass) (under as? ListScreen)?.lift(null, 1f) }

    override fun onDetachedFromWindow() {
        landed()
        super.onDetachedFromWindow()
    }

    override fun backPull(p: Float, fromLeft: Boolean) {
        if (leaving) return
        pullRun?.cancel()
        pull = p
        lean = (if (fromLeft) 1f else -1f) * p * width * 0.05f
        drag = 0f
        frame()
    }

    override fun backSettle() {
        if (leaving) return
        val pull0 = pull
        val lean0 = lean
        val drag0 = drag
        val s = Motion.sheet(1f)
        s.to(0f)
        pullRun?.cancel()
        pullRun = Motion.run(this, s, { v ->
            pull = pull0 * v
            lean = lean0 * v
            drag = drag0 * v
            frame()
        })
    }

    /** Edit grows the frosted dock up into the editor, over this page ([held]: under your thumb, as you swipe up). */
    private fun edit(held: Boolean = false): EditorScreen? {
        val item = Session.data?.byId(id) ?: return null
        val made = ready?.takeIf { readyFor == item.updated && it.parent == null }
        ready = null
        val ed = made ?: Perf.time("editor made now") { EditorScreen(host, id, item.kind, grow = dockRect(), held = held) }
        if (held) ed.hold()
        Perf.time("editor pushed") { host.push(ed) }
        return ed
    }

    /** For the screenshots: Edit, as if the pencil were tapped. */
    fun demoEdit() = edit()

    /** For the screenshots: swiped [k] of the way up into the editor, thumb still down. */
    fun demoRaise(k: Float) { (raising ?: edit(held = true).also { raising = it })?.follow(k) }

    /** For the screenshots: held part-way open over the list ([p] 0 to 1). */
    fun demoAt(p: Float) { presenceRun?.cancel(); presence.snap(p); frame() }

    /** Where the dock is on screen (the editor grows out of it). */
    /** Where the tile's top is on screen (the editor grows its own header from here). */
    fun tileTop(): Float? {
        val t = heroTile ?: return null
        val a = IntArray(2)
        t.getLocationOnScreen(a)
        return a[1].toFloat()
    }

    fun dockRect(): android.graphics.RectF {
        val a = IntArray(2)
        page.dock.getLocationOnScreen(a)
        return android.graphics.RectF(a[0].toFloat(), a[1].toFloat(), (a[0] + page.dock.width).toFloat(), (a[1] + page.dock.height).toFloat())
    }

    /** A tap here, above the name, is on nothing: it puts the page back. */
    private fun aboveHeader(y: Float): Boolean {
        val h = head ?: return false
        return y < restOf(h).top + h.paddingTop * 0.6f + drag
    }

    /** A finger is on the page: work done ahead waits until it lifts. */
    private var touching = false

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> touching = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
        }
        return super.dispatchTouchEvent(e)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (leaving || ring != null || menu != null || host.top() !== this) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; downAt = e.eventTime; dragging = false; raisingNow = false
                vt?.recycle()
                vt = android.view.VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dy = e.y - downY
                val upright = abs(dy) > abs(e.x - downX) * 1.3f
                // Swiping down, when there's nothing above to scroll back to, pulls the page away.
                if (glass && dy > slop && upright && !page.scroll.canScrollVertically(-1)) {
                    dragging = true
                    downY = e.y
                    pullRun?.cancel()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                // Swiping up, with nothing further down to scroll to, starts editing.
                if (dy < -slop && upright && !page.scroll.canScrollVertically(1) && Session.data?.byId(id) != null) {
                    raisingNow = true
                    downY = e.y
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                val tap = abs(e.x - downX) < slop && abs(e.y - downY) < slop && e.eventTime - downAt < 400
                if (glass && tap && aboveHeader(e.y)) { host.pop(); return true }
            }
        }
        return false
    }

    /** Swiping up: how far along the editor is, for how far your thumb has gone (all the way at 40% of the screen). */
    private fun raise(e: MotionEvent) = Perf.time("swipe to edit") { raiseNow(e) }

    private fun raiseNow(e: MotionEvent) {
        val up = (downY - e.y).coerceAtLeast(0f)
        val k = (up / (height * 0.4f)).coerceIn(0f, 1f)
        val ed = raising ?: (if (up > 0f) edit(held = true).also { raising = it } else null) ?: return
        ed.follow(k)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (raisingNow) {
            vt?.addMovement(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> raise(e)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    raisingNow = false
                    vt?.computeCurrentVelocity(1000)
                    val vy = vt?.yVelocity ?: 0f
                    vt?.recycle()
                    vt = null
                    val ed = raising
                    raising = null
                    if (ed != null) {
                        // Far enough, or flicked: it opens the rest of the way. Otherwise it folds back.
                        val go = e.actionMasked == MotionEvent.ACTION_UP && (ed.followed > 0.25f || vy < -900 * d) && vy < 600 * d
                        ed.release(go, -vy / (height * 0.4f))
                    }
                }
            }
            return true
        }
        if (!glass) return super.onTouchEvent(e)
        if (!dragging || leaving) return true
        vt?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                drag = (e.y - downY).coerceAtLeast(0f)
                pull = (drag / (height * 0.6f)).coerceIn(0f, 1f)
                frame()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                vt?.computeCurrentVelocity(1000)
                val vy = vt?.yVelocity ?: 0f
                vt?.recycle()
                vt = null
                if (e.actionMasked == MotionEvent.ACTION_UP && (drag > 110 * d || vy > 900 * d)) host.pop() else backSettle()
            }
        }
        return true
    }

    /** The dock's filled button: the thing you most often want from this kind of item. */
    private fun primary(it: Item): Pair<String?, () -> Unit> {
        it.login?.let { l ->
            if (l.password.isNotEmpty()) return "Copy password" to { Clip.copy(context, "Password", l.password); host.copied("Password", inPlace = true); used() }
            if (l.username.isNotEmpty()) return "Copy username" to { Clip.copy(context, "Username", l.username, sensitive = false); host.note("Username copied"); used() }
        }
        it.card?.let { c -> if (c.number.isNotEmpty()) return "Copy number" to { Clip.copy(context, "Card number", c.number); host.copied("Number", inPlace = true); used() } }
        if (it.kind == Kind.NOTE && it.notes.isNotEmpty()) return "Copy note" to { Clip.copy(context, "Note", it.notes); host.copied("Note", inPlace = true); used() }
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
            // The page has just been redrawn with the star: it pops once it's in place.
            if (it.favorite) post { starPop() }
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

    /**
     * A tap on More opens a small menu out of the button, to tap (Move to Trash is held there); holding
     * More opens the ring instead, to slide to.
     */
    private fun openMore(v: View) {
        if (menu != null) return
        val it = item() ?: return
        val rows = moreActions(it).map { a ->
            MenuPop.Row(a.label, a.glyph, if (a.glyph == Glyphs.G.STAR || a.glyph == Glyphs.G.STAR_FILLED) Retro.MUSTARD else a.accent,
                a.armMs) { a.run() }
        }
        lateinit var m: MenuPop
        m = MenuPop(context, v, rows, { s -> host.note(s) }) {
            if (menu === m) { menu = null; Motion.blurBehind(page, false) }
        }
        menu = m
        Motion.blurBehind(page, true)
        m.open(this)
    }

    /** For the screenshots: More's menu, open. */
    fun demoMore() {
        fun find(g: android.view.ViewGroup): View? {
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                if (c is RoundButton && c.glyph == Glyphs.G.MORE) return c
                if (c is android.view.ViewGroup) find(c)?.let { return it }
            }
            return null
        }
        find(page.dock)?.let { openMore(it) }
    }

    /** For the screenshots: the first secret, [at] seconds into decoding itself. */
    fun demoReveal(at: Float) {
        fun find(g: android.view.ViewGroup): SecretText? {
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                if (c is SecretText) return c
                if (c is android.view.ViewGroup) find(c)?.let { return it }
            }
            return null
        }
        find(col)?.demo(at)
    }

    /** For the screenshots: More's menu with Move to Trash part-way through a hold. */
    fun demoMoreHold(v: Float) { menu?.demoHold(v) }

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
        // Over the list, the glass is a touch clearer, so the blurred list tints it.
        g.background = if (glass) Glass(22 * d, d, Retro.withAlpha(Retro.SHEET, 0.8f)) else Glass(22 * d, d)
        g.clipToOutline = true
        g.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, 22 * d)
        }
        panes.add(g)
        return g
    }

    private fun divider() = View(context).apply { setBackgroundColor(Retro.withAlpha(Retro.INK, 0.07f)) }

    /** One field in a pane: its caption, the value under it (and a note), something on the right. */
    private fun rowView(caption: String, content: View, extra: View? = null, note: String? = null, h: Int = Ui.WRAP,
                        noteColor: Int = Retro.ORANGE): Pair<LinearLayout, TextView> {
        val r = Ui.hbox(context)
        r.setPadding((18 * d).toInt(), (11 * d).toInt(), (10 * d).toInt(), (11 * d).toInt())
        r.minimumHeight = (62 * d).toInt()
        val words = Ui.vbox(context)
        val cap = Ui.label(context, caption)
        words.addView(cap)
        words.addView(content, Ui.lp(h = h, top = (2 * d).toInt()))
        if (note != null) words.addView(Ui.text(context, note, 13f, Fonts.body, noteColor), Ui.lp(top = (4 * d).toInt()))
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
     * Copied: the row's caption says so for a moment, and the row glows mustard and fades back. No note
     * at the bottom: it's said where you looked (a secret's countdown ring sits above the dock).
     */
    private fun copiedHere(r: View, cap: TextView, caption: String, sensitive: Boolean) {
        // A secret: the clipboard pill's ring counts down to its clearing, above the dock.
        if (sensitive) host.copied(caption.substringBefore(" ·").replaceFirstChar { it.uppercase() }, inPlace = true)
        (cap.tag as? Runnable)?.let { cap.removeCallbacks(it) }
        cap.text = "Copied".uppercase()
        cap.setTextColor(Retro.MUSTARD)
        val back = Runnable { cap.text = caption.uppercase(); cap.setTextColor(Retro.DIM) }
        cap.tag = back
        cap.postDelayed(back, 1800)
        val glow = android.graphics.drawable.ColorDrawable(Retro.withAlpha(Retro.MUSTARD, 0.16f))
        r.foreground = glow
        android.animation.ObjectAnimator.ofInt(glow, "alpha", 255, 0).apply { duration = 700; startDelay = 120 }.start()
    }

    private fun field(caption: String, value: String, sensitive: Boolean = true, copy: Boolean = true, multiline: Boolean = false,
                      extra: View? = null, note: String? = null, noteColor: Int = Retro.ORANGE): View {
        val t = Ui.text(context, value, 16.5f, Fonts.body)
        if (!multiline) { t.isSingleLine = true; t.ellipsize = android.text.TextUtils.TruncateAt.END }
        val (r, cap) = rowView(caption, t, extra, note, noteColor = noteColor)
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

    /**
     * Dots until you hold it (they ripple while you do, then the secret decodes itself); tap copies;
     * tap twice and it's shown big, to type on something else ([BigTypeScreen]). It folds back into
     * dots after 10 seconds.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun secretField(caption: String, value: String, display: (String) -> String = { it }): View {
        val t = SecretText(context, display(value), value.length.coerceIn(8, 14))
        val label = "$caption · hold to see"
        val (p, cap) = rowView(label, t)
        val hide = Runnable { t.show(false) }
        var revealed = false
        val reveal = Runnable {
            revealed = true
            Buzz.buzz(p, Buzz.Kind.LONG)
            t.show(true)
            t.removeCallbacks(hide)
            t.postDelayed(hide, 10_000)
        }
        val vc = android.view.ViewConfiguration.get(context)
        var tappedAt = 0L
        var tapX = 0f
        var tapY = 0f
        var twice = false
        p.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val near = Math.hypot((e.x - tapX).toDouble(), (e.y - tapY).toDouble()) < vc.scaledDoubleTapSlop
                    twice = tappedAt > 0L && e.eventTime - tappedAt <= android.view.ViewConfiguration.getDoubleTapTimeout() && near
                    tappedAt = 0L
                    if (twice) {
                        // The first tap copied it; you meant to look, so that copy is taken back.
                        Clip.wipe(context)
                        (cap.tag as? Runnable)?.let { cap.removeCallbacks(it); it.run() }
                        showBig(caption, value, t)
                        return@setOnTouchListener true
                    }
                    revealed = false
                    v.isPressed = true
                    if (!t.shown) t.ripple(true)
                    v.postDelayed(reveal, 420)
                }
                MotionEvent.ACTION_UP -> {
                    if (twice) { twice = false; return@setOnTouchListener true }
                    v.removeCallbacks(reveal)
                    v.isPressed = false
                    t.ripple(false)
                    if (!revealed) {
                        Buzz.buzz(v, Buzz.Kind.CONFIRM)
                        Clip.copy(context, caption, value)
                        copiedHere(p, cap, label, true)
                        used()
                        tappedAt = e.eventTime
                        tapX = e.x
                        tapY = e.y
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(reveal)
                    v.isPressed = false
                    t.ripple(false)
                }
            }
            true
        }
        return p
    }

    /** [value] shown big over this page, its characters flying out of [t] (where it sits on this page). */
    private fun showBig(caption: String, value: String, t: SecretText?) {
        Session.checkExpiry(context)
        if (!Session.unlocked || value.isEmpty() || host.top() !== this) return
        val it = item() ?: return
        Buzz.buzz(this, Buzz.Kind.LONG)
        host.push(BigTypeScreen(host, it.name.ifEmpty { "Untitled" }, caption, value, t?.takeIf { v -> v.isAttachedToWindow }?.from(value)))
    }

    /** For the screenshots: the password shown big. */
    fun demoBig() {
        val l = item()?.login ?: return
        fun find(g: android.view.ViewGroup): SecretText? {
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                if (c is SecretText) return c
                if (c is android.view.ViewGroup) find(c)?.let { return it }
            }
            return null
        }
        showBig("Password", l.password, find(col))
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

/**
 * A secret on the item page, drawn: [dots] dots until it's shown. Held, the dots ripple left to
 * right; shown, each character flickers through a few others and lands in order, quickly, lit in the
 * accent first, with digits in teal and symbols in orange so they're easy to tell apart. Hiding
 * folds the characters back into dots.
 */
class SecretText(ctx: Context, private val value: String, private val dots: Int) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val size = 17f * d
    private val paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.mono; textSize = size }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clock = Motion.Clock()
    private val one = CharArray(1)
    private val seeds = IntArray(value.length)
    private val pool = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789#$%&*+=?@"
    /** Whether the characters are showing (or on their way). */
    var shown = false
        private set
    private var rippling = false
    private var rippleT = 0f
    /** Seconds since it last started showing or hiding. */
    private var t = 9f
    private val n = value.length
    private val step = minOf(0.024f, 0.28f / n.coerceAtLeast(1))
    private val hideStep = minOf(0.012f, 0.12f / n.coerceAtLeast(1))

    /** Where the characters of [raw] sit right now (it may be shown with spaces added), for the big view to fly them out of. */
    fun from(raw: String): BigType.From {
        val at = IntArray(2)
        getLocationInWindow(at)
        val cw = paint.measureText("M")
        val xs = FloatArray(raw.length)
        var j = 0
        for (i in raw.indices) {
            while (j < value.length - 1 && value[j] != raw[i]) j++
            xs[i] = at[0] + j.coerceAtMost(maxOf(0, value.length - 1)) * cw
            j++
        }
        return BigType.From(xs, at[1] + height / 2f + paint.textSize * 0.34f, paint.textSize)
    }

    fun show(on: Boolean) {
        if (on == shown) return
        shown = on
        rippling = false
        t = 0f
        val r = java.util.Random()
        for (i in seeds.indices) seeds[i] = r.nextInt(pool.length)
        clock.rest()
        postInvalidateOnAnimation()
    }

    private var frozen = false

    /** For the screenshots: shown, held still [at] seconds in. */
    fun demo(at: Float) { shown = true; t = at; frozen = true; for (i in seeds.indices) seeds[i] = i * 5; invalidate() }

    /** The finger is down: the dots ripple, ready to open. */
    fun ripple(on: Boolean) {
        if (on == rippling || shown) return
        rippling = on
        rippleT = 0f
        clock.rest()
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(MeasureSpec.getSize(w), (paint.fontSpacing + 4 * d).toInt())

    private fun finalColor(ch: Char) = when {
        ch.isDigit() -> Retro.blend(Retro.INK, Retro.TEAL, 0.7f)
        ch.isLetter() || ch == ' ' -> Retro.INK
        else -> Retro.blend(Retro.INK, Retro.ORANGE, 0.7f)
    }

    private fun ease(x: Float): Float { val k = x.coerceIn(0f, 1f); return 1f - (1f - k) * (1f - k) * (1f - k) }

    override fun onDraw(c: Canvas) {
        val dt = clock.dt()
        var moving = false
        if (rippling) { rippleT += dt; moving = rippleT < 0.6f }
        if (t < 2f && !frozen) t += dt
        // Long secrets get smaller to fit, down to about two thirds.
        val full = paint.measureText("M") * (size / paint.textSize)
        paint.textSize = (size * (width / (full * n.coerceAtLeast(1))).coerceAtMost(1f)).coerceAtLeast(size * 0.64f)
        val cw = paint.measureText("M")
        val dotW = full
        val cy = height / 2f
        val base = cy + paint.textSize * 0.34f
        val accent = Retro.MUSTARD
        c.save()
        c.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        val cells = maxOf(n, dots)
        for (i in 0 until cells) {
            // How far this cell has gone between dot and character, and whether it's still flickering.
            val local = t - i * step
            val dotK: Float
            val charK: Float
            val landK: Float
            if (shown) {
                dotK = 1f - (local / 0.07f).coerceIn(0f, 1f)
                charK = (local / 0.05f).coerceIn(0f, 1f)
                landK = ((local - 0.11f) / 0.12f).coerceIn(0f, 1f)
                if (local < 0.24f) moving = true
            } else {
                val k = ((t - i * hideStep) / 0.1f).coerceIn(0f, 1f)
                dotK = k
                charK = 1f - k
                landK = 1f
                if (k < 1f) moving = true
            }
            if (i < dots && dotK > 0f) {
                var lift = 0f
                if (rippling && !shown) {
                    val w = ((rippleT - i * (0.3f / dots)) / 0.16f)
                    if (w in 0f..1f) lift = 3f * d * kotlin.math.sin(Math.PI * w).toFloat()
                }
                dotPaint.color = Retro.withAlpha(Retro.blend(Retro.INK, accent, if (lift > 0f) 0.6f else 0f), dotK)
                c.drawCircle(i * dotW + dotW / 2f, cy - lift, 2.7f * d * (0.4f + 0.6f * dotK), dotPaint)
            }
            if (i < n && charK > 0f) {
                val real = value[i]
                val ch = if (shown && landK <= 0f) pool[(seeds[i] + ((t * 1000f).toInt() / 36) * 7) % pool.length] else real
                if (ch == ' ') continue
                val col = if (shown && landK < 1f) Retro.blend(accent, finalColor(real), landK) else finalColor(real)
                paint.color = Retro.withAlpha(col, charK * (if (shown && landK <= 0f) 0.75f else 1f))
                one[0] = ch
                val drop = if (shown) -3f * d * (1f - ease(landK)) else 0f
                c.drawText(one, 0, 1, i * cw, base + drop, paint)
            }
        }
        c.restore()
        if (moving) postInvalidateOnAnimation() else clock.rest()
    }
}

/** The code itself, redrawn when it changes. */
class CodeText(ctx: Context, private val totp: Totp) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.mono; textSize = 32f * d; color = Retro.INK; letterSpacing = 0.06f }
    /** The code on screen, and the one rolling away when it changes. */
    private var shown = ""
    private var from = ""
    /** Each digit's roll (0 = the old one, 1 = the new), left to right a beat apart, like an odometer. */
    private val rolls = Array(10) { Motion.pop(1f) }
    private val clock = Motion.Clock()
    private var rolling = false
    private val tick = Runnable { invalidate() }

    private fun grouped(code: String) = if (code.length == 6) code.substring(0, 3) + " " + code.substring(3) else code

    override fun onDraw(c: Canvas) {
        val now = System.currentTimeMillis()
        val code = grouped(totp.code(now))
        if (shown.isEmpty()) shown = code
        if (code != shown) {
            from = shown
            shown = code
            val at = clock.nowMs
            clock.rest()
            var n = 0
            for (i in shown.indices) {
                if (i >= rolls.size) break
                rolls[i].snap(if (from.getOrNull(i) == shown[i]) 1f else 0f)
                if (shown[i] != ' ') { rolls[i].to(1f, n * 45L, at); n++ }
            }
            rolling = true
        }
        // Warms toward brick over its last 6 seconds.
        val left = (totp.period - (now / 1000.0) % totp.period).toFloat()
        p.color = Retro.blend(Retro.INK, Retro.BRICK, ((6f - left) / 6f).coerceIn(0f, 1f) * 0.5f)
        val base = height / 2f + p.textSize * 0.36f
        val h = p.textSize * 1.15f
        var x = 0f
        var moving = false
        val dt = if (rolling) clock.dt() else 0f
        for (i in shown.indices) {
            val ch = shown[i]
            val w = p.measureText(shown, i, i + 1)
            val r = rolls.getOrNull(i)
            if (r != null && rolling && r.step(dt, clock.nowMs)) moving = true
            val k = r?.value ?: 1f
            val old = from.getOrNull(i)
            if (k >= 1f && kotlin.math.abs(k - 1f) < 0.001f || old == null || old == ch) {
                c.drawText(shown, i, i + 1, x, base, p)
            } else {
                // The old digit rolls up and out as the new one comes up from below.
                c.save()
                c.clipRect(x - 2 * d, base - p.textSize, x + w, base + p.textSize * 0.3f)
                val a = p.alpha
                p.alpha = (a * (1f - k).coerceIn(0f, 1f)).toInt()
                c.drawText(from, i, i + 1, x, base - h * k, p)
                p.alpha = (a * k.coerceIn(0f, 1f)).toInt()
                c.drawText(shown, i, i + 1, x, base + h * (1f - k), p)
                p.alpha = a
                c.restore()
            }
            x += w
        }
        rolling = moving
        if (!isShown) return
        if (rolling) postInvalidateOnAnimation()
        else {
            // A redraw for the next second (more often while it warms), never more than it needs.
            removeCallbacks(tick)
            postDelayed(tick, if (left < 6.5f) 120L else 500L)
        }
    }
}

/**
 * The item page's name and the line under it, which can also draw the row's own words ([row]: the
 * list's lettering, its username line) over them while they fly. [set] puts them [flown] of the way
 * from the row's layout to the page's, [melted] from the row's lettering to the page's: the two sit
 * in the same place at the same size, so the one becomes the other with nothing jumping.
 */
@SuppressLint("ViewConstructor")
class MorphWords(ctx: Context, val title: TextView, val sub: TextView) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density
    var row: RowWords? = null
    private var flown = 1f
    private var melted = 1f
    private var small = 1f
    private val namePaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; color = Retro.INK }
    private val subPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; color = Retro.DIM }
    private val warnPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; color = Retro.ORANGE }

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        addView(title)
        addView(sub, Ui.lp(top = (2 * d).toInt()))
    }

    /** Where the name's (first) baseline sits, at rest. */
    fun nameBase() = title.top + title.baseline.toFloat()
    private fun subBase() = sub.top + sub.baseline.toFloat()

    /** [scale] is how small the whole box is drawn at the row (the row's name size over the page's). */
    fun set(flown: Float, melted: Float, scale: Float) {
        this.flown = flown.coerceIn(0f, 1f)
        this.melted = melted.coerceIn(0f, 1f)
        small = if (scale > 0f) scale else 1f
        title.alpha = this.melted
        // The lines say different things, so they take turns rather than blur together: the row's
        // goes in the first part of the way, the page's comes in after.
        sub.alpha = ease((this.flown - 0.36f) / 0.4f)
        // The page's line rides where the row's line is, at its size, until they're one.
        val y = subY()
        sub.pivotX = 0f
        sub.pivotY = sub.baseline.toFloat()
        val k = subSize() / sub.textSize.coerceAtLeast(1f)
        sub.scaleX = k
        sub.scaleY = k
        sub.translationY = y - subBase()
        invalidate()
    }

    private fun lerp(a: Float, b: Float, t: Float) = if (t >= 1f) b else a + (b - a) * t
    private fun ease(t: Float): Float { val k = t.coerceIn(0f, 1f); return k * k * (3f - 2f * k) }
    /** The row's line is 19dp under its name at the row's size; the page's sits under its title. */
    private fun subY() = lerp(nameBase() + 19 * d / small, subBase(), flown)
    private fun subSize() = lerp(13.5f * d / small, sub.textSize, flown)

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        val r = row ?: return
        val a = 1f - melted
        if (a <= 0.004f) return
        val x = title.left.toFloat()
        namePaint.textSize = 16.5f * d / small
        namePaint.color = Retro.withAlpha(Retro.INK, a)
        c.drawText(r.name, x, nameBase(), namePaint)
        if (!r.twoLines) return
        val sa = 1f - ease((flown - 0.04f) / 0.34f)
        if (sa <= 0.004f) return
        val size = subSize()
        // It sinks a little as it goes.
        val y = subY() + 6 * d / small * (1f - sa)
        var sx = x
        if (r.warn.isNotEmpty()) {
            warnPaint.textSize = size
            warnPaint.color = Retro.withAlpha(Retro.ORANGE, sa)
            c.drawText(r.warn, sx, y, warnPaint)
            sx += warnPaint.measureText(r.warn)
        }
        subPaint.textSize = size
        subPaint.color = Retro.withAlpha(Retro.DIM, sa)
        c.drawText(r.sub, sx, y, subPaint)
    }
}
