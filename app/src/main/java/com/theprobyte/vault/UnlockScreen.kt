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
class UnlockScreen(host: MainActivity, private val gather: Boolean = false) : Screen(host), DoorScreen {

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
    private val light = Aurora(context)
    private var lightRun: Motion.Runner? = null

    init {
        // Soft colour light behind everything, for the frosted plate to sit on.
        addView(light, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))

        // ---- Up top, only for looking ----
        title.gravity = Gravity.CENTER_HORIZONTAL
        title.addView(Ui.text(context, "Vault", 44f, Fonts.displayBig).apply { gravity = Gravity.CENTER; isSingleLine = true }, Ui.lp(Ui.WRAP))
        title.addView(Ui.text(context, "Locked", 14f, Fonts.body, Retro.DIM).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, top = (2 * d).toInt()))
        addView(title, FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (56 * d).toInt() })

        // ---- Low, under the thumb: the dial on a plate of frosted glass, and the quiet way to type a password ----
        val low = Ui.vbox(context)
        low.gravity = Gravity.CENTER_HORIZONTAL
        low.background = Glass(34 * d, d, Retro.withAlpha(Retro.SHEET, 0.5f))
        low.setPadding((18 * d).toInt(), (22 * d).toInt(), (18 * d).toInt(), (20 * d).toInt())
        error.gravity = Gravity.CENTER
        low.addView(error, Ui.lp(Ui.WRAP, bottom = (10 * d).toInt()))

        dial.padlock = true
        dial.bolts = true
        // Turn it, flick it: it spins on, ticking. A tap still unlocks.
        dial.spinnable = true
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

        addView(low, FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.BOTTOM).apply {
            leftMargin = (12 * d).toInt(); rightMargin = (12 * d).toInt(); bottomMargin = (12 * d).toInt()
        })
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
        // Locked from the list the whole screen gathers in at once (see MainActivity.closeInto).
        if (!gather) Motion.enter(listOf(title, dial, hint, usePassword), step = 50L)
        val glow = Motion.settle(0f)
        glow.to(1f)
        lightRun = Motion.run(light, glow, { v -> light.level = v })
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

    /** For the screenshots: something typed, to see it's hidden. */
    fun demoType(s: String) = pw.setText(s)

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
                    dial.refuse()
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

/**
 * Soft colour light behind the lock: three wide glows in the app's colours (the wallpaper's, if
 * Vault takes them), low on the screen where the frosted plate is, so the plate looks like glass
 * with light behind it. [level] fades it in. Drawn once; nothing moves after.
 */
class Aurora(ctx: android.content.Context) : View(ctx), Bleed {
    private val glows = Array(3) { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    private val at = FloatArray(9)
    var level = 0f
        set(v) { if (v != field) { field = v; invalidate() } }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val spots = arrayOf(
            floatArrayOf(0.2f, 0.66f, 0.75f) to Retro.MUSTARD,
            floatArrayOf(0.86f, 0.74f, 0.7f) to Retro.TEAL,
            floatArrayOf(0.48f, 1.0f, 0.68f) to Retro.ORANGE,
        )
        for ((i, s) in spots.withIndex()) {
            val (p, c) = s
            val x = w * p[0]; val y = h * p[1]; val r = w * p[2]
            at[i * 3] = x; at[i * 3 + 1] = y; at[i * 3 + 2] = r
            glows[i].shader = android.graphics.RadialGradient(x, y, r,
                intArrayOf(Retro.withAlpha(c, 0.34f), Retro.withAlpha(c, 0.12f), android.graphics.Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP)
        }
    }

    override fun onDraw(c: android.graphics.Canvas) {
        if (level <= 0.004f) return
        for (i in glows.indices) {
            glows[i].alpha = (255 * level.coerceIn(0f, 1f)).toInt()
            c.drawCircle(at[i * 3], at[i * 3 + 1], at[i * 3 + 2], glows[i])
        }
    }
}
