package com.theprobyte.vault

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.view.View

/**
 * An item's tile, the same everywhere (the list's rows, the detail page's header): a rounded square
 * with your own picture, an icon you made, a logo, the app's own icon, or else its first letter on
 * plain glass (see [AppIcons.forItem] for which). Letters stay neutral, so the only colour in the
 * list comes from real logos and the icons you make.
 */
/**
 * How icons are coloured (Settings › Icon colours): their own colours; in theme (each moved to the
 * nearest of Vault's colours, so they still differ but sit with the app); soft (the mark in that
 * colour on frosted glass); or mono (cream marks on frosted glass, pictures in warm grey).
 */
object IconStyle {
    const val ORIGINAL = 0
    const val THEME = 1
    const val SOFT = 2
    const val MONO = 3
    val NAMES = listOf("Original", "In theme", "Soft", "Mono")

    /** The chosen style. */
    var now = ORIGINAL
    /** The style for what's being drawn right now: [now] inside a tile, original anywhere else. */
    var active = ORIGINAL
        internal set

    private val CREAM = Badge.COLORS[8]
    private val COCOA = Badge.COLORS[9]
    private val HUED = Badge.COLORS.copyOfRange(0, 8)
    /** "In theme" means the app's colours: the wallpaper's when Vault takes them from it. */
    private val hued get() = if (Retro.fromWall) Retro.RING else HUED
    private val hsv = FloatArray(3)
    private val other = FloatArray(3)

    /** Vault's colour nearest to [c] by hue (cream or cocoa for greys, whites and blacks). */
    fun nearest(c: Int): Int {
        android.graphics.Color.colorToHSV(c, hsv)
        if (hsv[1] < 0.18f || hsv[2] < 0.16f) return if (hsv[2] > 0.6f) CREAM else COCOA
        var best = c
        var bestD = Float.MAX_VALUE
        for (p in hued) {
            android.graphics.Color.colorToHSV(p, other)
            var dh = kotlin.math.abs(hsv[0] - other[0])
            if (dh > 180f) dh = 360f - dh
            if (dh < bestD) { bestD = dh; best = p }
        }
        return best
    }

    val glassy: Boolean get() = active == SOFT || active == MONO

    /** What a flat logo or made icon is filled with. */
    fun fill(c: Int): Int = if (active == ORIGINAL) c else nearest(c)

    /** A mark's colour on frosted glass: light enough to read on it. */
    fun mark(c: Int): Int {
        if (active == MONO) return Retro.withAlpha(Retro.INK, 0.92f)
        var p = nearest(c)
        if (p == COCOA) p = CREAM
        android.graphics.Color.colorToHSV(p, other)
        other[2] = other[2].coerceAtLeast(0.8f)
        return android.graphics.Color.HSVToColor(other)
    }

    /** The glow behind an item's page, for an icon whose own colour is [c]. */
    fun tone(c: Int): Int = when (now) { ORIGINAL -> c; MONO -> Retro.INK; else -> nearest(c) }

    private fun matrix(sat: Float, r: Float, g: Float, b: Float) = android.graphics.ColorMatrixColorFilter(
        android.graphics.ColorMatrix().apply { setSaturation(sat); postConcat(android.graphics.ColorMatrix().apply { setScale(r, g, b, 1f) }) })
    private val filters = arrayOf(null, matrix(0.7f, 1f, 0.96f, 0.88f), matrix(0.4f, 0.9f, 0.85f, 0.77f), matrix(0f, 0.93f, 0.88f, 0.77f))

    /** Pictures and app icons: warmed and quieted to match. */
    fun filter(): android.graphics.ColorFilter? = filters[active]
}

