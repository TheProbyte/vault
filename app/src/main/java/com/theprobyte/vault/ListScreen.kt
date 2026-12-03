package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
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
import android.view.autofill.AutofillManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Home. Everything you press is at the bottom, in reach of your thumb: Settings, the search pill (its
 * start says what's shown; tap it for kinds, Favorites, folders, addresses to fix and the sort) and + . The list opens at its top, at A: everything A–Z going down,
 * then Favorites and Recent (what you copied or filled last) at the end, right above the dock, with a
 * letter rail for long lists (its ★ jumps to Favorites and Recent). Tap a row for its details; swipe it right to copy the password or left for the
 * username; hold it and copies bloom out around your thumb. Hold + for a new card, note or the
 * generator. "Select" (in the hold ring) picks several items to move to a folder or Trash. Pull the
 * list down past its top and a padlock closes: let go once it clicks and Vault locks.
 */
/** The Show sheet's view of logins whose address can't be a website, and the orange words on their rows. */
private const val NOT_WEB = "Not a website"

/** A row's words as it shows them: the name, the warning (if the address can't be a site) and the line under it. */
class RowWords(val name: String, val warn: String, val sub: String) {
    val twoLines get() = warn.isNotEmpty() || sub.isNotEmpty()
}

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
    /** The empty search's magnifier, kept so it looks round only when the search first comes up empty. */
    private val miss = SearchMiss(context)
    private var missing = false
    private val setup = Ui.vbox(context)
    /** Which part of the vault the list shows ("All", a kind, Favorites or a folder), in the search pill. */
    private val lens = Ui.text(context, "All", 14f, Fonts.bodyMedium)
    private val normalDock = Ui.vbox(context)
    private val selectDock = Ui.hbox(context)
    private val selectCount = Ui.text(context, "", 15f, Fonts.bodyMedium)
    /** Under the count while selecting: picks everything showing (or nothing, once all are picked). */
    private val pickAll = Ui.text(context, "", 13f, Fonts.bodyMedium, Retro.MUSTARD)
    private var shown = "All"
    private var sort = VaultApp.prefs(host).listSort.coerceIn(0, ListOrder.CHOICES.size - 1)
    /** Logins with an address that can't be a website (worked out once per change to the vault). */
    private var flaggedIds: Set<String> = emptySet()
    private var views = listOf<ShowSheet.Option>()
    private var seen = -1
    private var ring: ThumbRing? = null
    private var revealed = false
    private val selected = LinkedHashSet<String>()
    private lateinit var plus: View
    /** While you scroll, the section you're in ("B", "Past 7 days") floats at the top; it fades once you stop. */
    private val section = SectionTag(context)
    private var sectionShown = false
    /** Past the top of the list: pull down to lock. */
    private val pullLock = PullLock(context)
    private val hideSection = Runnable {
        sectionShown = false
        section.animate().alpha(0f).translationY(-6 * d).setStartDelay(0).setDuration(280).start()
    }

    init {
        // The top is only for looking: the name and how much is in here.
        head.addView(Ui.title(context, "Vault", 34f))
        head.addView(count, Ui.lp(top = (2 * d).toInt()))
        head.setPadding((6 * d).toInt(), (28 * d).toInt(), 0, (14 * d).toInt())
        // It fades as the list scrolls: each word fades on its own, with no extra layer to draw it into.
        head.forceHasOverlappingRendering(false)
        page.content.addView(head, Ui.lp())
        empty.gravity = Gravity.CENTER
        page.content.addView(empty, Ui.lp())
        page.content.addView(rows, Ui.lp())
        page.content.addView(setup, Ui.lp(top = (8 * d).toInt()))
        page.content.setPadding((12 * d).toInt(), 0, (30 * d).toInt(), (6 * d).toInt())

        // The dock: Settings · [what's shown | search] · +. One row, so more of the list fits.
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.GEAR) { host.push(SettingsScreen(host)) })
        search.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        search.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        search.typeface = Fonts.body
        val clear = Ui.link(context, "Clear", Retro.DIM) { search.setText(""); host.hideKeyboard() }
        clear.visibility = View.GONE
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                clear.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                refill()
                // Search results sit right above the search pill; clearing it goes back to A.
                if (s.isNullOrEmpty()) toTop() else toBottom()
            }
        })
        search.setOnEditorActionListener { _, _, _ -> host.hideKeyboard(); true }
        // What's shown sits at the start of the search pill: tap it for kinds, favourites and folders.
        lens.gravity = Gravity.CENTER
        lens.maxWidth = (120 * d).toInt()
        lens.isSingleLine = true
        lens.ellipsize = android.text.TextUtils.TruncateAt.END
        lens.setPadding((12 * d).toInt(), (7 * d).toInt(), (12 * d).toInt(), (7 * d).toInt())
        lens.isClickable = true
        lens.contentDescription = "Show: All"
        Ui.pressable(lens, 0.92f)
        lens.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); openShow() }
        paintLens()
        val sp = Ui.hbox(context)
        sp.background = Glass(22 * d, d, null, Glass.Depth.WELL)
        sp.setPadding((7 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
        sp.addView(lens, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        sp.addView(search, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        sp.addView(clear)
        sp.minimumHeight = (52 * d).toInt()
        bar.addView(sp, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt(); rightMargin = (10 * d).toInt() })
        plus = RoundButton(context, Glyphs.G.PLUS, filled = true) { addNew(Kind.LOGIN) }
        Hold.attach(plus) { x, y -> openNewRing(x, y) }
        bar.addView(plus)
        normalDock.addView(bar, Ui.lp())
        page.dock.addView(normalDock, Ui.lp())

        // The dock while selecting: how many, move, Trash.
        selectDock.addView(RoundButton(context, Glyphs.G.CLOSE) { endSelect() })
        val counts = Ui.vbox(context)
        counts.addView(selectCount)
        pickAll.setPadding(0, (2 * d).toInt(), 0, (2 * d).toInt())
        pickAll.isClickable = true
        Ui.pressable(pickAll, 0.94f)
        pickAll.setOnClickListener { Buzz.buzz(it, Buzz.Kind.SOFT); pickAllShowing() }
        counts.addView(pickAll)
        selectDock.addView(counts, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (12 * d).toInt(); rightMargin = (12 * d).toInt() })
        selectDock.addView(Ui.button(context, "Move", filled = true) { moveSelected() }.apply { minHeight = (52 * d).toInt() },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = (10 * d).toInt() })
        selectDock.addView(HoldPill(context, "Trash", Retro.BRICK, 600L, { host.note("Hold to move them to Trash") }) { trashSelected() }.apply { glyph = Glyphs.G.TRASH },
            LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        selectDock.visibility = View.GONE
        page.dock.addView(selectDock, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))

        section.alpha = 0f
        section.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(section, LayoutParams((240 * d).toInt(), (34 * d).toInt(), Gravity.TOP or Gravity.START).apply {
            leftMargin = (18 * d).toInt(); topMargin = (10 * d).toInt()
        })
        page.scroll.setOnScrollChangeListener { _, _, y, _, _ -> scrolled(y) }
        addView(pullLock, LayoutParams(Ui.MATCH, (pullLock.reach + 60 * d).toInt(), Gravity.TOP))
        page.scroll.onPull = { over, let -> pulled(over, let) }

        // The letter rail along the right edge, in the lower part of the screen where a thumb reaches.
        addView(rail, LayoutParams((30 * d).toInt(), Ui.WRAP, Gravity.END or Gravity.BOTTOM))
        // Its letters swell out past its edge under the thumb.
        clipChildren = false
        page.dock.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ -> placeRail(bottom - top) }
        rail.onStart = {
            // Where each letter's section starts, as a place to scroll to (one not in the list keeps the last).
            val range = maxOf(0, (page.scroll.getChildAt(0)?.height ?: 0) - (page.scroll.height - page.scroll.paddingTop - page.scroll.paddingBottom))
            var last = 0
            marks = IntArray(rail.count) { i ->
                val l = rail.letter(i)
                val at = if (l == STAR) rows.topOf("Favorites").takeIf { it >= 0 } ?: rows.topOf("Recent") else rows.topOf(l)
                if (at >= 0) last = (rows.top + page.content.top + at - (8 * d).toInt()).coerceIn(0, range)
                last
            }
            // A fling still coasting stops here; a glide already under way carries on from where it is.
            page.scroll.fling(0)
            if (glideRun == null) glide = Motion.settle(page.scroll.scrollY.toFloat())
        }
        rail.onSlide = { f -> glideTo(f) }

        rows.icon = { AppIcons.forItem(context, it, rows) }
        rows.onTap = { item ->
            if (item.deleted != null) Unit // folding into the bin
            else if (selected.isNotEmpty()) toggle(item)
            else {
                // The row's tile and name grow into the detail page's header.
                val d = DetailScreen(host, item.id, RectF(rows.tappedTile))
                host.push(d, slide = false)
            }
        }
        rows.onHold = { item, x, y -> if (selected.isEmpty()) openItemRing(item, x, y) else toggle(item) }
        rows.onHoldMove = { x, y, up -> ring?.track(x, y, up) }
        rows.onSwipe = { item, right -> swiped(item, right) }
    }

    // Any touch on the list (not the rail) takes over from a glide still settling, so scrolling works at once.
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && glideRun != null && (rail.visibility != View.VISIBLE || e.x < rail.left || e.y < rail.top || e.y > rail.bottom)) {
            glideRun?.cancel()
            glideRun = null
        }
        return super.dispatchTouchEvent(e)
    }

    /** An item's page is open over the list ([id], or null once it's back in its row); see [RowsView.lift]. */
    fun lift(id: String?, star: Float) {
        rows.lift(id, star)
        // Trashed from its page: now the page is back in its row, the row can fold away.
        if (id == null && foldWaiting) { foldWaiting = false; post { if (host.top() === this) onShown() } }
    }

    /** What was in the list and in Trash when it was last filled (to see what's just gone or come back). */
    private var liveIds: Set<String> = emptySet()
    private var trashIds: Set<String> = emptySet()
    private var foldWaiting = false

    /** Something was trashed while its page is open over its row: it folds once the page has flowed back. */
    private fun foldLater(data: VaultData?): Boolean {
        if (data == null || seen == -1 || !rows.lifting) return false
        if (liveIds.none { id -> data.byId(id)?.deleted != null }) return false
        foldWaiting = true
        return true
    }
    fun wordsOf(id: String): RowWords? = Session.data?.byId(id)?.let { rows.wordsOf(it) }

    private var marks = IntArray(0)
    private var glide = Motion.settle()
    private var glideRun: Motion.Runner? = null

    /**
     * The list glides to [f] letters down the rail (between two letters, between their places), on a
     * spring that's quick over a long way and gentle over a short one, and never overshoots.
     */
    private fun glideTo(f: Float) {
        if (marks.isEmpty()) return
        val i = f.toInt().coerceIn(0, marks.size - 1)
        val j = (i + 1).coerceAtMost(marks.size - 1)
        glide.to(marks[i] + (marks[j] - marks[i]) * (f - i))
        if (glideRun == null) glideRun = Motion.run(this, glide, { v -> page.scroll.scrollTo(0, Math.round(v)) }) { glideRun = null }
    }

    /** Shows which section is under the top of the screen, while the list moves. */
    private fun scrolled(y: Int) = Perf.time("list scrolled") { onScrolled(y) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        Perf.time("list measure") { super.onMeasure(widthMeasureSpec, heightMeasureSpec) }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) =
        Perf.time("list layout") { super.onLayout(changed, left, top, right, bottom) }

    private fun onScrolled(y: Int) {
        rows.scrolled()
        // The title sits further back: it drifts up slower than the list, shrinks a touch and fades.
        val hh = head.height.coerceAtLeast(1)
        val k = (y / hh.toFloat()).coerceIn(0f, 1f)
        if (k < 1f || head.alpha > 0f) {
            head.pivotX = 0f
            head.pivotY = hh.toFloat()
            head.translationY = minOf(y, hh) * 0.45f
            head.alpha = 1f - k
            head.scaleX = 1f - 0.06f * k
            head.scaleY = head.scaleX
        }
        // Just under the soft fade at the top, in the rows' own coordinates.
        val at = y + (44 * d).toInt() - page.content.top - rows.top
        val s = if (at > 0 && search.text.isEmpty() && selected.isEmpty()) rows.sectionAt(at) else null
        if (s == null) { if (sectionShown) { removeCallbacks(hideSection); hideSection.run() }; return }
        val label = s.uppercase()
        section.label = label
        if (!sectionShown) {
            sectionShown = true
            section.animate().alpha(1f).translationY(0f).setStartDelay(0).setDuration(180).start()
        }
        removeCallbacks(hideSection)
        postDelayed(hideSection, 900)
    }

    /** Pulled past the top: the padlock closes as it comes down; let go once it has clicked shut and Vault locks. */
    private fun pulled(over: Float, let: Boolean) {
        if (selected.isNotEmpty() || ring != null || show != null) return
        if (!let) pullLock.pulled(over)
        else if (pullLock.armed) {
            pullLock.spent = true
            host.lockNow()
        }
    }

    /** For the screenshots: [name]'s row part-way into the bin, as if just trashed. */
    fun demoFold(name: String, p: Float) {
        rows.items().firstOrNull { it.name == name }?.let { rows.demoFold(it.id, p) }
    }

    /** The padlock as if pulled down [k] of the way to locking (for screenshots). */
    fun demoPull(k: Float) {
        val over = pullLock.reach * k
        page.scroll.getChildAt(0)?.translationY = over
        pullLock.pulled(over)
    }

    private fun toBottom() = page.scroll.post { page.scroll.fullScroll(View.FOCUS_DOWN) }
    private fun toTop() = page.scroll.post { page.scroll.scrollTo(0, 0) }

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
        // Every so often the phone's apps are read again (one may have been installed), in the background.
        if (AppIcons.stale() && seen == Session.version) Session.data?.live()?.let { AppIcons.prepare(context, it) { rows.invalidate() } }
        if (reveal && !revealed) {
            revealed = true
            Motion.develop(page, 440L)
            rows.cascade()
        }
        if (seen != Session.version && !(foldLater(Session.data))) {
            val first = seen == -1
            seen = Session.version
            buildViews()
            // Trashed: its row folds into the bin before the rows close up. Back from Trash (undo): it
            // unfolds out of the bin as they open up for it.
            val data = Session.data
            val nowLive = data?.live()?.map { it.id }?.toHashSet() ?: HashSet()
            val gone = if (first || data == null) emptySet() else liveIds.filter { it !in nowLive && data.byId(it)?.deleted != null }.toSet()
            val back = if (first) emptySet() else nowLive.filter { it in trashIds }.toSet()
            liveIds = nowLive
            trashIds = data?.trash()?.map { it.id }?.toHashSet() ?: HashSet()
            when {
                gone.isNotEmpty() -> rows.foldAway(gone) { refill(reflow = true) }
                back.isNotEmpty() -> { rows.unfold(back); refill(reflow = true) }
                else -> refill()
            }
            if (first) toTop()
            // Everything the tiles show (apps' icons, logos, pictures), got ready in the background; the rows redraw as it comes in.
            Session.data?.live()?.let { AppIcons.prepare(context, it) { rows.invalidate() } }
        } else buildSetup() // autofill may have been switched on while we were away
        // A launcher shortcut, or "start in search", asked for something once the vault is open.
        when (host.takePending() ?: if (revealed && reveal && VaultApp.prefs(context).startInSearch && !startedSearch) "search" else null) {
            "search" -> { startedSearch = true; post { host.showKeyboard(search) } }
            "generator" -> post { GeneratorSheet.openFor(host, this, null) }
        }
    }

    private var startedSearch = false

    private companion object {
        /** The rail's last mark: Favorites and Recent, at the end of the list. */
        const val STAR = "★"
    }

    override fun onBack(): Boolean {
        show?.let { it.close(); return true }
        ring?.let { it.close(); return true }
        if (selected.isNotEmpty()) { endSelect(); return true }
        if (search.text.isNotEmpty()) { search.setText(""); return true }
        return false
    }

    private fun addNew(k: Kind) = host.push(EditorScreen(host, null, k))

    /** The ways to narrow the list, with how many each holds (kinds only when there are some). */
    private fun buildViews() {
        val data = Session.data ?: return
        val live = data.live()
        val out = ArrayList<ShowSheet.Option>()
        out.add(ShowSheet.Option("All", Glyphs.G.LOCK, live.size))
        live.count { it.favorite }.takeIf { it > 0 }?.let { out.add(ShowSheet.Option("Favorites", Glyphs.G.STAR, it)) }
        for ((name, kind, g) in listOf(Triple("Logins", Kind.LOGIN, Glyphs.G.KEY), Triple("Cards", Kind.CARD, Glyphs.G.CARD),
                Triple("Notes", Kind.NOTE, Glyphs.G.NOTE), Triple("Identities", Kind.IDENTITY, Glyphs.G.ID))) {
            val n = live.count { it.kind == kind }
            if (n > 0) out.add(ShowSheet.Option(name, g, n))
        }
        flaggedIds = live.filter { i -> i.login?.uris?.any { u -> Domains.addressProblem(u.value) != null } == true }.map { it.id }.toSet()
        if (flaggedIds.isNotEmpty()) out.add(ShowSheet.Option(NOT_WEB, Glyphs.G.GLOBE, flaggedIds.size, warn = true))
        for ((f, n) in live.filter { it.folder.isNotEmpty() }.groupingBy { it.folder }.eachCount().toSortedMap(String.CASE_INSENSITIVE_ORDER))
            out.add(ShowSheet.Option(f, Glyphs.G.FOLDER, n, folder = true))
        views = out
        if (out.none { it.name == shown }) shown = "All"
        paintLens()
    }

    private var lensRun: Motion.Runner? = null
    private var lensFade: android.animation.ValueAnimator? = null

    /**
     * The pill's look: quiet glass for All A–Z, mustard when the list is narrowed or sorted another way.
     * With [animate] it stretches or shrinks to its new words on a spring, and they fade up into it.
     */
    private fun paintLens(animate: Boolean = false) {
        val before = lens.width
        val text = if (sort == ListOrder.NAME) shown else "$shown · ${ListOrder.SHORT[sort]}"
        val changed = text != lens.text.toString()
        lens.text = text
        lens.contentDescription = "Show: $shown, sorted by ${ListOrder.CHOICES[sort].lowercase()}"
        val on = shown != "All" || sort != ListOrder.NAME
        Ui.paintPill(lens, on, Retro.MUSTARD)
        lens.typeface = Fonts.bodyMedium
        if (!animate || !changed || before == 0 || !Motion.on) return
        val ink = if (on) Retro.BG else Retro.INK
        lens.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val after = lens.measuredWidth
        val lp = lens.layoutParams
        lensRun?.cancel()
        lensFade?.cancel()
        val s = Motion.sheet(before.toFloat())
        s.to(after.toFloat())
        lensRun = Motion.run(lens, s, { w -> lp.width = w.toInt(); lens.layoutParams = lp }) {
            lp.width = Ui.WRAP; lens.layoutParams = lp
        }
        lensFade = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            startDelay = 70
            interpolator = android.view.animation.DecelerateInterpolator(1.6f)
            addUpdateListener { a -> lens.setTextColor(Retro.withAlpha(ink, a.animatedValue as Float)) }
            lens.setTextColor(Retro.withAlpha(ink, 0f))
            start()
        }
    }

    private var show: ShowSheet? = null

    /** "Show": every kind, Favorites and folder as a big row with its count; picking one narrows the list. */
    private fun openShow() {
        if (show != null) return
        host.hideKeyboard()
        // The list goes back to its start right away (not on the next frame), so the rows' glide
        // is worked out from where they'll really be.
        val s = ShowSheet(host, views, shown, sort, onPick = { v ->
            shown = v
            paintLens(animate = true)
            refill(reflow = true)
            page.scroll.scrollTo(0, 0)
        }, onSort = { o ->
            sort = o
            VaultApp.prefs(context).listSort = o
            paintLens(animate = true)
            refill(reflow = true)
            page.scroll.scrollTo(0, 0)
        }, onFolders = { host.push(FoldersScreen(host)) }) { show = null }
        addView(s, LayoutParams(Ui.MATCH, Ui.MATCH))
        s.open()
        show = s
    }

    /** For the screenshots: the Show sheet. */
    fun demoShow() = openShow()

    /** For the screenshots: an item opened from its row, as a tap would. */
    fun demoOpen(name: String) {
        val item = Session.data?.live()?.firstOrNull { it.name == name } ?: return
        val r = RectF()
        if (rows.tileOf(item, r)) host.push(DetailScreen(host, item.id, r), slide = false)
    }

    /** For the screenshots: the list narrowed to one view (as if picked in Show). */
    fun demoView(v: String) { if (views.any { it.name == v }) { shown = v; paintLens(); refill(); toTop() } }

    /** For the screenshots: the list sorted another way (not remembered, unlike choosing it in Show). */
    fun demoSort(o: Int, reflow: Boolean = false) {
        sort = o
        paintLens(reflow)
        refill(reflow)
        if (reflow) page.scroll.scrollTo(0, 0) else toTop()
    }

    /** Fills the list; with [reflow] the rows glide to their new places (after a new view or sort). */
    private fun refill(reflow: Boolean = false) {
        val data = Session.data ?: return
        val q = search.text.toString().trim()
        val f = shown
        val live = data.live()
        val inFilter = live.filter { i ->
            when (f) {
                "All" -> true
                "Favorites" -> i.favorite
                "Logins" -> i.kind == Kind.LOGIN
                "Cards" -> i.kind == Kind.CARD
                "Notes" -> i.kind == Kind.NOTE
                "Identities" -> i.kind == Kind.IDENTITY
                NOT_WEB -> i.id in flaggedIds
                else -> i.folder == f
            }
        }
        val entries = ArrayList<RowsView.Entry>()
        val letters = ArrayList<String>()
        if (q.isNotEmpty()) {
            // Best match last: right above the search pill, where your eyes and thumb already are.
            val hits = Search.matches(inFilter, q)
            if (hits.isNotEmpty()) entries.add(RowsView.Entry(if (hits.size == 1) "1 match" else "${hits.size} matches", null))
            for (i in hits.reversed()) entries.add(RowsView.Entry(null, i))
        } else if (sort != ListOrder.NAME) {
            // Newest, last changed or most used first, in sections ("Today", "Past 7 days", "March 2026"…).
            for ((head, items) in ListOrder.sections(inFilter, sort)) {
                entries.add(RowsView.Entry(head, null))
                for (i in items) entries.add(RowsView.Entry(null, i))
            }
        } else {
            var letter = ""
            for (i in inFilter.sortedWith(compareBy({ it.name.lowercase() }, { it.username.lowercase() }))) {
                val l = i.name.firstOrNull()?.uppercaseChar()?.takeIf { it.isLetter() }?.toString() ?: "#"
                if (l != letter) { letter = l; letters.add(l); entries.add(RowsView.Entry(l, null)) }
                entries.add(RowsView.Entry(null, i))
            }
            val favs = inFilter.filter { it.favorite }.sortedBy { it.name.lowercase() }
            if (favs.isNotEmpty()) {
                entries.add(RowsView.Entry("Favorites", null))
                for (i in favs) entries.add(RowsView.Entry(null, i))
            }
            val recent = data.recent().filter { it in inFilter }
            if (recent.isNotEmpty()) {
                entries.add(RowsView.Entry("Recent", null))
                for (i in recent) entries.add(RowsView.Entry(null, i))
            }
        }
        rows.flagged = flaggedIds
        rows.set(entries, reflow)
        rows.selected = selected
        if (entries.any { it.header == "Favorites" || it.header == "Recent" }) letters.add(STAR)
        rail.set(if (q.isEmpty() && sort == ListOrder.NAME && inFilter.size > 25) letters else emptyList())
        count.setTextColor(if (Session.demo) Retro.MUSTARD else Retro.DIM)
        count.text = if (Session.demo) "Demo vault · nothing here is real · lock to leave" else when {
            live.isEmpty() -> "Empty"
            f != "All" -> "$f · ${inFilter.size} of ${live.size}"
            live.size == 1 -> "1 item"
            else -> "${live.size} items"
        } + if (Session.demo || sort == ListOrder.NAME || live.isEmpty()) "" else " · ${ListOrder.LINE[sort]}"

        empty.removeAllViews()
        if (live.isEmpty()) {
            empty.addView(Dial(context).apply { keyhole = true }, LinearLayout.LayoutParams((120 * d).toInt(), (120 * d).toInt()).apply { bottomMargin = (20 * d).toInt() })
            empty.addView(Ui.text(context, "Nothing here yet", 24f, Fonts.display), Ui.lp(Ui.WRAP))
            empty.addView(Ui.text(context, "Bring everything over from Bitwarden, or tap + to add a login.", 15f, Fonts.body, Retro.DIM)
                .apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, top = (6 * d).toInt(), bottom = (18 * d).toInt()))
            empty.addView(Ui.button(context, "Import from Bitwarden", filled = true) { ImportFlow.start(host) }, Ui.lp(Ui.WRAP, bottom = (12 * d).toInt()))
        } else if (entries.isEmpty() && q.isNotEmpty()) {
            // Searched and found nothing: say so kindly, and offer the next step, low where the thumb is.
            Ui.detach(miss)
            empty.addView(miss, LinearLayout.LayoutParams((84 * d).toInt(), (84 * d).toInt()).apply { bottomMargin = (14 * d).toInt() })
            val said = if (q.length > 22) q.take(21).trimEnd() + "…" else q
            empty.addView(Ui.text(context, "Nothing matches “$said”", 22f, Fonts.display).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP))
            empty.addView(Ui.text(context, "Search looks through names, usernames, websites and folders, and forgives a typo.",
                14f, Fonts.body, Retro.DIM).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, top = (6 * d).toInt(), bottom = (16 * d).toInt()))
            val elsewhere = if (f != "All") Search.matches(live, q).size else 0
            if (elsewhere > 0) empty.addView(Ui.button(context, if (elsewhere == 1) "1 match outside $f" else "$elsewhere matches outside $f") {
                shown = "All"
                paintLens(animate = true)
                refill(reflow = true)
            }.apply { minHeight = (52 * d).toInt() }, Ui.lp(Ui.WRAP, bottom = (10 * d).toInt()))
            empty.addView(Ui.button(context, "Add “$said” as a login", filled = elsewhere == 0) {
                host.hideKeyboard()
                host.push(EditorScreen(host, null, Kind.LOGIN, startName = q))
            }.apply { minHeight = (52 * d).toInt() }, Ui.lp(Ui.WRAP, bottom = (12 * d).toInt()))
            if (!missing) miss.look()
        } else if (entries.isEmpty()) {
            empty.addView(Ui.text(context, "Nothing in $f", 16f, Fonts.body, Retro.DIM), Ui.lp(Ui.WRAP, bottom = (20 * d).toInt()))
        }
        missing = miss.parent != null
        empty.visibility = if (empty.childCount > 0) View.VISIBLE else View.GONE
        buildSetup()
    }

    // ---- The setup card ----

    /**
     * "Get set up": the four things that make Vault work for you, each ticked off as it's done, with a
     * dial filling as you go. Gone once all four are done (or hidden).
     */
    private fun buildSetup() {
        setup.removeAllViews()
        val prefs = VaultApp.prefs(context)
        if (Session.demo || Session.data?.live().isNullOrEmpty() || search.text.isNotEmpty()) { setup.visibility = View.GONE; return }
        val autofill = context.getSystemService(AutofillManager::class.java)?.hasEnabledAutofillServices() == true
        val steps = listOf(
            Triple("Turn on autofill", autofill) { host.launchOutside(android.content.Intent(android.provider.Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData(android.net.Uri.parse("package:${context.packageName}"))) },
            Triple("Set up Chrome", prefs.chromeDone) { host.push(ChromeSetupScreen(host)) },
            Triple("Unlock with your fingerprint", Session.hasBio(context)) { host.offerFingerprint(quiet = false) },
            Triple("Save a backup", prefs.lastBackupAt > 0) { Backups.saveCopy(host) },
        )
        val done = steps.count { it.second }
        if (done == steps.size || prefs.setupHidden) { backupReminder(); return }
        setup.visibility = View.VISIBLE
        val card = Ui.vbox(context)
        card.background = Glass(22 * d, d)
        card.setPadding((18 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
        val top = Ui.hbox(context)
        val dial = Dial(context).apply { tickCount = 24; level(done / steps.size.toFloat()) }
        top.addView(dial, LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply { rightMargin = (12 * d).toInt() })
        val tcol = Ui.vbox(context)
        tcol.addView(Ui.text(context, "Get set up", 18f, Fonts.display))
        tcol.addView(Ui.text(context, "$done of ${steps.size} done", 13f, Fonts.body, Retro.DIM))
        top.addView(tcol, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        top.addView(Ui.link(context, "Hide", Retro.DIM) { prefs.setupHidden = true; buildSetup() })
        card.addView(top, Ui.lp(bottom = (6 * d).toInt()))
        for ((label, ok, act) in steps) {
            val r = Ui.hbox(context)
            r.minimumHeight = (48 * d).toInt()
            r.addView(CheckDot(context, ok), LinearLayout.LayoutParams((22 * d).toInt(), (22 * d).toInt()).apply { rightMargin = (14 * d).toInt() })
            r.addView(Ui.text(context, label, 15.5f, Fonts.body, if (ok) Retro.DIM else Retro.INK), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            if (!ok) {
                r.addView(Ui.text(context, "›", 20f, Fonts.body, Retro.DIM))
                r.isClickable = true
                Ui.pressable(r, 0.98f)
                r.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); act() }
            }
            card.addView(r, Ui.lp())
        }
        setup.addView(card, Ui.lp())
    }

    /** Once set up: a quiet nudge when there's been no backup in two weeks, or automatic backups stopped working. */
    private fun backupReminder() {
        val prefs = VaultApp.prefs(context)
        val days = if (prefs.lastBackupAt == 0L) -1 else ((System.currentTimeMillis() - prefs.lastBackupAt) / 86_400_000).toInt()
        val text = when {
            prefs.backupError != null -> prefs.backupError!! + " · tap to fix"
            days >= 14 -> "No backup in $days days · tap to save one"
            else -> null
        }
        if (text == null) { setup.visibility = View.GONE; return }
        setup.visibility = View.VISIBLE
        val r = Ui.row(context, "Backup", text, Ui.text(context, "›", 20f, Fonts.body, Retro.DIM)) {
            if (prefs.backupError != null) host.push(SettingsPageScreen(host, SettingsPage.BACKUP, "auto")) else Backups.saveCopy(host)
        }
        r.background = Glass(22 * d, d)
        r.setPadding((18 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
        setup.addView(r, Ui.lp())
    }

    // ---- Swipe to copy ----

    private fun swiped(item: Item, right: Boolean) {
        val l = item.login
        // Said right in the row, where the name's second line was, then it eases back; the clipboard
        // pill's ring counts down to its clearing.
        when {
            right && l != null && l.password.isNotEmpty() -> { Clip.copy(context, "Password", l.password); rows.say(item.id, "Password copied", Retro.MUSTARD); host.copied("Password", inPlace = true) }
            !right && l != null && l.username.isNotEmpty() -> { Clip.copy(context, "Username", l.username, sensitive = false); rows.say(item.id, "Username copied", Retro.TEAL) }
            right && item.card != null && item.card!!.number.isNotEmpty() -> { Clip.copy(context, "Card number", item.card!!.number); rows.say(item.id, "Number copied", Retro.MUSTARD); host.copied("Number", inPlace = true) }
            else -> { rows.say(item.id, "Nothing to copy that way", Retro.DIM); return }
        }
        Session.used(context, item)
    }

    // ---- Selecting several ----

    fun startSelect(item: Item) {
        selected.clear()
        selected.add(item.id)
        normalDock.visibility = View.GONE
        selectDock.visibility = View.VISIBLE
        Motion.enter(listOf(selectDock), step = 0)
        updateSelect()
    }

    private fun toggle(item: Item) {
        Buzz.buzz(this, Buzz.Kind.SOFT)
        if (!selected.remove(item.id)) selected.add(item.id)
        if (selected.isEmpty()) endSelect() else updateSelect()
    }

    private fun updateSelect() {
        selectCount.text = "${selected.size} picked"
        val showing = rows.items().map { it.id }
        pickAll.text = if (showing.isNotEmpty() && selected.containsAll(showing)) "Pick none" else "Pick all ${showing.size}"
        rows.selected = selected
        rows.invalidate()
    }

    /** "Pick all 12": everything the list is showing now (this view, this search), or back to none. */
    private fun pickAllShowing() {
        val showing = rows.items().map { it.id }
        if (selected.containsAll(showing)) { endSelect(); return }
        selected.addAll(showing)
        updateSelect()
    }

    private fun endSelect() {
        selected.clear()
        selectDock.visibility = View.GONE
        normalDock.visibility = View.VISIBLE
        rows.selected = selected
        rows.invalidate()
    }

    private fun moveSelected() {
        val data = Session.data ?: return
        val items = selected.mapNotNull { data.byId(it) }
        FolderSheet.open(host, this, items.firstOrNull()?.folder.orEmpty()) { folder ->
            val before = items.associate { it.id to it.folder }
            for (i in items) { i.folder = folder; i.updated = System.currentTimeMillis() }
            if (folder.isNotEmpty() && folder !in data.folders) data.folders.add(folder)
            Session.save(context)
            endSelect()
            host.undo.show("Moved ${items.size} to ${folder.ifEmpty { "no folder" }}") {
                for (i in items) i.folder = before[i.id].orEmpty()
                Session.save(context)
            }
        }
    }

    private fun trashSelected() {
        val data = Session.data ?: return
        val items = selected.mapNotNull { data.byId(it) }
        val now = System.currentTimeMillis()
        for (i in items) i.deleted = now
        Session.save(context)
        endSelect()
        host.undo.show("Moved ${items.size} to Trash") {
            for (i in items) i.deleted = null
            Session.save(context)
        }
    }

    // ---- Rings around the thumb ----

    private fun showRing(r: ThumbRing, x: Float, y: Float) {
        ring?.close()
        host.hideKeyboard()
        Buzz.buzz(this, Buzz.Kind.LONG)
        ring = r
        addView(r)
        Motion.blurBehind(page, true)
        rail.animate().alpha(0f).setDuration(120).setStartDelay(0).start()
        r.openAt(x, y)
    }

    private fun ringClosed(r: ThumbRing) {
        if (ring === r) {
            ring = null
            Motion.blurBehind(page, false)
            rail.animate().alpha(1f).setDuration(200).setStartDelay(0).start()
        }
    }

    /** Types into search, as you would (for screenshots). */
    fun demoSearch(q: String) = search.setText(q)

    /** Picks an item, as "Select" then taps would (for screenshots). */
    fun demoSelect(item: Item) { if (selected.isEmpty()) startSelect(item) else if (item.id !in selected) toggle(item) }

    /** For the screenshots: two rows held part-way through a swipe, one each way (one far enough to count). */
    fun demoSwipe() {
        val live = Session.data?.live()?.filter { it.login != null } ?: return
        rows.demoSwipe(live.getOrNull(1)?.id, 70f)
        rows.demoSwipe(live.getOrNull(3)?.id, -120f)
    }

    /** Opens the hold ring on a row in the lower part of the list, as a hold would (for screenshots). */
    fun demoRing(hover: Int = -1) {
        val item = Session.data?.live()?.firstOrNull { it.login?.totp?.isNotEmpty() == true } ?: return
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val r = openItemRing(item, loc[0] + width * 0.3f, loc[1] + height * 0.62f)
        if (hover >= 0) r.postDelayed({ r.demoHover(hover) }, 400)
    }

    /** For the screenshots: picks [label] in the open ring, as letting go on it would. */
    fun demoRingPick(label: String) { ring?.demoPick(label) }

    /** For the screenshots: scrolled [dp] down, so rows sit under the dock's glass. */
    fun demoScroll(dp: Int) { page.scroll.scrollTo(0, (dp * d).toInt()) }

    /** For the screenshots: the Add ring, held from + in the corner. */
    fun demoAddRing() {
        val loc = IntArray(2)
        plus.getLocationOnScreen(loc)
        openNewRing(loc[0] + plus.width / 2f, loc[1] + plus.height / 2f)
    }

    private fun openItemRing(item: Item, x: Float, y: Float): ThumbRing {
        val acts = QuickActions.ring(host, item) + ThumbRing.Action("Select", Glyphs.G.CHECK, Retro.INK) { startSelect(item) }
        lateinit var r: ThumbRing
        r = ThumbRing(context, item.name.ifEmpty { "Untitled" }, acts) { ringClosed(r) }
        showRing(r, x, y)
        return r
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

/** A small round tick for the setup card: an empty ring, or filled mustard with a check. */
class CheckDot(ctx: Context, private val on: Boolean) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c: Canvas) {
        val r = minOf(width, height) / 2f - d
        if (on) {
            p.style = Paint.Style.FILL; p.color = Retro.TEAL
            c.drawCircle(width / 2f, height / 2f, r, p)
            p.color = Retro.BG; p.strokeWidth = 2.2f * d
            Glyphs.draw(c, Glyphs.G.CHECK, width / 2f, height / 2f, r * 1.4f, p)
        } else {
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * d; p.color = Retro.withAlpha(Retro.INK, 0.4f)
            c.drawCircle(width / 2f, height / 2f, r, p)
        }
    }
}

/** Chrome can't be checked from here, so this shows the steps and you say when it's done. */
@SuppressLint("ViewConstructor")
class ChromeSetupScreen(host: MainActivity) : Screen(host) {
    init {
        val d = resources.displayMetrics.density
        val page = Page(context, bottomAlign = true)
        val head = Ui.vbox(context)
        head.setPadding((4 * d).toInt(), (28 * d).toInt(), 0, (14 * d).toInt())
        head.addView(Ui.title(context, "Set up Chrome", 30f))
        head.addView(Ui.text(context, "Chrome keeps its own passwords until you tell it to use Vault.", 14f, Fonts.body, Retro.DIM), Ui.lp(top = (4 * d).toInt()))
        page.content.addView(head, Ui.lp())
        val steps = listOf("Open Chrome", "Tap ⋮ then Settings", "Tap Autofill services", "Pick \"Autofill using another service\"", "Close Chrome fully and open it again")
        val box = Ui.vbox(context)
        box.background = Glass(22 * d, d)
        box.setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
        for ((i, s) in steps.withIndex()) {
            val r = Ui.hbox(context)
            r.minimumHeight = (46 * d).toInt()
            r.addView(Ui.text(context, "${i + 1}", 18f, Fonts.display, Retro.MUSTARD), LinearLayout.LayoutParams((30 * d).toInt(), Ui.WRAP))
            r.addView(Ui.text(context, s, 15.5f), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            box.addView(r, Ui.lp())
        }
        page.content.addView(box, Ui.lp(bottom = (8 * d).toInt()))
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        bar.addView(Ui.button(context, "I've done it", filled = true) {
            VaultApp.prefs(context).chromeDone = true
            host.pop()
            host.note("Chrome is set")
        }.apply { minHeight = (52 * d).toInt() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }
}

/** Picking a folder (for "Move", or the editor's folder chip): the folders you have as pills, or a new one. */
object FolderSheet {
    fun open(host: MainActivity, screen: Screen, current: String, title: String = "Move to", action: String = "Move here",
             onClosed: () -> Unit = {}, onPick: (String) -> Unit): Sheet? {
        val data = Session.data ?: return null
        val folders = (data.live().map { it.folder } + data.folders + listOf(current)).filter { it.isNotEmpty() }.distinct().sorted()
        lateinit var sheet: Sheet
        sheet = Sheet(host, onClosed)
        val d = host.resources.displayMetrics.density
        sheet.body.addView(Ui.title(host, title, 24f), Ui.lp(bottom = (8 * d).toInt()))
        val options = listOf("No folder") + folders
        var pick = if (current.isEmpty()) 0 else options.indexOf(current).coerceAtLeast(0)
        sheet.body.addView(Ui.pills(host, options, pick) { pick = it }, Ui.lp(bottom = (12 * d).toInt()))
        val name = Ui.input(host, "Or a new folder")
        sheet.body.addView(Ui.pill(host, null, name), Ui.lp(bottom = (14 * d).toInt()))
        sheet.body.addView(Ui.button(host, action, filled = true) {
            val typed = name.text.toString().trim()
            onPick(if (typed.isNotEmpty()) typed else if (pick == 0) "" else options[pick])
            sheet.close()
        }.apply { minHeight = (52 * d).toInt() }, Ui.lp())
        screen.addView(sheet, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        sheet.open()
        return sheet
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
            Motion.squeeze(v, 1f)
            ring = open(lastX, lastY)
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ring = null
                    downX = e.rawX; downY = e.rawY; lastX = e.rawX; lastY = e.rawY
                    Motion.squeeze(v, 0.9f)
                    v.postDelayed(fire, Motion.HOLD_MS)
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
                        Motion.squeeze(v, 1f)
                        if (kotlin.math.hypot(e.rawX - downX, e.rawY - downY) <= slop) v.performClick()
                    }
                    ring = null
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(fire)
                    Motion.squeeze(v, 1f)
                    ring = null
                }
            }
            true
        }
    }
}

/** What a hold on an item offers, for the list's ring and the detail screen's "more". */
object QuickActions {
    fun copied(host: MainActivity, what: String) = host.copied(what)

    fun ring(host: MainActivity, item: Item): List<ThumbRing.Action> {
        val out = ArrayList<ThumbRing.Action>()
        fun used() = Session.used(host, item)
        item.login?.let { l ->
            if (l.password.isNotEmpty()) out.add(ThumbRing.Action("Copy password", Glyphs.G.KEY) { Clip.copy(host, "Password", l.password); copied(host, "Password"); used() })
            if (l.username.isNotEmpty()) out.add(ThumbRing.Action("Copy username", Glyphs.G.USER, Retro.TEAL) { Clip.copy(host, "Username", l.username, sensitive = false); host.note("Username copied"); used() })
            Totp.parse(l.totp)?.let { t -> out.add(ThumbRing.Action("Copy code", Glyphs.G.CODE, Retro.ORANGE) { Clip.copy(host, "Code", t.code()); copied(host, "Code"); used() }) }
            l.uris.firstOrNull { Domains.isWeb(it.value) }?.let { u -> out.add(ThumbRing.Action("Open site", Glyphs.G.GLOBE, Retro.AVOCADO) { openSite(host, u.value) }) }
        }
        item.card?.let { c ->
            if (c.number.isNotEmpty()) out.add(ThumbRing.Action("Copy number", Glyphs.G.CARD) { Clip.copy(host, "Card number", c.number); copied(host, "Number"); used() })
            if (c.code.isNotEmpty()) out.add(ThumbRing.Action("Copy security code", Glyphs.G.KEY, Retro.ORANGE) { Clip.copy(host, "Security code", c.code); copied(host, "Security code"); used() })
        }
        if (item.kind == Kind.NOTE && item.notes.isNotEmpty()) out.add(ThumbRing.Action("Copy note", Glyphs.G.COPY) { Clip.copy(host, "Note", item.notes); copied(host, "Note"); used() })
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
 * and the list glides after it: anywhere along the rail, between letters too, quickly when it's far and
 * gently when it's close. The letters near your thumb swell, and a big letter shows beside it.
 */
class AlphaRail(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private var letters: List<String> = emptyList()
    private val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 11f * d; textAlign = Paint.Align.CENTER }
    /** Where the thumb is, counted in letters (0 is the first), between them too. */
    private var at = 0f
    private val touch = Motion.settle()
    /** Where the swell is: it follows the thumb on a spring, so it rolls along the letters. */
    private val swell = Motion.follow()
    private val clock = Motion.Clock()
    private val dim = Retro.withAlpha(Retro.INK, 0.5f)
    /** A thumb came down on the rail. */
    var onStart: () -> Unit = {}
    /** The thumb is at [at] letters down the rail. */
    var onSlide: (Float) -> Unit = {}

    val count get() = letters.size
    fun letter(i: Int) = letters[i]

    fun set(l: List<String>) {
        letters = l
        visibility = if (l.size >= 4) VISIBLE else GONE
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (letters.isEmpty()) return
        val dt = clock.dt()
        var moving = touch.step(dt, clock.nowMs)
        if (swell.step(dt, clock.nowMs)) moving = true
        val t = touch.value.coerceIn(0f, 1f)
        val step = height / letters.size.toFloat()
        val mid = swell.value
        for ((i, l) in letters.withIndex()) {
            // Letters near the thumb swell and lean out from the edge, like under a drop of water.
            val dist = i - mid
            val e = kotlin.math.exp(-dist * dist / 2.4f) * t
            p.color = Retro.blend(dim, Retro.MUSTARD, e)
            p.textSize = (11f + 8f * e) * d
            c.drawText(l, width / 2f - 24 * d * e, step * i + step / 2 + p.textSize * 0.36f, p)
        }
        if (moving) postInvalidateOnAnimation() else clock.rest()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (letters.isEmpty()) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                at = ((e.y / height) * letters.size - 0.5f).coerceIn(0f, letters.size - 1f)
                if (e.actionMasked == MotionEvent.ACTION_DOWN) { swell.snap(at); touch.to(1f); onStart() } else swell.to(at)
                onSlide(at)
                (parent as? ListScreen)?.let { bubble(it, letters[Math.round(at).coerceIn(0, letters.size - 1)], e.rawY) }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touch.to(0f)
                invalidate()
                bubbleView?.animate()?.alpha(0f)?.setDuration(220)?.setStartDelay(150)?.start()
            }
        }
        return true
    }

    private var bubbleView: TextView? = null

    /** The big letter beside the thumb. */
    private fun bubble(parent: FrameLayout, l: String, rawY: Float) {
        val b = bubbleView ?: Ui.text(context, "", 34f, Fonts.display).apply {
            gravity = Gravity.CENTER
            background = Glass(36 * d, d, null, Glass.Depth.FLOAT)
            bubbleView = this
            parent.addView(this, FrameLayout.LayoutParams((72 * d).toInt(), (72 * d).toInt()))
        }
        if (b.text.toString() != l) {
            b.text = l
            // Each new letter pops in.
            Motion.squeeze(b, 1f, from = 0.86f)
        }
        val loc = IntArray(2)
        parent.getLocationOnScreen(loc)
        b.x = parent.width - 120 * d
        b.y = (rawY - loc[1] - 36 * d).coerceIn(0f, parent.height - 72 * d)
        b.animate().cancel()
        b.alpha = 1f
    }
}

/**
 * The list itself, drawn on Canvas: only the rows on screen are drawn, and nothing is worked out
 * again while scrolling. Each row: a dark tile with the app's own icon (for app logins) or the first
 * letter in an accent, the name, and a quieter second line.
 *
 * Swipe a row sideways: right copies the password, left the username. Past the point where it counts
 * the side under it lights up and it buzzes; let go there and it copies, and the row springs back.
 */
class RowsView(ctx: Context) : View(ctx) {
    class Entry(val header: String?, val item: Item?)

    private val d = resources.displayMetrics.density
    private var entries: List<Entry> = emptyList()
    private val tops = ArrayList<Int>()
    private val headerH = (40 * d).toInt()
    private val rowH = (68 * d).toInt()
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 16.5f * d; color = Retro.INK }
    private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.body; textSize = 13.5f * d; color = Retro.DIM }
    private val headPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 11f * d; color = Retro.withAlpha(Retro.INK, 0.78f); letterSpacing = 0.16f }
    // Each section's name sits in a small frosted pill.
    private val pillFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.withAlpha(Retro.INK, 0.075f) }
    private val pillRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d; color = Retro.withAlpha(Retro.INK, 0.11f) }
    private val pillRect = RectF()
    private val headWidths = HashMap<String, Float>()
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tileRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val letterPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.display; textSize = 20f * d; textAlign = Paint.Align.CENTER }
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.withAlpha(Retro.INK, 0.06f) }
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.MUSTARD; strokeWidth = 1.4f * d }
    private val binPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.9f * d }
    /** Rows folding into the bin (trashed), how far in seconds, and what comes after (the rows close up). */
    private var foldIds: Set<String> = emptySet()
    private var foldT = 0f
    private var foldDone: (() -> Unit)? = null
    /** Rows coming back out of the bin (undo), as the rows open up for them. */
    private var unfoldIds: Set<String> = emptySet()
    private var unfoldP = -1f
    private val swipePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val swipeInk = Paint(Paint.ANTI_ALIAS_FLAG)
    private val swipeText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 11.5f * d; letterSpacing = 0.02f }
    private val clipPath = Path()
    private val clip = Rect()
    private val rf = RectF()
    private var pressed = -1
    private var holding = false

    var icon: (Item) -> android.graphics.drawable.Drawable? = { null }
    var selected: Set<String> = emptySet()
    /** How far each picked tile has turned into its check (0 = the picture, 1 = the check), as springs. */
    private val picks = HashMap<String, Spring>()
    private val checkPath = Path()
    private val checkPart = Path()
    private val checkMeasure = android.graphics.PathMeasure()
    private val checkInk = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    /** Items whose address can't be a website: their second line starts with an orange "Not a website". */
    var flagged: Set<String> = emptySet()
    private val warnPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 13.5f * d; color = Retro.ORANGE }
    var onTap: (Item) -> Unit = {}
    /** Where the last tapped row's tile sits on screen (for the detail page's header to grow out of). */
    val tappedTile = RectF()
    var onHold: (Item, Float, Float) -> Unit = { _, _, _ -> }
    var onHoldMove: (Float, Float, Boolean) -> Unit = { _, _, _ -> }
    var onSwipe: (Item, Boolean) -> Unit = { _, _ -> }

    // The shortened name and second line of each row, worked out once (not on every frame while scrolling).
    private var names = arrayOfNulls<CharSequence>(0)
    private var subs = arrayOfNulls<CharSequence>(0)
    private var cachedWidth = -1

    /** A new list. With [reflow], rows on screen glide to their new places, new ones fade in and gone ones fade out. */
    fun set(list: List<Entry>, reflow: Boolean = false) {
        val oldEntries = entries
        var oldKeys: List<String> = emptyList()
        var olds: HashMap<String, Float>? = null
        if (reflow && Motion.on && oldEntries.isNotEmpty() && isAttachedToWindow && isLaidOut) {
            getLocationInWindow(win)
            val screenH = rootView.height
            oldKeys = keys(oldEntries)
            olds = HashMap()
            for (i in oldEntries.indices) {
                val y = win[1] + drawnTop(i, win[1])
                if (y + heightOf(oldEntries[i]) > 0 && y < screenH) olds[oldKeys[i]] = y
            }
        }
        entries = list
        names = arrayOfNulls(list.size)
        subs = arrayOfNulls(list.size)
        for (n in blocks) n?.discardDisplayList()
        blocks = arrayOfNulls((list.size + BLOCK - 1) / BLOCK)
        blockOk = BooleanArray(blocks.size)
        prefill()
        tops.clear()
        var y = 0
        for (e in list) { tops.add(y); y += if (e.header != null) headerH else rowH }
        if (olds != null) {
            val newKeys = keys(list)
            val keep = newKeys.toHashSet()
            from = FloatArray(list.size) { i -> olds[newKeys[i]] ?: Float.NaN }
            leaving = oldEntries.indices.mapNotNull { i ->
                if (oldKeys[i] in keep) null else olds[oldKeys[i]]?.let { y0 -> oldEntries[i] to y0 }
            }
            flow.snap(0f)
            flow.to(1f)
            flowFresh = true
            cascadeAt = 0L
            clock.rest()
        } else {
            from = null
            leaving = emptyList()
        }
        requestLayout()
        invalidate()
    }

    /**
     * Trashed: each of [ids]' rows folds into its tile's place, which becomes a bin that nods and sinks
     * away; then [then] (the rows close up). At once if none of them is on screen.
     */
    fun foldAway(ids: Set<String>, then: () -> Unit) {
        var showing = false
        if (Motion.on && isAttachedToWindow && seen(vis)) {
            for (i in entries.indices) if (entries[i].item?.id in ids && tops[i] + rowH > vis[0] && tops[i] < vis[1]) { showing = true; break }
        }
        foldDone?.invoke()
        if (!showing) { foldIds = emptySet(); foldDone = null; then(); return }
        foldIds = ids
        foldT = 0f
        foldDone = then
        clock.rest()
        invalidate()
    }

    /** For the screenshots: [id]'s row held [p] of the way into the bin. */
    fun demoFold(id: String, p: Float) {
        foldIds = setOf(id)
        foldT = p * FOLD_S
        foldDone = {}
        foldHeld = true
        invalidate()
    }
    private var foldHeld = false

    /** Back from Trash: these rows unfold out of a bin in the next reflow. */
    fun unfold(ids: Set<String>) { unfoldIds = ids }

    /** An item's page is open over its row. */
    val lifting get() = liftId != null

    /** A row [p] of the way into the bin (0 = itself, 1 = gone): it folds into its tile's place, which becomes a bin that nods and sinks. */
    private fun drawFolding(c: Canvas, i: Int, it: Item, top: Float, p: Float) {
        val tcx = 28 * d
        val tcy = top + rowH / 2f
        val a = (p / 0.55f).coerceIn(0f, 1f).let { k -> k * k * (3f - 2f * k) }
        if (a < 0.995f) {
            c.save()
            c.saveLayerAlpha(0f, top, width.toFloat(), top + rowH, (255 * (1f - a)).toInt())
            c.scale(1f - a, 1f - 0.45f * a, tcx, tcy)
            drawRow(c, i, it, top, plain = true)
            c.restore()
            c.restore()
        }
        val g = ((p - 0.2f) / 0.3f).coerceIn(0f, 1f)
        val o = ((p - 0.68f) / 0.32f).coerceIn(0f, 1f)
        if (g > 0f && o < 1f) {
            // In with a small overshoot (the lid takes it), then down and away.
            val k = g - 1f
            val pop = 1f + k * k * (2.6f * k + 1.6f)
            val s = (0.55f + 0.45f * pop) * (1f - 0.25f * o)
            binPaint.color = Retro.withAlpha(Retro.BRICK, g * (1f - o))
            binPaint.strokeWidth = 1.9f * d
            Glyphs.draw(c, Glyphs.G.TRASH, tcx, tcy + 9 * d * o * o, 28 * d * s, binPaint)
        }
    }

    /** The section the row at [y] is in (its header), or null above the first one. */
    fun sectionAt(y: Int): String? {
        var i = indexAt(y.toFloat())
        while (i >= 0) { entries[i].header?.let { return it }; i-- }
        return null
    }

    private var cascadeAt = 0L

    // ---- Reflow: when the view or sort changes, rows glide from where they were to where they go ----
    private val flow = Motion.sheet(1f)
    /** Per entry, where its row was on screen before (window y), or NaN for one that's just arriving. */
    private var from: FloatArray? = null
    /** Rows that were on screen and aren't in the list now, with where they were: they fade out there. */
    private var leaving: List<Pair<Entry, Float>> = emptyList()
    private val win = IntArray(2)
    /** The first frame of a reflow still has to sort out which rows are moving somewhere off screen. */
    private var flowFresh = false

    /** Names each entry so the same row can be found again in the new list (Favorites repeat items). */
    private fun keys(list: List<Entry>): List<String> {
        val seen = HashMap<String, Int>()
        return list.map { e ->
            if (e.header != null) "h:" + e.header
            else { val id = e.item!!.id; val n = (seen[id] ?: 0) + 1; seen[id] = n; "i:$id#$n" }
        }
    }

    private fun heightOf(e: Entry) = if (e.header != null) headerH else rowH

    /** Where entry [i] is drawn now (part-way from where it was, while the list reflows). */
    private fun drawnTop(i: Int, winY: Int): Float {
        val f = from ?: return tops[i].toFloat()
        val y0 = f[i]
        if (y0.isNaN()) return tops[i] + 14 * d * (1f - flow.value.coerceIn(0f, 1f))
        val start = y0 - winY
        return start + (tops[i] - start) * flow.value
    }

    /** The rows on screen come in one after another, from the bottom up (after unlocking). */
    fun cascade() {
        cascadeAt = System.nanoTime() / 1_000_000 + 80
        clock.rest()
        invalidate()
    }

    /** Where [item]'s tile is on screen (its first row), as a tap would give it; false if it isn't in the list. */
    fun tileOf(item: Item, out: RectF): Boolean {
        val i = entries.indexOfFirst { it.item?.id == item.id }
        if (i < 0) return false
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val tile = 44 * d
        val ty = tops[i] + (rowH - tile) / 2
        out.set(loc[0] + 6 * d, loc[1] + ty, loc[0] + 6 * d + tile, loc[1] + ty + tile)
        return true
    }

    /** The items showing now, each once (Favorites and Recent repeat some). */
    fun items(): List<Item> = entries.mapNotNull { it.item }.distinctBy { it.id }

    /** Where a letter's header starts, or -1. */
    fun topOf(letter: String): Int {
        for ((i, e) in entries.withIndex()) if (e.header == letter) return tops[i]
        return -1
    }

    private val vis = IntArray(2)
    private val atWin = IntArray(2)
    private val portWin = IntArray(2)
    private var bandTop = 0
    private var bandBottom = 0
    private var port: View? = null

    /** The part of the rows the screen shows now (top and bottom, in the rows' own coordinates). */
    private fun seen(out: IntArray): Boolean {
        val sv = port ?: (generateSequence(parent) { it.parent }.firstOrNull { it is android.widget.ScrollView } as? View)?.also { port = it }
            ?: return false
        if (sv.height == 0 || !isAttachedToWindow) return false
        getLocationInWindow(atWin)
        sv.getLocationInWindow(portWin)
        out[0] = portWin[1] - atWin[1]
        out[1] = out[0] + sv.height
        return true
    }

    /** The list moved: once the screen nears the edge of what's drawn, the rows around it are drawn afresh. */
    fun scrolled() {
        if (!seen(vis)) return
        val margin = (vis[1] - vis[0]) / 3
        if ((vis[0] < bandTop + margin && bandTop > 0) || (vis[1] > bandBottom - margin && bandBottom < height)) {
            // Only which rows are drawn changes, not how they look: the blocks already drawn are kept.
            keepBlocks = true
            invalidate()
            keepBlocks = false
        }
    }

    // ---- Rows kept drawn, a few at a time ----
    // Rows are drawn into blocks of 8 that are kept until something on them changes, so scrolling to
    // rows not yet drawn only draws the blocks coming into view, and moments when the phone is idle
    // draw the next ones ahead (the first fast scroll down the list never stops to draw a screenful).
    private var blocks = arrayOfNulls<android.graphics.RenderNode>(0)
    private var blockOk = BooleanArray(0)
    private var blocksStale = true
    private var keepBlocks = false
    private var still = false

    /** Anything that redraws the rows (a press, a swipe, a picture arriving) draws the blocks afresh. */
    override fun invalidate() {
        if (!keepBlocks) blocksStale = true
        super.invalidate()
    }

    private fun blockBottom(b: Int): Int {
        val to = (b + 1) * BLOCK
        return if (to < entries.size) tops[to] else tops.last() + heightOf(entries.last())
    }

    /** Block [b], drawn now if it isn't already. */
    private fun block(b: Int): android.graphics.RenderNode {
        val node = blocks[b] ?: android.graphics.RenderNode("rows").also { it.setClipToBounds(false); blocks[b] = it }
        if (blockOk[b] && node.hasDisplayList()) return node
        val from = b * BLOCK
        val to = minOf(entries.size, from + BLOCK)
        val top = tops[from]
        node.setPosition(0, top, width, blockBottom(b))
        val rc = node.beginRecording()
        try {
            rc.translate(0f, -top.toFloat())
            for (i in from until to) drawEntry(rc, i, entries[i], tops[i].toFloat(), 1f)
        } finally {
            node.endRecording()
        }
        blockOk[b] = true
        return node
    }

    /** Draws the blocks just beyond what's showing, one per idle moment, nearest first. */
    private val ahead = android.os.MessageQueue.IdleHandler {
        if (!still || blocksStale || width == 0 || !isAttachedToWindow || !isShown || entries.isEmpty()) return@IdleHandler false
        if (!seen(vis)) return@IdleHandler false
        val h = vis[1] - vis[0]
        val lo = indexAt((vis[0] - 2 * h).coerceAtLeast(0).toFloat()).coerceAtLeast(0) / BLOCK
        val hi = indexAt((vis[1] + 2 * h).coerceAtMost(height - 1).toFloat()).coerceAtLeast(0) / BLOCK
        val mid = indexAt(((vis[0] + vis[1]) / 2).toFloat()).coerceAtLeast(0) / BLOCK
        // Nearest first: the block below, the one above, then further out.
        for (k in 0..(hi - lo + 1)) {
            for (b in intArrayOf(mid + k, mid - k)) {
                if (b < lo || b > hi || b >= blocks.size || b < 0) continue
                if (!blockOk[b]) { Perf.time("rows ahead") { block(b) }; return@IdleHandler true }
            }
        }
        false
    }
    private fun drawAhead() {
        android.os.Looper.myQueue().removeIdleHandler(ahead)
        android.os.Looper.myQueue().addIdleHandler(ahead)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        android.os.Looper.myQueue().removeIdleHandler(ahead)
        for (n in blocks) n?.discardDisplayList()
        blockOk.fill(false)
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

    private fun subline(it: Item): String = when (it.kind) {
        Kind.LOGIN -> listOf(it.username, it.quietSite).filter { s -> s.isNotEmpty() }.distinct().joinToString(" · ")
        Kind.CARD -> it.card?.let { cd -> listOf(cd.brand, cd.number.takeLast(4).let { n -> if (n.isEmpty()) "" else "•••• $n" }).filter { s -> s.isNotEmpty() }.joinToString(" ") }.orEmpty()
        Kind.NOTE -> "Note"
        Kind.IDENTITY -> "Identity"
    }

    override fun onDraw(c: Canvas) = Perf.time("rows draw") { paint(c) }

    private fun paint(c: Canvas) {
        if (!c.getClipBounds(clip)) return
        // Only the rows near the screen are drawn (a screen's worth either side), so redrawing (a press,
        // a swipe, a picture arriving) costs the same with 20 items or 2,000.
        val onScreen = seen(vis)
        if (onScreen) {
            val h = vis[1] - vis[0]
            bandTop = (vis[0] - h).coerceAtLeast(0)
            bandBottom = (vis[1] + h).coerceAtMost(height)
            if (clip.top < bandTop) clip.top = bandTop
            if (clip.bottom > bandBottom) clip.bottom = bandBottom
        } else { bandTop = 0; bandBottom = height }
        if (cachedWidth != width) { cachedWidth = width; names.fill(null); subs.fill(null); blocksStale = true }
        if (blocksStale) { blockOk.fill(false); blocksStale = false }
        val dt = clock.dt()
        var moving = spring.step(dt, clock.nowMs)
        moving = armSpring.step(dt, clock.nowMs) || moving
        // A row's note: redrawn while it fades in and out, and once in between.
        if (noteId != null) {
            val t = clock.nowMs - noteAt
            when {
                t >= NOTE_OUT + NOTE_FADE -> noteId = null
                t < NOTE_IN || t >= NOTE_OUT -> moving = true
                else -> postInvalidateDelayed(NOTE_OUT - t)
            }
        }
        // Picked tiles turn into checks, unpicked ones turn back; each on its own spring.
        for (id in selected) picks.getOrPut(id) { Motion.arrive(0f) }
        val done = ArrayList<String>()
        for ((id, s) in picks) {
            s.to(if (id in selected) 1f else 0f)
            if (s.step(dt, clock.nowMs)) moving = true
            else if (s.value == 0f) done.add(id)
        }
        for (id in done) picks.remove(id)
        if (!foldHeld) foldDone?.let { then ->
            foldT += dt
            if (foldT < FOLD_S) moving = true
            else { foldIds = emptySet(); foldDone = null; then() }
        }
        if (from != null) {
            if (flow.step(dt, clock.nowMs)) moving = true else { from = null; leaving = emptyList(); unfoldIds = emptySet() }
        }
        val fr = from
        if (fr != null) {
            // Reflowing: rows that stay glide to their new places; gone ones fade out quickly where
            // they were, then new ones rise in.
            getLocationInWindow(win)
            if (flowFresh) {
                // A row whose new place is off screen doesn't fly there: it fades where it was.
                flowFresh = false
                val screenH = rootView.height
                val extra = ArrayList<Pair<Entry, Float>>()
                for (j in entries.indices) {
                    if (fr[j].isNaN()) continue
                    val to = win[1] + tops[j]
                    if (to + heightOf(entries[j]) <= 0 || to >= screenH) { extra.add(entries[j] to fr[j]); fr[j] = Float.NaN }
                }
                if (extra.isNotEmpty()) leaving = leaving + extra
            }
            val f = flow.value.coerceIn(0f, 1f)
            val out = (1f - f * 3f).coerceIn(0f, 1f)
            if (out > 0f) for ((e, y0) in leaving) drawEntry(c, -1, e, y0 - win[1], out)
            val arrive = ((f - 0.3f) / 0.7f).coerceIn(0f, 1f)
            for (j in entries.indices) {
                val y = drawnTop(j, win[1])
                if (y + heightOf(entries[j]) < clip.top || y > clip.bottom) continue
                val fresh = fr[j].isNaN()
                if (fresh && entries[j].item?.id in unfoldIds) {
                    // Back from Trash: out of a bin, as the rows open up for it.
                    unfoldP = 1f - arrive
                    drawEntry(c, j, entries[j], y, 1f)
                    unfoldP = -1f
                } else drawEntry(c, j, entries[j], y, if (fresh) arrive else 1f)
            }
            postInvalidateOnAnimation()
            return
        }
        val start = indexAt(clip.top.toFloat()).coerceAtLeast(0)
        // The cascade counts from the first row on screen, not the first one drawn above it.
        val first = indexAt(if (onScreen) maxOf(clip.top, vis[0]).toFloat() else clip.top.toFloat()).coerceAtLeast(start)
        val last = indexAt(if (onScreen) minOf(clip.bottom, vis[1]).toFloat() else clip.bottom.toFloat()).coerceAtLeast(first)
        val sinceCascade = clock.nowMs - cascadeAt
        val cascading = cascadeAt > 0 && sinceCascade < 900
        if (!cascading && c.isHardwareAccelerated && blocks.isNotEmpty()) {
            // Settled: the kept blocks, drawing only the ones not drawn yet.
            var b = start / BLOCK
            while (b < blocks.size && tops[b * BLOCK] < clip.bottom) { c.drawRenderNode(block(b)); b++ }
            if (moving) { still = false; postInvalidateOnAnimation() }
            else { clock.rest(); if (!swiping) swipeRow = -1; still = true; drawAhead() }
            return
        }
        still = false
        var i = start
        while (i < entries.size && tops[i] < clip.bottom) {
            var top = tops[i].toFloat()
            var a = 1f
            if (cascading) {
                // Rows come in from the top down, the way the list reads.
                val k = ((sinceCascade - (i - first).coerceIn(0, last - first) * 26L) / 260f).coerceIn(0f, 1f)
                a = 1f - (1f - k) * (1f - k) * (1f - k)
                top += 18 * d * (1f - a)
            }
            drawEntry(c, i, entries[i], top, a)
            i++
        }
        if (cascading) postInvalidateOnAnimation()
        else if (moving) postInvalidateOnAnimation() else { clock.rest(); if (!swiping) swipeRow = -1 }
    }

    /** One header or row at [top], faded to [alpha]; [i] is -1 for a row that's leaving the list. */
    private fun drawEntry(c: Canvas, i: Int, e: Entry, top: Float, alpha: Float) {
        if (alpha <= 0.004f) return
        val layered = alpha < 0.996f
        if (layered) c.saveLayerAlpha(0f, top, width.toFloat(), top + heightOf(e), (255 * alpha).toInt())
        if (e.header != null) {
            val label = e.header.uppercase()
            val tw = headWidths.getOrPut(label) { headPaint.measureText(label) }
            pillRect.set(2 * d, top + headerH - 30 * d, 2 * d + tw + 22 * d, top + headerH - 6 * d)
            c.drawRoundRect(pillRect, 12 * d, 12 * d, pillFill)
            pillRect.inset(d / 2f, d / 2f)
            c.drawRoundRect(pillRect, 12 * d, 12 * d, pillRim)
            c.drawText(label, 13 * d, top + headerH - 14 * d, headPaint)
        } else {
            val offset = if (i >= 0 && i == swipeRow) spring.value else demoSwipes[i] ?: 0f
            if (offset != 0f) drawSwipeUnder(c, top, offset, if (i == swipeRow) armSpring.value else if (abs(offset) >= threshold) 1f else 0f)
            c.save()
            c.translate(offset, 0f)
            drawRow(c, i, e.item!!, top)
            c.restore()
        }
        if (layered) c.restore()
    }

    // A few words in place of a row's second line (what a swipe just copied), fading in and back out.
    private var noteId: String? = null
    private var noteText = ""
    private var noteColor = 0
    private var noteAt = 0L
    private companion object {
        const val NOTE_IN = 180L
        const val NOTE_OUT = 2000L
        const val NOTE_FADE = 320L
        /** How long a trashed row takes to fold into the bin, in seconds. */
        const val FOLD_S = 0.46f
        /** Rows to a kept block. */
        const val BLOCK = 8
    }

    fun say(id: String, text: String, color: Int) {
        noteId = id
        noteText = text
        noteColor = color
        noteAt = clock.nowMs
        clock.rest()
        invalidate()
    }

    /** How much of the note shows now (0 to 1). */
    private fun noteShown(): Float {
        val t = clock.nowMs - noteAt
        val k = when {
            t < NOTE_IN -> t / NOTE_IN.toFloat()
            t < NOTE_OUT -> 1f
            else -> 1f - (t - NOTE_OUT) / NOTE_FADE.toFloat()
        }.coerceIn(0f, 1f)
        return k * k * (3f - 2f * k)
    }

    /**
     * The item whose page is open over the list: its tile and words have lifted out of the row (the
     * page flies them, melting the words into its own), and its star fades as [liftStar].
     */
    private var liftId: String? = null
    private var liftStar = 1f
    private var liftFav = false

    fun lift(id: String?, star: Float) {
        // The list is redrawn only when what shows changes: which row is lifted, and a favourite's star
        // fading in 8 steps (it's under the frost by then), not on every frame of the page opening.
        val s = Math.round(star.coerceIn(0f, 1f) * 8f) / 8f
        if (id == liftId && (s == liftStar || !liftFav)) return
        if (id != liftId) liftFav = id != null && entries.any { e -> e.item?.id == id && e.item.favorite }
        liftId = id
        liftStar = s
        invalidate()
    }

    /** What a row says for [it], cut to fit, as it's drawn (the item page flies these out of the row). */
    fun wordsOf(it: Item): RowWords {
        val avail = width - 64 * d - 24 * d
        val name = TextUtils.ellipsize(it.name.ifEmpty { "Untitled" }, namePaint, avail, TextUtils.TruncateAt.END).toString()
        val bad = it.id in flagged
        val warnW = if (bad) warnPaint.measureText(NOT_WEB) else 0f
        val sub = TextUtils.ellipsize(if (bad) it.username.let { u -> if (u.isEmpty()) "" else " · $u" } else subline(it),
            subPaint, avail - warnW, TextUtils.TruncateAt.END).toString()
        return RowWords(name, if (bad) NOT_WEB else "", sub)
    }

    private fun nameOf(i: Int, it: Item, avail: Float): CharSequence = names.getOrNull(i)
        ?: TextUtils.ellipsize(it.name.ifEmpty { "Untitled" }, namePaint, avail, TextUtils.TruncateAt.END).also { n -> if (i >= 0) names[i] = n }

    private fun subOf(i: Int, it: Item, avail: Float): CharSequence = subs.getOrNull(i) ?: run {
        val bad = it.id in flagged
        val warnW = if (bad) warnPaint.measureText(NOT_WEB) else 0f
        TextUtils.ellipsize(if (bad) it.username.let { u -> if (u.isEmpty()) "" else " · $u" } else subline(it),
            subPaint, avail - warnW, TextUtils.TruncateAt.END).also { n -> if (i >= 0) subs[i] = n }
    }

    // Rows not yet drawn get their words and tiles ready while the phone is idle between frames, a
    // dozen at a time, so the first fast scroll down the list doesn't have to work them out as it goes.
    private var fillAt = 0
    private var filling = false
    private val filler = android.os.MessageQueue.IdleHandler {
        if (width == 0 || !isAttachedToWindow) { filling = false; return@IdleHandler false }
        if (cachedWidth != width) { cachedWidth = width; names.fill(null); subs.fill(null) }
        val avail = width - (6 + 44 + 14 + 24) * d
        var n = 0
        while (fillAt < entries.size && n < 12) {
            entries[fillAt].item?.let { item -> nameOf(fillAt, item, avail); subOf(fillAt, item, avail); icon(item) }
            fillAt++
            n++
        }
        filling = fillAt < entries.size
        filling
    }

    private fun prefill() {
        fillAt = 0
        if (!filling) { filling = true; android.os.Looper.myQueue().addIdleHandler(filler) }
    }

    private fun drawRow(c: Canvas, i: Int, it: Item, top: Float, plain: Boolean = false) {
        if (!plain) {
            val p = if (foldDone != null && it.id in foldIds) (foldT / FOLD_S).coerceIn(0f, 1f) else unfoldP
            if (p >= 0f) { drawFolding(c, i, it, top, p); return }
        }
        val lifted = it.id == liftId
        if ((i >= 0 && i == pressed) || it.id in selected) {
            rf.set(0f, top + 2 * d, width.toFloat(), top + rowH - 2 * d)
            pressPaint.color = if (it.id in selected) Retro.withAlpha(Retro.MUSTARD, 0.14f) else Retro.withAlpha(Retro.INK, 0.06f)
            c.drawRoundRect(rf, 18 * d, 18 * d, pressPaint)
        }
        if (lifted) {
            if (it.favorite && liftStar > 0.004f) {
                starPaint.alpha = (255 * liftStar).toInt()
                Glyphs.draw(c, Glyphs.G.STAR_FILLED, width - 12 * d, top + rowH / 2f, 12 * d, starPaint)
                starPaint.alpha = 255
            }
            return
        }
        val tile = 44 * d
        val ty = top + (rowH - tile) / 2
        rf.set(6 * d, ty, 6 * d + tile, ty + tile)
        val k = picks[it.id]?.value ?: 0f
        if (k <= 0.001f) TileArt.draw(c, rf, it, icon(it), d) else drawPicked(c, it, k)
        val tx = rf.right + 14 * d
        val avail = width - tx - 24 * d
        val name = nameOf(i, it, avail)
        val bad = it.id in flagged
        val warnW = if (bad) warnPaint.measureText(NOT_WEB) else 0f
        val sub = subOf(i, it, avail)
        val note = if (it.id == noteId) noteShown() else 0f
        if (sub.isEmpty() && !bad && note <= 0f) {
            c.drawText(name, 0, name.length, tx, top + rowH / 2f + 6 * d, namePaint)
        } else {
            c.drawText(name, 0, name.length, tx, top + rowH / 2f - 2 * d, namePaint)
            val y = top + rowH / 2f + 17 * d
            if (note < 1f) {
                // The usual line slips down and out as the note comes in (and back after).
                val was = subPaint.alpha
                val wasWarn = warnPaint.alpha
                subPaint.alpha = (was * (1f - note)).toInt()
                warnPaint.alpha = (wasWarn * (1f - note)).toInt()
                if (bad) c.drawText(NOT_WEB, tx, y + 6 * d * note, warnPaint)
                c.drawText(sub, 0, sub.length, tx + warnW, y + 6 * d * note, subPaint)
                subPaint.alpha = was
                warnPaint.alpha = wasWarn
            }
            if (note > 0f) {
                val was = subPaint.color
                subPaint.color = Retro.withAlpha(noteColor, note)
                c.drawText(noteText, tx, y - 6 * d * (1f - note), subPaint)
                subPaint.color = was
            }
        }
        if (it.favorite) Glyphs.draw(c, Glyphs.G.STAR_FILLED, width - 12 * d, top + rowH / 2f, 12 * d, starPaint)
    }

    /**
     * A tile part-way to picked ([k] 0 to 1): its picture shrinks a little and fades as the mustard
     * tile grows in over it, then the check draws itself in one stroke. Unpicking plays it backwards.
     */
    private fun drawPicked(c: Canvas, it: Item, k: Float) {
        val cx = rf.centerX()
        val cy = rf.centerY()
        val f = k.coerceIn(0f, 1f)
        if (f < 1f) {
            c.saveLayerAlpha(rf.left - 2 * d, rf.top - 2 * d, rf.right + 2 * d, rf.bottom + 2 * d, (255 * (1f - f)).toInt())
            c.scale(1f - 0.14f * f, 1f - 0.14f * f, cx, cy)
            TileArt.draw(c, rf, it, icon(it), d)
            c.restore()
        }
        // The check tile springs in from a little smaller (it may overshoot a touch, then settle).
        val s = 0.72f + 0.28f * k
        c.save()
        c.scale(s, s, cx, cy)
        tilePaint.color = Retro.withAlpha(Retro.MUSTARD, f)
        val radius = IconShape.radius(rf.width())
        c.drawRoundRect(rf, radius, radius, tilePaint)
        val p = ((f - 0.3f) / 0.7f).coerceIn(0f, 1f)
        if (p > 0f) {
            val w = rf.width()
            checkPath.reset()
            checkPath.moveTo(rf.left + w * 0.29f, rf.top + w * 0.52f)
            checkPath.lineTo(rf.left + w * 0.44f, rf.top + w * 0.66f)
            checkPath.lineTo(rf.left + w * 0.72f, rf.top + w * 0.37f)
            checkMeasure.setPath(checkPath, false)
            checkPart.reset()
            checkMeasure.getSegment(0f, checkMeasure.length * p, checkPart, true)
            checkInk.color = Retro.BG
            checkInk.strokeWidth = 2.6f * d
            c.drawPath(checkPart, checkInk)
        }
        c.restore()
    }

    /**
     * What a swipe opens up beside the row: a pill in the gap it leaves (never under the row's own
     * words), with the key or the person and what letting go will copy. It lights up once it counts.
     */
    private fun drawSwipeUnder(c: Canvas, top: Float, offset: Float, arm: Float) {
        val right = offset > 0
        val gap = abs(offset) - 10 * d
        if (gap <= 2 * d) return
        val k = (abs(offset) / threshold).coerceIn(0f, 1f)
        val a = arm.coerceIn(0f, 1f)
        val accent = if (right) Retro.MUSTARD else Retro.TEAL
        val l = if (right) 4 * d else width - 4 * d - gap
        rf.set(l, top + 6 * d, l + gap, top + rowH - 6 * d)
        val radius = minOf(18 * d, gap / 2f)
        // The colour fills in as you drag, and floods smoothly once it counts.
        swipePaint.color = Retro.blend(Retro.blend(Retro.CHIP, Retro.withAlpha(accent, 0.32f), k), Retro.withAlpha(accent, 0.92f), a)
        c.drawRoundRect(rf, radius, radius, swipePaint)
        val ink = Retro.blend(Retro.blend(Retro.INK, accent, 0.25f * k), Retro.BG, a)
        val cx = rf.centerX()
        val cy = top + rowH / 2f
        // The glyph comes in first; the word under it only once all of it fits, never cut off.
        val word = if (right) "Password" else "Username"
        val glyphIn = ((gap - 18 * d) / (22 * d)).coerceIn(0f, 1f)
        val wordIn = ((gap - swipeText.measureText(word) - 16 * d) / (16 * d)).coerceIn(0f, 1f)
        c.save()
        c.clipRect(rf)
        val lift = 8 * d * wordIn
        swipeInk.color = Retro.withAlpha(ink, glyphIn)
        swipeInk.strokeWidth = 2.1f * d
        val g = 18 * d * (0.8f + 0.2f * glyphIn) * (1f + 0.08f * a)
        Glyphs.draw(c, if (right) Glyphs.G.KEY else Glyphs.G.USER, cx, cy - lift, g, swipeInk)
        if (wordIn > 0f) {
            swipeText.color = Retro.withAlpha(ink, wordIn)
            swipeText.textAlign = Paint.Align.CENTER
            c.drawText(word, cx, cy + 15 * d + 4 * d * (1f - wordIn), swipeText)
        }
        c.restore()
    }

    // ---- Touch: tap, hold, and swipe ----

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val threshold = 96 * d
    private val spring = Motion.follow()
    /** 1 once a swipe has gone far enough to count (the colour floods in, smoothly). */
    private val armSpring = Motion.press()
    private val clock = Motion.Clock()
    private var swipeRow = -1
    private var swiping = false
    private var armed = false
    private var downX = 0f
    private var downY = 0f

    private val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        // The row lights up once the finger has rested on it a moment, so a drag doesn't flash it.
        override fun onShowPress(e: MotionEvent) {
            val i = indexAt(e.y)
            pressed = if (i >= 0 && entries[i].item != null) i else -1
            if (pressed >= 0) invalidate()
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val i = indexAt(e.y)
            val item = entries.getOrNull(i)?.item ?: return false
            Buzz.buzz(this@RowsView, Buzz.Kind.TICK)
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            val tile = 44 * d
            val ty = tops[i] + (rowH - tile) / 2
            tappedTile.set(loc[0] + 6 * d, loc[1] + ty, loc[0] + 6 * d + tile, loc[1] + ty + tile)
            onTap(item)
            return true
        }
    }).apply { setIsLongpressEnabled(false) }

    // The hold is timed here rather than by Android's (slower) long press, so the ring opens sooner.
    private var holdX = 0f
    private var holdY = 0f
    private var holdRawX = 0f
    private var holdRawY = 0f
    private val holdFire = Runnable {
        if (swiping) return@Runnable
        val i = indexAt(holdY)
        val item = entries.getOrNull(i)?.item ?: return@Runnable
        holding = true
        parent?.requestDisallowInterceptTouchEvent(true)
        onHold(item, holdRawX, holdRawY)
    }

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
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; swiping = false; armed = false
                holdX = e.x; holdY = e.y; holdRawX = e.rawX; holdRawY = e.rawY
                removeCallbacks(holdFire)
                postDelayed(holdFire, Motion.HOLD_MS)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX
                val dy = e.y - downY
                if (abs(dx) > slop || abs(dy) > slop) removeCallbacks(holdFire) else { holdRawX = e.rawX; holdRawY = e.rawY }
                if (!swiping && selected.isEmpty() && abs(dx) > slop && abs(dx) > abs(dy) * 1.6f) {
                    val i = indexAt(downY)
                    if (i >= 0 && entries[i].item != null) {
                        swiping = true
                        swipeRow = i
                        parent?.requestDisallowInterceptTouchEvent(true)
                        // The tap and the hold are off: this is a swipe.
                        val cancel = MotionEvent.obtain(e)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        gd.onTouchEvent(cancel)
                        cancel.recycle()
                        clearPress()
                    }
                }
                if (swiping) {
                    // Past the point where it counts, it drags with a little resistance.
                    val raw = dx - (if (dx > 0) slop else -slop)
                    val over = abs(raw) - threshold
                    val off = if (over > 0) (threshold + over * 0.35f) * (if (raw > 0) 1 else -1) else raw
                    spring.snap(off)
                    val nowArmed = abs(raw) >= threshold
                    if (nowArmed != armed) { armed = nowArmed; armSpring.to(if (armed) 1f else 0f); Buzz.buzz(this, if (armed) Buzz.Kind.TICK else Buzz.Kind.SOFT) }
                    clock.rest()
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (swiping) {
                val item = entries.getOrNull(swipeRow)?.item
                val right = spring.value > 0
                if (armed && item != null && e.actionMasked == MotionEvent.ACTION_UP) {
                    Buzz.buzz(this, Buzz.Kind.CONFIRM)
                    onSwipe(item, right)
                }
                swiping = false
                armed = false
                armSpring.to(0f)
                spring.to(0f)
                clock.rest()
                invalidate()
                return true
            }
        }
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) removeCallbacks(holdFire)
        val r = gd.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) clearPress()
        return r
    }

    private fun clearPress() {
        if (pressed >= 0) { pressed = -1; invalidate() }
    }

    // For the screenshots: rows held part-way through a swipe ([offset] in dp; negative is leftwards; far enough counts).
    private val demoSwipes = HashMap<Int, Float>()

    fun demoSwipe(id: String?, offset: Float) {
        val i = entries.indexOfFirst { it.item?.id == id }
        if (i < 0) return
        demoSwipes[i] = offset * d
        invalidate()
    }
}

