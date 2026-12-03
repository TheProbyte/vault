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
 * Adding or changing an item. The fields read top to bottom; Cancel and Save ride in the dock just
 * above the keyboard, so you never reach up to finish. For a new item the kind (login, card, note)
 * is picked in the dock too. The password field opens the generator as a sheet. Leaving without
 * saving can be undone.
 *
 * Opened from an item page ([grow], that page's dock on screen), it's that frosted dock growing up
 * into the editor, the page behind blurring as it does, and it shrinks back down into it to leave.
 */
@SuppressLint("ViewConstructor")
class EditorScreen(host: MainActivity, private val id: String?, startKind: Kind, private val restored: Item? = null,
                   private val grow: android.graphics.RectF? = null) : Screen(host) {

    private val d = resources.displayMetrics.density

    // ---- Glass: grown out of the item page's dock (declared before init, which uses them) ----
    override val glass: Boolean get() = grow != null
    private var opening = Motion.sheet(0f)
    private var openRun: Motion.Runner? = null
    private var pullRun: Motion.Runner? = null
    private var pull = 0f
    private var lean = 0f
    private var leaving = false
    private val shape = android.graphics.RectF()
    private var round = 0f
    private val here = IntArray(2)
    private val face = android.graphics.Paint().apply { color = Retro.withAlpha(Retro.BG, 0.86f) }
    private val original: Item? = id?.let { Session.data?.byId(it) }
    private val draft: Item = restored ?: original?.copy() ?: Item(kind = startKind, login = if (startKind == Kind.LOGIN) Login() else null)
    private val originalJson = (original ?: Item(id = draft.id, kind = startKind, created = draft.created, login = if (startKind == Kind.LOGIN) Login() else null)).toJson().toString()
    private val page = Page(context, bottomAlign = false)
    private val form = Ui.vbox(context)
    private val title = Ui.title(context, "", 30f)
    private var sheet: Sheet? = null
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
    private val strength = Ui.text(context, "", 13f, Fonts.bodyMedium, Retro.DIM)
    private val uriRows = ArrayList<Pair<EditText, LoginUri?>>()
    private val uriBox = Ui.vbox(context)
    private val fieldRows = ArrayList<Triple<EditText, EditText, CustomField>>()
    private val fieldBox = Ui.vbox(context)
    private val identityInputs = LinkedHashMap<String, EditText>()
    private var folder = draft.folder
    private val newFolder = Ui.input(context, "New folder name")
    private var newFolderPill: View? = null
    private val fav = Toggle(context, draft.favorite) {}
    private val pictureSub = Ui.text(context, "", 13f, Fonts.body, Retro.DIM)
    private var pictureTile: TileView? = null

    init {
        title.setPadding((4 * d).toInt(), (28 * d).toInt(), 0, (14 * d).toInt())
        page.content.addView(title, Ui.lp())
        page.content.addView(form, Ui.lp())
        page.content.setPadding((16 * d).toInt(), 0, (16 * d).toInt(), (24 * d).toInt())

        // ---- The dock: kind (when new), then Cancel · Save ----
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
        val saveBtn = Ui.button(context, "Save", filled = true) { save() }
        saveBtn.minHeight = (52 * d).toInt()
        bar.addView(saveBtn, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))

        if (draft.kind == Kind.CARD && draft.card == null) draft.card = Card()
        buildForm()
        if (glass) {
            // Frosted glass rather than the solid screen: the item page shows behind it, blurred.
            background = null
            setWillNotDraw(false)
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) =
                    o.setRoundRect(shape.left.toInt(), shape.top.toInt(), shape.right.toInt(), shape.bottom.toInt(), round)
            }
            clipToOutline = true
            // The keyboard coming and going changes the height: the glass keeps filling the screen.
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (!leaving) frame() }
            page.alpha = 0f
            // Just before the first frame (once sizes are known), it starts as the dock and grows.
            viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    viewTreeObserver.removeOnPreDrawListener(this)
                    opening.snap(0f)
                    frame()
                    opening.to(1f)
                    openRun = Motion.run(this@EditorScreen, opening, { frame() })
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

    /** Puts everything where it is for how far it has grown, and how far a back gesture pulls it. */
    private fun frame() {
        val g = grow ?: return
        val p = opening.value
        val q = p.coerceIn(0f, 1f)
        // Where this screen sits, untouched by its own lean and shrink.
        (parent as? View)?.getLocationOnScreen(here)
        here[0] += left
        here[1] += top
        // From the dock (just below its soft top edge) to the whole screen.
        val l = g.left - here[0]
        val t = g.top + 14 * d - here[1]
        val r = g.right - here[0]
        val b = g.bottom - here[1]
        shape.set(l * (1f - p), t * (1f - p), r + (width - r) * p, b + (height - b) * p)
        round = 28 * d * (1f - q) + 30 * d * pull
        invalidateOutline()
        face.alpha = (255 * 0.86f * (q * 3f).coerceAtMost(1f)).toInt()
        invalidate()
        under?.let { Motion.frost(it, q * (1f - 0.5f * pull)) }
        // The editor rises into the glass as it grows (and sinks back as it shrinks).
        val a = ((q - 0.22f) / 0.6f).coerceIn(0f, 1f)
        page.alpha = a
        page.translationY = 28 * d * (1f - a)
        // A back gesture: it shrinks a little toward the dock and leans with your thumb.
        val s = 1f - 0.06f * pull
        pivotX = width / 2f
        pivotY = height.toFloat()
        scaleX = s
        scaleY = s
        translationX = lean
    }

    /** For the screenshots: held part-way grown ([p] 0 to 1). */
    fun demoAt(p: Float) { openRun?.cancel(); opening.snap(p); frame() }

    override fun onDraw(c: android.graphics.Canvas) {
        if (glass) c.drawRect(shape, face)
        super.onDraw(c)
    }

    override fun leave(done: () -> Unit) {
        leaving = true
        sheet?.close()
        pullRun?.cancel()
        openRun?.cancel()
        // Back down into the dock, without a bounce; any pull lets go on the way.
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
        }, done)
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
    private fun add(v: View) = form.addView(v, Ui.lp(bottom = gap()))

    private fun buildForm() {
        form.removeAllViews()
        title.text = if (original != null) "Edit" else "New ${draft.kind.name.lowercase()}"
        name.setText(draft.name)
        add(Ui.pill(context, "Name", name))
        when (draft.kind) {
            Kind.LOGIN -> loginForm()
            Kind.CARD -> cardForm()
            Kind.NOTE -> {}
            Kind.IDENTITY -> identityForm()
        }
        notes.setText(draft.notes)
        notes.minLines = if (draft.kind == Kind.NOTE) 6 else 2
        notes.gravity = Gravity.TOP
        add(Ui.pill(context, "Notes", notes))

        fieldRows.clear()
        fieldBox.removeAllViews()
        for (f in draft.fields) addFieldRow(f)
        Ui.detach(fieldBox)
        form.addView(fieldBox, Ui.lp())
        form.addView(Ui.link(context, "+ Add a field", Retro.MUSTARD) { addFieldRow(CustomField("", "")) }, Ui.lp(Ui.WRAP, bottom = gap()))

        val folders = (Session.data?.live()?.map { it.folder }.orEmpty() + Session.data?.folders.orEmpty() + listOf(draft.folder))
            .filter { it.isNotEmpty() }.distinct().sorted()
        val options = listOf("None") + folders + listOf("New…")
        val nfPill = Ui.pill(context, null, newFolder)
        nfPill.visibility = View.GONE
        newFolderPill = nfPill
        form.addView(Ui.pillsRow(context, "Folder", options, if (folder.isEmpty()) 0 else options.indexOf(folder).coerceAtLeast(0)) { i ->
            val isNew = i == options.size - 1
            nfPill.visibility = if (isNew) View.VISIBLE else View.GONE
            folder = when (i) { 0 -> ""; options.size - 1 -> ""; else -> options[i] }
            if (isNew) host.showKeyboard(newFolder)
        }, Ui.lp())
        form.addView(nfPill, Ui.lp(top = gap()))
        form.addView(Ui.row(context, "Favorite", "Shows at the top of the list", fav), Ui.lp(top = gap()))
        form.addView(pictureRow(), Ui.lp())
    }

    // ---- Picture: a logo, your own photo, or the letter ----

    private fun pictureRow(): View {
        val r = Ui.hbox(context)
        r.setPadding(0, (10 * d).toInt(), 0, (10 * d).toInt())
        val col = Ui.vbox(context)
        col.addView(Ui.text(context, "Picture", 16f))
        Ui.detach(pictureSub)
        col.addView(pictureSub, Ui.lp(top = (2 * d).toInt()))
        r.addView(col, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        val tile = TileView(context, draft)
        pictureTile = tile
        r.addView(tile, LinearLayout.LayoutParams((46 * d).toInt(), (46 * d).toInt()).apply { leftMargin = (12 * d).toInt() })
        r.isClickable = true
        Ui.pressable(r, 0.97f)
        r.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); openPicture() }
        pictureSub.text = PictureSheet.describe(context, draft)
        return r
    }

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
        pictureSub.text = PictureSheet.describe(context, draft)
        pictureTile?.invalidate()
    }

    /** "Make an icon": letters, colour and look, for things with no logo. */
    private fun openBadge() {
        if (sheet != null) return
        sheet = BadgeSheet.openFor(host, this, draft, { pictureChanged() }) { sheet = null }
    }

    /** For the screenshots: the icon maker, with the whole name. */
    fun showBadge() { readInto(draft); openBadge(); (sheet as? BadgeSheet)?.demo() }

    private fun loginForm() {
        val l = draft.login ?: Login().also { draft.login = it }
        user.setText(l.username)
        add(Ui.pill(context, "Username", user))
        pass.setText(l.password)
        var showing = false
        val show = Ui.link(context, "Show", Retro.DIM) { v ->
            showing = !showing
            Ui.reveal(pass, showing)
            (v as TextView).text = if (showing) "Hide" else "Show"
        }
        val gen = RoundButton(context, Glyphs.G.DICE) { openGenerator() }
        gen.size = 42
        val pp = Ui.pill(context, "Password", pass, show, gen)
        form.addView(pp, Ui.lp())
        Ui.detach(strength)
        form.addView(strength, Ui.lp(top = (4 * d).toInt(), bottom = gap()))
        strength.setPadding((18 * d).toInt(), 0, 0, 0)
        showStrength()
        totp.setText(l.totp)
        // A screenshot of the site's QR code fills this in, so there's nothing to type.
        val scan = RoundButton(context, Glyphs.G.QR) { scanQr() }.apply { size = 42 }
        add(Ui.pill(context, "2FA setup key (optional)", totp, scan))

        form.addView(Ui.label(context, "Websites and apps"), Ui.lp(top = (6 * d).toInt(), bottom = (8 * d).toInt()))
        uriRows.clear()
        uriBox.removeAllViews()
        for (u in l.uris) addUriRow(u)
        if (l.uris.isEmpty()) addUriRow(null)
        Ui.detach(uriBox)
        form.addView(uriBox, Ui.lp())
        form.addView(Ui.link(context, "+ Add another", Retro.MUSTARD) { addUriRow(null) }, Ui.lp(Ui.WRAP, bottom = gap()))
    }

    private fun addUriRow(u: LoginUri?) {
        val e = Ui.input(context, "example.com")
        e.setText(u?.value.orEmpty())
        e.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        val pair = e to u
        lateinit var row: View
        val remove = RoundButton(context, Glyphs.G.CLOSE) { uriRows.remove(pair); uriBox.removeView(row) }.apply { size = 36 }
        val caption = when {
            u?.value?.startsWith(Domains.APP_SCHEME) == true -> if (u.certPin != null) "App · signature checked" else "App"
            u?.match == Match.HOST -> "Website · exact host"
            u?.match == Match.NEVER -> "Website · never fill"
            u?.match == Match.EXACT || u?.match == Match.STARTS -> "Website · exact address"
            else -> null
        }
        // Under the pill, a quiet orange note when the address can't be a real website (".con", no ending).
        val note = Ui.text(context, "", 13f, Fonts.body, Retro.ORANGE)
        note.setPadding((18 * d).toInt(), (6 * d).toInt(), (18 * d).toInt(), 0)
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
        val box = Ui.vbox(context)
        box.addView(Ui.pill(context, caption, e, remove), Ui.lp())
        box.addView(note, Ui.lp())
        row = box
        uriRows.add(pair)
        uriBox.addView(row, Ui.lp(bottom = (8 * d).toInt()))
    }

    /** From Password health: straight to the first address that isn't a website, ready to fix. */
    fun focusBadAddress() {
        val e = uriRows.firstOrNull { Domains.addressProblem(it.first.text.toString()) != null }?.first ?: return
        e.requestFocus()
        e.setSelection(e.text.length)
        host.showKeyboard(e)
    }

    private fun addFieldRow(f: CustomField) {
        val n = Ui.input(context, "Field name")
        val v = Ui.input(context, "Value", secret = f.type == FieldType.HIDDEN, mono = f.type == FieldType.HIDDEN)
        n.setText(f.name); v.setText(f.value)
        val box = Ui.vbox(context)
        box.addView(n); box.addView(v)
        val t = Triple(n, v, f)
        lateinit var row: View
        val remove = RoundButton(context, Glyphs.G.CLOSE) { fieldRows.remove(t); fieldBox.removeView(row) }.apply { size = 36 }
        row = Ui.pill(context, if (f.type == FieldType.HIDDEN) "Hidden field" else "Field", box, remove)
        fieldRows.add(t)
        fieldBox.addView(row, Ui.lp(bottom = (8 * d).toInt()))
    }

    private fun cardForm() {
        val c = draft.card ?: Card().also { draft.card = it }
        holder.setText(c.holder); number.setText(c.number); brand.setText(c.brand)
        month.setText(c.expMonth); year.setText(c.expYear); code.setText(c.code)
        number.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        month.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        year.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        code.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        add(Ui.pill(context, "Cardholder", holder))
        add(Ui.pill(context, "Number", number))
        val exp = Ui.hbox(context)
        exp.addView(Ui.pill(context, "Month", month), LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = gap() })
        exp.addView(Ui.pill(context, "Year", year), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        add(exp)
        add(Ui.pill(context, "Security code", code))
        add(Ui.pill(context, "Brand", brand))
    }

    private fun identityForm() {
        val o = draft.identity ?: org.json.JSONObject().also { draft.identity = it }
        identityInputs.clear()
        for (k in o.keys()) {
            val e = Ui.input(context, k)
            e.setText(o.optString(k))
            identityInputs[k] = e
            add(Ui.pill(context, k.replace(Regex("([a-z])([A-Z])"), "$1 $2"), e))
        }
    }

    private fun showStrength() {
        val p = pass.text.toString()
        if (p.isEmpty()) { strength.text = ""; return }
        val bits = Generator.estimateBits(p)
        strength.text = "${Generator.strengthWord(bits)} · about ${bits.toInt()} bits"
        strength.setTextColor(Retro.strengthColor(Generator.strength(bits)))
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
        it.favorite = fav.on
        it.folder = if (newFolderPill?.visibility == View.VISIBLE) newFolder.text.toString().trim() else folder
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
 * preview in Space Mono that crossfades as it changes, the strength dial filling beside it, steppers
 * you can hold to repeat, and "Use this" (or Copy, when it's opened on its own).
 */
@SuppressLint("ViewConstructor")
class GeneratorSheet(ctx: Context, private val prefs: Prefs, private val onUse: ((String) -> Unit)?, private val copy: (String) -> Unit,
                     onClosed: () -> Unit) : Sheet(ctx, onClosed) {
    private val preview = Ui.text(ctx, "", 20f, Fonts.mono).apply {
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
    }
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

    private fun regenerate() {
        val o = prefs.genOptions()
        current = Generator.generate(o)
        // The old one drifts up and fades; the new one settles in.
        preview.animate().cancel()
        preview.animate().alpha(0f).translationY(-7 * d).setDuration(90).setStartDelay(0).withEndAction {
            // Lines break only between words (after a separator), never inside one.
            preview.text = current.replace("-", "-\u200B").replace(".", ".\u200B").replace("_", "_\u200B")
            preview.translationY = 7 * d
            preview.animate().alpha(1f).translationY(0f).setDuration(160).setStartDelay(0).start()
        }.start()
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
                    view.animate().scaleX(0.88f).scaleY(0.88f).setDuration(80).setStartDelay(0).start()
                    delay = 110L; count = 0
                    repeat.run()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.removeCallbacks(repeat)
                    view.animate().scaleX(1f).scaleY(1f).setDuration(240).setStartDelay(0).setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
                }
            }
            true
        }
        return b
    }
}
