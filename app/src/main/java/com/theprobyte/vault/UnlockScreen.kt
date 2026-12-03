package com.theprobyte.vault

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** A screen the vault opens from: it plays the dial's flourish before the list comes in. */
interface DoorScreen {
    fun opened(after: () -> Unit)
    /** Where the lock is on screen, for the way in to open out from. */
    fun lockCentre(): android.graphics.PointF? = null
}

/** The middle of [v], in [screen]'s own coordinates. */
fun centreIn(screen: View, v: View): android.graphics.PointF {
    val a = IntArray(2)
    val b = IntArray(2)
    v.getLocationInWindow(a)
    screen.getLocationInWindow(b)
    return android.graphics.PointF(a[0] - b[0] + v.width / 2f, a[1] - b[1] + v.height / 2f)
}

/**
 * Locked. One big thing, low on the screen where your thumb already is: the dial. Tap it and the
 * fingerprint (or face) prompt opens; when it passes, the dial clicks open and you're in. Typing the
 * master password is there too, but quietly: a small "Use password" under the dial opens it (and it
 * opens on its own if fingerprint unlock isn't set up, or the prompt can't be used).
 */
@SuppressLint("ViewConstructor")
class UnlockScreen(host: MainActivity) : Screen(host), DoorScreen {

    private val d = resources.displayMetrics.density
    private val bio = Session.hasBio(context) && Keys.bioReady(context)
    private val title = Ui.vbox(context)
    private val dial = Dial(context)
    private val hint = Ui.text(context, "", 14f, Fonts.body, Retro.DIM)
    private val error = Ui.text(context, "", 14f, Fonts.body, Retro.BRICK)
    private val pw: EditText = Ui.input(context, "Master password", secret = true, mono = true)
    private val pwPill: LinearLayout
    private val panel = Ui.vbox(context)
    private val usePassword: TextView
    private val go: TextView
    private var panelOpen = false
    private var busy = false
    private var dialSize = 0

