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

/** How a screen comes in: from the right, up from the bottom over the frosted screen below, or fading in place. */
enum class Way { SLIDE, RISE, FADE }

/** A layer that covers its whole [Screen], status bar included (a sheet's shade, the ring, the unlock light). */
interface Bleed

/** A full-screen page in Vault's stack (lock, list, detail, editor, settings…). */
abstract class Screen(val host: MainActivity) : FrameLayout(host) {
    init {
        // Solid, so a screen never shows the one under it through itself (while sliding, or mid back-swipe).
        background = Backdrop()
        // It reaches up under the status bar (one background, no line where the bar ends); what's on it starts below.
        fitTop(host.topInset)
    }

    /** Keeps what's on the screen below the status bar, [top] pixels tall. */
    fun fitTop(top: Int) {
        if (paddingTop != top) setPadding(paddingLeft, top, paddingRight, paddingBottom)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        fitTop(host.topInset)
    }

    // Layers that cover the whole screen (a sheet's shade, the ring, the unlock light) go up under the status bar too.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (paddingTop == 0) return
        val ws = MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY)
        val hs = MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).let { if (it is Bleed && it.visibility != GONE) it.measure(ws, hs) }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (paddingTop == 0) return
        for (i in 0 until childCount) getChildAt(i).let { if (it is Bleed && it.visibility != GONE) it.layout(0, 0, right - left, bottom - top) }
    }

    /** Rounded corners while it's being swiped back, like the system's own back gesture. */
    var corner = 0f
        set(v) {
            field = v
            if (v > 0f && !clipToOutline) {
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) = outline.setRoundRect(0, 0, view.width, view.height, corner)
                }
                clipToOutline = true
            }
            if (v <= 0f) clipToOutline = false else invalidateOutline()
        }

    // ---- Frosted, while a glass screen is open over it ----
    // The blur is made once at two strengths and kept; frosting fades from the sharp screen through
    // the soft blur to the deep one, so no frame of an opening has to blur the whole screen afresh.
    private var frostK = 0f
    private var sharpNode: android.graphics.RenderNode? = null
    private var plainNode: android.graphics.RenderNode? = null
    private var softNode: android.graphics.RenderNode? = null
    private var deepNode: android.graphics.RenderNode? = null
    private var dimNode: android.graphics.RenderNode? = null
    private val dimPaint = android.graphics.Paint()

    /** How frosted it is, 0 (sharp) to 1, dimmed with it. It stays full size, so no edges show round it. */
    var frost: Float
        get() = frostK
        set(v) {
            val k = v.coerceIn(0f, 1f)
            if (k == frostK) return
            val was = frostK
            frostK = k
            if ((was == 0f) != (k == 0f)) {
                if (k == 0f) for (n in listOfNotNull(plainNode, softNode, deepNode, dimNode, sharpNode)) n.discardDisplayList()
                invalidate()
            } else {
                mixFrost()
                // Only the fade changed: the frame is put together again, nothing redrawn or blurred.
                (parent as? View)?.invalidate()
            }
        }

    private fun mixFrost() {
        val k = frostK
        plainNode?.alpha = if (k <= 0.5f) 1f else 0f
        softNode?.alpha = if (k >= 1f) 0f else (k * 2f).coerceAtMost(1f)
        deepNode?.alpha = ((k - 0.5f) * 2f).coerceIn(0f, 1f)
        // Dimmed toward the background, as if seen through smoked glass.
        dimNode?.alpha = 0.42f * k
    }

    private fun blurNode(name: String, r: Float) = android.graphics.RenderNode(name).apply {
        if (r > 0f) setRenderEffect(android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP))
    }

    override fun draw(c: android.graphics.Canvas) {
        if (frostK == 0f || !c.isHardwareAccelerated || width == 0 || height == 0) { super.draw(c); return }
        val d = resources.displayMetrics.density
        val sharp = sharpNode ?: android.graphics.RenderNode("sharp").also { sharpNode = it }
        sharp.setPosition(0, 0, width, height)
        val rc = sharp.beginRecording()
        super.draw(rc)
        sharp.endRecording()
        val plain = plainNode ?: blurNode("plain", 0f).also { plainNode = it }
        val soft = softNode ?: blurNode("soft", 9 * d).also { softNode = it }
        val deep = deepNode ?: blurNode("deep", 24 * d).also { deepNode = it }
        for (n in arrayOf(plain, soft, deep)) {
            n.setPosition(0, 0, width, height)
            n.beginRecording().drawRenderNode(sharp)
            n.endRecording()
            c.drawRenderNode(n)
        }
        val dim = dimNode ?: android.graphics.RenderNode("dim").also { dimNode = it; it.setHasOverlappingRendering(false) }
        dim.setPosition(0, 0, width, height)
        dimPaint.color = Retro.BG
        dim.beginRecording().drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        dim.endRecording()
        c.drawRenderNode(dim)
        mixFrost()
    }

    /** True if the screen handled back itself (closing a sheet, say). */
    open fun onBack(): Boolean = false
    /** The screen is on top again, maybe after something changed underneath. */
    open fun onShown() {}
    /** The screen is leaving the stack (back, Cancel, or a jump back to the list). */
    open fun onLeaving() {}

    /** How it comes in when nothing else says: from the side, or (the editor) up from the bottom. */
    open val way: Way get() = Way.SLIDE
    /** How it actually came in, so it goes back out the same way. */
    var cameIn = Way.SLIDE

    /** Opens as glass over the screen below (the item page, from its row): that one blurs and stays in view. */
    open val glass: Boolean get() = false
    /** The screen a glass screen opened over. */
    var under: Screen? = null
    /** A glass screen's way out, back to where it came from; [done] once it has gone. */
    open fun leave(done: () -> Unit) = done()
    /** A back gesture pulling a glass screen ([p] 0 to 1), from the left edge or the right. */
    open fun backPull(p: Float, fromLeft: Boolean) {}
    /** The back gesture let go without going back: a glass screen settles into place again. */
    open fun backSettle() {}
}

