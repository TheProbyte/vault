package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView

/** Bloom's bottom pill: "Moved to Trash    UNDO", or a short note like "Copied · clears in 60 s". */
@SuppressLint("ViewConstructor")
class UndoPill(ctx: Context) : TextView(ctx) {

    private val d = resources.displayMetrics.density
    private var onUndo: (() -> Unit)? = null
    private val hideLater = Runnable { dismiss() }

    /** The keyboard or gesture bar at the bottom: sit above it. */
    var bottomInset = 0
        set(v) { field = v; reposition() }

    init {
        typeface = Fonts.bodyMedium
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(Retro.INK)
        gravity = Gravity.CENTER
        isSingleLine = true
        setPadding((22 * d).toInt(), (13 * d).toInt(), (22 * d).toInt(), (13 * d).toInt())
        background = Glass(40f * d, d, null, Glass.Depth.FLOAT)
        elevation = 10f * d
        visibility = GONE
        setOnClickListener {
            val cb = onUndo ?: return@setOnClickListener
            onUndo = null
            Buzz.buzz(this, Buzz.Kind.CONFIRM)
            cb()
            dismiss()
        }
    }

    fun show(message: String, action: String = "UNDO", color: Int = Retro.MUSTARD, forMs: Long = HIDE_MS, undo: () -> Unit) {
        onUndo = undo
        val s = SpannableStringBuilder(message).append("    ")
        val start = s.length
        s.append(action)
        s.setSpan(ForegroundColorSpan(color), start, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        appear(s, forMs)
    }

    /** A note with nothing to undo. */
    fun note(message: String, forMs: Long = 2200L) {
        onUndo = null
        appear(message, forMs)
    }

    private fun appear(s: CharSequence, forMs: Long) {
        text = s
        reposition()
        removeCallbacks(hideLater)
        animate().cancel()
        if (visibility != VISIBLE) {
            alpha = 0f
            translationY = 18f * d
            visibility = VISIBLE
        }
        // A quick flash when it's already showing, so a second copy still feels like it happened.
        scaleX = 0.94f; scaleY = 0.94f
        animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(220).setStartDelay(0)
            .setInterpolator(DecelerateInterpolator()).start()
        postDelayed(hideLater, forMs)
    }

    private fun reposition() {
        (layoutParams as? FrameLayout.LayoutParams)?.let {
            val want = bottomInset + (24 * d).toInt()
            if (it.bottomMargin != want) { it.bottomMargin = want; layoutParams = it }
        }
    }

    val showing get() = visibility == VISIBLE && onUndo != null

    fun dismiss() {
        removeCallbacks(hideLater)
        onUndo = null
        if (visibility != VISIBLE) return
        animate().cancel()
        animate().alpha(0f).translationY(14f * d).setDuration(180).setStartDelay(0).withEndAction { visibility = GONE }.start()
    }

    companion object {
        const val HIDE_MS = 5000L
    }
}
