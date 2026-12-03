package com.theprobyte.vault

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * The vault's combination dial: a ring of 60 ticks around a thin track, with a mustard notch at the
 * top. It's the one motif Vault repeats:
 *  - while the master password is being checked it turns, lighting each tick as it passes the notch;
 *  - on unlock it gives a quick turn and the ticks flash outward, with a little run of buzzes ([open]);
 *  - for a 2FA code the track drains, and the dial clicks round one tick each second ([totp]);
 *  - for a password the track fills with its strength ([level]).
 */
class Dial(ctx: Context) : View(ctx) {
    enum class Mode { IDLE, BUSY, LEVEL, TOTP }

    private companion object {
        /** How fast it spins while working, in degrees a second. */
        const val SPIN = 150f
    }

    private val d = resources.displayMetrics.density
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val notch = Paint(Paint.ANTI_ALIAS_FLAG)
    private val center = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Fonts.bodyMedium; color = Retro.DIM }
    private val notchPath = Path()
    private val rf = RectF()
    private val clock = Motion.Clock()
    private val turn = Motion.bloom()        // degrees
    private val levelSpring = Motion.arrive()
    private var flash = -1f                  // 0..1 while the open flash runs
    private var flashAt = 0L
    private var spinStart = 0L
    private var totpSec = 0L

    /** 1 while it spins (working on it); it fades rather than vanishing when the spin stops. */
    private val busyGlow = Motion.settle()

    var mode = Mode.IDLE
        set(v) {
            if (field == Mode.BUSY && v != Mode.BUSY) {
                // The spin hands over to the spring where it is, still moving, so nothing jumps back.
                val spun = ((System.nanoTime() - spinStart) / 1e9f) * SPIN
                turn.snap(turn.value + spun, SPIN)
                busyGlow.to(0f)
                clock.rest()
            }
            if (v == Mode.BUSY && field != Mode.BUSY) { spinStart = System.nanoTime(); busyGlow.to(1f); clock.rest() }
            field = v
            invalidate()
        }
    /** What sits in the middle: a keyhole, a glyph, or nothing. */
    var glyph: Glyphs.G? = null
    var keyhole = false
    var totp: Totp? = null
    /** Text under the middle (seconds left, a strength word). */
    var caption: String? = null
    /** With a level: the caption counts up to this as the ring fills ("86 of 100"), landing on it exactly however the ring bounces. */
    var countTo = -1
    var accent = Retro.MUSTARD
    var tickCount = 60
    var stroke = 3f
    /** A vault door's bolts, sticking out of the dial while locked; they slide back in on [open]. */
    var bolts = false
    private val boltOut = Motion.arrive(1f)
    /** A padlock in the middle (the lock screen): on [open] its shackle pops up and swings free. */
    var padlock = false
    private val unlock = Motion.pop(0f)
    private val lock = Padlock()
    private val lockGlow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bolt = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    private var levelTarget = 0f
    fun level(f: Float) { mode = Mode.LEVEL; levelTarget = f.coerceIn(0f, 1f); levelSpring.to(levelTarget); clock.rest(); invalidate() }

    /**
     * The unlock flourish: the bolts slide back with a clunk, the padlock's shackle pops free, the dial
     * turns and light runs round the ticks. [after] comes while it's still settling, so the way in
     * carries straight on into the list.
     */
    fun open(after: () -> Unit) {
        // Straight from spinning (the fingerprint or password just passed), the turn carries the spin on.
        val spinning = mode == Mode.BUSY
        mode = Mode.IDLE
        val now = System.nanoTime() / 1_000_000
        val lead = if (bolts) 120L else 0L
        if (bolts) { boltOut.to(0f); Buzz.buzz(this, Buzz.Kind.LONG) }
        unlock.to(1f, delayMs = lead / 2, now = now)
        turn.to(turn.target + 120f, delayMs = if (spinning) 0L else lead, now = now)
        postDelayed({ flash = 0f; flashAt = System.nanoTime(); Motion.ripple(this, 3, 40) }, lead)
        clock.rest()
        postDelayed({ Buzz.buzz(this, Buzz.Kind.CONFIRM) }, 140 + lead)
        postDelayed(after, 300 + lead)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val dt = clock.dt()
        val now = System.nanoTime()
        var moving = turn.step(dt, now / 1_000_000)
        moving = levelSpring.step(dt, now / 1_000_000) || moving
        moving = boltOut.step(dt, now / 1_000_000) || moving
        moving = unlock.step(dt, now / 1_000_000) || moving
        moving = busyGlow.step(dt, now / 1_000_000) || moving
        val glowK = busyGlow.value.coerceIn(0f, 1f)

        val cx = width / 2f
        val cy = height / 2f
        val boltLen = if (bolts) minOf(cx, cy) * 0.14f else 0f
        val outer = minOf(cx, cy) - 2 * d - boltLen
        val tickLong = outer * 0.13f
        val tickShort = outer * 0.07f
        val trackR = outer - tickLong - outer * 0.08f

        var angle = turn.value
        if (mode == Mode.BUSY) {
            angle += ((now - spinStart) / 1e9f) * SPIN
            moving = true
        }
        val t = totp
        if (mode == Mode.TOTP && t != null) {
            // One tick per second, clicking round with the spring.
            val secs = System.currentTimeMillis() / 1000L
            if (totpSec == 0L) totpSec = secs
            else if (secs != totpSec) {
                turn.to(turn.target - 6f * (secs - totpSec).coerceIn(1, 5))
                totpSec = secs
            }
        }
        if (flash >= 0f) {
            flash = ((now - flashAt) / 1e9f) / 0.6f
            if (flash >= 1f) flash = -1f else moving = true
        }

        // The ticks.
        for (i in 0 until tickCount) {
            val a = Math.toRadians((i * 360.0 / tickCount) + angle - 90.0)
            val long = i % 5 == 0
            val len = if (long) tickLong else tickShort
            val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
            // How close this tick is to the notch at the top (for the busy glow).
            var deg = ((i * 360f / tickCount + angle) % 360f + 360f) % 360f
            if (deg > 180f) deg -= 360f
            val near = (1f - kotlin.math.abs(deg) / 40f).coerceIn(0f, 1f)
            var col = Retro.withAlpha(Retro.INK, if (long) 0.42f else 0.2f)
            if (glowK > 0.005f && (mode == Mode.BUSY || mode == Mode.IDLE)) col = Retro.blend(col, accent, near * glowK)
            if (flash >= 0f) {
                // A wave of light running out from the notch round both sides.
                val wave = kotlin.math.abs(deg) / 180f
                val k = (1f - kotlin.math.abs(wave - flash) * 5f).coerceIn(0f, 1f)
                col = Retro.blend(col, accent, k)
            }
            tick.color = col
            tick.strokeWidth = (if (long) 2.2f else 1.5f) * d
            c.drawLine(cx + ca * (outer - len), cy + sa * (outer - len), cx + ca * outer, cy + sa * outer, tick)
        }

        // The bolts: four thick bars at the corners, out while locked.
        if (bolts) {
            val o = boltOut.value.coerceIn(0f, 1.1f)
            bolt.strokeWidth = outer * 0.075f
            bolt.color = Retro.withAlpha(Retro.INK, 0.18f + 0.3f * o)
            for (k in 0 until 4) {
                val a = Math.toRadians(45.0 + 90.0 * k)
                val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
                val r0 = outer - boltLen * 0.2f
                val r1 = outer + boltLen * o
                if (r1 > r0) c.drawLine(cx + ca * r0, cy + sa * r0, cx + ca * r1, cy + sa * r1, bolt)
            }
        }

        // The track, and what it shows.
        rf.set(cx - trackR, cy - trackR, cx + trackR, cy + trackR)
        track.strokeWidth = stroke * d
        track.color = Retro.withAlpha(Retro.INK, 0.1f)
        c.drawOval(rf, track)
        when (mode) {
            Mode.LEVEL -> {
                track.color = accent
                c.drawArc(rf, -90f, 360f * levelSpring.value.coerceIn(0f, 1.02f), false, track)
            }
            Mode.TOTP -> if (t != null) {
                val left = t.remaining()
                track.color = if (left < 6) Retro.BRICK else accent
                c.drawArc(rf, -90f, 360f * (left / t.period), false, track)
            }
            Mode.BUSY, Mode.IDLE -> if (glowK > 0.005f) {
                track.color = Retro.withAlpha(accent, 0.8f * glowK)
                c.drawArc(rf, angle * 2f - 90f, 70f, false, track)
            }
        }

        // The notch at the top.
        val ny = cy - outer - 1 * d
        notchPath.reset()
        notchPath.moveTo(cx - 5 * d, ny - 6 * d)
        notchPath.lineTo(cx + 5 * d, ny - 6 * d)
        notchPath.lineTo(cx, ny + 2 * d)
        notchPath.close()
        notch.color = accent
        c.drawPath(notchPath, notch)

        // The middle.
        if (keyhole) {
            center.color = Retro.withAlpha(Retro.INK, 0.85f)
            center.style = Paint.Style.FILL
            val k = trackR * 0.2f
            c.drawCircle(cx, cy - k * 0.5f, k * 0.55f, center)
            notchPath.reset()
            notchPath.moveTo(cx - k * 0.28f, cy - k * 0.3f)
            notchPath.lineTo(cx + k * 0.28f, cy - k * 0.3f)
            notchPath.lineTo(cx + k * 0.45f, cy + k * 1.05f)
            notchPath.lineTo(cx - k * 0.45f, cy + k * 1.05f)
            notchPath.close()
            c.drawPath(notchPath, center)
        }
        if (padlock) drawPadlock(c, cx, cy, trackR)
        glyph?.let { g ->
            center.color = Retro.INK
            center.style = Paint.Style.STROKE
            center.strokeWidth = 2.2f * d
            Glyphs.draw(c, g, cx, cy, trackR * 0.8f, center)
        }
        val counted = if (countTo >= 0 && mode == Mode.LEVEL) {
            val k = if (levelTarget > 0f) (levelSpring.value / levelTarget).coerceIn(0f, 1f) else 1f
            "${Math.round(k * countTo)} of 100"
        } else caption
        counted?.let { s ->
            label.textSize = (trackR * 0.26f).coerceIn(10 * d, 14 * d)
            c.drawText(s, cx, cy + trackR * 0.62f, label)
        }
        if (mode == Mode.TOTP && t != null) {
            label.textSize = (trackR * 0.42f).coerceIn(11 * d, 22 * d)
            label.color = Retro.INK
            c.drawText(t.remaining().toInt().coerceAtLeast(1).toString(), cx, cy + label.textSize * 0.36f, label)
            label.color = Retro.DIM
        }
        if (moving && isShown) postInvalidateOnAnimation() else clock.rest()
        if (mode == Mode.TOTP && isShown && !moving) postInvalidateDelayed(250)
    }

    /** The padlock in the middle, warming to the accent colour as it unlocks. */
    private fun drawPadlock(c: Canvas, cx: Float, cy: Float, trackR: Float) {
        val u = unlock.value
        val warm = u.coerceIn(0f, 1f)
        if (warm > 0.01f) {
            lockGlow.color = Retro.withAlpha(accent, 0.16f * warm)
            c.drawCircle(cx, cy, trackR * 0.62f, lockGlow)
        }
        lock.draw(c, cx, cy, trackR, u, Retro.blend(Retro.withAlpha(Retro.INK, 0.88f), accent, warm), Retro.BG)
    }
}

