package com.theprobyte.vault

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.view.View
import java.lang.ref.WeakReference

/**
 * An app's icon as one plain shape, so it sits on Vault's glass like the built-in logos do: the app's
 * own themed icon (the one-colour layer Android's themed icons use) when it ships a usable one, else a
 * shape made from the icon the way Bloom makes it (the foreground on its own, the outline of a
 * see-through icon, or whatever stands out from the icon's background). Trimmed to the shape itself,
 * so every mark can be drawn the same size. Made in the background once per app, and forgotten on
 * lock: which apps go with the vault's items is the vault's own business.
 */
object AppMarks {
    /** [shape] is an alpha mask (null when none could be made); [tone] the icon's colour; [light] a mostly light icon. */
    class Mark(val shape: Bitmap?, val tone: Int, val light: Boolean)

    private val made = HashMap<String, Mark>()
    private val pending = HashSet<String>()
    private val waiting = ArrayList<WeakReference<View>>()
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "marks").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }
    }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    /** Bumped on lock, so a mark finished after it isn't kept. */
    private var generation = 0

    /** [pkg]'s mark once it's made, else null. */
    fun ready(pkg: String): Mark? = made[pkg]

    /** Starts making [pkg]'s mark (if it isn't made yet) and redraws [view] once it is. */
    fun want(pkg: String, icon: Drawable, view: View?) {
        if (made.containsKey(pkg)) return
        if (view != null && waiting.none { it.get() === view }) waiting.add(WeakReference(view))
        if (!pending.add(pkg)) return
        // A copy of its own, so the background never fights the screen over the icon's bounds.
        val copy = icon.constantState?.newDrawable()?.mutate()
        if (copy == null) { pending.remove(pkg); made[pkg] = Mark(null, Retro.INK, false); return }
        val gen = generation
        worker.execute {
            val m = try { Mark(shapeOf(copy), Tone.of(copy), isLight(copy)) } catch (e: Exception) { Mark(null, Retro.INK, false) }
            main.post {
                if (gen != generation) return@post
                pending.remove(pkg)
                made[pkg] = m
                for (w in waiting) w.get()?.invalidate()
                if (pending.isEmpty()) waiting.clear()
            }
        }
    }

    /** Locked: drop every mark (and any still being made). */
    fun forget() {
        generation++
        made.clear()
        pending.clear()
        waiting.clear()
    }

    private const val N = 144

    /** The app's themed layer if it's a real logo, else a shape made from the icon itself. */
    private fun shapeOf(icon: Drawable): Bitmap? {
        // The icon as it shows, for the colours of the details a plain shape would lose.
        val colour = render(icon, layer = false)
        if (icon is AdaptiveIconDrawable) {
            icon.monochrome?.let { mono ->
                val px = render(mono, layer = true)
                // A block that fills nearly the whole icon is a placeholder (some apps ship one), not a logo.
                if (!filledBlock(px)) {
                    val alpha = IntArray(N * N) { px[it] ushr 24 }
                    carve(colour, alpha)
                    trim(IntArray(N * N) { alpha[it] shl 24 })?.let { return it }
                }
            }
        }
        return glyph(icon, colour)
    }

    /** [d]'s alpha at N×N. A layer of an adaptive icon is drawn half as big again, as the icon shows it. */
    private fun render(d: Drawable, layer: Boolean): IntArray {
        val b = Bitmap.createBitmap(N, N, Bitmap.Config.ARGB_8888)
        if (layer) d.setBounds(-N / 4, -N / 4, N + N / 4, N + N / 4) else d.setBounds(0, 0, N, N)
        d.colorFilter = null
        d.alpha = 255
        d.draw(Canvas(b))
        val px = IntArray(N * N)
        b.getPixels(px, 0, N, 0, 0, N, N)
        b.recycle()
        return px
    }

    private fun filledBlock(px: IntArray): Boolean {
        var minX = N; var minY = N; var maxX = -1; var maxY = -1; var solid = 0
        for (y in 0 until N) for (x in 0 until N) if ((px[y * N + x] ushr 24) > 100) {
            solid++
            if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        if (maxX < 0) return true
        val w = (maxX - minX + 1).toFloat()
        val h = (maxY - minY + 1).toFloat()
        return solid / (w * h) > 0.8f && maxOf(w, h) / N > 0.78f
    }

    /** Bloom's way of finding a logo in an ordinary icon. */
    private fun glyph(icon: Drawable, colour: IntArray): Bitmap? {
        val alpha = IntArray(N * N)
        var done = false
        // 1) Adaptive icons: the foreground layer is usually just the logo on transparency.
        if (icon is AdaptiveIconDrawable) {
            icon.foreground?.let { fg ->
                val px = render(fg, layer = true)
                var cover = 0
                for (i in px.indices) { val a = px[i] ushr 24; alpha[i] = a; if (a > 128) cover++ }
                // Mostly solid is a picture, not a logo: try the contrast below instead.
                done = cover / (N * N).toFloat() in 0.02f..0.45f
                if (done) carve(colour, alpha)
            }
        }
        // 2) A plain picture with see-through surroundings: its outline is the logo.
        val px = if (!done) colour else null
        if (!done && icon !is AdaptiveIconDrawable && px != null) {
            var edgeClear = 0
            for (k in 0 until 48) {
                val t = k * Math.PI * 2 / 48
                val x = (N / 2 + Math.cos(t) * N * 0.47).toInt().coerceIn(0, N - 1)
                val y = (N / 2 + Math.sin(t) * N * 0.47).toInt().coerceIn(0, N - 1)
                if ((px[y * N + x] ushr 24) < 40) edgeClear++
            }
            if (edgeClear >= 30) {
                var cover = 0
                for (i in px.indices) { val a = px[i] ushr 24; alpha[i] = a; if (a > 128) cover++ }
                done = cover / (N * N).toFloat() in 0.02f..0.7f
                if (done) carve(colour, alpha) else java.util.Arrays.fill(alpha, 0)
            }
        }
        // 3) Otherwise: whatever stands out from the icon's background colour.
        if (!done && px != null) {
            val rs = IntArray(48); val gs = IntArray(48); val bs = IntArray(48)
            for (k in 0 until 48) {
                val t = k * Math.PI * 2 / 48
                val x = (N / 2 + Math.cos(t) * N * 0.41).toInt().coerceIn(0, N - 1)
                val y = (N / 2 + Math.sin(t) * N * 0.41).toInt().coerceIn(0, N - 1)
                val p = px[y * N + x]
                rs[k] = (p shr 16) and 255; gs[k] = (p shr 8) and 255; bs[k] = p and 255
            }
            rs.sort(); gs.sort(); bs.sort()
            val br = rs[24]; val bg = gs[24]; val bb = bs[24]
            val rr = N * 0.45f
            for (y in 0 until N) for (x in 0 until N) {
                val i = y * N + x
                val p = px[i]
                val dx = x - N / 2f; val dy = y - N / 2f
                if ((p ushr 24) < 160 || dx * dx + dy * dy > rr * rr) { alpha[i] = 0; continue }
                val dist = Math.abs(((p shr 16) and 255) - br) + Math.abs(((p shr 8) and 255) - bg) + Math.abs((p and 255) - bb)
                alpha[i] = ((dist - 60) * 2.2f).toInt().coerceIn(0, 255)
            }
        }
        // Only the alpha matters from here: put it where trim reads it.
        for (i in alpha.indices) alpha[i] = alpha[i] shl 24
        return trim(alpha)
    }

    /**
     * Details drawn in a second colour on the shape (a person on a contact card, the lens on a camera)
     * become holes, so the mark keeps them instead of turning into a plain blob.
     */
    private fun carve(colour: IntArray, alpha: IntArray) {
        val solid = { i: Int -> alpha[i] > 200 && (colour[i] ushr 24) > 200 }
        val rs = ArrayList<Int>(); val gs = ArrayList<Int>(); val bs = ArrayList<Int>()
        var minX = N; var minY = N; var maxX = -1; var maxY = -1
        for (y in 0 until N) for (x in 0 until N) {
            val i = y * N + x
            if (!solid(i)) continue
            val p = colour[i]
            rs.add((p shr 16) and 255); gs.add((p shr 8) and 255); bs.add(p and 255)
            if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        if (rs.size < 40) return
        // Only a solid shape: a logo that already has its own gaps (a letter, a ring) stays as it is.
        if (rs.size < 0.6f * (maxX - minX + 1) * (maxY - minY + 1)) return
        rs.sort(); gs.sort(); bs.sort()
        // The shape's own colour: the middle of its solid pixels.
        val mr = rs[rs.size / 2]; val mg = gs[gs.size / 2]; val mb = bs[bs.size / 2]
        val far = { p: Int -> Math.abs(((p shr 16) and 255) - mr) + Math.abs(((p shr 8) and 255) - mg) + Math.abs((p and 255) - mb) }
        var other = 0
        for (i in alpha.indices) if (solid(i) && far(colour[i]) > 120) other++
        // Only a real second colour (not shading, and not half the shape).
        val share = other / rs.size.toFloat()
        if (share < 0.03f || share > 0.55f) return
        for (i in alpha.indices) {
            if (alpha[i] == 0 || (colour[i] ushr 24) < 40) continue
            val keep = 1f - ((far(colour[i]) - 60) / 80f).coerceIn(0f, 1f)
            alpha[i] = (alpha[i] * keep).toInt()
        }
    }

    /** The shape cut to its own bounds, as an alpha mask; null if there's nothing there (or only a block). */
    private fun trim(px: IntArray): Bitmap? {
        var minX = N; var minY = N; var maxX = -1; var maxY = -1
        for (y in 0 until N) for (x in 0 until N) if ((px[y * N + x] ushr 24) > 60) {
            if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        if (maxX < 0) return null
        val w = maxX - minX + 1
        val h = maxY - minY + 1
        if (w < 6 || h < 6) return null
        var solid = 0
        for (y in minY..maxY) for (x in minX..maxX) if ((px[y * N + x] ushr 24) > 128) solid++
        if (solid > 0.85f * w * h && maxOf(w, h) > N * 0.9f) return null
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val op = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) op[y * w + x] = (px[(y + minY) * N + (x + minX)] and 0xFF000000.toInt()) or 0xFFFFFF
        out.setPixels(op, 0, w, 0, 0, w, h)
        return out.extractAlpha().also { out.recycle() }
    }

    /** True when the icon is mostly light, so a duotone flips to keep its ground dark. */
    fun isLight(icon: Drawable): Boolean {
        val n = 24
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, n, n)
        icon.colorFilter = null
        icon.draw(Canvas(b))
        val px = IntArray(n * n)
        b.getPixels(px, 0, n, 0, 0, n, n)
        b.recycle()
        var sum = 0.0
        var cnt = 0
        for (p in px) {
            if ((p ushr 24) < 128) continue
            sum += 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)
            cnt++
        }
        return cnt > 0 && sum / cnt > 150.0
    }
}
