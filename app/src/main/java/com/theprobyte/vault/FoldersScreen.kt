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
        val rows = fs.map { (f, n) -> SettingsUi.link(context, f, if (n == 1) "1 item" else "$n items") { edit(f) } }
        col.addView(SettingsUi.group(context, rows), Ui.lp())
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
