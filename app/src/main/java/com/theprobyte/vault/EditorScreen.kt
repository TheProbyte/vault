package com.theprobyte.vault

import android.annotation.SuppressLint
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Adding or changing an item. Built from Settings-style rows; the password field has a Generate
 * button that slides the generator up as a sheet. Leaving without saving can be undone.
 */
@SuppressLint("ViewConstructor")
class EditorScreen(host: MainActivity, private val id: String?, startKind: Kind, private val restored: Item? = null) : Screen(host) {

    private val d = resources.displayMetrics.density
    private val original: Item? = id?.let { Session.data?.byId(it) }
    private val draft: Item = restored ?: original?.copy() ?: Item(kind = startKind, login = if (startKind == Kind.LOGIN) Login() else null)
    private val originalJson = (original ?: Item(id = draft.id, kind = startKind, created = draft.created, login = if (startKind == Kind.LOGIN) Login() else null)).toJson().toString()
    private val col = Ui.vbox(context)
    private val form = Ui.vbox(context)
    private var sheet: GeneratorSheet? = null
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

    init {
        col.setPadding((16 * d).toInt(), (4 * d).toInt(), (16 * d).toInt(), (60 * d).toInt())
        val head = Ui.hbox(context)
        head.addView(Ui.link(context, "Cancel", Retro.DIM) { leave() })
        head.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(Ui.button(context, "Save", filled = true) { save() })
        col.addView(head, Ui.lp(bottom = (8 * d).toInt()))
        col.addView(Ui.title(context, when {
            original != null -> "Edit"
            else -> "New ${draft.kind.name.lowercase()}"
        }), Ui.lp(bottom = (10 * d).toInt()))

        if (original == null && restored == null) {
            val kinds = listOf(Kind.LOGIN, Kind.CARD, Kind.NOTE)
            col.addView(Ui.pills(context, listOf("Login", "Card", "Note"), kinds.indexOf(draft.kind).coerceAtLeast(0)) { k ->
                readInto(draft)
                draft.kind = kinds[k]
                if (draft.kind == Kind.LOGIN && draft.login == null) draft.login = Login()
                if (draft.kind == Kind.CARD && draft.card == null) draft.card = Card()
                (col.getChildAt(1) as? TextView)?.text = "New ${draft.kind.name.lowercase()}"
                buildForm()
            }, Ui.lp(bottom = (8 * d).toInt()))
        }
        if (draft.kind == Kind.CARD && draft.card == null) draft.card = Card()
        col.addView(form, Ui.lp())
        addView(Ui.scroller(context, col), FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        buildForm()
        pass.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { showStrength() }
        })
    }

    override fun onShown() {
        if (original == null && restored == null && name.text.isEmpty()) host.showKeyboard(name)
    }

    override fun onBack(): Boolean {
        sheet?.let { it.close(); return true }
        leave()
        return true
    }

    private fun gap() = (10 * d).toInt()

    private fun add(v: View) = form.addView(v, Ui.lp(bottom = gap()))

    private fun buildForm() {
        form.removeAllViews()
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

        // Custom fields.
        fieldRows.clear()
        fieldBox.removeAllViews()
        for (f in draft.fields) addFieldRow(f)
        Ui.detach(fieldBox)
        form.addView(fieldBox, Ui.lp())
        form.addView(Ui.link(context, "Add a field", Retro.MUSTARD) { addFieldRow(CustomField("", "")) }, Ui.lp(Ui.WRAP))

        // Folder and favorite.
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
    }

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
        val gen = Ui.link(context, "Generate", Retro.MUSTARD) { openGenerator() }
        val pp = Ui.pill(context, "Password", pass, show, gen)
        form.addView(pp, Ui.lp())
        Ui.detach(strength)
        form.addView(strength, Ui.lp(top = (4 * d).toInt(), bottom = gap()))
        strength.setPadding((18 * d).toInt(), 0, 0, 0)
        showStrength()
        totp.setText(l.totp)
        add(Ui.pill(context, "2FA setup key (optional)", totp))

        form.addView(Ui.label(context, "Websites and apps"), Ui.lp(top = (6 * d).toInt(), bottom = (8 * d).toInt()))
        uriRows.clear()
        uriBox.removeAllViews()
        for (u in l.uris) addUriRow(u)
        if (l.uris.isEmpty()) addUriRow(null)
        Ui.detach(uriBox)
        form.addView(uriBox, Ui.lp())
        form.addView(Ui.link(context, "Add another", Retro.MUSTARD) { addUriRow(null) }, Ui.lp(Ui.WRAP, bottom = gap()))
    }

    private fun addUriRow(u: LoginUri?) {
        val e = Ui.input(context, "example.com", mono = false)
        e.setText(u?.value.orEmpty())
        e.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        val pair = e to u
        lateinit var row: View
        val remove = Ui.link(context, "×", Retro.DIM) {
            uriRows.remove(pair)
            uriBox.removeView(row)
        }.apply { setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20f) }
        val caption = when {
            u?.value?.startsWith(Domains.APP_SCHEME) == true -> "App"
            u?.match == Match.HOST -> "Website · exact host"
            u?.match == Match.NEVER -> "Website · never fill"
            u?.match == Match.EXACT || u?.match == Match.STARTS -> "Website · exact address"
            else -> null
        }
        row = Ui.pill(context, caption, e, remove)
        uriRows.add(pair)
        uriBox.addView(row, Ui.lp(bottom = (8 * d).toInt()))
    }

    private fun addFieldRow(f: CustomField) {
        val n = Ui.input(context, "Field name")
        val v = Ui.input(context, "Value", secret = f.type == FieldType.HIDDEN, mono = f.type == FieldType.HIDDEN)
        n.setText(f.name); v.setText(f.value)
        val box = Ui.vbox(context)
        box.addView(n); box.addView(v)
        val t = Triple(n, v, f)
        lateinit var row: View
        val remove = Ui.link(context, "×", Retro.DIM) { fieldRows.remove(t); fieldBox.removeView(row) }
            .apply { setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20f) }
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

    private fun openGenerator() {
        host.hideKeyboard()
        if (sheet != null) return
        val s = GeneratorSheet(context, VaultApp.prefs(context), { pw ->
            pass.setText(pw)
            Ui.reveal(pass, true)
        }, { sheet = null })
        sheet = s
        addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        s.open()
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
            host.note("Couldn't save: ${e.message}")
            return
        }
        saved = true
        Buzz.buzz(this, Buzz.Kind.CONFIRM)
        host.hideKeyboard()
        if (original == null) {
            host.popTo { it is ListScreen }
            host.push(DetailScreen(host, draft.id))
            host.note("Saved")
        } else {
            host.pop()
            host.note("Saved")
        }
    }

    /** Back or Cancel: if anything changed, it's dropped but can be brought back from the undo pill. */
    private fun leave() {
        readInto(draft)
        val changed = draft.toJson().toString() != originalJson
        host.hideKeyboard()
        host.pop()
        if (changed && !saved) {
            val keep = draft
            host.undo.show("Changes dropped") { host.push(EditorScreen(host, id, keep.kind, keep)) }
        }
    }
}

