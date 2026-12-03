package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Adding or changing an item, on one page laid out exactly like the item page: the tile and name on top
 * (tap the tile for a picture; folder and favorite are the small chips under the name), then the same
 * panes of glass with a row per field, each one typed into where it sits, and notes in a pane of their
 * own. Close and Save ride in the dock just above the keyboard, so you never reach up to finish. For a
 * new item the kind (login, card, note) is picked in the dock too. The password's dice open the
 * generator. Leaving without saving can be undone.
 *
 * Opened from an item page ([grow] is that page's dock), it doesn't cover the page: it becomes it. It
 * comes up whole, never stretched or cut: from where the page's tile and name are, it rises into place
 * over the same blurred list and the same glow as the page fades, the values gain the line you type
 * on, and what the page didn't show (empty fields, Add website, Add field) fades in a beat later.
 * Leaving takes it back down into the item page. Opened from the list (the ring's Edit, or +), it
 * rises in the same way over the list, which frosts behind it. Rows you add or remove later open and
 * shut by moving and clipping, never a layout pass ([Growing], [restackAll]).
 */
@SuppressLint("ViewConstructor")
class EditorScreen(host: MainActivity, private val id: String?, startKind: Kind, private val restored: Item? = null,
                   private val grow: android.graphics.RectF? = null, held: Boolean = false, startName: String = "") : Screen(host) {

    private val d = resources.displayMetrics.density

    // ---- Glass: the item page turning into this one (declared before init, which uses them) ----
    // Always glass: from the item page it turns out of that page; from anywhere else (the ring's Edit,
    // +, Health) it rises in place over the screen below, which frosts behind it, the same blurred look.
    override val glass: Boolean get() = true
    override val way: Way get() = Way.RISE
    private var opening = Motion.settle(0f)
    private var openRun: Motion.Runner? = null
    private var pullRun: Motion.Runner? = null
    private var pull = 0f
    private var lean = 0f
    private var leaving = false
    /** Swiped up from the item page: how far your thumb has it open (it stays there until you let go). */
    var followed = 0f
        private set
    private var holding = held
    private var drawnYet = false
    private var letGo: (() -> Unit)? = null
    /** Swiping down: how far, and the touch that goes with it. */
    private var sinking = false
    private var sink = 0f
    /** Save, which says Saved (its check drawing itself again) as the editor folds away. */
    private var saveBtn: LensButton? = null
    private val slop = android.view.ViewConfiguration.get(host).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var vt: android.view.VelocityTracker? = null
    private val original: Item? = id?.let { Session.data?.byId(it) }
    private val draft: Item = restored ?: original?.copy() ?: Item(kind = startKind, name = startName, login = if (startKind == Kind.LOGIN) Login() else null)
    private val originalJson = (original ?: Item(id = draft.id, kind = startKind, created = draft.created, login = if (startKind == Kind.LOGIN) Login() else null)).toJson().toString()
    private val page = Page(context, bottomAlign = true)
    private val form = Ui.vbox(context)
    private var sheet: Sheet? = null
    /** The rows you type in, for their lines to draw in as it opens. */
    private val rows = ArrayList<EditRow>()
    /** What the item page didn't show, which fades in a beat after the rest as it turns into the editor. */
    private val growing = ArrayList<Growing>()
    private var lines = 1f
    /** How far the page sits below where it belongs, at the start: where the item page had its header. */
    private var shift = 0f
    private var saved = false

    // Fields, by kind (only the ones on screen are used).
    private val name = Ui.input(context, "Name")
    private val user = Ui.input(context, "Username or email")
    private val pass = Ui.input(context, "Password", secret = true, mono = true)
    private val totp = Ui.input(context, "otpauth://… or the setup key", mono = true)
    private val notes = Ui.input(context, "Notes", multiline = true)
    private val holder = Ui.input(context, "Name on card")
    private val number = Ui.input(context, "Card number", mono = true)
    private val brand = Ui.input(context, "Visa, Mastercard…")
    private val month = Ui.input(context, "MM", mono = true)
    private val year = Ui.input(context, "YYYY", mono = true)
    private val code = Ui.input(context, "CVC", secret = true, mono = true)
    private var passCaption: TextView? = null
    private val uriRows = ArrayList<Pair<EditText, LoginUri?>>()
    private var mainPane: LinearLayout? = null
    private var addSite: View? = null
    private val fieldRows = ArrayList<Triple<EditText, EditText, CustomField>>()
    private var fieldPane: Growing? = null
    private var addField: View? = null
    private val identityInputs = LinkedHashMap<String, EditText>()
    private var folder = draft.folder
    private var favOn = draft.favorite
    private var tileView: TileView? = null
    private val folderChip = chip("") { pickFolder() }
    private val favChip = chip("") { v ->
        favOn = !favOn
        Buzz.buzz(v, Buzz.Kind.SOFT)
        paintChips()
        // Starred: the chip pops and a spark flies off its star.
        if (favOn) v.post { sparkStar(v as TextView) }
    }

    private fun sparkStar(t: TextView) {
        val a = IntArray(2)
        val b = IntArray(2)
        t.getLocationInWindow(a)
        getLocationInWindow(b)
        val x = a[0] - b[0] + t.totalPaddingLeft + t.paint.measureText("★") / 2f
        Motion.squeeze(t, 1f, from = 1.12f)
        Motion.spark(this, x, a[1] - b[1] + t.height / 2f)
    }

    init {
        page.content.addView(form, Ui.lp())

        // ---- The dock: kind (when new), then Close · Save ----
        if (original == null && restored == null) {
            val kinds = listOf(Kind.LOGIN, Kind.CARD, Kind.NOTE)
            page.dock.addView(Ui.pills(context, listOf("Login", "Card", "Note"), kinds.indexOf(draft.kind).coerceAtLeast(0)) { k ->
                readInto(draft)
                draft.kind = kinds[k]
                if (draft.kind == Kind.LOGIN && draft.login == null) draft.login = Login()
                if (draft.kind == Kind.CARD && draft.card == null) draft.card = Card()
                buildForm()
            }, Ui.lp(bottom = (10 * d).toInt()))
        }
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.CLOSE) { host.pop() })
        val sb = Ui.button(context, "Save", filled = true, glyph = Glyphs.G.CHECK) { save() }
        sb.minHeight = (52 * d).toInt()
        saveBtn = sb
        bar.addView(sb, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))

        if (draft.kind == Kind.CARD && draft.card == null) draft.card = Card()
        buildForm()
        run {
            // Glass, not a screen of its own: the blurred list shows through.
            background = null
            isClickable = true
            // The keyboard coming and going changes the height: everything stays where it belongs.
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (!leaving) frame() }
            page.alpha = 0f
            // Just before the first frame (once sizes are known), it starts as the item page and opens.
            viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    viewTreeObserver.removeOnPreDrawListener(this)
                    // Everything where it starts (each part still shut), then from where the item page's tile is to where this one is.
                    restackAll()
                    val from = (under as? DetailScreen)?.tileTop()
                    val t = tileView
                    if (from != null && t != null) {
                        val at = IntArray(2)
                        t.getLocationOnScreen(at)
                        shift = from - at[1]
                    } else if (under !is DetailScreen) {
                        // Over the list: up from a little below where it belongs.
                        shift = height * 0.1f
                    }
                    opening.snap(if (holding) followed else 0f)
                    frame()
                    drawnYet = true
                    if (!holding) {
                        opening.to(1f)
                        openRun = Motion.run(this@EditorScreen, opening, { frame() })
                    }
                    letGo?.invoke()
                    letGo = null
                    return true
                }
            })
        }
        pass.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { showStrength() }
        })
    }

    override fun onShown() {
        if (original == null && restored == null && name.text.isEmpty()) host.showKeyboard(name)
    }

    private fun smooth(x: Float): Float { val k = x.coerceIn(0f, 1f); return k * k * (3f - 2f * k) }

    /** How much what the item page didn't show has faded in, for how far it has turned into the editor. */
    private fun freshK(): Float = smooth((opening.value - 0.3f) / 0.5f)

    /** Puts everything where it is for how far it has turned, and how far a back gesture pulls it. */
    private fun frame() {
        val p = opening.value
        val q = p.coerceIn(0f, 1f)
        // The item page gives way as this one, in the same places, comes up in its stead: both rise
        // together, their panes one thing turning into the other. The item page's words go first,
        // so the two pages' words never sit one over the other.
        val k = smooth((q - 0.04f) / 0.3f)
        page.alpha = k
        page.drift = shift * (1f - p)
        val detail = under as? DetailScreen
        if (detail != null) {
            detail.alpha = 1f - k
            detail.words(1f - smooth(q / 0.16f))
            detail.rise = shift * q
        } else {
            // Over the list (or Health): it frosts as this comes up, and clears as it goes.
            under?.let { Motion.frost(it, q * (1f - 0.55f * pull)) }
        }
        // What the item page didn't have fades in, whole and in its place, and the lines you type on draw in.
        val g = freshK()
        for (v in growing) v.alpha = g
        lines = smooth((q - 0.2f) / 0.6f)
        for (r in rows) r.k = lines
        // A back gesture: it shrinks a little toward the dock and leans with your thumb.
        val s = 1f - 0.06f * pull
        pivotX = width / 2f
        pivotY = height.toFloat()
        scaleX = s
        scaleY = s
        translationX = lean
    }

    /** Made ahead, then swiped up: it waits under your thumb instead of opening by itself. */
    fun hold() { if (!drawnYet) holding = true }

    /** Swiped up from the item page: it turns [k] of the way (0 to 1), right under your thumb. */
    fun follow(k: Float) {
        followed = k
        if (!drawnYet || leaving) return
        openRun?.cancel()
        opening.snap(k)
        frame()
    }

    /** Let go of a swipe up: it opens the rest of the way ([open]), carrying on at [speed], or folds back into the item page. */
    fun release(open: Boolean, speed: Float) {
        if (!drawnYet) { letGo = { release(open, speed) }; return }
        holding = false
        if (leaving) return
        if (!open) { if (host.top() === this) host.pop(); return }
        openRun?.cancel()
        // The rest of the way without overshooting: it settles into place.
        opening = Motion.settle(0f)
        opening.snap(followed, speed.coerceIn(-8f, 8f))
        opening.to(1f)
        openRun = Motion.run(this, opening, { frame() })
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (leaving || holding || sheet != null || host.top() !== this) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; sinking = false
                vt?.recycle()
                vt = android.view.VelocityTracker.obtain().also { it.addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dy = e.y - downY
                // Swiping down, with nothing above to scroll back to: done editing.
                if (dy > slop && dy > kotlin.math.abs(e.x - downX) * 1.3f && !page.scroll.canScrollVertically(-1)) {
                    sinking = true
                    downY = e.y
                    sink = 0f
                    openRun?.cancel()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!sinking) return super.onTouchEvent(e)
        vt?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> { sink = (e.y - downY).coerceAtLeast(0f); sunk() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                sinking = false
                vt?.computeCurrentVelocity(1000)
                val vy = vt?.yVelocity ?: 0f
                vt?.recycle()
                vt = null
                if (e.actionMasked == MotionEvent.ACTION_UP && (sink > 110 * d || vy > 900 * d) && vy > -600 * d) finish() else sinkBack()
            }
        }
        return true
    }

    /** Swiping down: it folds away as you go (back into the item page, or down over the list as it clears). */
    private fun sunk() {
        opening.snap(1f - (sink / (height * 0.45f)).coerceIn(0f, 0.85f))
        frame()
    }

    private fun sinkBack() {
        opening = Motion.settle(opening.value)
        opening.to(1f)
        openRun = Motion.run(this, opening, { frame() })
    }

    /** Swiped down: done. Saved if anything changed, then back where it came from. */
    private fun finish() {
        readInto(draft)
        if (draft.toJson().toString() == originalJson) { host.hideKeyboard(); host.pop(); return }
        save()
        // Couldn't save (it says why): it stays open, with your changes.
        if (!saved) sinkBack()
    }

    /** For the screenshots: swiped [px] down, thumb still down. */
    fun demoSink(px: Float) { openRun?.cancel(); sink = px; sunk() }

    /** For the screenshots: held part-way turned ([p] 0 to 1). */
    fun demoAt(p: Float) { openRun?.cancel(); opening.snap(p); frame() }

    override fun leave(done: () -> Unit) {
        leaving = true
        sheet?.close()
        pullRun?.cancel()
        openRun?.cancel()
        // Back into the item page, without a bounce; any pull lets go on the way.
        val p0 = opening.value.coerceAtLeast(0.001f)
        val pull0 = pull
        val lean0 = lean
        opening = Motion.settle(opening.value)
        opening.to(0f)
        openRun = Motion.run(this, opening, { v ->
            val k = (v / p0).coerceIn(0f, 1f)
            pull = pull0 * k
            lean = lean0 * k
            frame()
        }, { unhide(); done() })
    }

    /** The item page it turned out of, shown again where it was. */
    private fun unhide() {
        (under as? DetailScreen)?.let { it.alpha = 1f; it.words(1f); it.rise = 0f }
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(restacker)
        super.onDetachedFromWindow()
        unhide()
    }

    override fun backPull(p: Float, fromLeft: Boolean) {
        if (leaving) return
        pullRun?.cancel()
        pull = p
        lean = (if (fromLeft) 1f else -1f) * p * width * 0.04f
        frame()
    }

    override fun backSettle() {
        if (leaving) return
        val pull0 = pull
        val lean0 = lean
        val s = Motion.sheet(1f)
        s.to(0f)
        pullRun?.cancel()
        pullRun = Motion.run(this, s, { v -> pull = pull0 * v; lean = lean0 * v; frame() })
    }

    override fun onBack(): Boolean {
        sheet?.let { it.close(); return true }
        return false
    }

    private fun gap() = (10 * d).toInt()

    /** A small glass chip (folder, favorite). */
    private fun chip(text: String, onClick: (View) -> Unit): TextView {
        val t = Ui.text(context, text, 13.5f, Fonts.body, Retro.withAlpha(Retro.INK, 0.86f))
        t.isSingleLine = true
        t.setPadding((12 * d).toInt(), (5 * d).toInt(), (12 * d).toInt(), (5 * d).toInt())
        t.background = Lens(d)
        Ui.pressable(t)
        t.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onClick(it) }
        return t
    }

    private fun paintChips() {
        folderChip.text = (if (folder.isEmpty()) "No folder" else folder) + "  ▾"
        Ui.paintPill(favChip, favOn)
        favChip.text = if (favOn) "★ Favorite" else "☆ Favorite"
        favChip.textSize = 13.5f
    }

    /** Marks [v] as something the item page didn't show, so it fades in a beat after the rest of the editor. */
    private fun <T : Growing> fresh(v: T, isNew: Boolean = true): T {
        if (isNew) { v.alpha = freshK(); growing.add(v) }
        return v
    }

    /** A pane of glass, exactly as on the item page. */
    private fun pane(isNew: Boolean = false): Growing = fresh(Growing(context).apply {
        orientation = LinearLayout.VERTICAL
        panel = Glass(22 * d, d, Retro.withAlpha(Retro.SHEET, 0.8f))
    }, isNew)

    /**
     * Where everything sits for how open each part is, worked out just before each frame is drawn: what's
     * below a part still opening slides up over the room it doesn't take yet, the part shows only its
     * open share, and the page stays anchored at the bottom (the header rises as the parts open). No
     * layout pass, so opening and closing the editor is only moving and clipping.
     */
    private fun restackAll() {
        val short = restack(form)
        val room = (page.scroll.height - page.scroll.paddingTop - page.scroll.paddingBottom).toFloat()
        val full = page.content.height.toFloat()
        val anchor = maxOf(0f, room - (full - short)) - maxOf(0f, room - full)
        if (form.translationY != anchor) form.translationY = anchor
        // The header's glow stays behind the tile.
        val t = tileView
        val g = page.backdrop as? Glow
        if (t != null && g != null) { val (x, y) = page.centreOf(t); g.centre(x, y) }
    }

    /** Lays out [g]'s parts by translation for how open each is; returns how much shorter they look than they're laid out. */
    private fun restack(g: android.view.ViewGroup): Float {
        val across = (g as? LinearLayout)?.orientation == LinearLayout.HORIZONTAL
        var acc = 0f
        for (i in 0 until g.childCount) {
            val v = g.getChildAt(i)
            if (v.visibility == View.GONE) continue
            if (!across && v.translationY != -acc) v.translationY = -acc
            if (v is Growing) {
                val inner = restack(v)
                val h = v.height.toFloat()
                val short = inner + (1f - v.open.coerceIn(0f, 1f)) * (h - inner)
                v.shown = if (short < 0.5f) -1f else h - short
                if (!across) acc += short
            }
        }
        return acc
    }

    private val restacker = android.view.ViewTreeObserver.OnPreDrawListener { Perf.time("editor restack") { restackAll() }; true }

    override fun onAttachedToWindow() {
        Perf.time("editor attach") { attachNow() }
        viewTreeObserver.addOnPreDrawListener(restacker)
    }

    private fun attachNow() = super.onAttachedToWindow()

    override fun onMeasure(w: Int, h: Int) = Perf.time("editor measure") { measureNow(w, h) }
    private fun measureNow(w: Int, h: Int) = super.onMeasure(w, h)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Perf.time("editor layout") { layoutNow(changed, l, t, r, b) }
    private fun layoutNow(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = super.onLayout(changed, l, t, r, b)

    /**
     * One row of a pane, the item page's row with a line to type on: [caption] over [input], what's on
     * the right after it (each the same size, in one column), and an orange [note] under it.
     */
    private fun row(caption: String, input: EditText, vararg extra: View, note: TextView? = null, isNew: Boolean = false): EditRow {
        Ui.detach(input)
        val cap = Ui.label(context, caption)
        val r = EditRow(context, cap, input)
        r.setPadding((18 * d).toInt(), (11 * d).toInt(), (8 * d).toInt(), (11 * d).toInt())
        r.minimumHeight = (62 * d).toInt()
        val words = Ui.vbox(context)
        words.addView(cap)
        input.setPadding(0, 0, 0, (5 * d).toInt())
        words.addView(input, Ui.lp(top = (2 * d).toInt()))
        if (note != null) words.addView(note, Ui.lp())
        r.addView(words, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        for (x in extra) { Ui.detach(x); r.addView(x, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP)) }
        r.k = lines
        rows.add(r)
        return fresh(r, isNew)
    }

    /** "Add website", "Add field": a quiet last row of a pane, a plus in the accent and the words. */
    private fun addRow(words: String, onClick: () -> Unit): Growing {
        val r = Growing(context)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPadding((18 * d).toInt(), 0, (18 * d).toInt(), 0)
        r.minimumHeight = (50 * d).toInt()
        val plus = GlyphView(context, Glyphs.G.PLUS, Retro.MUSTARD)
        r.addView(plus, LinearLayout.LayoutParams((18 * d).toInt(), (18 * d).toInt()).apply { rightMargin = (12 * d).toInt() })
        r.addView(Ui.text(context, words, 15f, Fonts.body, Retro.withAlpha(Retro.INK, 0.8f)))
        r.isClickable = true
        r.background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), android.graphics.drawable.ColorDrawable(Retro.withAlpha(Retro.INK, 0.06f)))
            setExitFadeDuration(240)
        }
        r.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); onClick() }
        return fresh(r)
    }

    /** A row you just added springs open where it is. */
    private fun growIn(v: Growing) {
        v.open = 0f
        val s = Motion.sheet(0f)
        s.to(1f)
        Motion.run(v, s, { x -> v.open = x.coerceAtLeast(0f) })
    }

    /** A row you removed folds shut, then goes. */
    private fun foldAway(v: Growing, gone: () -> Unit) {
        growing.remove(v)
        val s = Motion.settle(v.open)
        s.to(0f)
        Motion.run(v, s, { x -> v.open = x.coerceAtLeast(0f) }, gone)
    }

    private fun buildForm() {
        form.removeAllViews()
        rows.clear()
        growing.clear()

        // ---- The header, as on the item page: the tile, the name, then folder and favorite ----
        val head = Ui.hbox(context)
        head.setPadding((4 * d).toInt(), (36 * d).toInt(), 0, (18 * d).toInt())
        head.gravity = Gravity.TOP
        val tile = TileView(context, draft)
        tileView = tile
        tile.isClickable = true
        Ui.pressable(tile, 0.92f)
        tile.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); openPicture() }
        tile.contentDescription = "Picture"
        head.addView(tile, LinearLayout.LayoutParams((56 * d).toInt(), (56 * d).toInt()).apply { rightMargin = (16 * d).toInt() })
        val words = Ui.vbox(context)
        name.setText(draft.name)
        name.hint = if (original != null) "Name" else "New ${draft.kind.name.lowercase()}"
        name.typeface = Fonts.display
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
        name.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        name.setPadding(0, 0, 0, (2 * d).toInt())
        Ui.detach(name)
        words.addView(name, Ui.lp())
        val chips = Ui.hbox(context)
        Ui.detach(folderChip); Ui.detach(favChip)
        chips.addView(folderChip, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { rightMargin = (8 * d).toInt() })
        chips.addView(favChip)
        paintChips()
        words.addView(chips, Ui.lp(top = (4 * d).toInt()))
        head.addView(words, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        form.addView(head, Ui.lp())
        // The item page's glow, the tile's own colour, behind the header (it moves with the tile).
        val tone = AppIcons.tone(context, draft)
        // (It's kept behind the tile as things move, by restackAll.)
        if (tone != null) {
            val glow = (page.backdrop as? Glow) ?: Glow(d).also { g -> page.backdrop = g }
            glow.color = tone
        } else page.backdrop = null

        // ---- The fields, in the item page's panes ----
        mainPane = null
        addSite = null
        if (draft.kind != Kind.NOTE) {
            val main = pane()
            mainPane = main
            form.addView(main, Ui.lp(bottom = gap()))
            when (draft.kind) {
                Kind.LOGIN -> loginForm(main)
                Kind.CARD -> cardForm(main)
                Kind.IDENTITY -> identityForm(main)
                Kind.NOTE -> {}
            }
        }

        // Your own fields, with Add field last.
        fieldRows.clear()
        val fp = pane(isNew = draft.fields.isEmpty())
        fieldPane = fp
        form.addView(fp, Ui.lp(bottom = gap()))
        for (f in draft.fields) addFieldRow(f)
        val af = addRow("Add field") { addFieldRow(CustomField("", ""), focus = true) }
        addField = af
        fp.addView(af, Ui.lp())

        // Notes, in a pane of their own.
        notes.setText(draft.notes)
        notes.minLines = if (draft.kind == Kind.NOTE) 6 else 1
        notes.maxLines = if (draft.kind == Kind.NOTE) 14 else 4
        notes.gravity = Gravity.TOP
        val np = pane(isNew = draft.notes.isEmpty())
        np.addView(row("Notes", notes), Ui.lp())
        form.addView(np, Ui.lp(bottom = gap()))
    }

    /** Folder: the folders you have, or a new one, in a sheet. */
    private fun pickFolder() {
        host.hideKeyboard()
        if (sheet != null) return
        sheet = FolderSheet.open(host, this, folder, title = "Folder", action = "Done", onClosed = { sheet = null }) { f -> folder = f; paintChips() }
    }

    // ---- Picture: a logo, your own photo, or the letter (the header's tile) ----

    /** For the screenshots: the picture sheet, with something searched. */
    fun showPicture(q: String) { openPicture(); (sheet as? PictureSheet)?.search(q) }

    private fun openPicture() {
        host.hideKeyboard()
        if (sheet != null) return
        // What's typed so far (the name, the site) helps find the right logo.
        readInto(draft)
        sheet = PictureSheet.openFor(host, this, draft, { pictureChanged() }, onMake = { openBadge() }) { sheet = null }
    }

    private fun pictureChanged() {
        tileView?.invalidate()
    }

    /** "Make an icon": letters, colour and look, for things with no logo. */
    private fun openBadge() {
        if (sheet != null) return
        sheet = BadgeSheet.openFor(host, this, draft, { pictureChanged() }) { sheet = null }
    }

    /** For the screenshots: the icon maker, with the whole name. */
    fun showBadge() { readInto(draft); openBadge(); (sheet as? BadgeSheet)?.demo() }

    private fun loginForm(main: LinearLayout) {
        val l = draft.login ?: Login().also { draft.login = it }
        user.setText(l.username)
        main.addView(row("Username", user, isNew = l.username.isEmpty()), Ui.lp())
        pass.setText(l.password)
        lateinit var eye: GlyphTap
        eye = GlyphTap(context, Glyphs.G.EYE) {
            eye.slash = !eye.slash
            Ui.reveal(pass, eye.slash)
        }
        val gen = GlyphTap(context, Glyphs.G.DICE) { openGenerator() }
        val pr = row("Password", pass, eye, gen, isNew = l.password.isEmpty())
        passCaption = pr.caption
        main.addView(pr, Ui.lp())
        showStrength()
        totp.setText(l.totp)
        // A screenshot of the site's QR code fills this in, so there's nothing to type.
        val scan = GlyphTap(context, Glyphs.G.QR) { scanQr() }
        main.addView(row("2FA setup key", totp, scan, isNew = l.totp.isEmpty()), Ui.lp())
        uriRows.clear()
        for (u in l.uris) addUriRow(u)
        if (l.uris.isEmpty()) addUriRow(null)
        val add = addRow("Add website") { addUriRow(null, focus = true) }
        addSite = add
        main.addView(add, Ui.lp())
    }

    private fun addUriRow(u: LoginUri?, focus: Boolean = false) {
        val main = mainPane ?: return
        val e = Ui.input(context, "example.com")
        e.setText(u?.value.orEmpty())
        e.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        val pair = e to u
        lateinit var row: EditRow
        val caption = when {
            u?.value?.startsWith(Domains.APP_SCHEME) == true -> if (u.certPin != null) "App · signature checked" else "App"
            u?.match == Match.HOST -> "Website · exact host"
            u?.match == Match.NEVER -> "Website · never fill"
            u?.match == Match.EXACT || u?.match == Match.STARTS -> "Website · exact address"
            else -> "Website"
        }
        // Under it, a quiet orange note when the address can't be a real website (".con", no ending).
        val note = Ui.text(context, "", 13f, Fonts.body, Retro.ORANGE)
        note.setPadding(0, (2 * d).toInt(), 0, 0)
        val check = Runnable {
            val why = Domains.addressProblem(e.text.toString())
            note.text = why.orEmpty()
            note.visibility = if (why == null) View.GONE else View.VISIBLE
        }
        check.run()
        e.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                // Wait for a pause, so it doesn't complain halfway through typing ".com".
                note.removeCallbacks(check)
                note.postDelayed(check, 900)
            }
        })
        val remove = GlyphTap(context, Glyphs.G.CLOSE, Retro.DIM) {
            uriRows.remove(pair)
            rows.remove(row)
            foldAway(row) { main.removeView(row) }
        }
        row = row(caption, e, remove, note = note, isNew = u == null)
        uriRows.add(pair)
        // Websites sit after the other fields, before Add website.
        val at = addSite?.let { main.indexOfChild(it) }?.takeIf { it >= 0 } ?: main.childCount
        main.addView(row, at, Ui.lp())
        if (focus) { growIn(row); e.requestFocus(); host.showKeyboard(e) }
    }

    /** From Password health: straight to the first address that isn't a website, ready to fix. */
    fun focusBadAddress() {
        val e = uriRows.firstOrNull { Domains.addressProblem(it.first.text.toString()) != null }?.first ?: return
        e.requestFocus()
        e.setSelection(e.text.length)
        host.showKeyboard(e)
    }

    private fun addFieldRow(f: CustomField, focus: Boolean = false) {
        val pane = fieldPane ?: return
        val n = Ui.input(context, "Field name")
        val v = Ui.input(context, "Value", secret = f.type == FieldType.HIDDEN, mono = f.type == FieldType.HIDDEN)
        n.setText(f.name); v.setText(f.value)
        // The field's name is typed where a caption would be.
        n.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        n.typeface = Fonts.bodyMedium
        n.letterSpacing = 0.16f
        n.setTextColor(Retro.DIM)
        n.setPadding(0, 0, 0, 0)
        val t = Triple(n, v, f)
        lateinit var row: EditRow
        val remove = GlyphTap(context, Glyphs.G.CLOSE, Retro.DIM) {
            fieldRows.remove(t)
            rows.remove(row)
            foldAway(row) { pane.removeView(row) }
        }
        row = row(if (f.type == FieldType.HIDDEN) "Hidden field" else "Field", v, remove, isNew = focus)
        // Its own name in place of the caption.
        val words = row.caption.parent as LinearLayout
        words.removeView(row.caption)
        words.addView(n, 0, Ui.lp())
        fieldRows.add(t)
        val at = addField?.let { pane.indexOfChild(it) }?.takeIf { it >= 0 } ?: pane.childCount
        pane.addView(row, at, Ui.lp())
        if (focus) { growIn(row); n.requestFocus(); host.showKeyboard(n) }
    }

    private fun cardForm(main: LinearLayout) {
        val c = draft.card ?: Card().also { draft.card = it }
        holder.setText(c.holder); number.setText(c.number); brand.setText(c.brand)
        month.setText(c.expMonth); year.setText(c.expYear); code.setText(c.code)
        number.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        month.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        year.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        code.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        main.addView(row("Cardholder", holder, isNew = c.holder.isEmpty()), Ui.lp())
        main.addView(row("Number", number, isNew = c.number.isEmpty()), Ui.lp())
        // Expiry and the code side by side, so the card fits on one page.
        val pair = fresh(Growing(context).apply { orientation = LinearLayout.HORIZONTAL }, c.expMonth.isEmpty() && c.code.isEmpty())
        month.minEms = 2; year.minEms = 3
        val exp = row("Expires", month)
        val words = month.parent as LinearLayout
        val both = Ui.hbox(context)
        words.removeView(month)
        both.addView(month, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        both.addView(Ui.text(context, "/", 16.5f, Fonts.body, Retro.DIM), LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (6 * d).toInt(); rightMargin = (6 * d).toInt() })
        Ui.detach(year)
        both.addView(year, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP))
        words.addView(both, Ui.lp(top = (2 * d).toInt()))
        exp.hair = false
        val sec = row("Security code", code)
        sec.hair = false
        pair.addView(exp, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        pair.addView(sec, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        main.addView(pair, Ui.lp())
        main.addView(row("Brand", brand, isNew = c.brand.isEmpty()), Ui.lp())
    }

    private fun identityForm(main: LinearLayout) {
        val o = draft.identity ?: org.json.JSONObject().also { draft.identity = it }
        identityInputs.clear()
        for (k in o.keys()) {
            val e = Ui.input(context, k)
            e.setText(o.optString(k))
            identityInputs[k] = e
            main.addView(row(k.replace(Regex("([a-z])([A-Z])"), "$1 $2"), e, isNew = o.optString(k).isEmpty()), Ui.lp())
        }
    }

    /** The password's caption says how strong it is, in the strength's colour. */
    private fun showStrength() {
        val cap = passCaption ?: return
        val p = pass.text.toString()
        if (p.isEmpty()) { cap.text = "PASSWORD"; cap.setTextColor(Retro.DIM); return }
        val bits = Generator.estimateBits(p)
        cap.text = "Password · ${Generator.strengthWord(bits).lowercase()}".uppercase()
        cap.setTextColor(Retro.strengthColor(Generator.strength(bits)))
    }

    /** Picks a screenshot with the 2FA QR code in it and reads the setup key from it. */
    private fun scanQr() {
        host.hideKeyboard()
        host.openFile("image/*") { uri ->
            if (uri == null) return@openFile
            val text = try { QrRead.fromImage(context, uri) } catch (e: Exception) { null }
            when {
                text == null -> host.note("No QR code found in that picture")
                text.startsWith("otpauth-migration:", true) -> host.note("That's an authenticator app's export, not a site's setup code")
                Totp.parse(text) != null -> {
                    totp.setText(text)
                    Buzz.buzz(this, Buzz.Kind.CONFIRM)
                    host.note("2FA added · codes will show once you save")
                }
                else -> host.note("That QR code isn't a 2FA setup code")
            }
        }
    }

    /** Opens the generator sheet over the editor. */
    fun showGenerator() = openGenerator()
    /** For the screenshots: the generator open, a new password part-way through rolling in. */
    fun demoRoll(at: Float) { openGenerator(); (sheet as? GeneratorSheet)?.demoRoll(at) }

    private fun openGenerator() {
        host.hideKeyboard()
        if (sheet != null) return
        sheet = GeneratorSheet.openFor(host, this, { pw ->
            pass.setText(pw)
            Ui.reveal(pass, true)
        }) { sheet = null }
    }

    /** Copies what's on screen into [it]. */
    private fun readInto(it: Item) {
        it.name = name.text.toString().trim()
        it.notes = notes.text.toString()
        it.favorite = favOn
        it.folder = folder
        it.fields.clear()
        for ((n, v, f) in fieldRows) {
            if (n.text.isBlank() && v.text.isEmpty()) continue
            it.fields.add(CustomField(n.text.toString().trim(), v.text.toString(), f.type))
        }
        when (it.kind) {
            Kind.LOGIN -> {
                val l = it.login ?: Login().also { x -> it.login = x }
                l.username = user.text.toString().trim()
                it.setPassword(pass.text.toString())
                l.totp = totp.text.toString().trim()
                val uris = uriRows.mapNotNull { (e, old) ->
                    val v = e.text.toString().trim()
                    if (v.isEmpty()) null
                    else if (old != null && old.value == v) old
                    else LoginUri(v, old?.match ?: Match.BASE)
                }
                l.uris.clear(); l.uris.addAll(uris)
            }
            Kind.CARD -> {
                val c = it.card ?: Card().also { x -> it.card = x }
                c.holder = holder.text.toString().trim()
                c.number = number.text.toString().filter { ch -> !ch.isWhitespace() }
                c.brand = brand.text.toString().trim()
                c.expMonth = month.text.toString().trim()
                c.expYear = year.text.toString().trim()
                c.code = code.text.toString().trim()
            }
            Kind.IDENTITY -> {
                val o = org.json.JSONObject()
                for ((k, e) in identityInputs) if (e.text.isNotEmpty()) o.put(k, e.text.toString())
                it.identity = o
            }
            Kind.NOTE -> {}
        }
        if (it.kind != Kind.LOGIN) it.login = null
        if (it.kind != Kind.CARD) it.card = null
    }

    private fun save() {
        val data = Session.data ?: return
        readInto(draft)
        if (draft.name.isEmpty()) {
            draft.name = when (draft.kind) {
                Kind.LOGIN -> draft.site.ifEmpty { draft.username }.ifEmpty { "Login" }
                Kind.CARD -> draft.card?.brand?.ifEmpty { null } ?: "Card"
                Kind.NOTE -> draft.notes.lineSequence().firstOrNull()?.take(40)?.ifEmpty { null } ?: "Note"
                Kind.IDENTITY -> "Identity"
            }
        }
        draft.updated = System.currentTimeMillis()
        val at = data.items.indexOfFirst { it.id == draft.id }
        if (at >= 0) data.items[at] = draft else data.items.add(draft)
        if (draft.folder.isNotEmpty() && draft.folder !in data.folders) data.folders.add(draft.folder)
        try {
            Session.save(context)
        } catch (e: Exception) {
            host.note("Couldn't save: ${e.javaClass.simpleName}")
            return
        }
        saved = true
        saveBtn?.swap("Saved", Glyphs.G.CHECK)
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        host.hideKeyboard()
        if (original == null) {
            host.popTo { it is ListScreen }
            host.push(DetailScreen(host, draft.id))
        } else host.pop()
        host.note("Saved")
    }

    /** Back or Cancel: if anything changed, it's dropped but can be brought back from the undo pill. */
    override fun onLeaving() {
        if (saved) return
        readInto(draft)
        if (draft.toJson().toString() != originalJson) {
            val keep = draft
            host.undo.show("Changes dropped") { host.push(EditorScreen(host, id, keep.kind, keep, (host.top() as? DetailScreen)?.dockRect())) }
        }
    }
}