object TileArt {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val letter = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val clip = Path()
    // Frosted glass, each layer drawn in a 0..1 square and stretched onto the tile: a pale veil
    // (brighter at the top), a soft light in the top corner, fine grain, and a bright rim where light
    // catches the edge.
    private const val WHITE = android.graphics.Color.WHITE
    private val veil = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.LinearGradient(0f, 0f, 0f, 1f, Retro.withAlpha(WHITE, 0.13f), Retro.withAlpha(WHITE, 0.035f),
            android.graphics.Shader.TileMode.CLAMP)
    }
    private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.RadialGradient(0.26f, 0.08f, 0.95f, Retro.withAlpha(WHITE, 0.16f), android.graphics.Color.TRANSPARENT,
            android.graphics.Shader.TileMode.CLAMP)
    }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        shader = android.graphics.LinearGradient(0f, 0f, 0f, 1f, Retro.withAlpha(WHITE, 0.30f), Retro.withAlpha(WHITE, 0.05f),
            android.graphics.Shader.TileMode.CLAMP)
    }
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = Glass.noise(); alpha = 20 }
    private val unit = android.graphics.Matrix()
    private val rimRect = RectF()

    /** [styled] false draws the icon as it is, whatever Settings › Icon colours says (the icon maker's previews). */
    fun draw(c: Canvas, r: RectF, item: Item, icon: android.graphics.drawable.Drawable?, density: Float, styled: Boolean = true) {
        IconStyle.active = if (styled) IconStyle.now else IconStyle.ORIGINAL
        try { drawTile(c, r, item, icon, density) } finally { IconStyle.active = IconStyle.ORIGINAL }
    }

    private fun drawTile(c: Canvas, r: RectF, item: Item, icon: android.graphics.drawable.Drawable?, density: Float) {
        val radius = r.width() * 0.295f
        fill.color = Retro.CHIP
        c.drawRoundRect(r, radius, radius, fill)
        val flat = icon is LogoDrawable || icon is BadgeDrawable
        if (icon == null || (flat && IconStyle.glassy)) frost(c, r, radius, density)
        if (icon != null) {
            if (!flat) icon.colorFilter = IconStyle.filter()
            c.save()
            clip.reset()
            clip.addRoundRect(r, radius, radius, Path.Direction.CW)
            c.clipPath(clip)
            // App icons carry their own margins, so they're drawn a little larger; logos and pictures fill the tile.
            val pad = if (icon is FlatArt) 0 else (r.width() * 0.09f).toInt()
            icon.setBounds(r.left.toInt() - pad, r.top.toInt() - pad, r.right.toInt() + pad, r.bottom.toInt() + pad)
            icon.draw(c)
            // App icons and pictures are shared with other places (the picture picker): leave them untinted.
            if (!flat && icon.colorFilter != null) icon.colorFilter = null
            c.restore()
            return
        }
        letter.typeface = Fonts.display
        letter.textSize = r.width() * 0.44f
        letter.color = Retro.withAlpha(Retro.INK, 0.92f)
        val ch = (item.name.firstOrNull { it.isLetterOrDigit() } ?: '•').uppercaseChar().toString()
        c.drawText(ch, r.centerX(), r.centerY() + letter.textSize * 0.35f, letter)
    }

    /** Frosted glass: the letter tiles' face, and what marks sit on in the soft and mono styles. */
    private fun frost(c: Canvas, r: RectF, radius: Float, density: Float) {
        unit.setScale(r.width(), r.height())
        unit.postTranslate(r.left, r.top)
        veil.shader.setLocalMatrix(unit)
        light.shader.setLocalMatrix(unit)
        edge.shader.setLocalMatrix(unit)
        c.drawRoundRect(r, radius, radius, veil)
        c.drawRoundRect(r, radius, radius, light)
        c.drawRoundRect(r, radius, radius, grain)
        edge.strokeWidth = density
        val inset = density / 2f
        rimRect.set(r)
        rimRect.inset(inset, inset)
        c.drawRoundRect(rimRect, radius - inset, radius - inset, edge)
    }
}

/** A tile on its own, as a view (the detail page's header, the editor's Picture row). Redraw it after a change. */
class TileView(ctx: Context, private val item: Item) : View(ctx) {
    private val r = RectF()
    override fun onDraw(c: Canvas) {
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        TileArt.draw(c, r, item, AppIcons.forItem(context, item, this), resources.displayMetrics.density)
    }
}

/**
 * An icon you made ([Badge]): its words fitted to the tile (one line, or two when it's long), in its
 * colour: filled (dark or light letters, whichever reads), soft (a wash of the colour) or outlined.
 */
class BadgeDrawable(private val badge: Badge) : android.graphics.drawable.Drawable(), FlatArt {
    override val tone: Int get() = badge.color
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val r = RectF()
    private val lines = Badge.lines(badge.text)

