package com.theprobyte.vault

import android.app.Activity
import android.content.Intent
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import javax.crypto.Cipher

/** A full-screen page in Vault's stack (lock, list, detail, editor, settings…). */
abstract class Screen(val host: MainActivity) : FrameLayout(host) {
    /** True if the screen handled back itself (closing a sheet, say). */
    open fun onBack(): Boolean = false
    /** The screen is on top again, maybe after something changed underneath. */
    open fun onShown() {}
}

/**
 * One activity owns everything, as in Bloom: screens stacked in a FrameLayout. Every window is
 * FLAG_SECURE (no screenshots, blank in Recents) unless you allow screenshots until the next lock.
 */
class MainActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var stage: FrameLayout
    lateinit var undo: UndoPill
        private set
    private val stack = ArrayList<Screen>()
    private var sessionVersion = -1
    private var opening = false
    private val onSession: () -> Unit = { sessionChanged() }

    /** A file picker or save dialog is open: leaving for it shouldn't lock the vault. */
    private var picking = false
    private val pickers = HashMap<Int, (Uri?) -> Unit>()
    private var nextRequest = 100

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Fonts.init(this)
        applySecure()
        window.setDecorFitsSystemWindows(false)

        root = FrameLayout(this)
        root.background = Backdrop()
        // Nothing typed into Vault is offered to any autofill service, Vault's own included.
        root.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        stage = FrameLayout(this)
        root.addView(stage, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        undo = UndoPill(this)
        root.addView(undo, FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            stage.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            undo.bottomInset = maxOf(bars.bottom, ime.bottom)
            insets
        }
        setContentView(root)
        Secure.window(this, root)
        Session.checkExpiry(this)

        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
        Session.listen(onSession)
        showStart()
    }

    override fun onDestroy() {
        Session.unlisten(onSession)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        Session.checkExpiry(this)
        if (!picking) Session.returned(this)
        picking = false
        if (sessionVersion != Session.version) sessionChanged()
        // Something may have changed outside (autofill switched on in system settings, say).
        else if (stack.lastOrNull() is SettingsScreen) stack.last().onShown()
    }

    override fun onStop() {
        super.onStop()
        if (!picking && !isChangingConfigurations) Session.left(this)
    }

    fun applySecure() {
        if (VaultApp.prefs(this).allowScreenshots || VaultApp.debuggable(this)) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** The first screen: make a vault, or unlock the one there is. */
    private fun showStart() {
        sessionVersion = Session.version
        if (Session.unlocked) replaceAll(ListScreen(this))
        else replaceAll(LockScreen(this, if (Session.exists(this)) LockScreen.Mode.UNLOCK else LockScreen.Mode.CREATE))
    }

    /** Locked from somewhere else (screen off, the timer): everything goes and the lock screen comes back. */
    private fun sessionChanged() {
        sessionVersion = Session.version
        applySecure()
        val top = stack.lastOrNull()
        if (!Session.unlocked && top !is LockScreen) {
            undo.dismiss()
            hideKeyboard()
            showStart()
            return
        }
        if (Session.unlocked && top is LockScreen) {
            // The dial's little flourish first, then the list sharpens into view.
            if (!opening) {
                opening = true
                top.opened { opening = false; if (Session.unlocked) replaceAll(ListScreen(this, reveal = true)) }
            }
            return
        }
        for (s in stack) if (s.isAttachedToWindow) s.onShown()
    }

    // ---- The stack ----

    fun replaceAll(s: Screen) {
        stage.removeAllViews()
        stack.clear()
        stack.add(s)
        stage.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        s.alpha = 0f
        s.animate().alpha(1f).setDuration(260).setStartDelay(0).start()
        s.onShown()
    }

    /** Slides a new screen in from the right; the one below drifts back a little. */
    fun push(s: Screen) {
        val below = stack.lastOrNull()
        stack.add(s)
        stage.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        val w = resources.displayMetrics.widthPixels.toFloat()
        s.translationX = w * 0.35f
        s.alpha = 0f
        s.animate().translationX(0f).alpha(1f).setDuration(280).setStartDelay(0).setInterpolator(DecelerateInterpolator(2.2f)).start()
        below?.animate()?.translationX(-w * 0.08f)?.alpha(0f)?.setDuration(280)?.setStartDelay(0)?.withEndAction {
            if (stack.lastOrNull() !== below) below.visibility = View.INVISIBLE
        }?.start()
        hideKeyboard()
        s.onShown()
    }

    fun pop() {
        if (stack.size <= 1) { moveTaskToBack(true); return }
        val top = stack.removeAt(stack.size - 1)
        val below = stack.last()
        val w = resources.displayMetrics.widthPixels.toFloat()
        hideKeyboard()
        top.animate().translationX(w * 0.35f).alpha(0f).setDuration(220).setStartDelay(0).withEndAction { stage.removeView(top) }.start()
        below.visibility = View.VISIBLE
        below.animate().translationX(0f).alpha(1f).setDuration(260).setStartDelay(0).setInterpolator(DecelerateInterpolator(2.2f)).start()
        below.onShown()
    }

    /** Back to the list (after saving a new login, say). */
    fun popTo(test: (Screen) -> Boolean) {
        while (stack.size > 1 && !test(stack.last())) {
            val top = stack.removeAt(stack.size - 1)
            stage.removeView(top)
        }
        stack.last().let { it.visibility = View.VISIBLE; it.translationX = 0f; it.alpha = 1f; it.onShown() }
    }

    fun top(): Screen? = stack.lastOrNull()

    // Back that follows your finger: the top screen slides with the gesture, and lets go or settles back.
    private val backCallback = object : OnBackAnimationCallback {
        override fun onBackStarted(e: BackEvent) {}
        override fun onBackProgressed(e: BackEvent) {
            if (stack.size <= 1) return
            val top = stack.last()
            val w = resources.displayMetrics.widthPixels.toFloat()
            top.translationX = e.progress * w * 0.18f
            top.alpha = 1f - e.progress * 0.25f
            stack[stack.size - 2].let { it.visibility = View.VISIBLE; it.alpha = e.progress * 0.6f; it.translationX = -w * 0.08f * (1 - e.progress) }
        }
        override fun onBackCancelled() {
            if (stack.size <= 1) return
            stack.last().animate().translationX(0f).alpha(1f).setDuration(200).setStartDelay(0).start()
            stack[stack.size - 2].animate().alpha(0f).setDuration(200).setStartDelay(0).start()
        }
        override fun onBackInvoked() {
            if (undo.showing && stack.size <= 1) undo.dismiss()
            val top = stack.lastOrNull() ?: return
            if (top.onBack()) {
                top.animate().translationX(0f).alpha(1f).setDuration(160).setStartDelay(0).start()
                return
            }
            pop()
        }
    }

    fun hideKeyboard() {
        currentFocus?.let { v ->
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
            v.clearFocus()
        }
    }

    fun showKeyboard(v: View) {
        v.requestFocus()
        v.post { getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(v, 0) }
    }

    /** A short note in the undo pill's spot ("Copied · clears in 60 s"). */
    fun note(msg: String) = undo.note(msg)

    // ---- Files (import, backup, restore) through the system picker: no storage permission needed ----

    fun openFile(onPicked: (Uri?) -> Unit) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        launch(i, onPicked)
    }

    fun createFile(name: String, onPicked: (Uri?) -> Unit) {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, name)
        launch(i, onPicked)
    }

    /** Opens a website or system settings. The lock timer runs as usual while you're there. */
    fun launchOutside(i: Intent) {
        try { startActivity(i) } catch (e: Exception) { note("Couldn't open that") }
    }

    private fun launch(i: Intent, cb: (Uri?) -> Unit) {
        val code = nextRequest++
        pickers[code] = cb
        picking = true
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, code)
        } catch (e: Exception) {
            picking = false
            pickers.remove(code)
            note("Couldn't open the file picker")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val cb = pickers.remove(requestCode) ?: return
        cb(if (resultCode == RESULT_OK) data?.data else null)
    }

    // ---- Fingerprint ----

    fun fingerprint(title: String, cipher: Cipher, onOk: (Cipher) -> Unit, onNo: (String?) -> Unit) =
        Bio.prompt(this, title, cipher, onOk, onNo)

    /** Turns on fingerprint unlock: the prompt unlocks a fresh Keystore key, which wraps the vault key. */
    fun offerFingerprint(quiet: Boolean = true) {
        if (!Keys.bioReady(this)) {
            if (!quiet) note("Set up a fingerprint in system settings first")
            return
        }
        val c = try { Keys.bioEncryptCipher(this) } catch (e: Exception) {
            note("Couldn't make a fingerprint key")
            return
        }
        Bio.prompt(this, "Unlock Vault with your fingerprint", c, { ok ->
            try {
                Session.enableBio(this, ok)
                note("Fingerprint unlock is on")
            } catch (e: Exception) {
                note("Couldn't turn on fingerprint unlock")
            }
        }, { msg ->
            Keys.deleteBio()
            // Any earlier fingerprint copy was made with the key just replaced, so it's dropped too.
            if (Session.unlocked && Session.hasBio(this)) Session.disableBio(this)
            if (msg != null) note(msg) else if (!quiet) note("Fingerprint unlock is off")
            sessionChanged()
        }, "Not now")
    }
}

/** The system fingerprint prompt, tied to a Keystore key through a CryptoObject. */
object Bio {
    fun prompt(a: Activity, title: String, cipher: Cipher, onOk: (Cipher) -> Unit, onNo: (String?) -> Unit, negative: String = "Use password") {
        val cancel = CancellationSignal()
        val p = BiometricPrompt.Builder(a)
            .setTitle(title)
            .setNegativeButton(negative, a.mainExecutor) { _, _ -> onNo(null) }
            .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setConfirmationRequired(false)
            .build()
        try {
            p.authenticate(BiometricPrompt.CryptoObject(cipher), cancel, a.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val c = result.cryptoObject?.cipher
                    if (c != null) onOk(c) else onNo("Fingerprint didn't unlock the key")
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onNo(if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) null else errString.toString())
                }
            })
        } catch (e: Exception) {
            onNo("Fingerprint isn't available right now")
        }
    }
}
