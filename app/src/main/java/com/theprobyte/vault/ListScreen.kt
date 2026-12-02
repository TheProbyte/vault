package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.Editable
import android.text.TextPaint
import android.text.TextUtils
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Home. Everything you press is at the bottom, in reach of your thumb: the search pill, the chips for
 * kinds and folders, Settings and + . The list sits low, favorites first and then A–Z, with a letter
 * rail along the right edge for long lists. Tap a row for its details; hold it and copies bloom out
 * around your thumb. Hold + for a new card, note, or the generator.
 */
@SuppressLint("ViewConstructor")
class ListScreen(host: MainActivity, private val reveal: Boolean = false) : Screen(host) {

    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)
    private val search: EditText = Ui.input(context, "Search")
    private val rows = RowsView(context)
    private val rail = AlphaRail(context)
    private val head = Ui.vbox(context)
    private val count = Ui.text(context, "", 13f, Fonts.body, Retro.DIM)
    private val empty = Ui.vbox(context)
    private val chipBox = FrameLayout(context)
    private var filter = 0
    private var filterNames = listOf<String>()
    private var seen = -1
    private var ring: ThumbRing? = null
    private var revealed = false

    init {
        // The top is only for looking: the name and how much is in here.
        head.addView(Ui.title(context, "Vault", 34f))
        head.addView(count, Ui.lp(top = (2 * d).toInt()))
        head.setPadding((6 * d).toInt(), (28 * d).toInt(), 0, (14 * d).toInt())
        page.content.addView(head, Ui.lp())
        empty.gravity = Gravity.CENTER
        page.content.addView(empty, Ui.lp())
        page.content.addView(rows, Ui.lp())
        page.content.setPadding((12 * d).toInt(), 0, (30 * d).toInt(), (6 * d).toInt())

        // The dock: chips, then Settings · search · +.
        page.dock.addView(chipBox, Ui.lp(bottom = (10 * d).toInt()))
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.GEAR) { host.push(SettingsScreen(host)) })
        search.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        search.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        val clear = Ui.link(context, "Clear", Retro.DIM) { search.setText(""); host.hideKeyboard() }
        clear.visibility = View.GONE
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                clear.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                refill()
                page.scroll.post { page.scroll.fullScroll(View.FOCUS_DOWN) }
            }
        })
        search.setOnEditorActionListener { _, _, _ -> host.hideKeyboard(); true }
        val sp = Ui.pill(context, null, search, clear)
        sp.minimumHeight = (52 * d).toInt()
        bar.addView(sp, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt(); rightMargin = (10 * d).toInt() })
        val plus = RoundButton(context, Glyphs.G.PLUS, filled = true) { addNew(Kind.LOGIN) }
        Hold.attach(plus) { x, y -> openNewRing(x, y) }
        bar.addView(plus)
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))

        // The letter rail along the right edge, in the lower part of the screen where a thumb reaches.
        addView(rail, LayoutParams((30 * d).toInt(), Ui.WRAP, Gravity.END or Gravity.BOTTOM))
        page.dock.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ -> placeRail(bottom - top) }
        rail.onLetter = { l ->
            val y = rows.topOf(l)
            // smoothScrollTo takes over from a fling that's still coasting (a plain scrollTo would be
            // overridden by it until it stopped), so the rail works mid-scroll too.
            if (y >= 0) page.scroll.smoothScrollTo(0, rows.top + page.content.top + y - (8 * d).toInt())
        }

        rows.onTap = { host.push(DetailScreen(host, it.id)) }
        rows.onHold = { item, x, y -> openItemRing(item, x, y) }
        rows.onHoldMove = { x, y, up -> ring?.track(x, y, up) }
    }

    private fun placeRail(dockH: Int) {
        val lp = rail.layoutParams as LayoutParams
        val h = (height * 0.55f).toInt().coerceAtLeast((240 * d).toInt())
        if (lp.height != h || lp.bottomMargin != dockH) {
            lp.height = h
            lp.bottomMargin = dockH
            rail.layoutParams = lp
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        post { placeRail(page.dock.height) }
    }

    override fun onShown() {
        if (reveal && !revealed) {
            revealed = true
            Motion.develop(page)
        }
        if (seen == Session.version) return
        val first = seen == -1
        seen = Session.version
        buildChips()
        refill()
        // A long list opens at the bottom, where the dock and your thumb are.
        if (first) page.scroll.post { page.scroll.fullScroll(View.FOCUS_DOWN) }
    }

    override fun onBack(): Boolean {
        ring?.let { it.close(); return true }
        if (search.text.isNotEmpty()) { search.setText(""); return true }
        return false
    }

    private fun addNew(k: Kind) = host.push(EditorScreen(host, null, k))

    private fun buildChips() {
        val data = Session.data ?: return
        val live = data.live()
        val names = ArrayList<String>()
        names.add("All")
        names.add("Logins")
        if (live.any { it.kind == Kind.CARD }) names.add("Cards")
        if (live.any { it.kind == Kind.NOTE }) names.add("Notes")
        if (live.any { it.kind == Kind.IDENTITY }) names.add("Identities")
        names.addAll(live.map { it.folder }.filter { it.isNotEmpty() }.distinct().sorted())
        val prev = filterNames.getOrNull(filter)
        filterNames = names
        filter = names.indexOf(prev).coerceAtLeast(0)
        chipBox.removeAllViews()
        if (live.isEmpty()) return
        chipBox.addView(Ui.pills(context, names, filter) { filter = it; refill(); page.scroll.post { page.scroll.fullScroll(View.FOCUS_DOWN) } })
    }

    private fun refill() {
        val data = Session.data ?: return
        val q = search.text.toString().trim().lowercase()
        val f = filterNames.getOrNull(filter) ?: "All"
        val live = data.live()
        val list = live.filter { i ->
            val kindOk = when (f) {
                "All" -> true
                "Logins" -> i.kind == Kind.LOGIN
                "Cards" -> i.kind == Kind.CARD
                "Notes" -> i.kind == Kind.NOTE
                "Identities" -> i.kind == Kind.IDENTITY
                else -> i.folder == f
            }
            kindOk && (q.isEmpty() || i.name.lowercase().contains(q) || i.username.lowercase().contains(q) ||
                i.login?.uris?.any { it.value.lowercase().contains(q) } == true)
        }.sortedWith(compareBy({ it.name.lowercase() }, { it.username.lowercase() }))
        val entries = ArrayList<RowsView.Entry>()
        val favs = list.filter { it.favorite }
        if (favs.isNotEmpty() && q.isEmpty()) {
            entries.add(RowsView.Entry("Favorites", null))
            for (i in favs) entries.add(RowsView.Entry(null, i))
        }
        var letter = ""
        val letters = ArrayList<String>()
        for (i in list) {
            if (i.favorite && q.isEmpty()) continue
            val l = i.name.firstOrNull()?.uppercaseChar()?.takeIf { it.isLetter() }?.toString() ?: "#"
            if (l != letter) { letter = l; letters.add(l); entries.add(RowsView.Entry(l, null)) }
            entries.add(RowsView.Entry(null, i))
        }
        rows.set(entries)
        rail.set(if (q.isEmpty() && list.size > 25) letters else emptyList())
        count.setTextColor(if (Session.demo) Retro.MUSTARD else Retro.DIM)
        if (Session.demo) { count.text = "Demo vault · nothing here is real · lock to leave"; } else count.text = when (live.size) {
            0 -> "Empty"
            1 -> "1 item"
            else -> "${live.size} items"
        } + if (q.isNotEmpty() || f != "All") " · ${list.size} shown" else ""

        empty.removeAllViews()
        if (live.isEmpty()) {
            empty.addView(Dial(context).apply { keyhole = true }, LinearLayout.LayoutParams((120 * d).toInt(), (120 * d).toInt()).apply { bottomMargin = (20 * d).toInt() })
            empty.addView(Ui.text(context, "Nothing here yet", 24f, Fonts.display), Ui.lp(Ui.WRAP))
            empty.addView(Ui.text(context, "Bring everything over from Bitwarden, or tap + to add a login.", 15f, Fonts.body, Retro.DIM)
                .apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, top = (6 * d).toInt(), bottom = (18 * d).toInt()))
            empty.addView(Ui.button(context, "Import from Bitwarden", filled = true) { ImportFlow.start(host) }, Ui.lp(Ui.WRAP, bottom = (12 * d).toInt()))
        } else if (entries.isEmpty()) {
            empty.addView(Ui.text(context, if (q.isNotEmpty()) "Nothing matches “$q”" else "Nothing in $f", 16f, Fonts.body, Retro.DIM), Ui.lp(Ui.WRAP, bottom = (20 * d).toInt()))
        }
        empty.visibility = if (empty.childCount > 0) View.VISIBLE else View.GONE
    }

    // ---- Rings around the thumb ----

    private fun showRing(r: ThumbRing, x: Float, y: Float) {
        ring?.close()
        host.hideKeyboard()
        Buzz.buzz(this, Buzz.Kind.LONG)
        ring = r
        addView(r)
        Motion.blurBehind(page, true)
        r.openAt(x, y)
    }

    private fun ringClosed(r: ThumbRing) {
        if (ring === r) { ring = null; Motion.blurBehind(page, false) }
    }

    /** Opens the hold ring on a row in the lower part of the list, as a hold would (for screenshots). */
    fun demoRing() {
        val item = Session.data?.live()?.firstOrNull { it.login?.totp?.isNotEmpty() == true } ?: return
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        openItemRing(item, loc[0] + width * 0.3f, loc[1] + height * 0.62f)
    }

    private fun openItemRing(item: Item, x: Float, y: Float) {
        val acts = QuickActions.ring(host, item)
        lateinit var r: ThumbRing
        r = ThumbRing(context, item.name.ifEmpty { "Untitled" }, acts) { ringClosed(r) }
        showRing(r, x, y)
    }

    private fun openNewRing(x: Float, y: Float): ThumbRing {
        lateinit var r: ThumbRing
        r = ThumbRing(context, "Add", listOf(
            ThumbRing.Action("New login", Glyphs.G.KEY) { addNew(Kind.LOGIN) },
            ThumbRing.Action("New card", Glyphs.G.CARD, Retro.ORANGE) { addNew(Kind.CARD) },
            ThumbRing.Action("New note", Glyphs.G.NOTE, Retro.TEAL) { addNew(Kind.NOTE) },
            ThumbRing.Action("Generator", Glyphs.G.DICE, Retro.AVOCADO) { GeneratorSheet.openFor(host, this, null) },
        )) { ringClosed(r) }
        showRing(r, x, y)
        return r
    }
}