/**
 * The generator, as a sheet you can pull down to close: Words (default), Characters or PIN; a big
 * preview in Space Mono that rolls in like a slot machine as it changes ([SlotText]), the strength
 * dial filling beside it, steppers you can hold to repeat, and "Use this" (or Copy, when it's opened
 * on its own).
 */
@SuppressLint("ViewConstructor")
class GeneratorSheet(ctx: Context, private val prefs: Prefs, private val onUse: ((String) -> Unit)?, private val copy: (String) -> Unit,
                     onClosed: () -> Unit) : Sheet(ctx, onClosed) {
    private val preview = SlotText(ctx)
    private val dial = Dial(ctx)
    private val strengthText = Ui.text(ctx, "", 13f, Fonts.bodyMedium, Retro.DIM)
    private val controls = Ui.vbox(ctx)
    private var current = ""

    companion object {
        /** Opens over [screen]; [onUse] fills a password field, or null to only copy. */
        fun openFor(host: MainActivity, screen: Screen, onUse: ((String) -> Unit)?, onClosed: () -> Unit = {}): GeneratorSheet {
            val s = GeneratorSheet(host, VaultApp.prefs(host), onUse, { pw ->
                Clip.copy(host, "Password", pw)
                QuickActions.copied(host, "Password")
            }, onClosed)
            screen.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
            s.open()
            return s
        }
    }

    init {
        VaultApp.loadWords(ctx)
        val head = Ui.hbox(ctx)
        head.addView(Ui.title(ctx, "Generator", 24f), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        body.addView(head)

        val pv = Ui.hbox(ctx)
        val pcol = Ui.vbox(ctx)
        pcol.addView(preview, Ui.lp())
        pcol.addView(strengthText, Ui.lp(top = (6 * d).toInt()))
        pv.addView(pcol, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        dial.tickCount = 40
        pv.addView(dial, LinearLayout.LayoutParams((72 * d).toInt(), (72 * d).toInt()).apply { leftMargin = (12 * d).toInt() })
        pv.background = Glass(22 * d, d, Retro.withAlpha(Retro.BG, 0.6f))
        pv.setPadding((16 * d).toInt(), (14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt())
        Ui.pressable(pv, 0.98f)
        pv.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); regenerate() }
        body.addView(pv, Ui.lp(top = (12 * d).toInt()))
        body.addView(Ui.text(ctx, "Tap it for another", 12f, Fonts.body, Retro.FAINT), Ui.lp(top = (6 * d).toInt()))

        val kind = when { prefs.genPin -> 2; prefs.genWords -> 0; else -> 1 }
        body.addView(Ui.pillsRow(ctx, "Kind", listOf("Words", "Characters", "PIN"), kind) {
            prefs.genWords = it == 0
            prefs.genPin = it == 2
            buildControls(); regenerate()
        })
        body.addView(controls, Ui.lp())

        val actions = Ui.hbox(ctx)
        actions.addView(Ui.button(ctx, if (onUse != null) "Copy" else "Again") {
            if (onUse != null) copy(current) else regenerate()
        }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = (10 * d).toInt() })
        actions.addView(Ui.button(ctx, if (onUse != null) "Use this" else "Copy", filled = true) {
            if (onUse != null) { onUse.invoke(current); close() } else copy(current)
        }.apply { minHeight = (52 * d).toInt() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1.4f))
        body.addView(actions, Ui.lp(top = (18 * d).toInt()))
        buildControls()
        regenerate()
    }

    private fun buildControls() {
        controls.removeAllViews()
        when {
            prefs.genPin -> controls.addView(Stepper(context, "Digits", 4, 12, prefs.genPinLength) { v -> prefs.genPinLength = v; regenerate() })
            prefs.genWords -> controls.addView(Stepper(context, "Words", 3, 10, prefs.genWordCount) { v -> prefs.genWordCount = v; regenerate() })
            else -> {
                controls.addView(Stepper(context, "Length", 8, 64, prefs.genLength) { v -> prefs.genLength = v; regenerate() })
                controls.addView(Ui.row(context, "Digits", null, Toggle(context, prefs.genDigits) { prefs.genDigits = it; regenerate() }))
                controls.addView(Ui.row(context, "Symbols", null, Toggle(context, prefs.genSymbols) { prefs.genSymbols = it; regenerate() }))
            }
        }
    }

    /** For the screenshots: a new password part-way through rolling in. */
    fun demoRoll(at: Float) { regenerate(); preview.demo(at) }

    private fun regenerate() {
        val o = prefs.genOptions()
        current = Generator.generate(o)
        preview.roll(current)
        val bits = Generator.bits(o)
        val f = Generator.strength(bits)
        dial.accent = Retro.strengthColor(f)
        dial.level(f)
        strengthText.text = "${Generator.strengthWord(bits)} · ${bits.toInt()} bits"
        strengthText.setTextColor(Retro.strengthColor(f))
    }
}