/**
 * The generator, slid up from the bottom like Bloom's widget bar: Words (default) or Characters, a big
 * preview in Space Mono, a strength arc that fills as you drag, and a filled "Use this" button.
 */
@SuppressLint("ViewConstructor")
class GeneratorSheet(ctx: android.content.Context, private val prefs: Prefs, private val onUse: (String) -> Unit, private val onClosed: () -> Unit) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val panel = Ui.vbox(ctx)
    private val preview = Ui.text(ctx, "", 20f, Fonts.mono)
    private val arc = StrengthArc(ctx)
    private val strengthText = Ui.text(ctx, "", 13f, Fonts.bodyMedium, Retro.DIM)
    private val controls = Ui.vbox(ctx)
    private var current = ""

    init {
        VaultApp.loadWords(ctx)
        setBackgroundColor(Retro.withAlpha(Retro.BG, 0.5f))
        isClickable = true
        setOnClickListener { close() }
        panel.isClickable = true
        panel.background = Glass(28 * d, d)
        panel.setPadding((20 * d).toInt(), (18 * d).toInt(), (20 * d).toInt(), (22 * d).toInt())

        val head = Ui.hbox(ctx)
        head.addView(Ui.title(ctx, "Generator", 24f), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        head.addView(Ui.link(ctx, "Close", Retro.DIM) { close() })
        panel.addView(head)

        val pv = Ui.hbox(ctx)
        preview.setTextIsSelectable(false)
        pv.addView(preview, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        pv.addView(arc, LinearLayout.LayoutParams((52 * d).toInt(), (52 * d).toInt()).apply { leftMargin = (10 * d).toInt() })
        panel.addView(pv, Ui.lp(top = (12 * d).toInt()))
        panel.addView(strengthText, Ui.lp(top = (4 * d).toInt()))

        panel.addView(Ui.pillsRow(ctx, "Kind", listOf("Words", "Characters"), if (prefs.genWords) 0 else 1) {
            prefs.genWords = it == 0
            buildControls(); regenerate()
        })
        panel.addView(controls, Ui.lp())

        val actions = Ui.hbox(ctx)
        actions.addView(Ui.button(ctx, "Again") { regenerate() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = (10 * d).toInt() })
        actions.addView(Ui.button(ctx, "Use this", filled = true) {
            onUse(current)
            close()
        }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        panel.addView(actions, Ui.lp(top = (18 * d).toInt()))

        addView(panel, LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.BOTTOM).apply {
            leftMargin = (8 * d).toInt(); rightMargin = (8 * d).toInt(); bottomMargin = (8 * d).toInt()
        })
        buildControls()
        regenerate()
    }

    private fun buildControls() {
        controls.removeAllViews()
        if (prefs.genWords) {
            controls.addView(Ui.sliderRow(context, "Words", 3, 10, prefs.genWordCount, { "$it" }) { v, _ ->
                if (v != prefs.genWordCount) { prefs.genWordCount = v; regenerate() }
            })
        } else {
            controls.addView(Ui.sliderRow(context, "Length", 8, 64, prefs.genLength, { "$it" }) { v, _ ->
                if (v != prefs.genLength) { prefs.genLength = v; regenerate() }
            })
            controls.addView(Ui.row(context, "Digits", null, Toggle(context, prefs.genDigits) { prefs.genDigits = it; regenerate() }))
            controls.addView(Ui.row(context, "Symbols", null, Toggle(context, prefs.genSymbols) { prefs.genSymbols = it; regenerate() }))
        }
    }

    private fun regenerate() {
        val o = prefs.genOptions()
        current = Generator.generate(o)
        preview.text = current
        val bits = Generator.bits(o)
        arc.to(Generator.strength(bits))
        strengthText.text = "${Generator.strengthWord(bits)} · ${bits.toInt()} bits"
        strengthText.setTextColor(Retro.strengthColor(Generator.strength(bits)))
    }

    fun open() {
        panel.translationY = 400 * d
        alpha = 0f
        animate().alpha(1f).setDuration(200).setStartDelay(0).start()
        panel.animate().translationY(0f).setDuration(280).setStartDelay(0).setInterpolator(android.view.animation.DecelerateInterpolator(2.2f)).start()
    }

    fun close() {
        onClosed()
        panel.animate().translationY(panel.height.toFloat() + 40 * d).setDuration(220).setStartDelay(0).start()
        animate().alpha(0f).setDuration(220).setStartDelay(0).withEndAction { (parent as? android.view.ViewGroup)?.removeView(this) }.start()
    }
}

/** The strength arc: fills on a spring as you drag, brick when weak through to teal when strong. */
class StrengthArc(ctx: android.content.Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE; strokeWidth = 4f * d; strokeCap = android.graphics.Paint.Cap.ROUND
    }
    private val r = android.graphics.RectF()
    private val spring = Spring(0f)
    private var last = 0L

    fun to(f: Float) { spring.to(f); last = 0L; invalidate() }

    override fun onDraw(c: android.graphics.Canvas) {
        val now = System.nanoTime()
        val dt = if (last == 0L) 1f / 60f else ((now - last) / 1e9f).coerceAtMost(0.05f)
        last = now
        val moving = spring.step(dt, now / 1_000_000)
        val s = 4 * d
        r.set(s, s, width - s, height - s)
        p.color = Retro.withAlpha(Retro.INK, 0.12f)
        c.drawArc(r, 135f, 270f, false, p)
        val f = spring.value.coerceIn(0f, 1.05f)
        p.color = Retro.strengthColor(spring.target)
        c.drawArc(r, 135f, 270f * f, false, p)
        if (moving) postInvalidateOnAnimation() else last = 0L
    }
}
