package com.theprobyte.vault

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.autofill.Dataset
import android.service.autofill.Presentations
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView

/**
 * The small glass card autofill opens. It unlocks (fingerprint, or the master password), then either
 * hands back one login's values, lets you pick a login by hand, or saves a new one. The decrypted
 * values exist here for about a second, for one login.
 */
class FillActivity : Activity() {

    companion object {
        const val MODE_FILL = "fill"
        const val MODE_CODE = "code"
        const val MODE_PICK = "pick"
        const val MODE_SAVE = "save"
        const val MODE_GENERATE = "generate"
        const val MODE_PK_CREATE = "pk_create"
        const val MODE_PK_GET = "pk_get"
        const val MODE_PK_UNLOCK = "pk_unlock"
        private const val X_CRED = "cred"

        /** For the passkey provider: which step, and (for using one) which login and passkey. */
        fun passkeyIntent(ctx: Context, mode: String, itemId: String?, credentialId: String?): Intent =
            Intent(ctx, FillActivity::class.java).putExtra(X_MODE, mode).putExtra(X_ID, itemId).putExtra(X_CRED, credentialId)

        private const val X_MODE = "mode"
        private const val X_ID = "id"
        private const val X_PKG = "pkg"
        private const val X_WEB = "web"
        private const val X_USERS = "users"
        private const val X_PASSES = "passes"
        private const val X_OTPS = "otps"
        private const val X_USER_VAL = "userVal"
        private const val X_PASS_VAL = "passVal"

        fun intent(ctx: Context, mode: String, f: FormParser.Form, id: String?): Intent =
            Intent(ctx, FillActivity::class.java)
                .putExtra(X_MODE, mode).putExtra(X_ID, id).putExtra(X_PKG, f.pkg).putExtra(X_WEB, f.webDomain)
                .putParcelableArrayListExtra(X_USERS, ArrayList(f.usernames))
                .putParcelableArrayListExtra(X_PASSES, ArrayList(f.passwords))
                .putParcelableArrayListExtra(X_OTPS, ArrayList(f.otps))

        fun saveIntent(ctx: Context, f: FormParser.Form, user: String, pass: String): Intent =
            intent(ctx, MODE_SAVE, f, null).putExtra(X_USER_VAL, user).putExtra(X_PASS_VAL, pass)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private lateinit var mode: String
    private var itemId: String? = null
    private var pkg = ""
    private var web: String? = null
    private var users: List<AutofillId> = emptyList()
    private var passes: List<AutofillId> = emptyList()
    private var otps: List<AutofillId> = emptyList()
    private lateinit var root: FrameLayout
    private lateinit var card: LinearLayout
    private var d = 1f
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!VaultApp.debuggable(this)) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.setDecorFitsSystemWindows(false)
        Fonts.init(this)
        d = resources.displayMetrics.density
        mode = intent.getStringExtra(X_MODE) ?: MODE_PICK
        itemId = intent.getStringExtra(X_ID)
        pkg = intent.getStringExtra(X_PKG).orEmpty()
        web = intent.getStringExtra(X_WEB)
        users = ids(X_USERS); passes = ids(X_PASSES); otps = ids(X_OTPS)