/**
 * Bloom's stepper: − and + either side of a slider. Hold − or + and it repeats, speeding up.
 */
@SuppressLint("ViewConstructor")
class Stepper(ctx: Context, name: String, private val min: Int, private val max: Int, start: Int, private val onChange: (Int) -> Unit) : LinearLayout(ctx) {
    private val d = resources.displayMetrics.density
    private var v = start.coerceIn(min, max)
    private val value = Ui.text(ctx, "$v", 15f, Fonts.bodyMedium, Retro.MUSTARD)
    private val slider: GlassSlider

    init {
        orientation = VERTICAL
        setPadding(0, (12 * d).toInt(), 0, 0)
        val head = Ui.hbox(ctx)
        head.addView(Ui.label(ctx, name), LayoutParams(0, Ui.WRAP, 1f))
        head.addView(value)
        addView(head)
        val row = Ui.hbox(ctx)
        row.addView(key(-1))
        slider = GlassSlider(ctx, min, max, v) { nv, _ -> set(nv, fromSlider = true) }
        row.addView(slider, LayoutParams(0, (40 * d).toInt(), 1f))
        row.addView(key(+1))
        addView(row, Ui.lp(top = (6 * d).toInt()))
    }

    private fun set(nv: Int, fromSlider: Boolean = false) {
        val c = nv.coerceIn(min, max)
        if (c == v) return
        v = c
        value.text = "$v"
        if (!fromSlider) slider.set(v)
        onChange(v)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun key(step: Int): View {
        val b = RoundButton(context, if (step < 0) Glyphs.G.MINUS else Glyphs.G.PLUS) {}
        b.size = 40
        var delay = 380L
        var count = 0
        val repeat = object : Runnable {
            override fun run() {
                count++
                set(v + step * (if (count > 12) 5 else 1))
                Buzz.buzz(b, Buzz.Kind.SOFT)
                delay = (delay * 0.88).toLong().coerceAtLeast(28L)
                b.postDelayed(this, if (count == 1) 380L else delay)
            }
        }
        b.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    Motion.squeeze(view, 0.88f)
                    delay = 110L; count = 0
                    repeat.run()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.removeCallbacks(repeat)
                    Motion.squeeze(view, 1f)
                }
            }
            true
        }
        return b
    }
}

