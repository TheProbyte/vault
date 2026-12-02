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
 * The way in. Three moods: making a new vault, unlocking (the fingerprint prompt opens on its own),
 * and restoring from a backup file. While Argon2id works (about a second) a thin ring turns.
 */
@SuppressLint("ViewConstructor")
class LockScreen(host: MainActivity, private val mode: Mode, private val backup: ByteArray? = null) : Screen(host) {

    enum class Mode { CREATE, UNLOCK, RESTORE }

    private val col = Ui.vbox(context)
    private val pw: EditText = Ui.input(context, if (mode == Mode.CREATE) "Master password" else "Master password", secret = true, mono = true)
    private val confirm: EditText = Ui.input(context, "Type it again", secret = true, mono = true)
    private val pwPill: LinearLayout
    private val strength = Ui.text(context, "", 13f, Fonts.bodyMedium, Retro.DIM)
    private val error = Ui.text(context, "", 14f, Fonts.body, Retro.BRICK)
    private val ring = RingView(context)
    private val go: TextView
    private var busy = false
    private var prompted = false
    private var shown = false

    init {
        val d = resources.displayMetrics.density
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding((28 * d).toInt(), (24 * d).toInt(), (28 * d).toInt(), (24 * d).toInt())

        val title = Ui.text(context, "Vault", 64f, Fonts.displayBig)
        col.addView(title, Ui.lp(Ui.WRAP))
        val sub = when (mode) {
            Mode.CREATE -> "Make a master password. It opens everything, so pick one you'll remember and no one could guess."
            Mode.UNLOCK -> "Locked"
            Mode.RESTORE -> "Type the master password this backup was made with."
        }
        col.addView(Ui.text(context, sub, 15f, Fonts.body, Retro.DIM).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, top = (6 * d).toInt(), bottom = (28 * d).toInt()))

        var showing = false
        val eye = Ui.link(context, "Show", Retro.DIM) {
            showing = !showing
            Ui.reveal(pw, showing); Ui.reveal(confirm, showing)
            (it as TextView).text = if (showing) "Hide" else "Show"
        }
        pwPill = Ui.pill(context, null, pw, eye)
        col.addView(pwPill, Ui.lp())

        if (mode == Mode.CREATE) {
            col.addView(Ui.pill(context, null, confirm), Ui.lp(top = (10 * d).toInt()))
            col.addView(strength, Ui.lp(top = (10 * d).toInt()))
            val suggest = Ui.link(context, "Suggest one", Retro.MUSTARD) {
                VaultApp.loadWords(context)
                val p = Generator.passphrase(Generator.Options(wordCount = 5, separator = "-", capitalize = true, addNumber = true))
                pw.setText(p); confirm.setText(p)
                if (!showing) eye.performClick()
                host.note("Write it down somewhere safe")
            }
            col.addView(suggest, Ui.lp(Ui.WRAP))
            pw.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val bits = Generator.estimateBits(s?.toString().orEmpty())
                    strength.text = if (s.isNullOrEmpty()) "" else "${Generator.strengthWord(bits)} · about ${bits.toInt()} bits"
                    strength.setTextColor(Retro.strengthColor(Generator.strength(bits)))
                }
            })
        }

        col.addView(error, Ui.lp(top = (8 * d).toInt()))

        val actions = Ui.hbox(context)
        actions.gravity = Gravity.CENTER
        // A spacer as wide as the ring on the right, so the button sits in the middle.
        actions.addView(View(context), LinearLayout.LayoutParams((40 * d).toInt(), 1))
        go = Ui.button(context, when (mode) {
            Mode.CREATE -> "Create vault"
            Mode.UNLOCK -> "Unlock"
            Mode.RESTORE -> "Restore"
        }, filled = true) { submit() }
        actions.addView(go)
        ring.visibility = View.INVISIBLE
        actions.addView(ring, LinearLayout.LayoutParams((26 * d).toInt(), (26 * d).toInt()).apply { leftMargin = (14 * d).toInt() })
        col.addView(actions, Ui.lp(top = (14 * d).toInt()))

        if (mode == Mode.UNLOCK && Session.hasBio(context)) {
            col.addView(Ui.link(context, "Use fingerprint", Retro.INK) { fingerprint() }, Ui.lp(Ui.WRAP, top = (8 * d).toInt()))
        }
        if (mode == Mode.CREATE) {
            col.addView(Ui.link(context, "Restore from a backup", Retro.DIM) { pickBackup() }, Ui.lp(Ui.WRAP, top = (18 * d).toInt()))
        }
        if (mode == Mode.RESTORE) {
            col.addView(Ui.link(context, "Cancel", Retro.DIM) { host.replaceAll(LockScreen(host, Mode.CREATE)) }, Ui.lp(Ui.WRAP, top = (8 * d).toInt()))
        }

        val outer = Ui.vbox(context)
        outer.gravity = Gravity.CENTER
        outer.addView(col, Ui.lp())
        addView(Ui.scroller(context, outer), LayoutParams(Ui.MATCH, Ui.MATCH))

        (if (mode == Mode.CREATE) confirm else pw).imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        (if (mode == Mode.CREATE) confirm else pw).setOnEditorActionListener { _, _, _ -> submit(); true }
    }

    override fun onShown() {
        if (shown) return
        shown = true
        if (mode == Mode.UNLOCK && !prompted && Session.hasBio(context) && Keys.bioReady(context)) {
            prompted = true
            post { fingerprint() }
        } else {
            host.showKeyboard(pw)
        }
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
            try {
                Session.unlockWithBio(context, ok)
            } catch (e: VaultFile.Damaged) {
                error.text = "This vault is damaged. Restore from a backup."
            } catch (e: Exception) {
                error.text = "Couldn't unlock with fingerprint. Use your password."
            }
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
                    pw.selectAll()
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
        ring.spinning = on
        ring.visibility = if (on) View.VISIBLE else View.INVISIBLE
        go.alpha = if (on) 0.6f else 1f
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