/**
 * A hold on a view that opens a [ThumbRing] and keeps following the same finger, so you can slide
 * onto a bubble without lifting. A quick tap still works as a tap.
 */
object Hold {
    @SuppressLint("ClickableViewAccessibility")
    fun attach(v: View, open: (Float, Float) -> ThumbRing) {
        val slop = ViewConfiguration.get(v.context).scaledTouchSlop
        var ring: ThumbRing? = null
        var downX = 0f
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        val fire = Runnable {
            v.parent?.requestDisallowInterceptTouchEvent(true)
            v.animate().scaleX(1f).scaleY(1f).setDuration(160).setStartDelay(0).start()
            ring = open(lastX, lastY)
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ring = null
                    downX = e.rawX; downY = e.rawY; lastX = e.rawX; lastY = e.rawY
                    v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(90).setStartDelay(0).start()
                    v.postDelayed(fire, 360L)
                }
                MotionEvent.ACTION_MOVE -> {
                    lastX = e.rawX; lastY = e.rawY
                    val r = ring
                    if (r != null) r.track(e.rawX, e.rawY, false)
                    else if (kotlin.math.hypot(e.rawX - downX, e.rawY - downY) > slop) v.removeCallbacks(fire)
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(fire)
                    val r = ring
                    if (r != null) r.track(e.rawX, e.rawY, true)
                    else {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(260).setStartDelay(0)
                            .setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
                        if (kotlin.math.hypot(e.rawX - downX, e.rawY - downY) <= slop) v.performClick()
                    }
                    ring = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(fire)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(200).setStartDelay(0).start()
                    ring = null
                }
            }
            true
        }
    }
}

