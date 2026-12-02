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
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Home: a search pill pinned at the top, chips for kinds and folders, then everything, favorites first
 * and A–Z under letter headers. Tap a row for its details; hold it for quick copies, and slide onto one
 * and let go.
 */
@SuppressLint("ViewConstructor")
class ListScreen(host: MainActivity) : Screen(host) {

    private val d = resources.displayMetrics.density
    private val search: EditText = Ui.input(context, "Search")
    private val rows = RowsView(context)
    private val scroll = ScrollView(context)
    private val empty = Ui.vbox(context)
    private var chipBox = FrameLayout(context)
    private var filter = 0 // 0 all, 1 logins, 2 cards, 3 notes, 4 identities, 5+ folders
    private var filterNames = listOf<String>()
    private var seen = -1
    private var menu: ActionMenu? = null

    init {
        val col = Ui.vbox(context)
        col.setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), 0)

        val head = Ui.hbox(context)
        head.addView(Ui.title(context, "Vault", 32f), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        head.addView(Ui.link(context, "Settings", Retro.DIM) { host.push(SettingsScreen(host)) })
        val add = Ui.button(context, "+", filled = true) { addNew() }
        add.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22f)
        add.setPadding((16 * d).toInt(), (4 * d).toInt(), (16 * d).toInt(), (6 * d).toInt())
        head.addView(add, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (6 * d).toInt() })
        col.addView(head, Ui.lp(bottom = (10 * d).toInt()))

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
                scroll.scrollTo(0, 0)
            }
        })
        search.setOnEditorActionListener { _, _, _ -> host.hideKeyboard(); true }
        col.addView(Ui.pill(context, null, search, clear), Ui.lp())
        col.addView(chipBox, Ui.lp(top = (10 * d).toInt(), bottom = (4 * d).toInt()))

        scroll.isVerticalScrollBarEnabled = false
        scroll.clipToPadding = false
        scroll.setPadding(0, 0, 0, (96 * d).toInt())
        scroll.addView(rows, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        val body = FrameLayout(context)
        body.addView(scroll, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))

        empty.gravity = Gravity.CENTER
        empty.setPadding((12 * d).toInt(), (40 * d).toInt(), (12 * d).toInt(), 0)
        body.addView(empty, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP))
        col.addView(body, Ui.lp(h = 0, weight = 1f))
        addView(col, LayoutParams(Ui.MATCH, Ui.MATCH))

        rows.onTap = { host.push(DetailScreen(host, it.id)) }
        rows.onHold = { item, x, y -> openMenu(item, x, y) }
        rows.onHoldMove = { x, y, up -> menu?.track(x, y, up) }
    }

    override fun onShown() {
        if (seen == Session.version) return
        seen = Session.version
        buildChips()
        refill()
    }

    override fun onBack(): Boolean {
        if (menu != null) { closeMenu(); return true }
        if (search.text.isNotEmpty()) { search.setText(""); return true }
        return false
    }

    private fun addNew() {
        host.push(EditorScreen(host, null, Kind.LOGIN))
    }

    private fun buildChips() {
        val data = Session.data ?: return
        val live = data.live()
        val names = ArrayList<String>()
        names.add("All")
        names.add("Logins")
        if (live.any { it.kind == Kind.CARD }) names.add("Cards")
        if (live.any { it.kind == Kind.NOTE }) names.add("Notes")
        if (live.any { it.kind == Kind.IDENTITY }) names.add("Identities")
        val folders = live.map { it.folder }.filter { it.isNotEmpty() }.distinct().sorted()
        names.addAll(folders)
        val prev = filterNames.getOrNull(filter)
        filterNames = names
        filter = names.indexOf(prev).coerceAtLeast(0)
        chipBox.removeAllViews()
        if (live.isEmpty()) return
        chipBox.addView(Ui.pills(context, names, filter) { filter = it; refill(); scroll.scrollTo(0, 0) })
    }

    private fun refill() {
        val data = Session.data ?: return
        val q = search.text.toString().trim().lowercase()
        val f = filterNames.getOrNull(filter) ?: "All"
        val list = data.live().filter { i ->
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
        for (i in list) {
            if (i.favorite && q.isEmpty()) continue
            val l = i.name.firstOrNull()?.uppercaseChar()?.takeIf { it.isLetter() }?.toString() ?: "#"
            if (l != letter) { letter = l; entries.add(RowsView.Entry(l, null)) }
            entries.add(RowsView.Entry(null, i))
        }
        rows.set(entries)

        empty.removeAllViews()
        if (data.live().isEmpty()) {
            empty.addView(Ui.text(context, "Nothing here yet", 22f, Fonts.display), Ui.lp(Ui.WRAP))
            empty.addView(Ui.text(context, "Add a login by hand, or bring everything over from Bitwarden.", 15f, Fonts.body, Retro.DIM)
                .apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, top = (6 * d).toInt(), bottom = (18 * d).toInt()))
            empty.addView(Ui.button(context, "Add a login", filled = true) { addNew() }, Ui.lp(Ui.WRAP))
            empty.addView(Ui.button(context, "Import from Bitwarden") { ImportFlow.start(host) }, Ui.lp(Ui.WRAP, top = (10 * d).toInt()))
        } else if (entries.isEmpty()) {
            empty.addView(Ui.text(context, "No matches", 16f, Fonts.body, Retro.DIM), Ui.lp(Ui.WRAP))
        }
        empty.visibility = if (empty.childCount > 0) View.VISIBLE else View.GONE
    }

    // ---- Hold for quick actions ----

    private fun openMenu(item: Item, rawX: Float, rawY: Float) {
        closeMenu()
        Buzz.buzz(this, Buzz.Kind.LONG)
        host.hideKeyboard()
        val acts = QuickActions.forItem(host, item)
        if (acts.isEmpty()) return
        val m = ActionMenu(context, acts) { closeMenu() }
        menu = m
        addView(m, LayoutParams(Ui.MATCH, Ui.MATCH))
        m.place(rawX, rawY)
    }

    private fun closeMenu() {
        val m = menu ?: return
        menu = null
        m.animate().alpha(0f).setDuration(140).setStartDelay(0).withEndAction { removeView(m) }.start()
    }
}

