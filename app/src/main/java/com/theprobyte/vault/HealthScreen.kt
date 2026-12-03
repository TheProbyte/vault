package com.theprobyte.vault

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

/**
 * Password health: the dial shows the score, and below it what needs fixing: passwords used for more
 * than one login, weak ones, and ones that haven't changed in two years; then website addresses that
 * can't be real sites. Tap one to change it (the editor opens with the generator ready, or on the
 * address). All worked out on the phone.
 */
@SuppressLint("ViewConstructor")
class HealthScreen(host: MainActivity) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)
    private var seen = -1
    private val dockNote = Ui.text(context, "Checked on this phone, nothing sent anywhere", 13f, Fonts.body, Retro.DIM)
    /** The websites found for logins with none, and which of them are ticked to add. */
    private var hints: List<SiteHints.Hint> = emptyList()
    private val picked = HashSet<String>()
    private val addSites = Ui.button(context, "", filled = true, glyph = Glyphs.G.GLOBE) { addPicked() }

    init {
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        bar.addView(dockNote, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (14 * d).toInt() })
        addSites.minHeight = (52 * d).toInt()
        bar.addView(addSites, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    override fun onShown() {
        if (seen == Session.version) return
        val first = seen == -1
        seen = Session.version
        build(first)
    }

    private fun build(animate: Boolean) {
        val col = page.content
        col.removeAllViews()
        val r = Health.check(Session.data?.items.orEmpty())
        val parts = ArrayList<View>()

        val head = Ui.vbox(context)
        head.gravity = Gravity.CENTER_HORIZONTAL
        head.setPadding(0, (24 * d).toInt(), 0, (18 * d).toInt())
        val f = r.score / 100f
        val dial = Dial(context).apply { accent = Retro.strengthColor(f); caption = "${r.score} of 100"; countTo = r.score; level(f) }
        // Everything in order: once the ring has filled, a light runs round it.
        if (r.score >= 100) dial.postDelayed({ dial.sweep() }, 900)
        head.addView(dial, LinearLayout.LayoutParams((168 * d).toInt(), (168 * d).toInt()))
        head.addView(Ui.text(context, when {
            r.total == 0 -> "No passwords to check yet"
            r.problems == 0 && r.addresses.isNotEmpty() -> "Passwords look good"
            r.problems == 0 -> "Everything looks good"
            r.problems == 1 -> "1 login could be safer"
            else -> "${r.problems} logins could be safer"
        }, 22f, Fonts.display).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, top = (14 * d).toInt()))
        col.addView(head, Ui.lp()); parts.add(head)

        fun section(title: String, why: String, items: List<Item>, onTap: (Item) -> Unit = { fix(it) }, sub: (Item) -> String) {
            if (items.isEmpty()) return
            col.addView(Ui.label(context, "$title · ${items.size}"), Ui.lp(top = (12 * d).toInt(), bottom = (2 * d).toInt()))
            col.addView(Ui.text(context, why, 13f, Fonts.body, Retro.DIM), Ui.lp(bottom = (8 * d).toInt()))
            val rows = items.map { item -> SettingsUi.link(context, item.name.ifEmpty { "Untitled" }, sub(item)) { onTap(item) } }
            val g = SettingsUi.group(context, rows)
            col.addView(g, Ui.lp()); parts.add(g)
        }
        for (group in r.reused) {
            section("Same password", "One leak would open all of these. Give each its own.", group) { it.username.ifEmpty { it.site } }
        }
        section("Weak", "Short or easy to guess.", r.weak) { "${Generator.strengthWord(Generator.estimateBits(it.login!!.password))} · ${it.site.ifEmpty { it.username }}" }
        section("Not changed in 2 years", "Worth a fresh one, especially for email and money.", r.old) {
            "Since " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(Health.changedAt(it)))
        }
        val why = r.addresses.toMap()
        section("Address isn't a website", "Autofill can't find a site for these. Fix the address, or remove it if there's none.",
            r.addresses.map { it.first }, onTap = { fixAddress(it) }) { why[it].orEmpty() }

        // Websites found on the phone for logins with none: ticked to add, untick any that look wrong.
        hints = SiteHints.find(context, Session.data?.items.orEmpty())
        picked.clear()
        hints.forEach { h -> picked.add(h.item.id) }
        if (hints.isNotEmpty()) {
            col.addView(Ui.label(context, "Websites found · ${hints.size}"), Ui.lp(top = (12 * d).toInt(), bottom = (2 * d).toInt()))
            col.addView(Ui.text(context, "Autofill offers a login only on its website, and these have none. Found on this phone; untick any that look wrong.",
                13f, Fonts.body, Retro.DIM), Ui.lp(bottom = (8 * d).toInt()))
            val rows = hints.map { h ->
                Ui.row(context, h.item.name.ifEmpty { "Untitled" }, "${h.site} · ${h.why.replaceFirstChar { c -> c.lowercase() }}",
                    Toggle(context, true) { on -> if (on) picked.add(h.item.id) else picked.remove(h.item.id); paintDock() })
            }
            val g = SettingsUi.group(context, rows)
            col.addView(g, Ui.lp()); parts.add(g)
        }
        paintDock()
        if (animate) Motion.enter(parts, step = 40L)
    }

    /** The dock says what's checked here, or offers to add the ticked websites. */
    private fun paintDock() {
        val n = picked.size
        addSites.visibility = if (hints.isEmpty()) View.GONE else View.VISIBLE
        dockNote.visibility = if (hints.isEmpty()) View.VISIBLE else View.GONE
        addSites.text = if (n == 1) "Add 1 website" else "Add $n websites"
        addSites.isEnabled = n > 0
        addSites.alpha = if (n > 0) 1f else 0.5f
    }

    private fun addPicked() {
        SiteHints.add(host, hints.filter { it.item.id in picked })
    }

    private fun fixAddress(it: Item) {
        val e = EditorScreen(host, it.id, it.kind)
        host.push(e)
        e.postDelayed({ e.focusBadAddress() }, 350)
    }

    private fun fix(it: Item) {
        val e = EditorScreen(host, it.id, it.kind)
        host.push(e)
        e.postDelayed({ e.showGenerator() }, 350)
    }
}