/**
 * Something on the editor that the item page didn't show (an empty field, Add website, a pane): it
 * takes [open] of its height (0 to 1) and fades with it, so it grows open in place. A fine line sits
 * above it when it isn't the first in its pane, as between the item page's rows.
 */
open class Growing(ctx: Context) : LinearLayout(ctx) {
    protected val d = resources.displayMetrics.density
    private val hairPaint = android.graphics.Paint().apply { color = Retro.withAlpha(Retro.INK, 0.07f) }
    private val clip = android.graphics.Rect()
    var hair = true
    /**
     * How open it is, 0 (shut) to 1. It's always laid out at full size, so opening never needs a
     * layout pass: the editor slides what's below up over the room it doesn't take yet, and it shows
     * only its open part ([shown]).
     */
    var open = 1f
        set(v) {
            if (v == field) return
            field = v
            alpha = (v * 1.4f - 0.2f).coerceIn(0f, 1f)
            // The editor works out where everything sits just before the frame is drawn.
            invalidate()
        }
    /** How much of it shows from the top, in pixels, or below 0 for all of it (set by the editor every frame). */
    var shown = -1f
        set(v) {
            if (v == field) return
            field = v
            if (v < 0f) clipBounds = null else { clip.set(0, 0, width, kotlin.math.ceil(v).toInt()); clipBounds = clip }
            if (panel != null) invalidate()
        }
    /** A pane's glass: drawn only as tall as what shows, so its rounded bottom comes up with it. */
    var panel: android.graphics.drawable.Drawable? = null
        set(v) { field?.callback = null; field = v; v?.callback = this; invalidate() }