/** What a hold on an item offers, for the list's ring and the detail screen's "more". */
object QuickActions {
    fun copied(host: MainActivity, what: String) {
        val secs = VaultApp.prefs(host).clipboardClearSec
        host.note(if (secs > 0) "$what copied · clears in $secs s" else "$what copied")
    }

    fun ring(host: MainActivity, item: Item): List<ThumbRing.Action> {
        val out = ArrayList<ThumbRing.Action>()
        item.login?.let { l ->
            if (l.password.isNotEmpty()) out.add(ThumbRing.Action("Copy password", Glyphs.G.KEY) { Clip.copy(host, "Password", l.password); copied(host, "Password") })
            if (l.username.isNotEmpty()) out.add(ThumbRing.Action("Copy username", Glyphs.G.USER, Retro.TEAL) { Clip.copy(host, "Username", l.username, sensitive = false); host.note("Username copied") })
            Totp.parse(l.totp)?.let { t -> out.add(ThumbRing.Action("Copy code", Glyphs.G.CODE, Retro.ORANGE) { Clip.copy(host, "Code", t.code()); copied(host, "Code") }) }
            l.uris.firstOrNull { Domains.isWeb(it.value) }?.let { u -> out.add(ThumbRing.Action("Open site", Glyphs.G.GLOBE, Retro.AVOCADO) { openSite(host, u.value) }) }
        }
        item.card?.let { c ->
            if (c.number.isNotEmpty()) out.add(ThumbRing.Action("Copy number", Glyphs.G.CARD) { Clip.copy(host, "Card number", c.number); copied(host, "Number") })
            if (c.code.isNotEmpty()) out.add(ThumbRing.Action("Copy security code", Glyphs.G.KEY, Retro.ORANGE) { Clip.copy(host, "Security code", c.code); copied(host, "Security code") })
        }
        if (item.kind == Kind.NOTE && item.notes.isNotEmpty()) out.add(ThumbRing.Action("Copy note", Glyphs.G.COPY) { Clip.copy(host, "Note", item.notes); copied(host, "Note") })
        out.add(ThumbRing.Action("Edit", Glyphs.G.EDIT, Retro.INK) { host.push(EditorScreen(host, item.id, item.kind)) })
        return out
    }

