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
    /** The colours as Bloom made them, before the wallpaper's. */
    val RETRO_RING = RING.copyOf()
    /** Whether the colours come from the wallpaper right now (Settings › Look). */
    var fromWall = false
        private set

    /**
     * Swaps in colours from the wallpaper ([WallPalette]), or back to Bloom's with null. Mustard is
     * what you press and teal what's good, so they take the wallpaper's two strongest colours; brick
     * stays red (it means danger) but in the wallpaper's softness.
     */
    fun applyRing(colors: IntArray?) {
        fromWall = colors != null
        if (colors == null) { RETRO_RING.copyInto(RING); return }
        RING[1] = colors[0]
        RING[2] = colors[1]
        RING[0] = colors[2]
        RING[4] = colors[3]
        RING[3] = WallPalette.danger(colors)
    }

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

/**
 * Colours from the phone's wallpaper, like Bloom's photo colours: the system's own reading of the
 * wallpaper (its main colours and Material You's accents, so no permission and nothing read from
 * storage), kept to distinct hues and tamed to sit warm and readable on dark glass.
 */
object WallPalette {
    fun read(ctx: Context): IntArray? {
        val seeds = ArrayList<Int>()
        try {
            val wc = android.app.WallpaperManager.getInstance(ctx).getWallpaperColors(android.app.WallpaperManager.FLAG_SYSTEM)
            if (wc != null) listOfNotNull(wc.primaryColor, wc.secondaryColor, wc.tertiaryColor).forEach { seeds.add(it.toArgb()) }
        } catch (e: Exception) { }
        try {
            for (id in intArrayOf(android.R.color.system_accent1_300, android.R.color.system_accent3_300, android.R.color.system_accent2_300))
                seeds.add(ctx.getColor(id))
        } catch (e: Exception) { }
        return pick(seeds)
    }

    /** Four distinct, tamed colours from [seeds] (strongest first), or null when they're all grey. */
    fun pick(seeds: List<Int>): IntArray? {
        val hsv = FloatArray(3)
        val picked = ArrayList<Int>()
        val hues = ArrayList<Float>()
        for (c in seeds) {
            Color.colorToHSV(c, hsv)
            if (hsv[1] < 0.15f || hsv[2] < 0.08f) continue
            if (hues.any { hueDist(it, hsv[0]) < 28f }) continue
            hues.add(hsv[0])
            picked.add(tame(c))
            if (picked.size == 4) break
        }
        if (picked.isEmpty()) return null
        // Not enough distinct colours: neighbours of the strongest ones, like Bloom.
        var k = 0
        val found = hues.size
        while (picked.size < 4) {
            Color.colorToHSV(picked[k % found], hsv)
            hsv[0] = (hsv[0] + 38f * (1 + k / found) * (if (k % 2 == 0) 1 else -1) + 360f) % 360f
            picked.add(tame(Color.HSVToColor(hsv)))
            k++
        }
        return picked.toIntArray()
    }