/** The orders the list can be in (Show › Sort), and how each one is split into sections. */
object ListOrder {
    const val NAME = 0
    const val ADDED = 1
    const val CHANGED = 2
    const val USED = 3
    /** The choices in the Show sheet. */
    val CHOICES = listOf("Name", "Added", "Changed", "Used")
    /** After the view on the search pill: "All · Newest". */
    val SHORT = listOf("A–Z", "Newest", "Changed", "Most used")
    /** On the line under "Vault". */
    val LINE = listOf("", "newest first", "last changed first", "most used first")

    /**
     * The list in [order], top to bottom, as titled sections: by date ("Today", "Yesterday",
     * "Past 7 days", "Past 30 days", then each month) or, for Used, "Used most" then "Not used yet".
     * A–Z isn't here: it has its letters.
     */
    fun sections(items: List<Item>, order: Int, now: Long = System.currentTimeMillis(),
                 zone: TimeZone = TimeZone.getDefault()): List<Pair<String, List<Item>>> {
        val byName = compareBy<Item>({ it.name.lowercase() }, { it.username.lowercase() })
        if (order == USED) {
            val used = items.filter { it.uses > 0 }
                .sortedWith(compareByDescending<Item> { it.uses }.thenByDescending { it.used }.then(byName))
            val not = items.filter { it.uses == 0 }.sortedWith(byName)
            return listOfNotNull(("Used most" to used).takeIf { used.isNotEmpty() }, ("Not used yet" to not).takeIf { not.isNotEmpty() })
        }
        val at: (Item) -> Long = if (order == ADDED) { i -> i.created } else { i -> i.updated }
        val out = LinkedHashMap<String, MutableList<Item>>()
        for (i in items.sortedWith(compareByDescending(at).then(byName))) out.getOrPut(band(at(i), now, zone)) { ArrayList() }.add(i)
        return out.map { it.key to it.value }
    }