    init {
        // ---- Up top, only for looking ----
        title.gravity = Gravity.CENTER_HORIZONTAL
        title.addView(Ui.text(context, "Vault", 44f, Fonts.displayBig).apply { gravity = Gravity.CENTER })
        title.addView(Ui.text(context, "Locked", 14f, Fonts.body, Retro.DIM).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, top = (2 * d).toInt()))
        addView(title, FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (56 * d).toInt() })

        // ---- Low, under the thumb: the dial, and the quiet way to type a password ----
        val low = Ui.vbox(context)
        low.gravity = Gravity.CENTER_HORIZONTAL
        low.setPadding((22 * d).toInt(), 0, (22 * d).toInt(), (26 * d).toInt())
        error.gravity = Gravity.CENTER
        low.addView(error, Ui.lp(Ui.WRAP, bottom = (10 * d).toInt()))

        dial.padlock = true
        dial.bolts = true
        dial.tickCount = 60
        dial.isClickable = true
        Ui.pressable(dial, 0.95f)
        dial.setOnClickListener { Buzz.buzz(it, Buzz.Kind.TICK); if (bio) fingerprint() else openPanel() }
        dial.contentDescription = if (bio) "Unlock with fingerprint" else "Unlock"
        dialSize = (236 * d).toInt()
        low.addView(dial, LinearLayout.LayoutParams(dialSize, dialSize))
        hint.gravity = Gravity.CENTER
        hint.text = if (bio) "Tap to unlock" else "Type your master password"
        low.addView(hint, Ui.lp(Ui.WRAP, top = (14 * d).toInt()))

        // The password, folded away until it's wanted.
        var showing = false
        val eye = Ui.link(context, "Show", Retro.DIM) {
            showing = !showing
            Ui.reveal(pw, showing)
            (it as TextView).text = if (showing) "Hide" else "Show"
        }
        pwPill = Ui.pill(context, null, pw, eye)
        pwPill.minimumHeight = (56 * d).toInt()
        panel.addView(pwPill, Ui.lp(bottom = (12 * d).toInt()))
        go = Ui.button(context, "Unlock", filled = true) { submit() }
        go.minHeight = (56 * d).toInt()
        panel.addView(go, Ui.lp())
        panel.visibility = View.GONE
        low.addView(panel, Ui.lp(top = (18 * d).toInt()))

        usePassword = Ui.link(context, "Use password", Retro.DIM) { openPanel() }
        usePassword.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
        low.addView(usePassword, Ui.lp(Ui.WRAP, top = (6 * d).toInt()))
        if (!bio) usePassword.visibility = View.GONE

        addView(low, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.BOTTOM))
        // The title steps aside only when the dial and password would run into it (a small screen, keyboard up).
        low.addOnLayoutChangeListener { _, _, t, _, _, _, _, _, _ ->
            val crowded = t < title.bottom + 12 * d
            val want = if (crowded) 0f else 1f
            if (title.alpha != want && title.animation == null) title.animate().alpha(want).setDuration(160).setStartDelay(0).start()
        }

        pw.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        pw.setOnEditorActionListener { _, _, _ -> submit(); true }
    }

    private var shown = false

    override fun onShown() {
        if (shown) return
        shown = true
        Motion.enter(listOf(title, dial, hint, usePassword), step = 50L)
        if (!bio) post { openPanel() }
    }

    override fun onBack(): Boolean {
        // With fingerprint set up, back folds the password away again.
        if (panelOpen && bio && !busy) { closePanel(); return true }
        return false
    }

    // ---- The password panel ----

    /** Opens the password field (the "Use password" link). */
    fun showPassword() = openPanel()

    private fun openPanel() {
        if (panelOpen) { host.showKeyboard(pw); return }
        panelOpen = true
        usePassword.visibility = View.GONE
        hint.visibility = View.GONE
        panel.visibility = View.VISIBLE
        panel.alpha = 0f
        panel.translationY = 24 * d
        panel.animate().alpha(1f).translationY(0f).setDuration(260).setStartDelay(0).setInterpolator(DecelerateInterpolator(2f)).start()
        resizeDial(132)
        host.showKeyboard(pw)
    }

    private fun closePanel() {
        panelOpen = false
        host.hideKeyboard()
        panel.visibility = View.GONE
        hint.visibility = View.VISIBLE
        usePassword.visibility = View.VISIBLE
        resizeDial(236)
        title.animate().alpha(1f).setDuration(220).setStartDelay(0).start()
    }

    /** The dial grows or shrinks smoothly (smaller while you type, so everything fits above the keyboard). */
    private fun resizeDial(sizeDp: Int) {
        val to = (sizeDp * d).toInt()
        val a = ValueAnimator.ofInt(dialSize, to)
        a.duration = 260
        a.interpolator = DecelerateInterpolator(2f)
        a.addUpdateListener {
            val v = it.animatedValue as Int
            val lp = dial.layoutParams
            lp.width = v; lp.height = v
            dial.layoutParams = lp
        }
        a.start()
        dialSize = to
    }

    // ---- Unlocking ----

    private fun fingerprint() {
        if (busy) return
        val c = Session.bioUnlockCipher(context)
        if (c == null) {
            error.text = "Fingerprint unlock was reset (a new fingerprint was added). Use your password."
            openPanel()
            return
        }
        error.text = ""
        dial.mode = Dial.Mode.BUSY
        host.fingerprint("Unlock Vault", c, { ok ->
            // The vault opens off the main thread, so the dial keeps turning smoothly while it does and
            // glides on into opening.
            busy = true
            val app = context.applicationContext
            Thread {
                var fail: String? = null
                var damaged = false
                try {
                    Session.unlockWithBio(app, ok)
                } catch (e: VaultFile.Damaged) {
                    damaged = true
                } catch (e: Exception) {
                    fail = "Couldn't unlock with fingerprint. Use your password."
                }
                post {
                    busy = false
                    if (damaged) {
                        dial.mode = Dial.Mode.IDLE
                        error.text = "This vault is damaged. Restore from a backup."
                    } else if (fail != null) {
                        dial.mode = Dial.Mode.IDLE
                        error.text = fail
                        openPanel()
                    }
                }
            }.start()
        }, { msg ->
            dial.mode = Dial.Mode.IDLE
            if (msg != null) {
                // Too many tries, or the sensor isn't available: typing is the way in.
                error.text = msg
                openPanel()
            }
            // A plain cancel leaves you at the dial, to try again or pick "Use password".
        }, onPassword = { dial.mode = Dial.Mode.IDLE; openPanel() })
    }

    private fun submit() {
        if (busy) return
        error.text = ""
        val t = pw.text
        val p = CharArray(t.length) { t[it] }
        if (p.isEmpty()) { Ui.shake(pwPill); return }
        busy = true
        dial.mode = Dial.Mode.BUSY
        go.text = "Opening…"
        go.alpha = 0.6f
        pw.isEnabled = false
        host.hideKeyboard()
        val app = context.applicationContext
        Thread {
            var fail: String? = null
            var wrong = false
            try {
                Session.unlockWithPassword(app, p)
            } catch (e: VaultFile.WrongPassword) {
                wrong = true
            } catch (e: VaultFile.Damaged) {
                fail = "This vault is damaged. Restore from a backup."
            } catch (e: Exception) {
                fail = "Something went wrong: ${e.javaClass.simpleName}"
            } finally {
                Crypto.wipe(p)
            }
            post {
                busy = false
                go.text = "Unlock"
                go.alpha = 1f
                pw.isEnabled = true
                if (wrong || fail != null) {
                    dial.mode = Dial.Mode.IDLE
                    error.text = fail ?: "That's not it"
                    Ui.shake(pwPill)
                    Ui.shake(dial)
                    pw.selectAll()
                    host.showKeyboard(pw)
                } else {
                    pw.setText("")
                }
            }
        }.start()
    }

    override fun lockCentre() = centreIn(this, dial)

    override fun opened(after: () -> Unit) {
        host.hideKeyboard()
        dial.accent = Retro.MUSTARD
        dial.open(after)
    }
}
