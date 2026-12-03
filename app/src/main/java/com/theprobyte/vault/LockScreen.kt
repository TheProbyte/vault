package com.theprobyte.vault

import android.annotation.SuppressLint
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The way in. Up top, for looking: the name and the combination dial. At thumb height: the password
 * pill, the fingerprint button and Unlock. While Argon2id checks the password (about a second) the
 * dial turns; when it opens, the dial gives a quick turn and the ticks flash, with a run of buzzes.
 * Making a new vault, the dial fills with the password's strength as you type.
 */
@SuppressLint("ViewConstructor")
class LockScreen(host: MainActivity, private val mode: Mode, private val backup: ByteArray? = null) : Screen(host), DoorScreen {

    enum class Mode { CREATE, UNLOCK, RESTORE }

    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = false)
    private val dial = Dial(context)
    private val pw: EditText = Ui.input(context, "Master password", secret = true, mono = true)
    private val confirm: EditText = Ui.input(context, "Type it again", secret = true, mono = true)
    private val pwPill: LinearLayout
    private val sub: TextView
    private val error = Ui.text(context, "", 14f, Fonts.body, Retro.BRICK)
    private val go: TextView
    private var busy = false
    private var prompted = false
    private var shown = false

    init {
        // ---- Up top: the name and the dial ----
        val top = page.content
        top.gravity = Gravity.CENTER_HORIZONTAL
        top.addView(Ui.text(context, "Vault", 56f, Fonts.displayBig).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, top = (28 * d).toInt()))
        sub = Ui.text(context, when (mode) {
            Mode.CREATE -> "Make a master password. It opens everything, so pick one you'll remember and no one could guess."
            Mode.UNLOCK -> if (Session.hasBio(context)) "Locked · touch the sensor or type your password" else "Locked"
            Mode.RESTORE -> "Type the master password this backup was made with."
        }, 15f, Fonts.body, Retro.DIM).apply { gravity = Gravity.CENTER }
        top.addView(sub, Ui.lp(Ui.WRAP, top = (4 * d).toInt(), bottom = (22 * d).toInt()))
        dial.padlock = mode != Mode.CREATE
        top.addView(dial, LinearLayout.LayoutParams((200 * d).toInt(), (200 * d).toInt()).apply { gravity = Gravity.CENTER_HORIZONTAL })

        // ---- At thumb height: the controls ----
        val dock = page.dock
        dock.setPadding((18 * d).toInt(), (20 * d).toInt(), (18 * d).toInt(), (18 * d).toInt())
        dock.addView(error, Ui.lp(bottom = (8 * d).toInt()))
        var showing = false
        val eye = Ui.link(context, "Show", Retro.DIM) {
            showing = !showing
            Ui.reveal(pw, showing); Ui.reveal(confirm, showing)
            (it as TextView).text = if (showing) "Hide" else "Show"
        }
        pwPill = Ui.pill(context, null, pw, eye)
        pwPill.minimumHeight = (56 * d).toInt()
        if (mode == Mode.CREATE) {
            dock.addView(pwPill, Ui.lp(bottom = (10 * d).toInt()))
            dock.addView(Ui.pill(context, null, confirm).apply { minimumHeight = (56 * d).toInt() }, Ui.lp(bottom = (8 * d).toInt()))
            val row = Ui.hbox(context)
            row.addView(Ui.link(context, "Suggest one", Retro.MUSTARD) {
                VaultApp.loadWords(context)
                val p = Generator.passphrase(Generator.Options(wordCount = 5, separator = "-", capitalize = true, addNumber = true))
                pw.setText(p); confirm.setText(p)
                if (!showing) eye.performClick()
                host.note("Write it down somewhere safe")
            })
            row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            row.addView(Ui.link(context, "Restore a backup", Retro.DIM) { pickBackup() })
            dock.addView(row, Ui.lp(bottom = (6 * d).toInt()))
            dial.level(0f)
            pw.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val bits = Generator.estimateBits(s?.toString().orEmpty())
                    val f = Generator.strength(bits)
                    dial.accent = Retro.strengthColor(f)
                    dial.caption = if (s.isNullOrEmpty()) null else Generator.strengthWord(bits)
                    dial.level(f)
                }
            })
        } else {
            dock.addView(pwPill, Ui.lp(bottom = (12 * d).toInt()))
        }

        val actions = Ui.hbox(context)
        if (mode == Mode.UNLOCK && Session.hasBio(context)) {
            val fp = RoundButton(context, Glyphs.G.FINGER) { fingerprint() }
            fp.size = 56
            actions.addView(fp, LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { rightMargin = (12 * d).toInt() })
        }
        if (mode == Mode.RESTORE) {
            actions.addView(RoundButton(context, Glyphs.G.CLOSE) { host.replaceAll(LockScreen(host, Mode.CREATE)) },
                LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { rightMargin = (12 * d).toInt() })
        }
        go = Ui.button(context, when (mode) { Mode.CREATE -> "Create vault"; Mode.UNLOCK -> "Unlock"; Mode.RESTORE -> "Restore" }, filled = true) { submit() }
        go.minHeight = (56 * d).toInt()
        actions.addView(go, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        dock.addView(actions, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))

        (if (mode == Mode.CREATE) confirm else pw).imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        (if (mode == Mode.CREATE) confirm else pw).setOnEditorActionListener { _, _, _ -> submit(); true }

        // With the keyboard up there's less room: the dial gets smaller and the words step aside.
        page.scroll.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
            val room = b - t
            val small = room < 430 * d
            val size = (if (small) 120 else 200) * d
            val lp = dial.layoutParams
            if (lp.width != size.toInt()) post {
                lp.width = size.toInt(); lp.height = size.toInt(); dial.layoutParams = lp
                sub.visibility = if (small && mode != Mode.RESTORE) View.GONE else View.VISIBLE
            }
        }
    }

    override fun onShown() {
        if (shown) return
        shown = true
        Motion.enter(listOf(dial, page.dock), step = 60L)
        if (mode == Mode.UNLOCK && !prompted && Session.hasBio(context) && Keys.bioReady(context)) {
            prompted = true
            postDelayed({ fingerprint() }, 250)
        } else if (mode != Mode.UNLOCK) {
            host.showKeyboard(pw)
        }
    }

    override fun lockCentre() = centreIn(this, dial)

    /** Called when the vault has just opened: the dial's flourish, then [after]. */
    override fun opened(after: () -> Unit) {
        host.hideKeyboard()
        dial.accent = Retro.MUSTARD
        dial.open(after)
    }

    private fun fingerprint() {
        if (busy) return
        val c = Session.bioUnlockCipher(context)
        if (c == null) {
            error.text = "Fingerprint unlock was reset (a new fingerprint was added). Use your password."
            host.showKeyboard(pw)
            return
        }
        host.fingerprint("Unlock Vault", c, { ok ->
            // Opened off the main thread, so the dial's opening isn't held up.
            busy = true
            dial.mode = Dial.Mode.BUSY
            val app = context.applicationContext
            Thread {
                val fail = try {
                    Session.unlockWithBio(app, ok)
                    null
                } catch (e: VaultFile.Damaged) {
                    "This vault is damaged. Restore from a backup."
                } catch (e: Exception) {
                    "Couldn't unlock with fingerprint. Use your password."
                }
                post {
                    busy = false
                    if (fail != null) { dial.mode = Dial.Mode.IDLE; error.text = fail }
                }
            }.start()
        }, { msg ->
            if (msg != null) error.text = msg
            host.showKeyboard(pw)
        })
    }

    private fun chars(e: EditText): CharArray {
        val t = e.text
        return CharArray(t.length) { t[it] }
    }

    private fun submit() {
        if (busy) return
        error.text = ""
        val p = chars(pw)
        if (p.isEmpty()) { Ui.shake(pwPill); return }
        if (mode == Mode.CREATE) {
            val c = chars(confirm)
            val same = p.contentEquals(c)
            Crypto.wipe(c)
            if (!same) { error.text = "The two don't match"; Ui.shake(pwPill); Crypto.wipe(p); return }
            if (p.size < 8) { error.text = "Use at least 8 characters (5 random words is better)"; Ui.shake(pwPill); Crypto.wipe(p); return }
        }
        working(true)
        val app = context.applicationContext
        Thread {
            var fail: String? = null
            var wrong = false
            try {
                when (mode) {
                    Mode.CREATE -> Session.create(app, p)
                    Mode.UNLOCK -> Session.unlockWithPassword(app, p)
                    Mode.RESTORE -> Session.restore(app, backup!!, p)
                }
            } catch (e: VaultFile.WrongPassword) {
                wrong = true
            } catch (e: VaultFile.Damaged) {
                fail = if (mode == Mode.RESTORE) "That backup is damaged or isn't a Vault backup" else "This vault is damaged. Restore from a backup."
            } catch (e: Exception) {
                fail = "Something went wrong: ${e.javaClass.simpleName}"
            } finally {
                Crypto.wipe(p)
            }
            post {
                working(false)
                if (wrong) {
                    error.text = "That's not it"
                    Ui.shake(pwPill)
                    Ui.shake(dial)
                    pw.selectAll()
                    host.showKeyboard(pw)
                } else if (fail != null) {
                    error.text = fail
                } else if (mode == Mode.CREATE) {
                    pw.setText(""); confirm.setText("")
                    host.offerFingerprint()
                } else {
                    pw.setText("")
                }
            }
        }.start()
    }

    private fun working(on: Boolean) {
        busy = on
        if (on) dial.mode = Dial.Mode.BUSY
        else if (mode == Mode.CREATE) dial.level(Generator.strength(Generator.estimateBits(pw.text.toString())))
        else dial.mode = Dial.Mode.IDLE
        go.alpha = if (on) 0.6f else 1f
        go.text = if (on) "Opening…" else when (mode) { Mode.CREATE -> "Create vault"; Mode.UNLOCK -> "Unlock"; Mode.RESTORE -> "Restore" }
        pw.isEnabled = !on
        if (on) host.hideKeyboard()
    }

    private fun pickBackup() {
        host.openFile { uri ->
            if (uri == null) return@openFile
            try {
                val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                VaultFile.decode(bytes)
                host.replaceAll(LockScreen(host, Mode.RESTORE, bytes))
            } catch (e: Exception) {
                error.text = "That isn't a Vault backup (.vault)"
            }
        }
    }
}