/** What a hold on a row offers, also used by the detail screen. */
object QuickActions {
    class Action(val label: String, val run: () -> Unit)

    fun forItem(host: MainActivity, item: Item): List<Action> {
        val out = ArrayList<Action>()
        val secs = VaultApp.prefs(host).clipboardClearSec
        val clears = if (secs > 0) " · clears in $secs s" else ""
        item.login?.let { l ->
            if (l.username.isNotEmpty()) out.add(Action("Copy username") { Clip.copy(host, "Username", l.username, sensitive = false); host.note("Username copied") })
            if (l.password.isNotEmpty()) out.add(Action("Copy password") { Clip.copy(host, "Password", l.password); host.note("Password copied$clears") })
            Totp.parse(l.totp)?.let { t -> out.add(Action("Copy code") { Clip.copy(host, "Code", t.code()); host.note("Code copied$clears") }) }
            l.uris.firstOrNull { Domains.isWeb(it.value) }?.let { u ->
                out.add(Action("Open site") { openSite(host, u.value) })
            }
        }
        item.card?.let { c ->
            if (c.number.isNotEmpty()) out.add(Action("Copy number") { Clip.copy(host, "Card number", c.number); host.note("Number copied$clears") })
            if (c.code.isNotEmpty()) out.add(Action("Copy security code") { Clip.copy(host, "Security code", c.code); host.note("Security code copied$clears") })
        }
        if (item.kind == Kind.NOTE && item.notes.isNotEmpty()) out.add(Action("Copy note") { Clip.copy(host, "Note", item.notes); host.note("Note copied$clears") })
        out.add(Action("Edit") { host.push(EditorScreen(host, item.id, item.kind)) })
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
 * The hold menu: glass pills beside your finger. Slide onto one and let go, or lift first and tap.
 * One tick as you reach each pill.
 */
@SuppressLint("ViewConstructor")
class ActionMenu(ctx: Context, private val actions: List<QuickActions.Action>, private val close: () -> Unit) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val col = Ui.vbox(ctx)
    private val pills = ArrayList<TextView>()
    private var hot = -1
    private val loc = IntArray(2)
    private val r = Rect()

    init {
        setBackgroundColor(Retro.withAlpha(Retro.BG, 0.45f))
        isClickable = true
        setOnClickListener { close() }
        for ((i, a) in actions.withIndex()) {
            val t = Ui.text(ctx, a.label, 16f, Fonts.bodyMedium)
            t.setPadding((20 * d).toInt(), (12 * d).toInt(), (22 * d).toInt(), (12 * d).toInt())
            t.background = Glass(40 * d, d)
            t.setOnClickListener { run(i) }
            Ui.pressable(t)
            pills.add(t)
            col.addView(t, Ui.lp(Ui.WRAP, bottom = (8 * d).toInt()))
        }
        addView(col, LayoutParams(Ui.WRAP, Ui.WRAP))
        alpha = 0f
        animate().alpha(1f).setDuration(160).setStartDelay(0).start()
    }

    /** Puts the pills just beside the finger, kept on screen. */
    fun place(rawX: Float, rawY: Float) {
        post {
            getLocationOnScreen(loc)
            val x = rawX - loc[0]
            val y = rawY - loc[1]
            val w = col.width.toFloat()
            val h = col.height.toFloat()
            val left = if (x + 24 * d + w < width) x + 24 * d else (x - 24 * d - w).coerceAtLeast(12 * d)
            col.x = left.coerceIn(12 * d, width - w - 12 * d)
            col.y = (y - h / 2).coerceIn(12 * d, height - h - 12 * d)
            for ((i, p) in pills.withIndex()) {
                p.translationX = -18 * d
                p.alpha = 0f
                p.animate().translationX(0f).alpha(1f).setStartDelay(i * 28L).setDuration(220)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
            }
        }
    }

    /** The finger is still down from the hold: light up the pill under it, run it on release. */
    fun track(rawX: Float, rawY: Float, up: Boolean) {
        var under = -1
        for ((i, p) in pills.withIndex()) {
            p.getGlobalVisibleRect(r)
            r.inset(0, (-4 * d).toInt())
            if (r.contains(rawX.toInt(), rawY.toInt())) under = i
        }
        if (under != hot) {
            if (hot >= 0) pills[hot].animate().scaleX(1f).scaleY(1f).setDuration(120).setStartDelay(0).start()
            hot = under
            if (hot >= 0) {
                Buzz.buzz(this, Buzz.Kind.TICK)
                pills[hot].animate().scaleX(1.06f).scaleY(1.06f).setDuration(120).setStartDelay(0).start()
                (pills[hot].background as? Glass)?.fill = Retro.withAlpha(Retro.MUSTARD, 0.28f)
            }
            for ((i, p) in pills.withIndex()) if (i != hot) (p.background as? Glass)?.fill = Retro.withAlpha(Retro.SHEET, 0.97f)
        }
        if (up && hot >= 0) run(hot)
    }

    private fun run(i: Int) {
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        close()
        actions[i].run()
    }
}

/** The list itself, drawn on Canvas: only the rows on screen are drawn, and nothing is allocated per frame. */
class RowsView(ctx: Context) : View(ctx) {
    class Entry(val header: String?, val item: Item?)

