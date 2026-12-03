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
 * with your own picture, an icon you made, a logo, the app's own icon, or else its initials on glass
 * (see [AppIcons.forItem] for which). Initials are drawn like a logo's mark, in a colour of Vault's
 * that's the item's own (the same every time), so two items starting with C still look different.
 */
/**
 * How icons look (Settings › Look › Icons), as in Bloom:
 * - Original: as they come (brand colours, the apps' real icons).
 * - In theme: the same, each colour moved to the nearest of Vault's.
 * - Glass: every tile frosted glass with one mark on it, all the same size, in its own colour: a
 *   logo's shape, an app's themed icon (or a mark made from its icon), your icon's words, the initials.
 * - Mono: the same marks, all in cream.
 * - Duotone: every tile in two tones of its colour, real icons and pictures included (Bloom's retro duotone).
 * - Letters: just the initials, on glass, all in cream.
 */
object IconStyle {
    const val ORIGINAL = 0
    const val THEME = 1
    const val GLASS = 2
    const val MONO = 3
    const val DUOTONE = 4
    const val LETTERS = 5
    val NAMES = listOf("Original", "In theme", "Glass", "Mono", "Duotone", "Letters")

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

    /**
     * The colour an item with only initials gets: one of Vault's (the wallpaper's when it's in use),
     * picked by its name, so it's the same every time. Never brick: that means danger.
     */
    fun letterColor(name: String): Int {
        val pool = hued
        val i = Math.floorMod(LogoMatch.norm(name).hashCode(), pool.size - 1)
        return pool[if (i >= 3) i + 1 else i]
    }

    /** Marks on frosted glass (Glass and Mono). */
    val glassy: Boolean get() = active == GLASS || active == MONO
    /** Every app icon drawn as its mark, so these styles need marks made. */
    val wantsMarks: Boolean get() = now == GLASS || now == MONO || now == DUOTONE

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

    /** Duotone's light tone for something whose colour is [c]: the nearest of Vault's, pale. */
    fun duoLight(c: Int): Int {
        var p = nearest(c)
        if (p == COCOA) p = CREAM
        android.graphics.Color.colorToHSV(p, other)
        other[1] = other[1].coerceAtMost(0.5f)
        other[2] = other[2].coerceAtLeast(0.88f)
        return android.graphics.Color.HSVToColor(other)
    }

    /** Duotone's dark tone: the ground, a deep shade of the light one. */
    fun duoDark(light: Int): Int = Retro.blend(Retro.BG, light, 0.2f)

    /** The glow behind an item's page, for an icon whose own colour is [c]. */
    fun tone(c: Int): Int = when (now) { ORIGINAL -> c; MONO, LETTERS -> Retro.INK; DUOTONE -> duoLight(c); else -> nearest(c) }

    private fun matrix(sat: Float, r: Float, g: Float, b: Float) = android.graphics.ColorMatrixColorFilter(
        android.graphics.ColorMatrix().apply { setSaturation(sat); postConcat(android.graphics.ColorMatrix().apply { setScale(r, g, b, 1f) }) })
    private val themeFilter = matrix(0.7f, 1f, 0.96f, 0.88f)
    private val glassFilter = matrix(0.4f, 0.9f, 0.85f, 0.77f)
    private val monoFilter = matrix(0f, 0.93f, 0.88f, 0.77f)

    /** Pictures and app icons: warmed and quieted to match. */
    fun filter(): android.graphics.ColorFilter? = when (active) {
        THEME -> themeFilter
        GLASS -> glassFilter
        MONO -> monoFilter
        else -> null
    }

    private val duos = HashMap<Long, android.graphics.ColorFilter>()

    /** Bloom's duotone: dark parts of a picture become [lo], light parts [hi]. */
    fun duotone(lo: Int, hi: Int): android.graphics.ColorFilter {
        val key = (lo.toLong() shl 32) or (hi.toLong() and 0xFFFFFFFFL)
        duos[key]?.let { return it }
        if (duos.size > 64) duos.clear()
        fun ch(v: Int, shift: Int) = ((v shr shift) and 255).toFloat()
        val rows = FloatArray(20)
        for ((row, shift) in listOf(0 to 16, 1 to 8, 2 to 0)) {
            val k = (ch(hi, shift) - ch(lo, shift)) / 255f
            rows[row * 5 + 0] = 0.299f * k
            rows[row * 5 + 1] = 0.587f * k
            rows[row * 5 + 2] = 0.114f * k
            rows[row * 5 + 4] = ch(lo, shift)
        }
        rows[18] = 1f
        return android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(rows)).also { duos[key] = it }
    }
}