    init { setWillNotDraw(false) }

    // Fading in, it's drawn straight through rather than into a layer of its own each frame.
    override fun hasOverlappingRendering() = false

    override fun verifyDrawable(who: android.graphics.drawable.Drawable) = who === panel || super.verifyDrawable(who)

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (shown >= 0f) { clip.set(0, 0, w, kotlin.math.ceil(shown).toInt()); clipBounds = clip }
    }

    override fun onDraw(c: android.graphics.Canvas) {
        panel?.let { p ->
            p.setBounds(0, 0, width, if (shown < 0f) height else minOf(height, kotlin.math.ceil(shown).toInt()))
            p.draw(c)
        }
        super.onDraw(c)
    }

    override fun dispatchDraw(c: android.graphics.Canvas) {
        super.dispatchDraw(c)
        val p = parent as? LinearLayout ?: return
        if (hair && p.orientation == VERTICAL && p.indexOfChild(this) > 0) c.drawRect(18 * d, 0f, width - 18 * d, 1f, hairPaint)
    }
}

/**
 * A row of the editor's pane, a row of the item page's with a line to type on: a [caption], and the
 * [field] under it. The line draws itself in from the left ([k], as the item page turns into the
 * editor) and goes mustard while you're typing there, the caption with it.
 */
@SuppressLint("ViewConstructor")
class EditRow(ctx: Context, val caption: TextView, val field: EditText) : Growing(ctx) {
    private val line = android.graphics.Paint()
    private var lit = false
    private var was: Int = caption.currentTextColor
    var k = 1f
        set(v) { if (v != field) { field = v; invalidate() } }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        field.setOnFocusChangeListener { _, has ->
            lit = has
            if (has) { was = caption.currentTextColor; caption.setTextColor(Retro.MUSTARD) } else caption.setTextColor(was)
            invalidate()
        }
    }

    override fun dispatchDraw(c: android.graphics.Canvas) {
        super.dispatchDraw(c)
        if (k <= 0.004f) return
        // Where the field is, inside its column.
        var x = field.left.toFloat()
        var y = field.bottom.toFloat()
        var v = field.parent as? View
        while (v != null && v !== this) { x += v.left; y += v.top; v = v.parent as? View }
        val w = (field.width.toFloat()).coerceAtLeast(0f)
        line.color = if (lit) Retro.withAlpha(Retro.MUSTARD, 0.8f) else Retro.withAlpha(Retro.INK, 0.13f)
        c.drawRect(x, y - (if (lit) 1.5f else 1f) * d, x + w * k, y, line)
    }
}