    /** Which section a date falls in, counted in whole days on this phone's clock. */
    fun band(t: Long, now: Long, zone: TimeZone): String {
        val cal = Calendar.getInstance(zone)
        cal.timeInMillis = now
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        val today = cal.timeInMillis
        fun daysBack(n: Int): Long { val c = cal.clone() as Calendar; c.add(Calendar.DAY_OF_YEAR, -n); return c.timeInMillis }
        return when {
            t >= today -> "Today"
            t >= daysBack(1) -> "Yesterday"
            t >= daysBack(6) -> "Past 7 days"
            t >= daysBack(29) -> "Past 30 days"
            else -> java.text.SimpleDateFormat("MMMM yyyy", Locale.getDefault()).apply { timeZone = zone }.format(java.util.Date(t))
        }
    }
}

/**
 * The section name floating at the top while the list moves ("B", "Past 7 days"), in a small glass
 * pill. Drawn here rather than as text in a layout, so changing it mid-fling never re-lays out the screen.
 */
class SectionTag(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val glass = Glass(40f * d, d, null, Glass.Depth.FLOAT)
    private val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.bodyMedium
        textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        letterSpacing = 0.14f
        color = Retro.INK
        textAlign = Paint.Align.CENTER
    }
    var label = ""
        set(v) { if (v != field) { field = v; invalidate() } }

    override fun onDraw(c: Canvas) {
        if (label.isEmpty()) return
        val w = maxOf(40 * d, p.measureText(label) + 28 * d).coerceAtMost(width.toFloat())
        glass.setBounds(0, 0, w.toInt(), height)
        glass.draw(c)
        c.drawText(label, w / 2f, height / 2f - (p.descent() + p.ascent()) / 2f, p)
    }
}