/**
 * A padlock: a rounded body with a keyhole cut in it, and the shackle over it. As it opens the
 * shackle lifts and swings out on its right leg. The unlock dial draws one, and so does the list
 * when it's pulled down to lock.
 */
class Padlock {
    private val shackle = Path()
    private val rf = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** [r] sets the size (the dial's track radius), [open] how far the shackle is up (0 = shut), [hole] the keyhole's colour. */
    fun draw(c: Canvas, cx: Float, cy: Float, r: Float, open: Float, color: Int, hole: Int) {
        val bw = r * 0.62f
        val bh = r * 0.48f
        val top = cy - bh * 0.18f
        // The shackle: an arch whose legs go into the body.
        val lx = cx - bw * 0.3f
        val rx = cx + bw * 0.3f
        val half = (rx - lx) / 2f
        val legTop = top - bh * 0.42f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = r * 0.085f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = color
        shackle.reset()
        shackle.moveTo(lx, top + bh * 0.1f)
        shackle.lineTo(lx, legTop)
        rf.set(lx, legTop - half, rx, legTop + half)
        shackle.arcTo(rf, 180f, 180f, false)
        shackle.lineTo(rx, top + bh * 0.1f)
        c.save()
        c.translate(0f, -bh * 0.34f * open)
        c.rotate(-24f * ((open - 0.35f) / 0.65f).coerceIn(0f, 1.2f), rx, top)
        c.drawPath(shackle, paint)
        c.restore()
        // The body, over the shackle's legs, with the keyhole cut out of it.
        paint.style = Paint.Style.FILL
        rf.set(cx - bw / 2f, top, cx + bw / 2f, top + bh)
        c.drawRoundRect(rf, bh * 0.22f, bh * 0.22f, paint)
        paint.color = hole
        val k = bh * 0.13f
        val ky = top + bh * 0.42f
        c.drawCircle(cx, ky, k, paint)
        rf.set(cx - k * 0.42f, ky, cx + k * 0.42f, ky + bh * 0.3f)
        c.drawRoundRect(rf, k * 0.3f, k * 0.3f, paint)
    }
}