    /** Opens a saved website in the browser. Only http and https addresses; anything else is ignored. */
    fun openSite(host: MainActivity, uri: String) {
        if (!Domains.isWeb(uri)) { host.note("That isn't a web address"); return }
        val u = if (uri.contains("://")) uri else "https://$uri"
        host.launchOutside(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)))
    }
}

/**
 * The letter rail: the letters in the list, top to bottom, down the right edge. Slide a thumb along it
 * to jump; a big letter shows beside your thumb and each new letter ticks.
 */
class AlphaRail(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var letters: List<String> = emptyList()
    private val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 11f * d; textAlign = Paint.Align.CENTER }
    private var active = -1
    var onLetter: (String) -> Unit = {}

    fun set(l: List<String>) {
        letters = l
        visibility = if (l.size >= 4) VISIBLE else GONE
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (letters.isEmpty()) return
        val step = height / letters.size.toFloat()
        for ((i, l) in letters.withIndex()) {
            p.color = if (i == active) Retro.MUSTARD else Retro.withAlpha(Retro.INK, 0.5f)
            p.textSize = (if (i == active) 14f else 11f) * d
            c.drawText(l, width / 2f, step * i + step / 2 + p.textSize * 0.36f, p)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (letters.isEmpty()) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val i = ((e.y / height) * letters.size).toInt().coerceIn(0, letters.size - 1)
                if (i != active) {
                    active = i
                    Buzz.buzz(this, Buzz.Kind.SOFT)
                    onLetter(letters[i])
                    (parent as? ListScreen)?.let { bubble(it, letters[i], e.rawY) }
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                active = -1
                invalidate()
                bubbleView?.animate()?.alpha(0f)?.setDuration(220)?.setStartDelay(150)?.start()
            }
        }
        return true
    }

    private var bubbleView: android.widget.TextView? = null

    /** The big letter beside the thumb. */
    private fun bubble(parent: FrameLayout, l: String, rawY: Float) {
        val b = bubbleView ?: Ui.text(context, "", 34f, Fonts.display).apply {
            gravity = Gravity.CENTER
            background = Glass(36 * d, d)
            bubbleView = this
            parent.addView(this, FrameLayout.LayoutParams((72 * d).toInt(), (72 * d).toInt()))
        }
        b.text = l
        val loc = IntArray(2)
        parent.getLocationOnScreen(loc)
        b.x = parent.width - 120 * d
        b.y = (rawY - loc[1] - 36 * d).coerceIn(0f, parent.height - 72 * d)
        b.animate().cancel()
        b.alpha = 1f
    }
}