    /** Red for danger, as soft as the wallpaper's colours. */
    fun danger(colors: IntArray): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(colors[0], hsv)
        return Color.HSVToColor(floatArrayOf(9f, hsv[1].coerceIn(0.55f, 0.7f), hsv[2].coerceIn(0.78f, 0.86f)))
    }

    private fun hueDist(a: Float, b: Float): Float {
        val d = kotlin.math.abs(a - b) % 360f
        return kotlin.math.min(d, 360f - d)
    }

    private fun tame(c: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        hsv[1] = hsv[1].coerceIn(0.42f, 0.74f)
        hsv[2] = hsv[2].coerceIn(0.74f, 0.9f)
        return Color.HSVToColor(hsv)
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
 * Vault's glass, at three depths, all with the same fine film grain and no hard outlines: edges come
 * from light instead.
 * - [Depth.WELL]: sunk into the surface, for fields you type in (a soft shadow inside the top edge,
 *   light catching the lower lip).
 * - [Depth.PANEL]: raised panes and sheets (a faint edge, light along the top).
 * - [Depth.FLOAT]: things that float and are pressed: buttons, the undo pill (brighter light on top).
 * [radius] in pixels; [fill] tints it (a chosen or pressed state, or an accent button).
 */
class Glass(private val radius: Float, private val density: Float, fill: Int? = null, private val depth: Depth = Depth.PANEL) : Drawable() {
    enum class Depth { WELL, PANEL, FLOAT }

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fill ?: when (depth) {
            Depth.WELL -> Retro.withAlpha(Color.BLACK, 0.30f)
            Depth.PANEL -> Retro.withAlpha(Retro.SHEET, 0.94f)
            Depth.FLOAT -> Retro.withAlpha(Retro.CHIP, 0.96f)
        }
    }
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = noise(); alpha = if (depth == Depth.WELL) 10 else 16 }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density }
    private val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f * density }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private var builtTop = Int.MIN_VALUE
    private var builtH = -1
    private var fixedRim: Int? = null
    private val r = RectF()
    /** For sheets along the bottom: only the top corners are round. */
    var flatBottom = false
    var fill: Int
        get() = bg.color
        set(v) { bg.color = v; invalidateSelf() }
    /** A plain edge colour of its own (an accent, or 0 for none), instead of the light. */
    var rimColor: Int
        get() = fixedRim ?: rim.color
        set(v) { fixedRim = v; rim.shader = null; rim.color = v; invalidateSelf() }

    private fun build() {
        val top = bounds.top.toFloat()
        val h = bounds.height().toFloat().coerceAtLeast(1f)
        val clear = Color.TRANSPARENT
        when (depth) {
            Depth.WELL -> {
                if (fixedRim == null) rim.shader = android.graphics.LinearGradient(0f, top, 0f, top + h,
                    intArrayOf(Retro.withAlpha(Color.BLACK, 0.45f), Retro.withAlpha(Color.WHITE, 0.07f)), null, Shader.TileMode.CLAMP)
                shade.shader = android.graphics.LinearGradient(0f, top, 0f, top + minOf(12f * density, h),
                    intArrayOf(Retro.withAlpha(Color.BLACK, 0.30f), clear), null, Shader.TileMode.CLAMP)
            }
            else -> {
                val strong = depth == Depth.FLOAT
                if (fixedRim == null) rim.shader = android.graphics.LinearGradient(0f, top, 0f, top + h,
                    intArrayOf(Retro.withAlpha(Retro.INK, if (strong) 0.16f else 0.10f), Retro.withAlpha(Retro.INK, 0.04f)), null, Shader.TileMode.CLAMP)
                // Bloom's glint: a little light catching the top edge, fading down.
                glint.shader = android.graphics.LinearGradient(0f, top, 0f, top + minOf((if (strong) 34f else 60f) * density, h),
                    intArrayOf(Retro.withAlpha(Color.WHITE, if (strong) 0.20f else 0.12f), clear), null, Shader.TileMode.CLAMP)
            }
        }
        builtTop = bounds.top
        builtH = bounds.height()
    }

    override fun draw(c: Canvas) {
        r.set(bounds)
        r.inset(density / 2f, density / 2f)
        val rr = if (flatBottom) radius else minOf(radius, r.height() / 2f)
        if (flatBottom) r.bottom += rr
        if (builtTop != bounds.top || builtH != bounds.height()) build()
        c.drawRoundRect(r, rr, rr, bg)
        c.drawRoundRect(r, rr, rr, grain)
        if (depth == Depth.WELL) c.drawRoundRect(r, rr, rr, shade)
        c.drawRoundRect(r, rr, rr, rim)
        if (depth != Depth.WELL) c.drawRoundRect(r, rr, rr, glint)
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

/**
 * What you press, made of the search bar's glass: see-through, dark and grained like it, but domed
 * instead of sunk (light along the top edge, a soft sheen over the top half, no outline). With an
 * [accent] it's glass tinted that colour, brightest at the top, and what's on it is drawn in [on]
 * (the accent, lightened), so a main action reads first without a flat block of paint. [lit] (0 to 1)
 * brightens it, for a press or a hold. Pill-shaped, or a circle in a square.
 */
class Lens(private val density: Float, accent: Int? = null) : Drawable() {
    var accent: Int? = accent
        set(v) { field = v; builtH = -1; invalidateSelf() }
    var lit = 0f
        set(v) { if (v != field) { field = v; invalidateSelf() } }
    /** How strongly it's tinted (0 to 1): a hold pill rests quiet and deepens as you hold. */
    var tint = 1f
        set(v) { if (v != field) { field = v; invalidateSelf() } }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = Glass.noise(); alpha = 14 }
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private var builtTop = Int.MIN_VALUE
    private var builtH = -1

    private fun build() {
        val top = bounds.top.toFloat()
        val h = bounds.height().toFloat().coerceAtLeast(1f)
        val clear = Color.TRANSPARENT
        val a = accent
        // A touch lighter than what's behind, as the search bar is a touch darker.
        bg.color = Retro.withAlpha(Retro.INK, 0.07f)
        if (a != null) wash.shader = android.graphics.LinearGradient(0f, top, 0f, top + h,
            intArrayOf(Retro.withAlpha(a, 0.5f), Retro.withAlpha(a, 0.27f)), null, Shader.TileMode.CLAMP)
        sheen.shader = android.graphics.LinearGradient(0f, top, 0f, top + h * 0.6f,
            intArrayOf(Retro.withAlpha(Color.WHITE, if (a != null) 0.13f else 0.08f), clear), null, Shader.TileMode.CLAMP)
        val edge = if (a != null) Retro.blend(a, Color.WHITE, 0.35f) else Retro.INK
        rim.shader = android.graphics.LinearGradient(0f, top, 0f, top + h,
            intArrayOf(Retro.withAlpha(edge, if (a != null) 0.5f else 0.2f), Retro.withAlpha(edge, 0.03f)), null, Shader.TileMode.CLAMP)
        glow.color = if (a != null) a else Retro.INK
        builtTop = bounds.top
        builtH = bounds.height()
    }

    override fun draw(c: Canvas) {
        if (builtTop != bounds.top || builtH != bounds.height()) build()
        r.set(bounds)
        r.inset(density / 2f, density / 2f)
        val rr = r.height() / 2f
        c.drawRoundRect(r, rr, rr, bg)
        if (accent != null) {
            wash.alpha = (255 * tint.coerceIn(0f, 1f)).toInt()
            c.drawRoundRect(r, rr, rr, wash)
        }
        c.drawRoundRect(r, rr, rr, grain)
        if (lit > 0.004f) {
            glow.alpha = (255 * 0.12f * lit.coerceIn(0f, 1f)).toInt()
            c.drawRoundRect(r, rr, rr, glow)
        }
        c.drawRoundRect(r, rr, rr, sheen)
        c.drawRoundRect(r, rr, rr, rim)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        /** What's written or drawn on glass tinted [accent]: the accent, lightened to read on it. */
        fun on(accent: Int): Int = Retro.blend(accent, Color.WHITE, 0.3f)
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