        root = FrameLayout(this)
        root.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        root.setOnClickListener { cancel() }
        card = Ui.vbox(this)
        card.isClickable = true
        card.background = Glass(28 * d, d)
        card.setPadding((20 * d).toInt(), (18 * d).toInt(), (20 * d).toInt(), (20 * d).toInt())
        root.addView(card, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.BOTTOM).apply {
            leftMargin = (8 * d).toInt(); rightMargin = (8 * d).toInt(); bottomMargin = (8 * d).toInt()
        })
        root.setOnApplyWindowInsetsListener { _, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            root.setPadding(0, b.top, 0, b.bottom)
            insets
        }
        setContentView(root)
        // Up from the bottom on the sheet spring, like every sheet in Vault.
        card.translationY = 300 * d
        Motion.run(card, Motion.sheet(0f).also { it.to(1f) }, { k -> card.translationY = 300 * d * (1f - k) })

        Secure.window(this, root)
        if (mode.startsWith("pk_")) passkeyCaller()
        // A strong new password for a sign-up form: nothing to unlock, it's made and filled at once.
        if (mode == MODE_GENERATE) { fillNewPassword(); return }
        // The lock timer may have run out while Vault was paused: check before filling anything.
        Session.checkExpiry(this)
        // Autofill never works from the demo vault: it's locked, and the real one is asked for.
        if (Session.demo) Session.lock(this)
        if (Session.unlocked) proceed() else showLock()
    }

    @Suppress("DEPRECATION")
    private fun ids(k: String): List<AutofillId> = intent.getParcelableArrayListExtra<AutofillId>(k).orEmpty()

    override fun onStart() {
        super.onStart()
        Session.returned(this)
    }

    override fun onStop() {
        super.onStop()
        Session.left(this)
        if (!done && !isChangingConfigurations) { setResult(RESULT_CANCELED); finish() }
    }

    /** The vault was unlocked in this card just now (so that already counts as you, for a passkey). */
    private var unlockedHere = false

    private fun cancel() {
        done = true
        setResult(RESULT_CANCELED)
        finish()
    }

    private var pill: UndoPill? = null

    /**
     * Ends with a short note in Vault's own pill over the app (not the system's grey toast). The answer
     * goes back, and the fill happens, once the note has been read; a tap anywhere goes on at once.
     */
    private fun finishWith(note: String, code: Int, result: Intent? = null) {
        done = true
        if (result != null) setResult(code, result) else setResult(code)
        // The card sinks away; an empty one (filling straight away, nothing to ask) isn't shown at all.
        if (card.childCount == 0 || !card.isLaidOut) card.visibility = View.GONE
        else Motion.run(card, Motion.leave(0f).also { it.to(1f) }, { k -> card.translationY = card.height * k; card.alpha = 1f - k }) {
            card.visibility = View.GONE
        }
        val p = pill ?: UndoPill(this).also { p ->
            p.isSingleLine = false
            p.maxLines = 3
            p.maxWidth = resources.displayMetrics.widthPixels - (48 * d).toInt()
            root.addView(p, FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            pill = p
        }
        var gone = false
        val go = Runnable { if (!gone) { gone = true; finish() } }
        p.setOnClickListener { go.run() }
        root.setOnClickListener { go.run() }
        p.note(note, 10_000L)
        root.postDelayed(go, (700L + 24L * note.length).coerceIn(1000L, 2400L))
    }

    /**
     * The card's top: who is asking (the app's own icon and name, or the website in a browser), so a
     * look-alike is easier to spot, then the title and a close button.
     */
    private fun header(title: String, sub: String?) {
        card.removeAllViews()
        val head = Ui.hbox(this)
        val icon = android.widget.ImageView(this)
        try { icon.setImageDrawable(packageManager.getApplicationIcon(pkg)) } catch (e: Exception) {}
        head.addView(icon, LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply { rightMargin = (12 * d).toInt() })
        val col = Ui.vbox(this)
        col.addView(Ui.text(this, if (web != null) "${appLabel(pkg)} · $web" else appLabel(pkg), 13f, Fonts.bodyMedium, Retro.DIM).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END })
        col.addView(Ui.title(this, title, 24f))
        head.addView(col, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        head.addView(RoundButton(this, Glyphs.G.CLOSE) { cancel() }.apply { size = 44 })
        card.addView(head)
        if (sub != null) card.addView(Ui.text(this, sub, 14f, Fonts.body, Retro.DIM), Ui.lp(top = (8 * d).toInt(), bottom = (14 * d).toInt()))
        else card.addView(View(this), Ui.lp(h = (12 * d).toInt()))
    }

    private fun who(): String = web?.removePrefix("www.") ?: appLabel(pkg)

    private fun appLabel(p: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(p, 0)).toString()
    } catch (e: Exception) { p }

    // ---- Unlocking ----

    private fun showLock() {
        header("Unlock Vault", if (mode == MODE_SAVE) "To save this login" else null)
        val pw = Ui.input(this, "Master password", secret = true, mono = true)
        pw.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val pill = Ui.pill(this, null, pw)
        card.addView(pill, Ui.lp())
        val err = Ui.text(this, "", 14f, Fonts.body, Retro.BRICK)
        card.addView(err, Ui.lp(top = (6 * d).toInt()))
        val ring = RingView(this)
        ring.visibility = View.INVISIBLE
        val row = Ui.hbox(this)
        var busy = false
        fun submit() {
            if (busy) return
            val chars = CharArray(pw.text.length) { pw.text[it] }
            if (chars.isEmpty()) { Ui.shake(pill); return }
            busy = true; ring.visibility = View.VISIBLE; ring.spinning = true
            val app = applicationContext
            Thread {
                var wrong = false
                var fail = false
                try { Session.unlockWithPassword(app, chars) } catch (e: VaultFile.WrongPassword) { wrong = true } catch (e: Exception) { fail = true } finally { Crypto.wipe(chars) }
                runOnUiThread {
                    busy = false; ring.spinning = false; ring.visibility = View.INVISIBLE
                    when {
                        wrong -> { err.text = "That's not it"; Ui.shake(pill) }
                        fail -> err.text = "Couldn't open the vault"
                        else -> { unlockedHere = true; proceed() }
                    }
                }
            }.start()
        }
        if (Session.hasBio(this)) {
            row.addView(RoundButton(this, Glyphs.G.FINGER) { fingerprint(err, pw) }.apply { size = 56 },
                LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { rightMargin = (12 * d).toInt() })
        }
        row.addView(Ui.button(this, "Unlock", filled = true) { submit() }.apply { minHeight = (56 * d).toInt() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        row.addView(ring, LinearLayout.LayoutParams((26 * d).toInt(), (26 * d).toInt()).apply { leftMargin = (14 * d).toInt() })
        card.addView(row, Ui.lp(top = (12 * d).toInt()))
        pw.setOnEditorActionListener { _, _, _ -> submit(); true }
        if (Session.hasBio(this) && Keys.bioReady(this)) card.post { fingerprint(err, pw) }
        else { pw.requestFocus(); window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE) }
    }

    private fun fingerprint(err: TextView, pw: EditText) {
        val c = Session.bioUnlockCipher(this)
        if (c == null) { err.text = "Use your master password"; pw.requestFocus(); return }
        Bio.prompt(this, "Unlock Vault", c, { ok ->
            try {
                Session.unlockWithBio(this, ok)
                unlockedHere = true
                proceed()
            } catch (e: Exception) {
                err.text = "Couldn't unlock with fingerprint"
            }
        }, { msg ->
            if (msg != null) err.text = msg
            pw.requestFocus()
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(pw, 0)
        })
    }

    // ---- After unlocking ----

    private fun proceed() {
        val data = Session.data ?: return showLock()
        when (mode) {
            MODE_PK_CREATE -> return passkeyCreate()
            MODE_PK_GET -> return passkeyGet()
            MODE_PK_UNLOCK -> return passkeyList()
        }
        when (mode) {
            MODE_FILL, MODE_CODE -> {
                val item = itemId?.let { data.byId(it) }
                if (item?.login == null || item.deleted != null || !Domains.matches(item, web, pkg)) return showPick()
                guard(item, remember = false) { if (mode == MODE_CODE) fillCode(item) else fill(item) }
            }
            MODE_SAVE -> showSave()
            else -> showPick()
        }
    }

    /**
     * Every fill passes through here. Websites were already checked (only a real browser may say which
     * site is open). Apps are checked by signing certificate, not just package name: a look-alike app
     * can copy a name but not the certificate. A first fill for an app that didn't come from Google Play,
     * or any login picked by hand for an app, is shown before anything is filled. A changed certificate
     * needs the master password to fill anyway.
     */
    private fun guard(item: Item, remember: Boolean, then: () -> Unit) {
        if (web != null || pkg.isEmpty()) return then()
        val certs = AppCerts.of(this, pkg)
        if (certs.isEmpty()) {
            header("Can't check this app", "Vault couldn't read ${appLabel(pkg)}'s signature, so it won't fill it.")
            card.addView(Ui.button(this, "Close", filled = true) { cancel() }, Ui.lp(Ui.WRAP, top = (8 * d).toInt()))
            return
        }
        val u = item.login!!.uris.firstOrNull { Domains.appPackage(it.value) == pkg }
        val pin = u?.certPin
        when {
            u == null -> confirmApp(item, null, certs, remember, then)
            pin == null && AppCerts.fromTrustedSource(this, pkg) -> { u.certPin = certs.first(); Session.save(this); then() }
            pin == null -> confirmApp(item, u, certs, true, then)
            pin in certs -> then()
            else -> changedApp(item, u, certs, then)
        }
    }

    /** "Fill <app>?": who the app is and where it came from, before its first fill. */
    private fun confirmApp(item: Item, u: LoginUri?, certs: List<String>, remember: Boolean, then: () -> Unit) {
        header("Fill ${appLabel(pkg)}?", "$pkg is ${AppCerts.sourceWords(this, pkg)}. Only fill it if it's the app you meant to sign in to.")
        val keep = Toggle(this, remember) {}
        card.addView(Ui.row(this, "Remember this app for ${item.name}", "Vault will check it's the same app every time", keep))
        val row = Ui.hbox(this)
        row.addView(Ui.button(this, "Don't fill") { cancel() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = (10 * d).toInt() })
        row.addView(Ui.button(this, "Fill", filled = true) {
            if (keep.on) {
                if (u != null) u.certPin = certs.first()
                else item.login!!.uris.add(LoginUri(Domains.APP_SCHEME + pkg, Match.BASE, certs.first()))
                item.updated = System.currentTimeMillis()
                Session.save(this)
            }
            then()
        }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        card.addView(row, Ui.lp(top = (8 * d).toInt()))
    }

    /** The app's certificate changed since Vault remembered it: warn, and ask for the master password to go on. */
    private fun changedApp(item: Item, u: LoginUri, certs: List<String>, then: () -> Unit) {
        header("Check this app", "${appLabel(pkg)} isn't signed the way it was when Vault first filled it. A look-alike app could be asking. It's ${AppCerts.sourceWords(this, pkg)}.")
        val row = Ui.hbox(this)
        row.addView(Ui.button(this, "Fill anyway…", accent = Retro.BRICK) {
            askPassword("Fill anyway", "Type your master password to trust the new ${appLabel(pkg)}") {
                u.certPin = certs.first()
                item.updated = System.currentTimeMillis()
                Session.save(this)
                then()
            }
        }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = (10 * d).toInt() })
        row.addView(Ui.button(this, "Don't fill", filled = true) { cancel() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        card.addView(row, Ui.lp(top = (8 * d).toInt()))
    }

    /** The master password, typed (not the fingerprint), for a decision that deserves it. */
    private fun askPassword(title: String, sub: String, onOk: () -> Unit) {
        header(title, sub)
        val pw = Ui.input(this, "Master password", secret = true, mono = true)
        val pill = Ui.pill(this, null, pw)
        card.addView(pill, Ui.lp())
        val err = Ui.text(this, "", 14f, Fonts.body, Retro.BRICK)
        card.addView(err, Ui.lp(top = (6 * d).toInt()))
        val ring = RingView(this)
        ring.visibility = View.INVISIBLE
        val row = Ui.hbox(this)
        var busy = false
        row.addView(Ui.button(this, "Confirm", filled = true) {
            if (busy) return@button
            val chars = CharArray(pw.text.length) { pw.text[it] }
            if (chars.isEmpty()) { Ui.shake(pill); return@button }
            busy = true; ring.visibility = View.VISIBLE; ring.spinning = true
            val app = applicationContext
            Thread {
                val ok = try { Session.checkPassword(app, chars) } catch (e: Exception) { false } finally { Crypto.wipe(chars) }
                runOnUiThread {
                    busy = false; ring.spinning = false; ring.visibility = View.INVISIBLE
                    if (ok) onOk() else { err.text = "That's not it"; Ui.shake(pill) }
                }
            }.start()
        })
        row.addView(ring, LinearLayout.LayoutParams((26 * d).toInt(), (26 * d).toInt()).apply { leftMargin = (14 * d).toInt() })
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(Ui.link(this, "Cancel", Retro.DIM) { cancel() })
        card.addView(row, Ui.lp(top = (12 * d).toInt()))
        pw.requestFocus()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    private fun presentation(title: String): Presentations {
        val rv = RemoteViews(packageName, R.layout.fill_row)
        rv.setTextViewText(R.id.title, title)
        rv.setTextViewText(R.id.subtitle, "Vault")
        return Presentations.Builder().setMenuPresentation(rv).build()
    }

    @Suppress("DEPRECATION")
    private fun fill(item: Item) {
        val l = item.login!!
        var codeCopied = false
        val b = Dataset.Builder(presentation(item.name))
        var any = false
        for (id in users) if (l.username.isNotEmpty()) { b.setValue(id, AutofillValue.forText(l.username)); any = true }
        for (id in passes) if (l.password.isNotEmpty()) { b.setValue(id, AutofillValue.forText(l.password)); any = true }
        val t = Totp.parse(l.totp)
        if (t != null) {
            if (otps.isNotEmpty()) for (id in otps) { b.setValue(id, AutofillValue.forText(t.code())); any = true }
            else {
                // The site will ask for the code next: it's on the clipboard, ready to paste.
                Clip.copy(this, "Code", t.code())
                codeCopied = true
            }
        }
        if (!any) return finishWith("That login has nothing to fill here", RESULT_CANCELED)
        Session.used(this, item)
        val result = Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, b.build())
        // Some apps keep a remembered username locked (shown as ****): only the password can go in.
        val partial = users.isEmpty() && l.username.isNotEmpty() && passes.isNotEmpty() && l.password.isNotEmpty()
        val notes = listOfNotNull(
            if (partial) "Only the password can go in: Vault can't reach ${who()}'s username box" else null,
            if (codeCopied) "2FA code copied" else null)
        if (notes.isEmpty()) {
            done = true
            setResult(RESULT_OK, result)
            finish()
        } else finishWith(notes.joinToString(" · "), RESULT_OK, result)
    }

    @Suppress("DEPRECATION")
    private fun fillNewPassword() {
        VaultApp.loadWords(this)
        val prefs = VaultApp.prefs(this)
        // Sites' rules vary, so characters (with digits and symbols) rather than words.
        val pw = Generator.characters(Generator.Options(useWords = false, length = prefs.genLength.coerceAtLeast(16), digits = true, symbols = true))
        val b = Dataset.Builder(presentation("Strong password"))
        for (id in passes) b.setValue(id, AutofillValue.forText(pw))
        finishWith("A strong new password · Vault will offer to save it", RESULT_OK,
            Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, b.build()))
    }

    @Suppress("DEPRECATION")
    private fun fillCode(item: Item) {
        val t = Totp.parse(item.login!!.totp) ?: return cancel()
        val b = Dataset.Builder(presentation("2FA code"))
        for (id in otps) b.setValue(id, AutofillValue.forText(t.code()))
        Session.used(this, item)
        done = true
        setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, b.build()))
        finish()
    }

    // ---- Picking a login by hand ----

    private fun showPick() {
        val data = Session.data ?: return showLock()
        header("Fill ${who()}", null)
        val search = Ui.input(this, "Search")
        search.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        card.addView(Ui.pill(this, null, search), Ui.lp(top = (10 * d).toInt()))
        val remember = Toggle(this, true) {}
        val canRemember = web != null || pkg.isNotEmpty()
        if (canRemember) card.addView(Ui.row(this, "Remember for ${who()}", "Next time it's offered right away", remember))
        val list = Ui.vbox(this)
        val scroll = android.widget.ScrollView(this)
        scroll.addView(list)
        card.addView(scroll, Ui.lp(h = (300 * d).toInt(), top = (6 * d).toInt()))
        fun refill() {
            list.removeAllViews()
            val q = search.text.toString().trim().lowercase()
            val all = data.live().filter { it.login != null }
            val matching = all.filter { Domains.matches(it, web, pkg) }
            val rest = all.filter { it !in matching && (q.isEmpty() || it.name.lowercase().contains(q) || it.username.lowercase().contains(q) || it.site.contains(q)) }
                .sortedBy { it.name.lowercase() }
            val shown = (matching.filter { q.isEmpty() || it.name.lowercase().contains(q) || it.username.lowercase().contains(q) } + rest).take(40)
            if (shown.isEmpty()) list.addView(Ui.text(this, if (all.isEmpty()) "No logins in Vault yet" else "No matches", 15f, Fonts.body, Retro.DIM), Ui.lp(top = (12 * d).toInt()))
            for (it in shown) {
                val col = Ui.vbox(this)
                col.addView(Ui.text(this, it.name.ifEmpty { "Untitled" }, 16f))
                col.addView(Ui.text(this, listOf(it.username, it.site).filter { s -> s.isNotEmpty() }.joinToString(" · "), 13f, Fonts.body, Retro.DIM))
                col.setPadding((4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt())
                Ui.pressable(col, 0.97f)
                col.setOnClickListener { v ->
                    Buzz.buzz(v, Buzz.Kind.CONFIRM)
                    val go = { if (otps.isNotEmpty() && users.isEmpty() && passes.isEmpty()) fillCode(it) else fill(it) }
                    if (web != null) {
                        // A real browser told Vault the site, and you chose this login for it.
                        if (remember.on && !Domains.matches(it, web, pkg)) {
                            it.login!!.uris.add(LoginUri("https://$web"))
                            it.updated = System.currentTimeMillis()
                            Session.save(this)
                        }
                        go()
                    } else {
                        // An app: always checked (and shown first, if it's new for this login).
                        guard(it, remember.on, go)
                    }
                }
                list.addView(col, Ui.lp())
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = refill()
        })
        refill()
    }

    // ---- Saving a new login ----

    private fun showSave() {
        val data = Session.data ?: return showLock()
        val user = intent.getStringExtra(X_USER_VAL).orEmpty()
        val pass = intent.getStringExtra(X_PASS_VAL).orEmpty()
        val existing = data.live().firstOrNull { it.login != null && Domains.matches(it, web, pkg) && it.username.equals(user, true) }
        header(if (existing != null) "Update password?" else "Save to Vault?", if (existing != null) existing.name else who())
        val name = Ui.input(this, "Name")
        name.setText(existing?.name ?: web?.let { Domains.registrable(it) ?: it }?.removePrefix("www.") ?: appLabel(pkg))
        val u = Ui.input(this, "Username")
        u.setText(user)
        val p = Ui.input(this, "Password", secret = true, mono = true)
        p.setText(pass)
        if (existing == null) card.addView(Ui.pill(this, "Name", name), Ui.lp(bottom = (8 * d).toInt()))
        card.addView(Ui.pill(this, "Username", u), Ui.lp(bottom = (8 * d).toInt()))
        card.addView(Ui.pill(this, "Password", p), Ui.lp(bottom = (8 * d).toInt()))
        val row = Ui.hbox(this)
        row.addView(Ui.button(this, if (existing != null) "Update" else "Save", filled = true) {
            val now = System.currentTimeMillis()
            if (existing != null) {
                existing.setPassword(p.text.toString(), now)
                existing.login!!.username = u.text.toString().trim()
                existing.updated = now
            } else {
                val it = Item(kind = Kind.LOGIN, name = name.text.toString().trim().ifEmpty { who() })
                val l = Login(u.text.toString().trim(), p.text.toString())
                if (web != null) l.uris.add(LoginUri("https://$web"))
                else if (pkg.isNotEmpty()) l.uris.add(LoginUri(Domains.APP_SCHEME + pkg, Match.BASE, AppCerts.of(this, pkg).firstOrNull()))
                it.login = l
                data.items.add(it)
            }
            Session.save(this)
            finishWith(if (existing != null) "Password updated" else "Saved to Vault", RESULT_OK)
        })
        row.addView(View(this), LinearLayout.LayoutParams((10 * d).toInt(), 1))
        row.addView(Ui.button(this, "Not now") { cancel() })
        card.addView(row, Ui.lp(top = (8 * d).toInt()))
    }

    // ---- Passkeys ----

    private var callerOrigin: String? = null
    private var callerIsBrowser = false

    /**
     * Who is asking for a passkey. A real browser (the same ones autofill trusts) says which website;
     * any other app is identified by its own signing key, which the site checks against its app list.
     */
    private fun passkeyCaller() {
        val info = when (mode) {
            MODE_PK_CREATE -> androidx.credentials.provider.PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent)?.callingAppInfo
            MODE_PK_GET -> androidx.credentials.provider.PendingIntentHandler.retrieveProviderGetCredentialRequest(intent)?.callingAppInfo
            else -> androidx.credentials.provider.PendingIntentHandler.retrieveBeginGetCredentialRequest(intent)?.callingAppInfo
        } ?: return
        pkg = info.packageName
        val origin = try { info.getOrigin(Browsers.allowlistJson(this)) } catch (e: Exception) { null }
        if (origin != null && Browsers.trusted(this, pkg)) {
            callerOrigin = origin.trimEnd('/')
            callerIsBrowser = true
            web = callerOrigin!!.removePrefix("https://").substringBefore('/')
        } else {
            val si = info.signingInfo
            val cert = (if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory).firstOrNull()
            callerOrigin = cert?.let { "android:apk-key-hash:" + WebAuthn.b64url(WebAuthn.sha256(it.toByteArray())) }
        }
    }

    /** A fresh "it's you" for every passkey use: the fingerprint (or the master password), unless you just unlocked. */
    private fun verify(title: String, then: () -> Unit) {
        if (unlockedHere) return then()
        val byPassword = { askPassword(title, "Type your master password") { then() } }
        if (!Keys.bioReady(this)) return byPassword()
        Bio.confirm(this, title, web ?: appLabel(pkg), { then() }, { msg -> if (msg != null) byPassword() }, byPassword)
    }

    private fun passkeyFail(message: String) {
        val r = Intent()
        if (mode == MODE_PK_CREATE) androidx.credentials.provider.PendingIntentHandler.setCreateCredentialException(r,
            androidx.credentials.exceptions.CreateCredentialUnknownException(message))
        else androidx.credentials.provider.PendingIntentHandler.setGetCredentialException(r,
            androidx.credentials.exceptions.GetCredentialUnknownException(message))
        finishWith(message, RESULT_OK, r)
    }

    /** Saving a new passkey: where it's for and which account, then your fingerprint. */
    private fun passkeyCreate() {
        val data = Session.data ?: return showLock()
        val req = androidx.credentials.provider.PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent) ?: return passkeyFail("Nothing to save")
        val call = req.callingRequest as? androidx.credentials.CreatePublicKeyCredentialRequest ?: return passkeyFail("Vault only keeps passkeys here")
        val origin = callerOrigin ?: return passkeyFail("Vault couldn't tell which app is asking")
        val json = try { org.json.JSONObject(call.requestJson) } catch (e: Exception) { return passkeyFail("That request didn't make sense") }
        val rp = json.optJSONObject("rp") ?: org.json.JSONObject()
        val rpId = rp.optString("id").ifEmpty { web ?: "" }
        if (rpId.isEmpty()) return passkeyFail("The site didn't say who it is")
        if (callerIsBrowser && !WebAuthn.originFits(origin, rpId)) return passkeyFail("$web can't make a passkey for $rpId")
        val algs = json.optJSONArray("pubKeyCredParams")
        if (algs != null && (0 until algs.length()).none { algs.getJSONObject(it).optInt("alg") == -7 }) return passkeyFail("That site wants a kind of passkey Vault can't make")
        val user = json.optJSONObject("user") ?: org.json.JSONObject()
        val userName = user.optString("name")
        val display = user.optString("displayName").ifEmpty { userName }
        val userHandle = try { WebAuthn.unb64(user.optString("id")) } catch (e: Exception) { ByteArray(0) }
        // Already saved here: the site asked not to make another.
        val exclude = PasskeyService.allowed(org.json.JSONObject().put("allowCredentials", json.optJSONArray("excludeCredentials") ?: org.json.JSONArray()))
        val have = data.live().flatMap { it.login?.passkeys.orEmpty() }.map { WebAuthn.idText(WebAuthn.idBytes(it.optString("credentialId"))) }
        if (exclude.any { it in have }) return passkeyFail("You already have a passkey for $rpId in Vault")

        header("Save a passkey?", "For $rpId · ${userName.ifEmpty { display }}")
        val row = Ui.hbox(this)
        row.addView(Ui.button(this, "Not now") { cancel() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = (10 * d).toInt() })
        row.addView(Ui.button(this, "Save", filled = true) {
            verify("Save a passkey for $rpId") {
                val made = WebAuthn.make(rpId, rp.optString("name").ifEmpty { rpId }, userHandle, userName, display)
                // It goes with the login for that site and account, or a new login.
                val item = data.live().firstOrNull { it.login != null && Domains.matches(it, rpId, null) && it.username.equals(userName, true) }
                    ?: data.live().firstOrNull { it.login != null && Domains.matches(it, rpId, null) && it.login!!.passkeys.isEmpty() && it.username.isEmpty() }
                    ?: Item(name = rp.optString("name").ifEmpty { rpId }, login = Login(userName, "", "", mutableListOf(LoginUri("https://$rpId")))).also { data.items.add(it) }
                item.login!!.passkeys.add(made.passkey.json)
                item.updated = System.currentTimeMillis()
                Session.save(this)
                val credId = made.passkey.credentialId
                val auth = WebAuthn.authData(rpId, WebAuthn.FLAGS_CREATE, 0, WebAuthn.attestedData(credId, made.publicKey))
                val clientData = if (call.clientDataHash != null) "{}".toByteArray()
                    else WebAuthn.clientDataJson("webauthn.create", json.optString("challenge"), origin, if (callerIsBrowser) null else pkg)
                val r = Intent()
                androidx.credentials.provider.PendingIntentHandler.setCreateCredentialResponse(r,
                    androidx.credentials.CreatePublicKeyCredentialResponse(WebAuthn.registrationJson(credId, clientData, auth, made.publicKey)))
                finishWith("Passkey saved in Vault", RESULT_OK, r)
            }
        }.apply { minHeight = (52 * d).toInt() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        card.addView(row, Ui.lp(top = (8 * d).toInt()))
    }

    /** Signing in with a passkey: your fingerprint, then the signed answer for the site. */
    private fun passkeyGet() {
        val data = Session.data ?: return showLock()
        val req = androidx.credentials.provider.PendingIntentHandler.retrieveProviderGetCredentialRequest(intent) ?: return passkeyFail("Nothing to sign in to")
        val opt = req.credentialOptions.filterIsInstance<androidx.credentials.GetPublicKeyCredentialOption>().firstOrNull() ?: return passkeyFail("Not a passkey request")
        val origin = callerOrigin ?: return passkeyFail("Vault couldn't tell which app is asking")
        val json = try { org.json.JSONObject(opt.requestJson) } catch (e: Exception) { return passkeyFail("That request didn't make sense") }
        val rpId = json.optString("rpId").ifEmpty { web ?: "" }
        if (callerIsBrowser && !WebAuthn.originFits(origin, rpId)) return passkeyFail("$web can't use a passkey for $rpId")
        val item = itemId?.let { data.byId(it) } ?: return passkeyFail("That passkey isn't in Vault any more")
        val credText = intent.getStringExtra(X_CRED)
        val pkJson = item.login?.passkeys?.firstOrNull { it.optString("credentialId") == credText } ?: return passkeyFail("That passkey isn't in Vault any more")
        val pk = WebAuthn.Passkey(pkJson)
        if (!pk.rpId.equals(rpId, true)) return passkeyFail("That passkey is for ${pk.rpId}, not $rpId")
        verify("Sign in to $rpId") {
            try {
                val auth = WebAuthn.authData(rpId, WebAuthn.FLAGS_GET, 0)
                val clientData = WebAuthn.clientDataJson("webauthn.get", json.optString("challenge"), origin, if (callerIsBrowser) null else pkg)
                val hash = opt.clientDataHash ?: WebAuthn.sha256(clientData)
                val sig = WebAuthn.sign(pk.privateKey(), auth, hash)
                Session.used(this, item)
                val r = Intent()
                androidx.credentials.provider.PendingIntentHandler.setGetCredentialResponse(r,
                    androidx.credentials.GetCredentialResponse(androidx.credentials.PublicKeyCredential(
                        WebAuthn.assertionJson(pk.credentialId, if (opt.clientDataHash != null) "{}".toByteArray() else clientData, auth, sig, pk.userHandle))))
                done = true
                setResult(RESULT_OK, r)
                finish()
            } catch (e: Exception) {
                passkeyFail("Couldn't use that passkey")
            }
        }
    }

    /** "Unlock Vault" from the passkey list (when sites are hidden): once open, the passkeys that fit. */
    private fun passkeyList() {
        val req = androidx.credentials.provider.PendingIntentHandler.retrieveBeginGetCredentialRequest(intent) ?: return cancel()
        val r = Intent()
        androidx.credentials.provider.PendingIntentHandler.setBeginGetCredentialResponse(r, PasskeyService.offers(this, req))
        done = true
        setResult(RESULT_OK, r)
        finish()
    }
}