/** The list itself, drawn on Canvas: only the rows on screen are drawn, and nothing is allocated per frame. */
class RowsView(ctx: Context) : View(ctx) {
    class Entry(val header: String?, val item: Item?)

    private val d = resources.displayMetrics.density
    private var entries: List<Entry> = emptyList()
    private val tops = ArrayList<Int>()
    private val headerH = (40 * d).toInt()
    private val rowH = (68 * d).toInt()
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 16.5f * d; color = Retro.INK }
    private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 13.5f * d; color = Retro.DIM }
    private val headPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 11f * d; color = Retro.DIM; letterSpacing = 0.16f }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tileRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val letterPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.display; textSize = 20f * d; textAlign = Paint.Align.CENTER }
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.withAlpha(Retro.INK, 0.06f) }
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.MUSTARD; strokeWidth = 1.4f * d }
    private val clip = Rect()
    private val rf = RectF()
    private var pressed = -1
    private var holding = false

    var onTap: (Item) -> Unit = {}
    var onHold: (Item, Float, Float) -> Unit = { _, _, _ -> }
    var onHoldMove: (Float, Float, Boolean) -> Unit = { _, _, _ -> }

    // The shortened name and second line of each row, worked out once (not on every frame while scrolling).
    private var names = arrayOfNulls<CharSequence>(0)
    private var subs = arrayOfNulls<CharSequence>(0)
    private var cachedWidth = -1

    fun set(list: List<Entry>) {
        entries = list
        names = arrayOfNulls(list.size)
        subs = arrayOfNulls(list.size)
        tops.clear()
        var y = 0
        for (e in list) { tops.add(y); y += if (e.header != null) headerH else rowH }
        requestLayout()
        invalidate()
    }

    /** Where a letter's header starts, or -1. */
    fun topOf(letter: String): Int {
        for ((i, e) in entries.withIndex()) if (e.header == letter) return tops[i]
        return -1
    }

    override fun onMeasure(w: Int, h: Int) {
        val total = if (tops.isEmpty()) 0 else tops.last() + (if (entries.last().header != null) headerH else rowH)
        setMeasuredDimension(MeasureSpec.getSize(w), total)
    }

    private fun indexAt(y: Float): Int {
        var lo = 0
        var hi = tops.size - 1
        var ans = -1
        while (lo <= hi) {
            val m = (lo + hi) / 2
            if (tops[m] <= y) { ans = m; lo = m + 1 } else hi = m - 1
        }
        return ans
    }

    override fun onDraw(c: Canvas) {
        if (!c.getClipBounds(clip)) return
        if (cachedWidth != width) { cachedWidth = width; names.fill(null); subs.fill(null) }
        val start = indexAt(clip.top.toFloat()).coerceAtLeast(0)
        var i = start
        while (i < entries.size && tops[i] < clip.bottom) {
            val e = entries[i]
            val top = tops[i].toFloat()
            if (e.header != null) {
                c.drawText(e.header.uppercase(), 6 * d, top + headerH - 12 * d, headPaint)
            } else {
                val it = e.item!!
                if (i == pressed) {
                    rf.set(0f, top + 2 * d, width.toFloat(), top + rowH - 2 * d)
                    c.drawRoundRect(rf, 18 * d, 18 * d, pressPaint)
                }
                // A dark tile with the first letter in its accent, like a vault's numbered box.
                val tile = 44 * d
                val ty = top + (rowH - tile) / 2
                rf.set(6 * d, ty, 6 * d + tile, ty + tile)
                val accent = Retro.accentFor(it.site.ifEmpty { it.name })
                tilePaint.color = Retro.CHIP
                c.drawRoundRect(rf, 13 * d, 13 * d, tilePaint)
                tileRim.color = Retro.withAlpha(accent, 0.55f)
                c.drawRoundRect(rf, 13 * d, 13 * d, tileRim)
                letterPaint.color = accent
                val letter = (it.name.firstOrNull { ch -> ch.isLetterOrDigit() } ?: '•').uppercaseChar().toString()
                c.drawText(letter, rf.centerX(), rf.centerY() + letterPaint.textSize * 0.35f, letterPaint)
                val tx = rf.right + 14 * d
                val avail = width - tx - 24 * d
                val name = names[i] ?: TextUtils.ellipsize(it.name.ifEmpty { "Untitled" }, namePaint, avail, TextUtils.TruncateAt.END).also { n -> names[i] = n }
                val sub = subs[i] ?: TextUtils.ellipsize(subline(it), subPaint, avail, TextUtils.TruncateAt.END).also { n -> subs[i] = n }
                if (sub.isEmpty()) {
                    c.drawText(name, 0, name.length, tx, top + rowH / 2f + 6 * d, namePaint)
                } else {
                    c.drawText(name, 0, name.length, tx, top + rowH / 2f - 2 * d, namePaint)
                    c.drawText(sub, 0, sub.length, tx, top + rowH / 2f + 17 * d, subPaint)
                }
                if (it.favorite) Glyphs.draw(c, Glyphs.G.STAR_FILLED, width - 12 * d, top + rowH / 2f, 12 * d, starPaint)
            }
            i++
        }
    }

    private fun subline(it: Item): String = when (it.kind) {
        Kind.LOGIN -> listOf(it.username, it.site).filter { s -> s.isNotEmpty() }.distinct().joinToString(" · ")
        Kind.CARD -> it.card?.let { cd -> listOf(cd.brand, cd.number.takeLast(4).let { n -> if (n.isEmpty()) "" else "•••• $n" }).filter { s -> s.isNotEmpty() }.joinToString(" ") }.orEmpty()
        Kind.NOTE -> "Note"
        Kind.IDENTITY -> "Identity"
    }

    private val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            val i = indexAt(e.y)
            pressed = if (i >= 0 && entries[i].item != null) i else -1
            invalidate()
            return true
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val i = indexAt(e.y)
            val item = entries.getOrNull(i)?.item ?: return false
            Buzz.buzz(this@RowsView, Buzz.Kind.TICK)
            onTap(item)
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            val i = indexAt(e.y)
            val item = entries.getOrNull(i)?.item ?: return
            holding = true
            parent?.requestDisallowInterceptTouchEvent(true)
            onHold(item, e.rawX, e.rawY)
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (holding) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> onHoldMove(e.rawX, e.rawY, false)
                MotionEvent.ACTION_UP -> { onHoldMove(e.rawX, e.rawY, true); holding = false; clearPress() }
                MotionEvent.ACTION_CANCEL -> { holding = false; clearPress() }
            }
            return true
        }
        val r = gd.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) clearPress()
        return r
    }

    private fun clearPress() {
        if (pressed >= 0) { pressed = -1; invalidate() }
    }
}