/**
 * A new password rolling in like a slot machine: each character is a little reel that spins through
 * a few others of its kind (letters, digits or symbols) and lands, left to right, with a small
 * overshoot. Digits are tinted teal and symbols orange, as on the item page. Lines break only after
 * a separator, never inside a word (unless one word is longer than a line).
 */
class SlotText(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val paint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.mono
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 20f, resources.displayMetrics)
    }
    private val clock = Motion.Clock()
    private val one = CharArray(1)
    private var text = ""
    /** What each cell showed before this roll. */
    private var was = CharArray(0)
    private var seeds = IntArray(0)
    private var spins = IntArray(0)
    private var line = IntArray(0)
    private var col = IntArray(0)
    private var lines = 1
    private var laidFor = -1
    /** Seconds since the roll started. */
    private var t = 9f
    private val step get() = minOf(0.022f, 0.4f / text.length.coerceAtLeast(1))
    private val spin = 0.34f
    private val lh get() = paint.fontSpacing * 1.04f
    private val cw get() = paint.measureText("M")

    private companion object {
        const val LETTERS = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ"
        const val DIGITS = "0123456789"
        const val SYMBOLS = "#$%&*+=?@!-_."
    }

    /** Rolls [s] in, from whatever is showing now. */
    fun roll(s: String) {
        val n = maxOf(s.length, text.length)
        val now = CharArray(n) { i -> showing(i) }
        text = s
        was = CharArray(s.length) { i -> if (i < now.size) now[i] else ' ' }
        val r = java.util.Random()
        seeds = IntArray(s.length) { r.nextInt(997) }
        spins = IntArray(s.length) { i -> 3 + (i % 3) + r.nextInt(2) }
        t = 0f
        contentDescription = s
        laidFor = -1
        requestLayout()
        clock.rest()
        postInvalidateOnAnimation()
    }

    /** The character cell [i] shows at the moment (to start the next roll from). */
    private fun showing(i: Int): Char {
        if (i >= text.length) return ' '
        val k = Math.round(at(i)).coerceAtLeast(0)
        return glyph(i, k)
    }

    private fun ease(x: Float): Float {
        // Out, with a small overshoot: a reel that thunks into place.
        val k = x.coerceIn(0f, 1f) - 1f
        val s = 1.4f
        return 1f + k * k * ((s + 1f) * k + s)
    }

    /** How far cell [i]'s reel has turned, in characters (lands on its spin count). */
    private fun at(i: Int): Float = ease((t - i * step) / spin) * spins[i]

    private fun glyph(i: Int, k: Int): Char {
        val n = spins[i]
        return when {
            k <= 0 -> was[i]
            k >= n -> if (k == n) text[i] else ' '
            else -> {
                val c = text[i]
                val pool = when { c.isDigit() -> DIGITS; c.isLetter() -> LETTERS; c == ' ' -> " "; else -> SYMBOLS }
                pool[(seeds[i] + k * 7) % pool.length]
            }
        }
    }

    private fun colorOf(ch: Char) = when {
        ch.isDigit() -> Retro.blend(Retro.INK, Retro.TEAL, 0.7f)
        ch.isLetter() || ch == ' ' -> Retro.INK
        else -> Retro.blend(Retro.INK, Retro.ORANGE, 0.7f)
    }

    /** Places each character on a line: breaks go after a separator, or inside a word only if it can't fit a line. */
    private fun place(width: Int) {
        val per = (width / cw).toInt().coerceAtLeast(1)
        if (laidFor == per && line.size == text.length) return
        laidFor = per
        line = IntArray(text.length)
        col = IntArray(text.length)
        var ln = 0
        var cl = 0
        var i = 0
        while (i < text.length) {
            var j = i
            while (j < text.length && text[j] !in "-._ ") j++
            if (j < text.length) j++ // the separator stays with its word
            val len = j - i
            if (cl > 0 && cl + len > per) { ln++; cl = 0 }
            for (k in i until j) {
                if (cl >= per) { ln++; cl = 0 }
                line[k] = ln; col[k] = cl; cl++
            }
            i = j
        }
        lines = ln + 1
    }

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        place(width)
        setMeasuredDimension(width, (lines * lh + 2 * d).toInt())
    }

    private var frozen = false

    /** For the screenshots: the roll held still [at] seconds in. */
    fun demo(at: Float) { t = at; frozen = true; invalidate() }

    override fun onDraw(c: android.graphics.Canvas) {
        if (t < 3f && !frozen) t += clock.dt()
        place(width)
        val h = lh
        val w = cw
        val base = -paint.ascent() + (h - paint.fontSpacing) / 2f
        val last = if (text.isEmpty()) 0f else (text.length - 1) * step + spin
        for (ln in 0 until lines) {
            c.save()
            c.clipRect(0f, ln * h, width.toFloat(), (ln + 1) * h)
            for (i in text.indices) {
                if (line[i] != ln) continue
                val p = at(i)
                val k = Math.floor(p.toDouble()).toInt()
                val frac = p - k
                val x = col[i] * w
                val y = ln * h + base - frac * h
                for (m in 0..1) {
                    val ch = glyph(i, k + m)
                    if (ch == ' ') continue
                    one[0] = ch
                    // Mid-spin the passing characters are faint; the one it lands on is full strength.
                    val landed = k + m == spins[i] || k + m == 0
                    paint.color = if (landed) colorOf(ch) else Retro.withAlpha(Retro.INK, 0.42f)
                    c.drawText(one, 0, 1, x, y + m * h, paint)
                }
            }
            c.restore()
        }
        if (t < last && !frozen) postInvalidateOnAnimation() else clock.rest()
    }
}