/** Opening Bitwarden's password-protected export: its password, then the usual summary. */
@SuppressLint("ViewConstructor")
class ImportPasswordScreen(host: MainActivity, private val text: String) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)
    private val pw = Ui.input(context, "The export's password", secret = true, mono = true)
    private val error = Ui.text(context, "", 14f, Fonts.body, Retro.BRICK)
    private val dial = Dial(context)
    private var busy = false

    init {
        val col = page.content
        val head = Ui.vbox(context)
        head.setPadding((4 * d).toInt(), (28 * d).toInt(), 0, (14 * d).toInt())
        head.addView(Ui.title(context, "Protected export", 30f))
        head.addView(Ui.text(context, "This Bitwarden export is locked with a password (the one you set when exporting). It's opened here, on the phone.",
            14f, Fonts.body, Retro.DIM), Ui.lp(top = (4 * d).toInt()))
        col.addView(head, Ui.lp())
        dial.keyhole = true
        col.addView(dial, LinearLayout.LayoutParams((110 * d).toInt(), (110 * d).toInt()).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = (14 * d).toInt() })
        col.addView(error, Ui.lp(bottom = (6 * d).toInt()))
        val bar = Ui.vbox(context)
        bar.addView(Ui.pill(context, null, pw).apply { minimumHeight = (56 * d).toInt() }, Ui.lp(bottom = (10 * d).toInt()))
        val row = Ui.hbox(context)
        row.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        row.addView(Ui.button(context, "Open it", filled = true) { open() }.apply { minHeight = (52 * d).toInt() },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        bar.addView(row, Ui.lp())
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
        pw.setOnEditorActionListener { _, _, _ -> open(); true }
    }

    override fun onShown() = host.showKeyboard(pw)

    private fun open() {
        if (busy) return
        val p = CharArray(pw.text.length) { pw.text[it] }
        if (p.isEmpty()) return
        busy = true; dial.mode = Dial.Mode.BUSY; error.text = ""
        host.hideKeyboard()
        Thread {
            var result: Importer.Result? = null
            var msg: String? = null
            try {
                val plain = BitwardenEncrypted.decrypt(text, p)
                result = Importer.read(plain, Session.data?.items.orEmpty())
            } catch (e: BitwardenEncrypted.WrongPassword) {
                msg = "That's not its password"
            } catch (e: Importer.Unreadable) {
                msg = e.message
            } catch (e: Exception) {
                msg = "Couldn't open it: ${e.javaClass.simpleName}"
            } finally {
                Crypto.wipe(p)
            }
            post {
                busy = false
                val r = result
                if (r != null) dial.open { host.pop(); host.push(ImportScreen(host, r)) }
                else { dial.mode = Dial.Mode.IDLE; error.text = msg; Ui.shake(dial); host.showKeyboard(pw) }
            }
        }.start()
    }
}