/**
 * Pulled down past the top of the list: a padlock comes down into the gap with its shackle up, and
 * it closes as you pull. At [reach] it clicks shut and warms; let go then and Vault locks.
 */
class PullLock(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val lock = Padlock()
    private val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.body
        textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
    }
    private val clock = Motion.Clock()
    /** 1 once it has clicked shut (it pops a little going there). */
    private val shut = Motion.pop(0f)
    private var pull = 0f
    /** How far past the top it has to be pulled to lock. */
    val reach = 84 * d
    /** Shut: letting go now locks. */
    var armed = false
        private set
    /** Let go to lock: the spring back that follows changes nothing. */
    var spent = false

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun pulled(over: Float) {
        if (spent) return
        pull = over
        val now = over >= reach
        if (now != armed) {
            armed = now
            Buzz.buzz(this, if (now) Buzz.Kind.TICK else Buzz.Kind.SOFT)
            shut.to(if (now) 1f else 0f)
            clock.rest()
        }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val moving = shut.step(clock.dt(), clock.nowMs)
        // It comes in once the pull is clearly a pull, not the list's own little give.
        val show = ((pull - 14 * d) / (reach * 0.4f)).coerceIn(0f, 1f)
        if (show > 0f) {
            val s = shut.value
            val k = (pull / reach).coerceIn(0f, 1f)
            val gap = pull + 40 * d
            val cx = width / 2f
            val cy = gap * 0.4f
            val r = 30 * d * (0.86f + 0.14f * s)
            val col = Retro.blend(Retro.withAlpha(Retro.INK, 0.72f), Retro.MUSTARD, s.coerceIn(0f, 1f))
            lock.draw(c, cx, cy, r, (1f - k) * (1f - s.coerceIn(0f, 1f)), Retro.withAlpha(col, show), Retro.withAlpha(Retro.BG, show))
            // "Pull to lock" gives way to "Let go to lock" as it clicks shut.
            val ty = cy + r * 0.62f + 18 * d
            words.color = Retro.withAlpha(Retro.DIM, show * (1f - s).coerceIn(0f, 1f))
            if (s < 0.99f) c.drawText("Pull to lock", cx, ty, words)
            words.color = Retro.withAlpha(Retro.MUSTARD, show * s.coerceIn(0f, 1f))
            if (s > 0.01f) c.drawText("Let go to lock", cx, ty, words)
        }
        if (moving) postInvalidateOnAnimation() else clock.rest()
    }
}

