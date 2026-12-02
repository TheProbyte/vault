package com.theprobyte.vault

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.view.View

/**
 * An item's tile, the same everywhere (the list's rows, the detail page's header): a dark rounded
 * square with the app's own icon (for app logins) or the first letter in the item's accent.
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
            val pad = (r.width() * 0.09f).toInt()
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

/** A tile on its own, as a view (the detail page's header). */
class TileView(ctx: Context, private val item: Item) : View(ctx) {
    private val icon = AppIcons.forItem(ctx, item)
    private val r = RectF()
    override fun onDraw(c: Canvas) {
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        TileArt.draw(c, r, item, icon, resources.displayMetrics.density)
    }
}