    override fun draw(c: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        r.set(b)
        // On frosted glass (the soft and mono icon styles) there's no fill of colour, only a wash.
        val glassy = IconStyle.glassy
        val mono = IconStyle.active == IconStyle.MONO
        val col = if (glassy) IconStyle.mark(badge.color) else IconStyle.fill(badge.color)
        when (badge.look) {
            Badge.FILL -> if (glassy) {
                if (!mono) { fill.color = Retro.withAlpha(col, 0.2f); c.drawRect(r, fill) }
                ink.color = col
            } else { fill.color = col; c.drawRect(r, fill); ink.color = if (light(col)) 0xFF15120F.toInt() else 0xFFFFFFFF.toInt() }
            Badge.SOFT -> {
                if (!glassy) { fill.color = Retro.CHIP; c.drawRect(r, fill) }
                if (!mono) { fill.color = Retro.withAlpha(col, 0.24f); c.drawRect(r, fill) }
                ink.color = col
            }
            else -> {
                if (!glassy) { fill.color = Retro.CHIP; c.drawRect(r, fill) }
                // Inside the tile's rounded edge (the tile clips to the same corners).
                rim.strokeWidth = (w * 0.034f).coerceAtLeast(1f)
                rim.color = Retro.withAlpha(col, 0.7f)
                val inset = rim.strokeWidth / 2f
                r.inset(inset, inset)
                val radius = w * 0.295f - inset
                c.drawRoundRect(r, radius, radius, rim)
                ink.color = col
            }
        }
        ink.typeface = when (badge.font) { Badge.SANS -> Fonts.bodyMedium; Badge.MONO -> Fonts.mono; else -> Fonts.display }
        // Biggest size that fits: a single letter fills about half the tile; longer words shrink to fit.
        val n = lines.size
        val one = lines.size == 1 && lines[0].length <= 1
        var size = w * (if (one) 0.5f else if (n == 1 && lines[0].length == 2) 0.42f else if (n == 1) 0.36f else 0.3f)
        ink.textSize = size
        val widest = lines.maxOf { ink.measureText(it) }
        val room = w * 0.8f
        if (widest > room) size *= room / widest
        ink.textSize = size
        val lineH = size * 1.02f
        val top = b.exactCenterY() - lineH * (n - 1) / 2f + size * 0.35f
        for ((i, l) in lines.withIndex()) c.drawText(l, b.exactCenterX(), top + i * lineH, ink)
    }

    private fun light(color: Int): Boolean {
        val rr = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val bl = (color and 0xFF) / 255f
        return 0.2126f * rr + 0.7152f * g + 0.0722f * bl > 0.55f
    }

    override fun setAlpha(alpha: Int) { fill.alpha = alpha; ink.alpha = alpha; rim.alpha = alpha }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { ink.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
}

/** The main colour of a picture or icon, for a glow: its average, lifted so it reads as light. */
object Tone {
    private val px = IntArray(12 * 12)

    fun of(dr: android.graphics.drawable.Drawable): Int {
        val bmp = android.graphics.Bitmap.createBitmap(12, 12, android.graphics.Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val old = android.graphics.Rect(dr.bounds)
        dr.setBounds(0, 0, 12, 12)
        dr.draw(c)
        dr.bounds = old
        bmp.getPixels(px, 0, 12, 0, 0, 12, 12)
        bmp.recycle()
        var r = 0f; var g = 0f; var b = 0f; var w = 0f
        for (p in px) {
            val a = (p ushr 24) / 255f
            if (a < 0.1f) continue
            // Colourful pixels count more than grey ones, so a logo's colour wins over its white mark.
            val pr = (p shr 16 and 0xFF) / 255f; val pg = (p shr 8 and 0xFF) / 255f; val pb = (p and 0xFF) / 255f
            val sat = maxOf(pr, pg, pb) - minOf(pr, pg, pb)
            val k = a * (0.15f + sat)
            r += pr * k; g += pg * k; b += pb * k; w += k
        }
        if (w <= 0f) return Retro.INK
        val hsv = FloatArray(3)
        android.graphics.Color.RGBToHSV((r / w * 255).toInt(), (g / w * 255).toInt(), (b / w * 255).toInt(), hsv)
        hsv[2] = maxOf(hsv[2], 0.75f)
        return android.graphics.Color.HSVToColor(hsv)
    }
}

/**
 * A soft light behind the item page's header, in the colour of its tile (a logo's brand colour, your
 * picture's, your icon's), like light through tinted glass. Centred on the tile; fades in.
 */
class Glow(private val density: Float) : android.graphics.drawable.Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var cx = Float.NaN
    private var cy = Float.NaN
    var color: Int = 0
        set(v) { field = v; cx = Float.NaN; invalidateSelf() }
    private var at = Float.NaN to Float.NaN
    /** How bright it is now (0 = off): the glass item page brings it up as it opens. */
    var level = 1f
        set(v) { if (field != v) { field = v; invalidateSelf() } }

    fun centre(x: Float, y: Float) {
        if (x == at.first && y == at.second) return
        at = x to y
        cx = Float.NaN
        invalidateSelf()
    }

    /** Brightens from nothing over [ms]. */
    fun fadeIn(ms: Long = 600L) {
        val a = android.animation.ValueAnimator.ofFloat(0f, 1f)
        a.duration = ms
        a.interpolator = android.view.animation.DecelerateInterpolator(1.5f)
        a.addUpdateListener { level = it.animatedValue as Float }
        a.start()
    }

    override fun draw(c: Canvas) {
        if (color == 0 || at.first.isNaN()) return
        if (cx.isNaN()) {
            cx = at.first; cy = at.second
            p.shader = android.graphics.RadialGradient(cx, cy, 270f * density,
                intArrayOf(Retro.withAlpha(color, 0.36f), Retro.withAlpha(color, 0.13f), android.graphics.Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f), android.graphics.Shader.TileMode.CLAMP)
        }
        p.alpha = (255 * level).toInt()
        c.drawRect(bounds, p)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