/** The picture when a search finds nothing: a magnifier in a sunken circle that looks left and right once. */
class SearchMiss(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val well = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.withAlpha(android.graphics.Color.BLACK, 0.24f) }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f * d; strokeCap = Paint.Cap.ROUND; color = Retro.withAlpha(Retro.INK, 0.86f)
    }
    private val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f * d; strokeCap = Paint.Cap.ROUND; color = Retro.withAlpha(Retro.INK, 0.32f)
    }
    private val arc = RectF()
    private val clock = Motion.Clock()
    /** Seconds into the look round, or below 0 while it's still. */
    private var t = -1f

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** Looks left, then right, then settles back. */
    fun look() {
        if (!Motion.on) return
        t = 0f
        clock.rest()
        postInvalidateOnAnimation()
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        c.drawCircle(cx, cy, minOf(width, height) / 2f, well)
        var x = 0f
        var lean = 0f
        if (t >= 0f) {
            t += clock.dt()
            val u = t / 1.6f
            if (u >= 1f) t = -1f
            else {
                // One look each way, smaller the second time, then home.
                val w = kotlin.math.sin(u * 2f * Math.PI.toFloat()) * (1f - u)
                x = -w * 11 * d
                lean = -w * 10f
                postInvalidateOnAnimation()
            }
        }
        val r = 13 * d
        val lx = cx - 4 * d + x
        val ly = cy - 4 * d
        c.save()
        c.rotate(lean, lx, ly)
        c.drawCircle(lx, ly, r, ink)
        val k = 0.7071f
        c.drawLine(lx + r * k + 1.5f * d, ly + r * k + 1.5f * d, lx + (r + 11 * d) * k, ly + (r + 11 * d) * k, ink)
        arc.set(lx - r + 4.5f * d, ly - r + 4.5f * d, lx + r - 4.5f * d, ly + r - 4.5f * d)
        c.drawArc(arc, 200f, 55f, false, glint)
        c.restore()
    }
}