/** The tiles' shape (Settings › Look › Icon shape): rounded squares, circles, or squarer squares. */
object IconShape {
    const val ROUNDED = 0
    const val ROUND = 1
    const val SQUARE = 2
    val NAMES = listOf("Rounded", "Round", "Square")
    var now = ROUNDED

    /** The corner radius for a tile [w] wide. */
    fun radius(w: Float): Float = w * when (now) { ROUND -> 0.5f; SQUARE -> 0.16f; else -> 0.295f }
}

/** Fitting a mark into a tile so every mark looks the same size, as in Bloom: by its area, never too wide. */
object MarkFit {
    /** The scale that draws a [w]×[h] shape in a tile [tile] wide. */
    fun scale(w: Float, h: Float, tile: Float): Float {
        if (w <= 0f || h <= 0f) return 1f
        val byArea = tile * 0.5f / kotlin.math.sqrt(w * h)
        val byWidth = tile * 0.68f / maxOf(w, h)
        return minOf(byArea, byWidth)
    }
}

object TileArt {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val letter = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val maskDst = RectF()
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
    /** Whether each picture is mostly light (a duotone flips for those), worked out once. */
    private val lightPics = java.util.WeakHashMap<android.graphics.drawable.Drawable, Boolean>()

    /** [styled] false draws the icon as it is, whatever Settings › Icons says (the icon maker's previews). */
    fun draw(c: Canvas, r: RectF, item: Item, icon: android.graphics.drawable.Drawable?, density: Float, styled: Boolean = true) {
        draw(c, r, item, icon, density, if (styled) IconStyle.now else IconStyle.ORIGINAL)
    }

    /** As [IconStyle] [style] would draw it (the Look page's preview of each style). */
    fun draw(c: Canvas, r: RectF, item: Item, icon: android.graphics.drawable.Drawable?, density: Float, style: Int) {
        IconStyle.active = style
        try { drawTile(c, r, item, icon, density) } finally { IconStyle.active = IconStyle.ORIGINAL }
    }

    private fun drawTile(c: Canvas, r: RectF, item: Item, icon: android.graphics.drawable.Drawable?, density: Float) {
        val radius = IconShape.radius(r.width())
        val style = IconStyle.active
        val app = icon as? AppIcon
        val mark = app?.let { AppMarks.ready(it.pkg) }
        when {
            // Nothing else to show (or the Letters style): its initials, like a logo's mark.
            icon == null || style == IconStyle.LETTERS -> initials(c, r, radius, item, density)
            // Glass and mono: one mark on frosted glass. An app without a mark (yet) shows its letter.
            IconStyle.glassy && icon !is PictureDrawable -> {
                glass(c, r, radius, density)
                when {
                    app == null -> art(c, r, radius, icon, pad = false)
                    mark?.shape != null -> shape(c, r, mark.shape, IconStyle.mark(mark.tone))
                    else -> letter(c, r, item, Retro.withAlpha(Retro.INK, 0.92f))
                }
            }
            // Duotone: two tones of its colour. Logos and made icons draw their own; apps and pictures are remapped.
            style == IconStyle.DUOTONE && (app != null || icon is PictureDrawable) -> {
                val tone = mark?.tone ?: (icon as? FlatArt)?.tone ?: Retro.INK
                val hi = IconStyle.duoLight(tone)
                val lo = IconStyle.duoDark(hi)
                fill.color = lo
                c.drawRoundRect(r, radius, radius, fill)
                val flip = mark?.light ?: lightPics.getOrPut(icon) { AppMarks.isLight(icon) }
                val filter = if (flip) IconStyle.duotone(hi, lo) else IconStyle.duotone(lo, hi)
                art(c, r, radius, icon, pad = app != null, filter = filter)
            }
            else -> {
                fill.color = Retro.CHIP
                c.drawRoundRect(r, radius, radius, fill)
                val flat = icon is FlatArt && icon !is AppIcon
                art(c, r, radius, icon, pad = !flat, filter = if (flat) null else IconStyle.filter())
            }
        }
    }