/**
 * One activity owns everything, as in Bloom: screens stacked in a FrameLayout. Every window is
 * FLAG_SECURE (no screenshots, blank in Recents) unless you allow screenshots until the next lock.
 */
class MainActivity : Activity() {

    companion object {
        /** The Settings page to show again once Vault has redrawn itself (new colours). */
        private var reopen: SettingsPage? = null
        const val ACTION_SEARCH = "com.theprobyte.vault.SEARCH"
        const val ACTION_GENERATOR = "com.theprobyte.vault.GENERATOR"
    }

    private lateinit var root: FrameLayout
    private lateinit var stage: FrameLayout
    lateinit var undo: UndoPill
    private lateinit var clipPill: ClipPill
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
        Session.onWriteFailed = { note("Couldn't save to the phone's storage. Your next change tries again") }
        Fonts.init(this)
        if (VaultApp.prefs(this).wallColors) Retro.applyRing(WallPalette.read(this))
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Retro.BG))
        applySecure()
        window.setDecorFitsSystemWindows(false)

        root = FrameLayout(this)
        root.background = Backdrop()
        // Nothing typed into Vault is offered to any autofill service, Vault's own included.
        root.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        stage = FrameLayout(this)
        root.addView(stage, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        clipPill = ClipPill(this) { note("Clipboard cleared") }
        root.addView(clipPill, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        undo = UndoPill(this)
        undo.onAppear = { clipPill.makeRoom() }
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

    /** How tall the status bar is: screens draw under it and start their content below it. */
    var topInset = 0
        private set

    private fun applyInsets(insets: WindowInsets) {
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val ime = insets.getInsets(WindowInsets.Type.ime())
        val bottom = maxOf(bars.bottom, ime.bottom)
        // Screens run up under the status bar and keep their own content below it (see [Screen.fitTop]).
        if (stage.paddingBottom != bottom || stage.paddingLeft != bars.left || stage.paddingRight != bars.right)
            stage.setPadding(bars.left, 0, bars.right, bottom)
        if (topInset != bars.top) {
            topInset = bars.top
            for (i in 0 until stage.childCount) (stage.getChildAt(i) as? Screen)?.fitTop(topInset)
        }
        undo.bottomInset = bottom
        clipPill.bottomInset = bottom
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
        Session.onWriteFailed = null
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
        if (Session.unlocked) {
            replaceAll(ListScreen(this))
            reopen?.let { p ->
                reopen = null
                push(SettingsScreen(this), slide = false)
                push(SettingsPageScreen(this, p), slide = false)
            }
        } else replaceAll(if (Session.exists(this)) UnlockScreen(this) else LockScreen(this, LockScreen.Mode.CREATE))
    }

    /** Locked from somewhere else (screen off, the timer): everything goes and the lock screen comes back. */
    private fun sessionChanged() {
        sessionVersion = Session.version
        applySecure()
        val top = stack.lastOrNull()
        if (!Session.unlocked && top !is DoorScreen) {
            undo.dismiss()
            hideKeyboard()
            if (lockingHere) closeInto(if (Session.exists(this)) UnlockScreen(this, gather = true) else LockScreen(this, LockScreen.Mode.CREATE))
            else showStart()
            return
        }
        if (Session.unlocked && top is DoorScreen) {
            // The dial's little flourish first, then the list sharpens into view.
            if (!opening) {
                opening = true
                // While the dial turns, the list's tiles are got ready in the background, so it opens and scrolls without waiting on them.
                Session.data?.live()?.let { AppIcons.prepare(this, it) {} }
                top.opened {
                    opening = false
                    // Only if the dial is still what's on screen (something else may have opened meanwhile).
                    if (Session.unlocked && stack.lastOrNull() === top) openInto(ListScreen(this, reveal = true), top)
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

    /**
     * The vault opening: the list comes in underneath (sharpening from a blur) while the lock screen
     * dissolves toward you, opening out from the padlock as if you'd stepped through it.
     */
    private fun openInto(s: Screen, door: Screen) {
        stack.clear()
        stack.add(s)
        stage.addView(s, 0, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        s.onShown()
        door.isEnabled = false
        (door as? DoorScreen)?.lockCentre()?.let { p -> door.pivotX = p.x; door.pivotY = p.y }
        val d = resources.displayMetrics.density
        var gone = false
        val remove = { if (!gone) { gone = true; stage.removeView(door) } }
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            // Quick: you see it every time you open Vault.
            duration = 360
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                val f = it.animatedValue as Float
                door.alpha = 1f - f
                val sc = 1f + 0.14f * f
                door.scaleX = sc
                door.scaleY = sc
                val r = 16 * d * f
                door.setRenderEffect(if (r < 0.5f) null else android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP))
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) = remove()
            })
            start()
        }
        stage.postDelayed(remove, 800)
    }


    /** Set while the list locks itself (pulled down), so the lock screen comes in as the opening played backwards. */
    private var lockingHere = false

    /** Locks now, from inside Vault (the list pulled down past its padlock). */
    fun lockNow() {
        if (!Session.unlocked) return
        lockingHere = true
        try { Session.lock(this) } finally { lockingHere = false }
    }

    /**
     * Locked from the list: the vault opening played backwards. The list sinks into a blur while the
     * lock screen gathers in around its padlock, from a little too close.
     */
    private fun closeInto(door: Screen) {
        val old = stack.toList()
        for (s in old) still(s)
        stack.clear()
        stack.add(door)
        stage.addView(door, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        door.alpha = 0f
        door.onShown()
        val under = old.lastOrNull()
        val d = resources.displayMetrics.density
        var pivoted = false
        var gone = false
        val remove = {
            if (!gone) {
                gone = true
                for (s in old) stage.removeView(s)
                door.setRenderEffect(null)
                door.alpha = 1f
                door.scaleX = 1f
                door.scaleY = 1f
                // Anything the list drew on its way out is forgotten too.
                AppIcons.forget()
            }
        }
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 380
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                val f = it.animatedValue as Float
                if (!pivoted && door.width > 0) {
                    pivoted = true
                    door.scaleX = 1f
                    door.scaleY = 1f
                    (door as? DoorScreen)?.lockCentre()?.let { p -> door.pivotX = p.x; door.pivotY = p.y }
                }
                door.alpha = f
                val sc = 1.14f - 0.14f * f
                door.scaleX = sc
                door.scaleY = sc
                val r = 16 * d * (1f - f)
                door.setRenderEffect(if (r < 0.5f) null else android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP))
                under?.let { s -> Motion.frost(s, f) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) = remove()
            })
            start()
        }
        stage.postDelayed(remove, 900)
    }

    // ---- Screens moving: every one on a house spring, from wherever it is now ----

    /** Where a screen sits and how it looks: moved between two of these on a spring. [f] is how frosted it is. */
    private class Pose(val x: Float = 0f, val y: Float = 0f, val a: Float = 1f, val s: Float = 1f,
                       val r: Float = 0f, val f: Float = 0f, val py: Float = 0.5f)

    private val moving = java.util.WeakHashMap<Screen, Motion.Runner>()

    private fun poseOf(v: Screen): Pose {
        val f = Motion.frostOf(v)
        return Pose(v.translationX, v.translationY, v.alpha, v.scaleX, v.corner, f,
            if (v.height > 0) v.pivotY / v.height else 0.5f)
    }

    private fun put(v: Screen, p: Pose) {
        v.translationX = p.x
        v.translationY = p.y
        v.corner = p.r
        if (v.height > 0) { v.pivotX = v.width / 2f; v.pivotY = v.height * p.py }
        Motion.frost(v, p.f)
        v.alpha = p.a.coerceIn(0f, 1f)
        v.scaleX = p.s
        v.scaleY = p.s
    }

    /** Stops whatever is moving [v], leaving it where it is. */
    private fun still(v: Screen) {
        moving.remove(v)?.cancel()
        v.animate().cancel()
    }

    /** Moves [v] from where it is now to [to] on [spring], then [done]. */
    private fun glide(v: Screen, spring: Spring, to: Pose, done: () -> Unit = {}) {
        still(v)
        val from = poseOf(v)
        fun mix(a: Float, b: Float, k: Float) = a + (b - a) * k
        spring.snap(0f)
        spring.to(1f)
        moving[v] = Motion.run(v, spring, { k ->
            put(v, Pose(mix(from.x, to.x, k), mix(from.y, to.y, k), mix(from.a, to.a, k).coerceIn(0f, 1f),
                mix(from.s, to.s, k), mix(from.r, to.r, k).coerceAtLeast(0f), mix(from.f, to.f, k).coerceIn(0f, 1f), mix(from.py, to.py, k)))
        }, { moving.remove(v); done() })
    }

    /** Where a screen waits before it comes in [way]. */
    private fun offstage(way: Way): Pose {
        val d = resources.displayMetrics.density
        return when (way) {
            Way.SLIDE -> Pose(x = w * 0.3f, a = 0f)
            // Up from the bottom, a little smaller, its corners rounded like a sheet: it fades in as it rises.
            Way.RISE -> Pose(y = resources.displayMetrics.heightPixels * 0.14f, a = 0f, s = 0.94f, r = 28f * d, py = 1f)
            Way.FADE -> Pose(a = 0f)
        }
    }

    /** Where the screen underneath goes while one comes in [way]. */
    private fun behind(way: Way): Pose = when (way) {
        Way.SLIDE, Way.FADE -> Pose(x = -w * 0.08f, a = 0f)
        // It stays in view, frosted, until the new one has risen over it.
        Way.RISE -> Pose(f = 1f)
    }

    /**
     * A new screen comes in its own [Screen.way] (from the side, or the editor up from the bottom).
     * [slide] false: it fades in where it is (something on it is already moving into place).
     */
    fun push(s: Screen, slide: Boolean = true) {
        val below = stack.lastOrNull()
        if (s.glass && below != null) {
            // Glass: the new screen plays its own way in, and the one below stays in view behind it.
            s.under = below
            stack.add(s)
            stage.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
            hideKeyboard()
            s.onShown()
            return
        }
        val way = if (slide) s.way else Way.FADE
        s.cameIn = way
        stack.add(s)
        stage.addView(s, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        put(s, offstage(way))
        glide(s, Motion.sheet(), Pose())
        below?.let { b ->
            glide(b, Motion.sheet(), behind(way)) {
                // Once covered, it stops being drawn.
                if (stack.contains(b) && stack.lastOrNull() !== b) b.visibility = View.INVISIBLE
            }
        }
        hideKeyboard()
        s.onShown()
    }

    /**
     * Back one screen: it goes out the way it came in, and the one below comes back from wherever it
     * is (mid back-swipe, say). It's taken out of the stack straight away and removed once it's gone,
     * or after a moment regardless, so it can never be left stuck on top.
     */
    fun pop() {
        if (stack.size <= 1) { moveTaskToBack(true); return }
        val top = stack.removeAt(stack.size - 1)
        val below = stack.last()
        hideKeyboard()
        top.isEnabled = false
        if (top.glass) {
            // It flows back to where it came from as the screen behind sharpens; taken away once it's
            // there (or after a moment regardless, so it can never be left stuck on top).
            still(below)
            below.visibility = View.VISIBLE
            var gone = false
            val remove = { if (!gone) { gone = true; stage.removeView(top); Motion.frost(below, 0f) } }
            top.leave(remove)
            stage.postDelayed(remove, 900)
            top.onLeaving()
            below.onShown()
            return
        }
        var gone = false
        val remove = { if (!gone) { gone = true; still(top); stage.removeView(top) } }
        glide(top, Motion.leave(), offstage(top.cameIn).let { if (top.cameIn == Way.RISE) Pose(y = it.y * 0.7f, a = 0f, s = 0.96f, r = it.r, py = 1f) else it }, remove)
        stage.postDelayed(remove, 600)
        still(below)
        below.visibility = View.VISIBLE
        glide(below, Motion.settle(), Pose())
        top.onLeaving()
        below.onShown()
    }

    /** Back to the list (after saving a new login, say). */
    fun popTo(test: (Screen) -> Boolean) {
        while (stack.size > 1 && !test(stack.last())) {
            val top = stack.removeAt(stack.size - 1)
            still(top)
            stage.removeView(top)
            top.onLeaving()
        }
        stack.last().let { still(it); it.visibility = View.VISIBLE; put(it, Pose()); it.onShown() }
    }

    fun top(): Screen? = stack.lastOrNull()

    // Back that follows your finger: the top screen slides with the gesture, and lets go or settles back.
    private val backCallback = object : OnBackAnimationCallback {
        override fun onBackStarted(e: BackEvent) {}
        override fun onBackProgressed(e: BackEvent) {
            if (stack.size <= 1) return
            val top = stack.last()
            val p = e.progress
            if (top.glass) { top.backPull(p, e.swipeEdge == BackEvent.EDGE_LEFT); return }
            val d = resources.displayMetrics.density
            still(top)
            // Like Android's own back: the screen shrinks a little, rounds its corners and leans away from your thumb.
            top.pivotX = w / 2f; top.pivotY = top.height / 2f
            top.scaleX = 1f - 0.1f * p; top.scaleY = 1f - 0.1f * p
            top.translationX = (if (e.swipeEdge == BackEvent.EDGE_LEFT) 1f else -1f) * p * w * 0.06f
            top.corner = 30f * d * p
            stack[stack.size - 2].let {
                still(it)
                Motion.frost(it, 0f)
                it.visibility = View.VISIBLE
                it.alpha = 0.35f + 0.65f * p
                it.translationX = 0f
                it.scaleX = 1f; it.scaleY = 1f
            }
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
        if (top.glass) { top.backSettle(); return }
        glide(top, Motion.settle(), Pose())
        if (stack.size >= 2) {
            val b = stack[stack.size - 2]
            glide(b, Motion.leave(), behind(top.cameIn)) {
                if (stack.contains(b) && stack.lastOrNull() !== b) b.visibility = View.INVISIBLE
            }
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

    /** Redraws everything (after switching to or from pure black), keeping the vault as it is. */
    /** Redraws everything in new colours; [back] is the Settings page to come back to after. */
    fun postDelayedRecreate(back: SettingsPage? = null) {
        reopen = back
        root.postDelayed({ recreate() }, 260)
    }

    /** A short note in the undo pill's spot ("Copied · clears in 60 s"). */
    fun note(msg: String) = undo.note(msg)

    /**
     * A secret was copied: the clipboard pill counts down to when it's cleared (just a note if it never
     * is). [inPlace]: where it was copied from already says "Copied", so only the countdown ring shows.
     */
    fun copied(what: String, inPlace: Boolean = false) {
        if (Clip.clearsAt > 0L) clipPill.copied(what, inPlace || undo.showing)
        else if (!inPlace) note("$what copied")
    }

    // ---- Files (import, backup, restore) through the system picker: no storage permission needed ----

    fun openFile(type: String = "*/*", onPicked: (Uri?) -> Unit) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
        launch(i, onPicked)
    }

    /** A photo or screenshot, through Android's photo picker (it only hands over the one you pick). */
    fun pickPhoto(onPicked: (Uri?) -> Unit) {
        val i = Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*")
        if (i.resolveActivity(packageManager) != null) launch(i, onPicked) else openFile("image/*", onPicked)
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
