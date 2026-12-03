package com.theprobyte.vault

import android.annotation.SuppressLint
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Your folders and how much is in each. Tap one to rename it; removing a folder only takes the folder
 * away (its items stay, just without one), and can be undone.
 */
@SuppressLint("ViewConstructor")
class FoldersScreen(host: MainActivity) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)

    init {
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        bar.addView(Ui.text(context, "Move items into folders by holding them in the list", 13f, Fonts.body, Retro.DIM),
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (14 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    override fun onShown() = build()

    private fun folders(): List<Pair<String, Int>> {
        val data = Session.data ?: return emptyList()
        val live = data.live()
        return (live.map { it.folder } + data.folders).filter { it.isNotEmpty() }.distinct().sortedBy { it.lowercase() }
            .map { f -> f to live.count { it.folder == f } }
    }

    private fun build() {
        val col = page.content
        col.removeAllViews()
        val head = Ui.vbox(context)
        head.setPadding((4 * d).toInt(), (28 * d).toInt(), 0, (18 * d).toInt())
        head.addView(Ui.title(context, "Folders", 30f))
        col.addView(head, Ui.lp())
        val fs = folders()
        if (fs.isEmpty()) {
            col.addView(Ui.text(context, "No folders yet. Pick one when adding or editing an item, or hold items in the list and Move them.", 15f, Fonts.body, Retro.DIM), Ui.lp(bottom = (12 * d).toInt()))
            return
        }
        val live = Session.data?.live().orEmpty()
        val stacks = ArrayList<FolderStack>()
        val rows = fs.map { (f, n) ->
            SettingsUi.link(context, f, if (n == 1) "1 item" else "$n items") { edit(f) }.also { r ->
                // Its first 3 tiles, fanned like a little stack of cards.
                val inside = live.filter { it.folder == f }.sortedBy { it.name.lowercase() }.take(3)
                val stack = FolderStack(context, inside)
                stacks.add(stack)
                r.addView(stack, 0, LinearLayout.LayoutParams((72 * d).toInt(), (52 * d).toInt()).apply { rightMargin = (10 * d).toInt() })
            }
        }
        col.addView(SettingsUi.group(context, rows), Ui.lp())
        // They fan out one after another as the page comes in.
        for ((i, s) in stacks.withIndex()) s.fan(i * 40L)
    }

    private fun edit(folder: String) {
        val data = Session.data ?: return
        val sheet = Sheet(context)
        sheet.body.addView(Ui.title(context, folder, 24f), Ui.lp(bottom = (10 * d).toInt()))
        val name = Ui.input(context, "Folder name")
        name.setText(folder)
        sheet.body.addView(Ui.pill(context, "Name", name), Ui.lp(bottom = (12 * d).toInt()))
        val row = Ui.hbox(context)
        row.addView(HoldPill(context, "Hold to remove", Retro.BRICK, 600L, { host.note(it) }) {
            val had = data.live().filter { it.folder == folder }
            for (i in had) i.folder = ""
            data.folders.remove(folder)
            Session.save(context)
            sheet.close()
            build()
            host.undo.show("Removed $folder") {
                for (i in had) i.folder = folder
                if (folder !in data.folders) data.folders.add(folder)
                Session.save(context)
            }
        }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = (10 * d).toInt() })
        row.addView(Ui.button(context, "Rename", filled = true) {
            val to = name.text.toString().trim()
            if (to.isEmpty() || to == folder) { sheet.close(); return@button }
            for (i in data.items) if (i.folder == folder) i.folder = to
            data.folders.remove(folder)
            if (to !in data.folders) data.folders.add(to)
            Session.save(context)
            host.hideKeyboard()
            sheet.close()
            build()
            host.note("Renamed to $to")
        }.apply { minHeight = (52 * d).toInt() }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        sheet.body.addView(row, Ui.lp())
        addView(sheet, FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
        sheet.open()
    }
}

/**
 * A folder's first tiles (up to 3), fanned like cards: the first in front and upright, the next two
 * leaning out behind it. An empty folder shows one faint, empty card.
 */
@SuppressLint("ViewConstructor")
class FolderStack(ctx: android.content.Context, private val items: List<Item>) : android.view.View(ctx) {
    private val d = resources.displayMetrics.density
    private val r = android.graphics.RectF()
    private val gap = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val empty = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val open = Motion.pop(0f)
    private var run: Motion.Runner? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        if (!Motion.on) open.snap(1f)
    }

    /** Spreads the cards out from one pile, after [delayMs]. */
    fun fan(delayMs: Long) {
        if (!Motion.on) { open.snap(1f); invalidate(); return }
        run?.cancel()
        open.to(1f, delayMs, System.nanoTime() / 1_000_000)
        run = Motion.run(this, open, { invalidate() })
    }

    override fun onDetachedFromWindow() { run?.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(c: android.graphics.Canvas) {
        val s = 36 * d
        val cx = width / 2f
        val cy = height / 2f
        val k = open.value
        val radius = IconShape.radius(s)
        if (items.isEmpty()) {
            r.set(cx - s / 2f, cy - s / 2f, cx + s / 2f, cy + s / 2f)
            empty.color = Retro.withAlpha(Retro.INK, 0.07f)
            c.drawRoundRect(r, radius, radius, empty)
            return
        }
        gap.color = Retro.SHEET
        // Back to front: the third leans right, the second left, the first sits upright on top.
        for (i in items.indices.reversed()) {
            val lean = when (i) { 1 -> -1f; 2 -> 1f; else -> 0f }
            c.save()
            c.translate(cx + lean * 15 * d * k, cy + (if (i == 0) 0f else 3 * d) * k)
            c.rotate(lean * 16f * k)
            val sc = 1f - (if (i == 0) 0f else 0.1f)
            r.set(-s / 2f * sc, -s / 2f * sc, s / 2f * sc, s / 2f * sc)
            // A thin edge of the panel's colour round each card, so the ones behind read as behind.
            val e = 1.6f * d
            c.drawRoundRect(r.left - e, r.top - e, r.right + e, r.bottom + e, radius * sc + e, radius * sc + e, gap)
            TileArt.draw(c, r, items[i], AppIcons.forItem(context, items[i], this), d)
            c.restore()
        }
    }
}
