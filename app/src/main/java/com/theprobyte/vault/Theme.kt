package com.theprobyte.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import kotlin.random.Random

/** Bloom's retro 70s palette, exactly, so Vault feels like a room in the same house. */
object Retro {
    /** The background: Bloom's warm near-black, or pure black (Settings → Copying and feel). */
    var BG = Color.parseColor("#0D0B09")
        private set
    val INK = Color.parseColor("#F3E7D3")
    val DIM = Color.parseColor("#9A8B76")
    val FAINT = Color.parseColor("#7D705F")
    var SHEET = Color.parseColor("#1A1511")
        private set
    var CHIP = Color.parseColor("#241D17")
        private set

    /** Pure black: the darkest, most vault-like look (and the panels a touch deeper to match). */
    fun pureBlack(on: Boolean) {
        BG = Color.parseColor(if (on) "#000000" else "#0D0B09")
        SHEET = Color.parseColor(if (on) "#141110" else "#1A1511")
        CHIP = Color.parseColor(if (on) "#1D1814" else "#241D17")
    }
    val RING = intArrayOf(
        Color.parseColor("#E2702F"), // burnt orange
        Color.parseColor("#E8B53A"), // mustard (primary actions)
        Color.parseColor("#3E9E94"), // teal (good)
        Color.parseColor("#C9553F"), // brick (danger)
        Color.parseColor("#9AA04A"), // avocado
    )
    val ORANGE get() = RING[0]
    val MUSTARD get() = RING[1]
    val TEAL get() = RING[2]
    val BRICK get() = RING[3]
    val AVOCADO get() = RING[4]

    fun withAlpha(color: Int, alpha: Float): Int {
        val a = (Color.alpha(color) * alpha.coerceIn(0f, 1f)).toInt()
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    fun blend(from: Int, to: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * k).toInt()
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * k).toInt()
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * k).toInt()
        val a = (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * k).toInt()
        return Color.argb(a, r, g, b)
    }

    /** A steady accent for a name or site, so the same login always gets the same tile color. */
    fun accentFor(key: String): Int {
        var h = 0
        for (c in key.lowercase()) h = h * 31 + c.code
        return RING[Math.floorMod(h, RING.size)]
    }

    /** The strength arc's color: brick when weak, mustard, then teal when strong. */
    fun strengthColor(f: Float): Int = when {
        f < 0.4f -> BRICK
        f < 0.6f -> ORANGE
        f < 0.8f -> MUSTARD
        else -> TEAL
    }
}

/** Fraunces for titles, Outfit for text, Space Mono for passwords (every character easy to tell apart). */
object Fonts {
    lateinit var display: Typeface
        private set
    lateinit var displayBig: Typeface
        private set
    lateinit var body: Typeface
        private set
    lateinit var bodyMedium: Typeface
        private set
    lateinit var mono: Typeface
        private set
    private var ready = false

    fun init(ctx: Context) {
        if (ready) return
        val serif = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        val sans = Typeface.create("sans-serif", Typeface.NORMAL)
        display = load(ctx, "fonts/Fraunces.ttf", "'SOFT' 100, 'WONK' 1, 'wght' 500, 'opsz' 48") ?: serif
        displayBig = load(ctx, "fonts/Fraunces.ttf", "'SOFT' 100, 'WONK' 1, 'wght' 400, 'opsz' 144") ?: serif
        body = load(ctx, "fonts/Outfit.ttf", "'wght' 400") ?: sans
        bodyMedium = load(ctx, "fonts/Outfit.ttf", "'wght' 500") ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)
        mono = load(ctx, "fonts/SpaceMono.ttf", "") ?: Typeface.MONOSPACE
        ready = true
    }

    private fun load(ctx: Context, path: String, axes: String): Typeface? = try {
        ctx.assets.open(path).close()
        val b = Typeface.Builder(ctx.assets, path)
        if (axes.isNotEmpty()) b.setFontVariationSettings(axes)
        b.build()
    } catch (e: Exception) {
        null
    }
}

/**
 * Vault's glass: Bloom's no-photo fallback (the sheet color at 97% with a 14% ink hairline), with the
 * same fine film grain. [radius] in pixels; [fill] lets a pill be tinted (a pressed or chosen state).
 */
class Glass(private val radius: Float, private val density: Float, fill: Int = Retro.withAlpha(Retro.SHEET, 0.97f)) : Drawable() {
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = noise(); alpha = 16 }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = Retro.withAlpha(Retro.INK, 0.14f)
    }
    private val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f * density }
    private var glintTop = Int.MIN_VALUE
    private val r = RectF()
    /** For sheets along the bottom: only the top corners are round. */
    var flatBottom = false
    var fill: Int
        get() = bg.color
        set(v) { bg.color = v; invalidateSelf() }
    var rimColor: Int
        get() = rim.color
        set(v) { rim.color = v; invalidateSelf() }

    override fun draw(c: Canvas) {
        r.set(bounds)
        r.inset(density / 2f, density / 2f)
        val rr = if (flatBottom) radius else minOf(radius, r.height() / 2f)
        if (flatBottom) r.bottom += rr
        c.drawRoundRect(r, rr, rr, bg)
        c.drawRoundRect(r, rr, rr, grain)
        c.drawRoundRect(r, rr, rr, rim)
        // Bloom's glint: a little light catching the top edge, fading down.
        if (glintTop != bounds.top) {
            glintTop = bounds.top
            glint.shader = android.graphics.LinearGradient(0f, bounds.top.toFloat(), 0f, bounds.top + minOf(60f * density, bounds.height().toFloat()),
                intArrayOf(Retro.withAlpha(Color.WHITE, 0.16f), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        }
        c.drawRoundRect(r, rr, rr, glint)
    }

    override fun setAlpha(alpha: Int) { bg.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private var noiseShader: BitmapShader? = null
        fun noise(): BitmapShader {
            noiseShader?.let { return it }
            val n = 160
            val g = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            g.setPixels(IntArray(n * n) { val v = Random.nextInt(256); Color.argb(255, v, v, v) }, 0, n, 0, 0, n, n)
            return BitmapShader(g, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).also { noiseShader = it }
        }
    }
}

/** The screen behind everything: near-black with the same film grain. */
class Backdrop : Drawable() {
    private val grain = Paint().apply { shader = Glass.noise(); alpha = 10 }
    override fun draw(c: Canvas) {
        c.drawColor(Retro.BG)
        c.drawRect(bounds, grain)
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
