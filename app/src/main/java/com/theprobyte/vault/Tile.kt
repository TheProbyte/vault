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
 * with your own picture, an icon you made, a logo, the app's own icon, or the first letter in the
 * item's accent (see [AppIcons.forItem] for which).
 */
object TileArt {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val letter = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val clip = Path()

    fun draw(c: Canvas, r: RectF, item: Item, icon: android.graphics.drawable.Drawable?, density: Float) {
        val radius = r.width() * 0.295f
        fill.color = Retro.CHIP
        c.drawRoundRect(r, radius, radius, fill)
        if (icon != null) {
            c.save()
            clip.reset()
            clip.addRoundRect(r, radius, radius, Path.Direction.CW)
            c.clipPath(clip)
            // App icons carry their own margins, so they're drawn a little larger; logos and pictures fill the tile.
            val pad = if (icon is FlatArt) 0 else (r.width() * 0.09f).toInt()
            icon.setBounds(r.left.toInt() - pad, r.top.toInt() - pad, r.right.toInt() + pad, r.bottom.toInt() + pad)
            icon.draw(c)
            c.restore()
            return
        }
        val accent = Retro.accentFor(item.site.ifEmpty { item.name })
        rim.strokeWidth = 1.5f * density
        rim.color = Retro.withAlpha(accent, 0.55f)
        c.drawRoundRect(r, radius, radius, rim)
        letter.typeface = Fonts.display
        letter.textSize = r.width() * 0.455f
        letter.color = accent
        val ch = (item.name.firstOrNull { it.isLetterOrDigit() } ?: '•').uppercaseChar().toString()
        c.drawText(ch, r.centerX(), r.centerY() + letter.textSize * 0.35f, letter)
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
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val r = RectF()
    private val lines = Badge.lines(badge.text)

    override fun draw(c: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        r.set(b)
        val col = badge.color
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