    /** [icon] filling the tile, clipped to its shape. App icons carry their own margins, so they're drawn a little larger. */
    private fun art(c: Canvas, r: RectF, radius: Float, icon: android.graphics.drawable.Drawable, pad: Boolean,
                    filter: android.graphics.ColorFilter? = null) {
        if (filter != null) icon.colorFilter = filter
        c.save()
        clip.reset()
        clip.addRoundRect(r, radius, radius, Path.Direction.CW)
        c.clipPath(clip)
        val p = if (pad) (r.width() * 0.09f).toInt() else 0
        icon.setBounds(r.left.toInt() - p, r.top.toInt() - p, r.right.toInt() + p, r.bottom.toInt() + p)
        icon.draw(c)
        c.restore()
        // App icons and pictures are shared with other places (the picture picker): leave them untinted.
        if (filter != null) icon.colorFilter = null
    }

    /** An app's mark, the same size as a logo's. */
    private fun shape(c: Canvas, r: RectF, mask: android.graphics.Bitmap, color: Int) {
        val s = MarkFit.scale(mask.width.toFloat(), mask.height.toFloat(), r.width())
        val w = mask.width * s
        val h = mask.height * s
        maskDst.set(r.centerX() - w / 2f, r.centerY() - h / 2f, r.centerX() + w / 2f, r.centerY() + h / 2f)
        maskPaint.color = color
        c.drawBitmap(mask, null, maskDst, maskPaint)
    }

    /** Initials on glass, in the item's own colour (cream for Mono and Letters); two tones of it for Duotone. */
    private fun initials(c: Canvas, r: RectF, radius: Float, item: Item, density: Float) {
        val style = IconStyle.active
        if (style == IconStyle.DUOTONE) {
            val hi = IconStyle.duoLight(IconStyle.letterColor(item.name))
            fill.color = IconStyle.duoDark(hi)
            c.drawRoundRect(r, radius, radius, fill)
            letter(c, r, item, hi)
            return
        }
        glass(c, r, radius, density)
        letter(c, r, item, if (style == IconStyle.LETTERS) Retro.withAlpha(Retro.INK, 0.92f) else IconStyle.mark(IconStyle.letterColor(item.name)))
    }

    private fun letter(c: Canvas, r: RectF, item: Item, color: Int) {
        val text = Initials.of(item.name)
        letter.typeface = Fonts.display
        letter.letterSpacing = if (text.length > 1) -0.03f else 0f
        letter.textSize = r.width() * (if (text.length > 1) 0.38f else 0.44f)
        // Two wide letters (MW) shrink to sit inside the same space a logo would.
        val wide = letter.measureText(text)
        if (wide > r.width() * 0.66f) letter.textSize *= r.width() * 0.66f / wide
        letter.color = color
        c.drawText(text, r.centerX(), r.centerY() + letter.textSize * 0.35f, letter)
    }