    private val d = resources.displayMetrics.density
    private var entries: List<Entry> = emptyList()
    private val tops = ArrayList<Int>()
    private val headerH = (38 * d).toInt()
    private val rowH = (66 * d).toInt()
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 16.5f * d; color = Retro.INK }
    private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 13.5f * d; color = Retro.DIM }
    private val headPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 11f * d; color = Retro.DIM; letterSpacing = 0.16f }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val letterPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.display; textSize = 20f * d; color = Retro.BG; textAlign = Paint.Align.CENTER }
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.withAlpha(Retro.INK, 0.06f) }
    private val clip = Rect()
    private val rf = RectF()
    private var pressed = -1
    private var holding = false

    var onTap: (Item) -> Unit = {}
    var onHold: (Item, Float, Float) -> Unit = { _, _, _ -> }
    var onHoldMove: (Float, Float, Boolean) -> Unit = { _, _, _ -> }

    fun set(list: List<Entry>) {
        entries = list
        tops.clear()
        var y = 0
        for (e in list) { tops.add(y); y += if (e.header != null) headerH else rowH }
        requestLayout()
        invalidate()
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
        val start = indexAt(clip.top.toFloat()).coerceAtLeast(0)
        var i = start
        while (i < entries.size && tops[i] < clip.bottom) {
            val e = entries[i]
            val top = tops[i].toFloat()
            if (e.header != null) {
                c.drawText(e.header.uppercase(), 4 * d, top + headerH - 12 * d, headPaint)
            } else {
                val it = e.item!!
                if (i == pressed) {
                    rf.set(0f, top + 2 * d, width.toFloat(), top + rowH - 2 * d)
                    c.drawRoundRect(rf, 16 * d, 16 * d, pressPaint)
                }
                val tile = 42 * d
                val ty = top + (rowH - tile) / 2
                rf.set(6 * d, ty, 6 * d + tile, ty + tile)
                tilePaint.color = Retro.accentFor(it.site.ifEmpty { it.name })
                c.drawRoundRect(rf, 12 * d, 12 * d, tilePaint)
                val letter = (it.name.firstOrNull { ch -> ch.isLetterOrDigit() } ?: '•').uppercaseChar().toString()
                c.drawText(letter, rf.centerX(), rf.centerY() + letterPaint.textSize * 0.35f, letterPaint)
                val tx = rf.right + 14 * d
                val avail = width - tx - 8 * d
                val sub = when (it.kind) {
                    Kind.LOGIN -> it.username.ifEmpty { it.site }
                    Kind.CARD -> it.card?.let { cd -> listOf(cd.brand, cd.number.takeLast(4).let { n -> if (n.isEmpty()) "" else "•••• $n" }).filter { s -> s.isNotEmpty() }.joinToString(" ") }.orEmpty()
                    Kind.NOTE -> "Note"
                    Kind.IDENTITY -> "Identity"
                }
                val name = TextUtils.ellipsize(it.name.ifEmpty { "Untitled" }, namePaint, avail, TextUtils.TruncateAt.END)
                if (sub.isEmpty()) {
                    c.drawText(name, 0, name.length, tx, top + rowH / 2f + 6 * d, namePaint)
                } else {
                    c.drawText(name, 0, name.length, tx, top + rowH / 2f - 2 * d, namePaint)
                    val s = TextUtils.ellipsize(sub, subPaint, avail, TextUtils.TruncateAt.END)
                    c.drawText(s, 0, s.length, tx, top + rowH / 2f + 17 * d, subPaint)
                }
            }
            i++
        }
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
