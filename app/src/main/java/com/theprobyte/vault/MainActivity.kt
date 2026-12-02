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
    /** The screen is leaving the stack (back, Cancel, or a jump back to the list). */
    open fun onLeaving() {}
}

/**
 * One activity owns everything, as in Bloom: screens stacked in a FrameLayout. Every window is
 * FLAG_SECURE (no screenshots, blank in Recents) unless you allow screenshots until the next lock.
 */
class MainActivity : Activity() {

    companion object {
        const val ACTION_SEARCH = "com.theprobyte.vault.SEARCH"
        const val ACTION_GENERATOR = "com.theprobyte.vault.GENERATOR"
    }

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
            // While the keyboard slides, the frames below move everything with it instead.
            if (!imeMoving) applyInsets(insets)
            insets
        }
        // The dock rides up and down with the keyboard, frame by frame, instead of jumping ahead of it.
        root.setWindowInsetsAnimationCallback(object : android.view.WindowInsetsAnimation.Callback(DISPATCH_MODE_STOP) {
            override fun onPrepare(a: android.view.WindowInsetsAnimation) {
                if (a.typeMask and WindowInsets.Type.ime() != 0) imeMoving = true
            }
            override fun onProgress(insets: WindowInsets, running: MutableList<android.view.WindowInsetsAnimation>): WindowInsets {
                if (imeMoving) applyInsets(insets)
                return insets
            }
            override fun onEnd(a: android.view.WindowInsetsAnimation) {
                if (a.typeMask and WindowInsets.Type.ime() != 0) {
                    imeMoving = false
                    root.rootWindowInsets?.let { applyInsets(it) }
                }
            }
        })
        setContentView(root)
        Secure.window(this, root)
        Session.checkExpiry(this)

        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
        Session.listen(onSession)
        showStart()
        shortcuts()
        takeAction(intent)
        DebugHooks.handle(this, intent)
    }

    private var imeMoving = false

    private fun applyInsets(insets: WindowInsets) {
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val ime = insets.getInsets(WindowInsets.Type.ime())
        val bottom = maxOf(bars.bottom, ime.bottom)
        if (stage.paddingBottom != bottom || stage.paddingTop != bars.top || stage.paddingLeft != bars.left || stage.paddingRight != bars.right)
            stage.setPadding(bars.left, bars.top, bars.right, bottom)
        undo.bottomInset = bottom
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeAction(intent)
        DebugHooks.handle(this, intent)
    }

    // ---- Launcher shortcuts (hold Vault's icon): Search, and New password ----

    private var pending: String? = null

    /** What a shortcut asked for, once: the list does it as soon as the vault is open. */
    fun takePending(): String? = pending.also { pending = null }

    private fun takeAction(i: Intent?) {
        pending = when (i?.action) {
            ACTION_SEARCH -> "search"
            ACTION_GENERATOR -> "generator"
            else -> return
        }
        if (Session.unlocked) {
            popTo { it is ListScreen }
            stack.lastOrNull()?.onShown()
        }
    }

    private fun shortcuts() {
        try {
            val sm = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return
            fun sc(id: String, label: String, icon: Int, action: String) = android.content.pm.ShortcutInfo.Builder(this, id)
                .setShortLabel(label)
                .setIcon(android.graphics.drawable.Icon.createWithResource(this, icon))
                .setIntent(Intent(this, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                .build()
            sm.dynamicShortcuts = listOf(
                sc("search", "Search", R.drawable.ic_sc_search, ACTION_SEARCH),
                sc("generator", "New password", R.drawable.ic_sc_dice, ACTION_GENERATOR),
            )
        } catch (e: Exception) {
        }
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

    // ---- Locking when left untouched while open ----

    private var lastTouch = android.os.SystemClock.elapsedRealtime()
    private val idleCheck = object : Runnable {
        override fun run() {
            val mins = VaultApp.prefs(this@MainActivity).idleLockMin
            if (mins > 0 && Session.unlocked && android.os.SystemClock.elapsedRealtime() - lastTouch > mins * 60_000L) {
                Session.lock(this@MainActivity)
                note("Locked after $mins minutes untouched")
            }
            root.postDelayed(this, 20_000)
        }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        lastTouch = android.os.SystemClock.elapsedRealtime()
        return super.dispatchTouchEvent(ev)
    }

    override fun onResume() {
        super.onResume()
        lastTouch = android.os.SystemClock.elapsedRealtime()
        root.removeCallbacks(idleCheck)
        root.postDelayed(idleCheck, 20_000)
    }

    override fun onPause() {
        root.removeCallbacks(idleCheck)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!picking && !isChangingConfigurations) Session.left(this)
    }

    fun applySecure() {
        if (VaultApp.prefs(this).allowScreenshots || Session.demo || VaultApp.debuggable(this)) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** The first screen: make a vault, or unlock the one there is. */
    private fun showStart() {
        sessionVersion = Session.version
        if (Session.unlocked) replaceAll(ListScreen(this))
        else replaceAll(if (Session.exists(this)) UnlockScreen(this) else LockScreen(this, LockScreen.Mode.CREATE))
    }

    /** Locked from somewhere else (screen off, the timer): everything goes and the lock screen comes back. */
    private fun sessionChanged() {
        sessionVersion = Session.version
        applySecure()
        val top = stack.lastOrNull()
        if (!Session.unlocked && top !is DoorScreen) {
            undo.dismiss()
            hideKeyboard()
            showStart()
            return
        }
        if (Session.unlocked && top is DoorScreen) {
            // The dial's little flourish first, then the list sharpens into view.
            if (!opening) {
                opening = true
                top.opened {
                    opening = false
                    // Only if the dial is still what's on screen (something else may have opened meanwhile).
                    if (Session.unlocked && stack.lastOrNull() === top) replaceAll(ListScreen(this, reveal = true))
                }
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
        s.animate().alpha(1f).setDuration(260).setStartDelay(0).withLayer().start()
        s.onShown()
    }

    private val w get() = resources.displayMetrics.widthPixels.toFloat()

    /** Hides a screen that's covered, once the one on top has finished sliding in. */
    private fun hideWhenCovered(v: Screen, ms: Long) {
        v.postDelayed({ if (stack.contains(v) && stack.lastOrNull() !== v) v.visibility = View.INVISIBLE }, ms)
    }

    /** Slides a new screen in from the right; the one below drifts back a little and fades. */
    fun push(s: Screen) {
        val below = stack.lastOrNull()
        stack.add(s)
        stage.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        s.translationX = w * 0.3f
        s.alpha = 0f
        s.animate().translationX(0f).alpha(1f).setDuration(300).setStartDelay(0)
            .setInterpolator(DecelerateInterpolator(2.2f)).withLayer().start()
        below?.let { b ->
            b.animate().cancel()
            b.animate().translationX(-w * 0.08f).alpha(0f).setDuration(300).setStartDelay(0)
                .setInterpolator(DecelerateInterpolator(2.2f)).withLayer().start()
            hideWhenCovered(b, 320)
        }
        hideKeyboard()
        s.onShown()
    }

    /**
     * Back one screen. The screen leaving is taken out of the stack straight away and removed from view
     * on a timer, not at the end of its animation: an animation that gets replaced never finishes, and
     * the screen would be left stuck on top.
     */
    fun pop() {
        if (stack.size <= 1) { moveTaskToBack(true); return }
        val top = stack.removeAt(stack.size - 1)
        val below = stack.last()
        hideKeyboard()
        top.isEnabled = false
        top.animate().cancel()
        top.animate().translationX(w * 0.3f).alpha(0f).setDuration(220).setStartDelay(0)
            .setInterpolator(DecelerateInterpolator(1.6f)).withLayer().start()
        stage.postDelayed({ stage.removeView(top) }, 240)
        below.animate().cancel()
        below.visibility = View.VISIBLE
        below.animate().translationX(0f).alpha(1f).setDuration(280).setStartDelay(0)
            .setInterpolator(DecelerateInterpolator(2.2f)).withLayer().start()
        top.onLeaving()
        below.onShown()
    }

    /** Back to the list (after saving a new login, say). */
    fun popTo(test: (Screen) -> Boolean) {
        while (stack.size > 1 && !test(stack.last())) {
            val top = stack.removeAt(stack.size - 1)
            top.animate().cancel()
            stage.removeView(top)
            top.onLeaving()
        }
        stack.last().let { it.animate().cancel(); it.visibility = View.VISIBLE; it.translationX = 0f; it.alpha = 1f; it.onShown() }
    }

    fun top(): Screen? = stack.lastOrNull()

    // Back that follows your finger: the top screen slides with the gesture, and lets go or settles back.
    private val backCallback = object : OnBackAnimationCallback {
        override fun onBackStarted(e: BackEvent) {}
        override fun onBackProgressed(e: BackEvent) {
            if (stack.size <= 1) return
            val top = stack.last()
            top.animate().cancel()
            top.translationX = e.progress * w * 0.16f
            top.alpha = 1f - e.progress * 0.2f
            stack[stack.size - 2].let { it.animate().cancel(); it.visibility = View.VISIBLE; it.alpha = e.progress * 0.6f; it.translationX = -w * 0.08f * (1 - e.progress) }
        }
        override fun onBackCancelled() {
            if (stack.size <= 1) return
            settleTop()
        }
        override fun onBackInvoked() {
            if (undo.showing && stack.size <= 1) undo.dismiss()
            val top = stack.lastOrNull() ?: return
            // The screen dealt with back itself (closed a sheet or a ring): it stays, so it settles back.
            if (top.onBack()) {
                if (stack.lastOrNull() === top) settleTop()
                return
            }
            if (stack.lastOrNull() === top) pop()
        }
    }

    /** The top screen slides back into place and the one below fades away again. */
    private fun settleTop() {
        val top = stack.lastOrNull() ?: return
        top.animate().translationX(0f).alpha(1f).setDuration(200).setStartDelay(0).setInterpolator(DecelerateInterpolator(2f)).start()
        if (stack.size >= 2) {
            val b = stack[stack.size - 2]
            b.animate().alpha(0f).setDuration(200).setStartDelay(0).start()
            hideWhenCovered(b, 220)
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

    fun openFile(type: String = "*/*", onPicked: (Uri?) -> Unit) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
        launch(i, onPicked)
    }

    /** A folder, for automatic backups. */
    fun openFolder(onPicked: (Uri?) -> Unit) {
        launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), onPicked)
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

    fun fingerprint(title: String, cipher: Cipher, onOk: (Cipher) -> Unit, onNo: (String?) -> Unit, onPassword: (() -> Unit)? = null) =
        Bio.prompt(this, title, cipher, onOk, onNo, onPassword = onPassword)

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
    /** "Is it you?" with no key behind it: for confirming a passkey while the vault is already open. */
    fun confirm(a: Activity, title: String, sub: String?, onOk: () -> Unit, onNo: (String?) -> Unit, onPassword: () -> Unit) {
        val b = BiometricPrompt.Builder(a)
            .setTitle(title)
            .setNegativeButton("Use password", a.mainExecutor) { _, _ -> onPassword() }
            .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setConfirmationRequired(false)
        if (!sub.isNullOrEmpty()) b.setSubtitle(sub)
        try {
            b.build().authenticate(CancellationSignal(), a.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onOk()
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onNo(if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) null else errString.toString())
                }
            })
        } catch (e: Exception) {
            onNo("Fingerprint isn't available right now")
        }
    }

    /** [onPassword]: the prompt's "Use password" button (otherwise it counts as a cancel). */
    fun prompt(a: Activity, title: String, cipher: Cipher, onOk: (Cipher) -> Unit, onNo: (String?) -> Unit, negative: String = "Use password",
               onPassword: (() -> Unit)? = null) {
        val cancel = CancellationSignal()
        val p = BiometricPrompt.Builder(a)
            .setTitle(title)
            .setNegativeButton(negative, a.mainExecutor) { _, _ -> if (onPassword != null) onPassword() else onNo(null) }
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