    /** Frosted glass: the letter tiles' face, and what marks sit on in the glass and mono styles. */
    private fun glass(c: Canvas, r: RectF, radius: Float, density: Float) {
        fill.color = Retro.CHIP
        c.drawRoundRect(r, radius, radius, fill)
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

/**
 * A tile's letters when there's nothing else to show: the first letters of its first two words
 * ("Credit Karma" → CK, "com.xogrp.planner" → XP), or of its one word ("Cronometer" → C).
 */
object Initials {
    private val skip = setOf("com", "org", "net", "www", "app", "apps", "android", "io", "co", "the", "of", "and", "for", "my", "a", "an")

    fun of(name: String): String {
        val parts = name.replace("'", "").replace("\u2019", "").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        val words = parts.filter { it.lowercase() !in skip }.ifEmpty { parts }
        if (words.isEmpty()) return "•"
        val first = words[0].first().uppercaseChar()
        return if (words.size == 1) first.toString() else "$first${words[1].first().uppercaseChar()}"
    }
}

/**
 * An app's real icon in a tile, knowing which app it is (so the glass styles can draw its mark
 * instead). Draws exactly as the icon does anywhere else.
 */
class AppIcon(val pkg: String, val full: android.graphics.drawable.Drawable) : android.graphics.drawable.Drawable() {
    override fun draw(c: Canvas) {
        full.bounds = bounds
        full.draw(c)
    }
    override fun setAlpha(alpha: Int) { full.alpha = alpha }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { full.colorFilter = cf }
    override fun getColorFilter(): android.graphics.ColorFilter? = full.colorFilter
    override fun getIntrinsicWidth() = full.intrinsicWidth
    override fun getIntrinsicHeight() = full.intrinsicHeight
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/**
 * A few of your own tiles in the chosen icon style and shape (Settings › Look): one of each kind there
 * is (an app's icon, a logo, an icon you made, a picture, a letter), then any others.
 */
class IconPreview(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val r = RectF()
    private val picks: List<Item> by lazy {
        val items = Session.data?.live().orEmpty().filter { it.kind == Kind.LOGIN || it.kind == Kind.CARD }
        val kinds = items.groupBy { item ->
            when (val icon = AppIcons.forItem(context, item, this)) {
                null -> 0
                is AppIcon -> 1
                is LogoDrawable -> 2
                is BadgeDrawable -> 3
                else -> if (icon is PictureDrawable) 4 else 5
            }
        }
        val first = listOf(1, 2, 3, 4, 0).mapNotNull { kinds[it]?.firstOrNull() }
        (first + listOf(1, 2, 3, 0).flatMap { kinds[it].orEmpty().drop(1) }).distinct().take(6)
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (62 * d).toInt())

    override fun onDraw(c: Canvas) {
        val size = 46 * d
        val gap = ((width - size * 6) / 5f).coerceIn(6 * d, 14 * d)
        var x = 0f
        for (item in picks) {
            r.set(x, 8 * d, x + size, 8 * d + size)
            TileArt.draw(c, r, item, AppIcons.forItem(context, item, this), d)
            x += size + gap
        }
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
        val glassy = IconStyle.glassy
        val col = if (glassy) IconStyle.mark(badge.color) else IconStyle.fill(badge.color)
        when {
            // On frosted glass (the glass and mono styles): just the words, like every other mark there.
            glassy -> ink.color = col
            // Duotone: the words in the light tone on the dark one, whatever look it was made with.
            IconStyle.active == IconStyle.DUOTONE -> {
                val hi = IconStyle.duoLight(badge.color)
                fill.color = IconStyle.duoDark(hi)
                c.drawRect(r, fill)
                ink.color = hi
            }
            else -> drawLook(c, r, w, col)
        }
        drawWords(c, b, w)
    }

    /** The look it was made with: filled (dark or light letters, whichever reads), soft (a wash of its colour) or outlined. */
    private fun drawLook(c: Canvas, r: RectF, w: Float, col: Int) {
        when (badge.look) {
            Badge.FILL -> { fill.color = col; c.drawRect(r, fill); ink.color = if (light(col)) 0xFF15120F.toInt() else 0xFFFFFFFF.toInt() }
            Badge.SOFT -> {
                fill.color = Retro.CHIP; c.drawRect(r, fill)
                fill.color = Retro.withAlpha(col, 0.24f); c.drawRect(r, fill)
                ink.color = col
            }
            else -> {
                fill.color = Retro.CHIP; c.drawRect(r, fill)
                // Inside the tile's rounded edge (the tile clips to the same corners).
                rim.strokeWidth = (w * 0.034f).coerceAtLeast(1f)
                rim.color = Retro.withAlpha(col, 0.7f)
                val inset = rim.strokeWidth / 2f
                r.inset(inset, inset)
                val radius = IconShape.radius(w) - inset
                c.drawRoundRect(r, radius, radius, rim)
                ink.color = col
            }
        }
    }

    private fun drawWords(c: Canvas, b: android.graphics.Rect, w: Float) {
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
    /** Safe from any thread (app marks are made in the background). */
    fun of(dr: android.graphics.drawable.Drawable): Int {
        val px = IntArray(12 * 12)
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
    /** How far the light has moved down with the page's words (they move; the page and its edges stay put). */
    var drift = 0f
        set(v) { if (field != v) { field = v; invalidateSelf() } }
    private val moved = android.graphics.Matrix()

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
        moved.setTranslate(0f, drift)
        p.shader?.setLocalMatrix(moved)
        p.alpha = (255 * level).toInt()
        c.drawRect(bounds, p)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
