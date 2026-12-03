package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.autofill.AutofillManager
import android.widget.LinearLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The pages of Settings. */
enum class SettingsPage(val title: String) {
    AUTOFILL("Autofill"),
    SECURITY("Locking and security"),
    FEEL("Copying and feel"),
    BACKUP("Backup and import"),
    HELP("Help"),
}

/** Every setting, and the words it can be found by. */
object SettingsIndex {
    class Entry(val page: SettingsPage, val key: String, val title: String, val words: String)

    val all = listOf(
        Entry(SettingsPage.AUTOFILL, "system", "System autofill", "autofill service fill apps passwords on off"),
        Entry(SettingsPage.AUTOFILL, "chrome", "Chrome", "browser chrome autofill another service"),
        Entry(SettingsPage.AUTOFILL, "hide", "Hide sites until unlocked", "privacy locked sites index dropdown"),
        Entry(SettingsPage.SECURITY, "lock", "Lock after leaving Vault", "lock timeout minutes screen off auto"),
        Entry(SettingsPage.SECURITY, "idle", "Lock if left untouched", "idle untouched lock minutes open"),
        Entry(SettingsPage.SECURITY, "finger", "Fingerprint unlock", "biometric fingerprint face unlock"),
        Entry(SettingsPage.SECURITY, "master", "Change master password", "master password change key"),
        Entry(SettingsPage.SECURITY, "now", "Lock now", "lock now"),
        Entry(SettingsPage.FEEL, "clip", "Clear the clipboard after", "clipboard copy clear seconds"),
        Entry(SettingsPage.FEEL, "buzz", "Vibration", "haptics vibration buzz ripple"),
        Entry(SettingsPage.FEEL, "black", "Pure black", "black dark amoled oled background theme"),
        Entry(SettingsPage.FEEL, "frost", "Frosted dock", "frosted glass blur dock bottom bar"),
        Entry(SettingsPage.FEEL, "icons", "Icon colours", "icon icons colour color theme palette soft mono logo tint"),
        Entry(SettingsPage.FEEL, "search", "Open in search", "search keyboard start open"),
        Entry(SettingsPage.BACKUP, "auto", "Automatic backups", "backup automatic folder daily copies"),
        Entry(SettingsPage.BACKUP, "save", "Save a copy", "backup save export drive file"),
        Entry(SettingsPage.BACKUP, "import", "Import from Bitwarden or Google", "import bitwarden google csv json"),
        Entry(SettingsPage.HELP, "update", "Updates", "update check new version release download install latest"),
        Entry(SettingsPage.HELP, "demo", "Demo vault", "demo try screenshot fake sample"),
        Entry(SettingsPage.HELP, "shots", "Allow screenshots until Vault locks", "screenshot bug report"),
        Entry(SettingsPage.HELP, "crash", "Crash log", "crash log error bug claude"),
    )

    fun search(q: String): List<Entry> {
        val words = q.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        return all.filter { e ->
            val hay = (e.title + " " + e.words + " " + e.page.title).lowercase()
            words.all { hay.contains(it) }
        }
    }
}

/** Shared bits for Settings pages: rounded groups of rows with hairline dividers, Bloom-style. */
object SettingsUi {
    fun group(ctx: Context, rows: List<View>): LinearLayout {
        val d = ctx.resources.displayMetrics.density
        val g = Ui.vbox(ctx)
        g.background = Glass(22 * d, d)
        g.setPadding((18 * d).toInt(), (2 * d).toInt(), (14 * d).toInt(), (2 * d).toInt())
        for ((i, r) in rows.withIndex()) {
            if (i > 0) g.addView(View(ctx).apply { setBackgroundColor(Retro.withAlpha(Retro.INK, 0.08f)) }, Ui.lp(h = d.toInt().coerceAtLeast(1)))
            if (r is LinearLayout && r.minimumHeight == 0) r.minimumHeight = (58 * d).toInt()
            g.addView(r, Ui.lp())
        }
        return g
    }

    /** A row that opens something: a "›" on the right. */
    fun link(ctx: Context, title: String, sub: String?, onClick: (View) -> Unit): LinearLayout =
        Ui.row(ctx, title, sub, Ui.text(ctx, "›", 22f, Fonts.body, Retro.DIM), onClick)

    /** Brings a setting to your eye after a search: it pulses mustard, then fades. */
    fun pulse(v: View) {
        val d = v.resources.displayMetrics.density
        val bg = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 14 * d; setColor(Retro.withAlpha(Retro.MUSTARD, 0.28f)) }
        v.background = bg
        val a = android.animation.ValueAnimator.ofInt(255, 0)
        a.duration = 1500
        a.addUpdateListener { bg.alpha = it.animatedValue as Int }
        a.start()
        Buzz.buzz(v, Buzz.Kind.SOFT)
    }
}

/** The Settings hub: a group of pages, and search in the dock. */
@SuppressLint("ViewConstructor")
class SettingsScreen(host: MainActivity) : Screen(host) {

    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)
    private val list = Ui.vbox(context)
    private val search = Ui.input(context, "Search settings")
    private var built = false

    init {
        val head = Ui.vbox(context)
        head.setPadding((4 * d).toInt(), (28 * d).toInt(), 0, (18 * d).toInt())
        head.addView(Ui.title(context, "Settings", 34f))
        head.addView(Ui.text(context, "Vault ${BuildInfo.version(context)} · no internet permission", 13f, Fonts.body, Retro.DIM), Ui.lp(top = (2 * d).toInt()))
        page.content.addView(head, Ui.lp())
        page.content.addView(list, Ui.lp())

        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        search.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = build(false)
        })
        bar.addView(Ui.pill(context, null, search).apply { minimumHeight = (52 * d).toInt() },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    override fun onShown() {
        // Autofill can be switched on in system settings while we're away, so this always rebuilds.
        build(!built)
        built = true
    }

    override fun onBack(): Boolean {
        if (search.text.isNotEmpty()) { search.setText(""); return true }
        return false
    }

    private fun build(animate: Boolean) {
        list.removeAllViews()
        val q = search.text.toString().trim()
        if (q.isNotEmpty()) {
            val hits = SettingsIndex.search(q)
            if (hits.isEmpty()) {
                list.addView(Ui.text(context, "Nothing matches “$q”", 15f, Fonts.body, Retro.DIM), Ui.lp(bottom = (12 * d).toInt()))
                return
            }
            val rows = hits.map { e -> SettingsUi.link(context, e.title, e.page.title) { host.push(SettingsPageScreen(host, e.page, e.key)) } }
            list.addView(SettingsUi.group(context, rows), Ui.lp(bottom = (10 * d).toInt()))
            Motion.enter(rows, step = 22L)
            return
        }
        val am = context.getSystemService(AutofillManager::class.java)
        val autofillOn = am?.hasEnabledAutofillServices() == true
        val trash = Session.data?.trash().orEmpty()
        val groups = ArrayList<View>()
        val health = Health.check(Session.data?.items.orEmpty())
        groups.add(SettingsUi.group(context, listOf(
            SettingsUi.link(context, "Password health", if (health.toLookAt == 0) "${health.score} of 100 · everything looks good"
                else "${health.score} of 100 · ${health.toLookAt} to look at") { host.push(HealthScreen(host)) },
            SettingsUi.link(context, "Updates", Bloom.summary(context)) { host.push(UpdatesScreen(host)) },
        )))
        groups.add(SettingsUi.group(context, listOf(
            SettingsUi.link(context, "Autofill", if (autofillOn) "On ✓ · fills apps and Chrome" else "Off · tap to set up") { host.push(SettingsPageScreen(host, SettingsPage.AUTOFILL)) },
            SettingsUi.link(context, "Locking and security", lockWords()) { host.push(SettingsPageScreen(host, SettingsPage.SECURITY)) },
            SettingsUi.link(context, "Copying and feel", "Clipboard, vibration") { host.push(SettingsPageScreen(host, SettingsPage.FEEL)) },
        )))
        groups.add(SettingsUi.group(context, listOf(
            SettingsUi.link(context, "Backup and import", "Save a copy, bring logins in") { host.push(SettingsPageScreen(host, SettingsPage.BACKUP)) },
            SettingsUi.link(context, "Folders", "Rename or remove them") { host.push(FoldersScreen(host)) },
            SettingsUi.link(context, if (trash.isEmpty()) "Trash" else "Trash (${trash.size})", "Deleted items stay for 30 days") { host.push(TrashScreen(host)) },
            SettingsUi.link(context, "Help", "Screenshots, crash log") { host.push(SettingsPageScreen(host, SettingsPage.HELP)) },
        )))
        for (g in groups) list.addView(g, Ui.lp(bottom = (12 * d).toInt()))
        if (animate) Motion.enter(groups)
    }

    private fun lockWords(): String {
        val s = VaultApp.prefs(context).lockAfterSec
        val lock = when { s == 0 -> "Locks right away"; s < 0 -> "Locks with the screen"; s < 60 -> "Locks after $s s"; else -> "Locks after ${s / 60} min" }
        return lock + if (Session.hasBio(context)) " · fingerprint on" else ""
    }
}

/** One page of Settings. [focus] is a setting to scroll to and pulse (from search). */
@SuppressLint("ViewConstructor")
class SettingsPageScreen(host: MainActivity, private val which: SettingsPage, private val focus: String? = null) : Screen(host) {

    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)
    private val list = Ui.vbox(context)
    private val keyed = HashMap<String, View>()
    private var built = false

    init {
        val head = Ui.vbox(context)
        head.setPadding((4 * d).toInt(), (28 * d).toInt(), 0, (18 * d).toInt())
        head.addView(Ui.title(context, which.title, 30f))
        page.content.addView(head, Ui.lp())
        page.content.addView(list, Ui.lp())
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        bar.addView(Ui.text(context, "Settings", 14f, Fonts.body, Retro.DIM), LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (14 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    override fun onShown() {
        build()
        if (!built) {
            built = true
            Motion.enter((0 until list.childCount).map { list.getChildAt(it) })
            focus?.let { k -> keyed[k]?.let { v -> postDelayed({
                var y = 0
                var p: View? = v
                while (p != null && p !== page.scroll) { y += p.top; p = p.parent as? View }
                page.scroll.smoothScrollTo(0, (y - 140 * d).toInt().coerceAtLeast(0))
                SettingsUi.pulse(v)
            }, 360) } }
        }
    }

    private fun keep(key: String, v: View): View { keyed[key] = v; return v }

    private fun note(text: String): View = Ui.text(context, text, 13f, Fonts.body, Retro.DIM).apply {
        setPadding((6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt(), (14 * d).toInt())
    }

    private fun gap() = list.addView(View(context), Ui.lp(h = (12 * d).toInt()))

    private fun build() {
        list.removeAllViews()
        keyed.clear()
        val prefs = VaultApp.prefs(context)
        fun group(vararg rows: View) = list.addView(SettingsUi.group(context, rows.toList()), Ui.lp())
        when (which) {
            SettingsPage.AUTOFILL -> {
                val am = context.getSystemService(AutofillManager::class.java)
                val on = am?.hasEnabledAutofillServices() == true
                group(keep("system", SettingsUi.link(context, if (on) "System autofill: on ✓" else "System autofill: off",
                    if (on) "Vault fills logins in apps" else "Tap to make Vault your autofill service") {
                    host.launchOutside(Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData(Uri.parse("package:${context.packageName}")))
                }))
                list.addView(note("Websites are only filled in real browsers (Chrome, Firefox and others from Google Play). Every other app only gets logins saved for that exact app, checked by its signature."), Ui.lp())
                group(keep("chrome", Ui.row(context, "Chrome: one more step",
                    "Chrome → Settings → Autofill services → \"Autofill using another service\", then restart Chrome. Without it, Chrome keeps its own passwords.")))
                gap()
                group(keep("hide", Ui.row(context, "Hide sites until unlocked",
                    "While locked, autofill shows only \"Unlock Vault\", so nothing about which sites you use is readable",
                    Toggle(context, prefs.hideSitesWhenLocked) { v -> prefs.hideSitesWhenLocked = v; Session.writeIndex(context) })))
            }
            SettingsPage.SECURITY -> {
                val lockOpts = listOf(0 to "Right away", 60 to "1 min", 300 to "5 min", 900 to "15 min", -1 to "Screen off only")
                group(keep("lock", Ui.pillsRow(context, "Lock after leaving Vault", lockOpts.map { it.second },
                    lockOpts.indexOfFirst { it.first == prefs.lockAfterSec }.coerceAtLeast(0)) { prefs.lockAfterSec = lockOpts[it].first }
                    .apply { setPadding(0, (14 * d).toInt(), 0, (14 * d).toInt()) }))
                list.addView(note("Vault always locks when the screen turns off."), Ui.lp())
                val idleOpts = listOf(0 to "Never", 2 to "2 min", 5 to "5 min", 10 to "10 min")
                group(keep("idle", Ui.pillsRow(context, "Lock if left untouched", idleOpts.map { it.second },
                    idleOpts.indexOfFirst { it.first == prefs.idleLockMin }.coerceAtLeast(0)) { prefs.idleLockMin = idleOpts[it].first }
                    .apply { setPadding(0, (14 * d).toInt(), 0, (14 * d).toInt()) }))
                list.addView(note("While Vault is open on screen and nothing is touched."), Ui.lp())
                group(
                    keep("finger", Ui.row(context, "Fingerprint unlock",
                        if (Keys.bioReady(context)) "Adding a new fingerprint turns this off until you unlock with your password" else "Set up a fingerprint in system settings first",
                        Toggle(context, Session.hasBio(context)) { want ->
                            if (want) host.offerFingerprint(quiet = false) else { Session.disableBio(context); host.note("Fingerprint unlock is off") }
                        })),
                    keep("master", SettingsUi.link(context, "Change master password", "Makes a new key for everything") {
                        if (Session.demo) host.note("That's the demo vault. Lock it first.") else host.push(ChangePasswordScreen(host))
                    }),
                )
                gap()
                list.addView(keep("now", HoldPill(context, "Hold to lock now", Retro.MUSTARD, 450L, { host.note(it) }) { Session.lock(context) }), Ui.lp())
            }
            SettingsPage.FEEL -> {
                val clipOpts = listOf(30 to "30 s", 60 to "60 s", 120 to "2 min", 0 to "Never")
                group(
                    keep("clip", Ui.pillsRow(context, "Clear the clipboard after", clipOpts.map { it.second },
                        clipOpts.indexOfFirst { it.first == prefs.clipboardClearSec }.coerceAtLeast(1)) { prefs.clipboardClearSec = clipOpts[it].first }
                        .apply { setPadding(0, (14 * d).toInt(), 0, (14 * d).toInt()) }),
                    keep("buzz", Ui.pillsRow(context, "Vibration", listOf("Off", "One buzz", "A ripple"), prefs.haptics) { prefs.haptics = it; Buzz.buzz(list, Buzz.Kind.CONFIRM) }
                        .apply { setPadding(0, (14 * d).toInt(), 0, (14 * d).toInt()) }),
                )
                list.addView(note("Locking, and the screen turning off, also clear anything Vault copied."), Ui.lp())
                group(keep("black", Ui.row(context, "Pure black", "The darkest look. Vault redraws itself to switch",
                    Toggle(context, prefs.pureBlack) { v -> prefs.pureBlack = v; Retro.pureBlack(v); host.postDelayedRecreate() })))
                group(keep("icons", Ui.pillsRow(context, "Icon colours", IconStyle.NAMES, IconStyle.now) { v ->
                    prefs.iconStyle = v
                    IconStyle.now = v
                    Ui.redrawAll(host.window.decorView)
                }.apply { setPadding(0, (14 * d).toInt(), 0, (14 * d).toInt()) }))
                list.addView(note("In theme moves each logo to the nearest of Vault's colours. Soft and Mono put marks on frosted glass."), Ui.lp())
                group(keep("frost", Ui.row(context, "Frosted dock", "What scrolls under the bottom bar shows through it, softly blurred",
                    Toggle(context, prefs.frostedDock) { v -> prefs.frostedDock = v; Page.frosted = v; Page.refreshAll(host.window.decorView) })))
                group(keep("search", Ui.row(context, "Open in search", "After unlocking, the keyboard is up and ready to find a login",
                    Toggle(context, prefs.startInSearch) { v -> prefs.startInSearch = v })))
            }
            SettingsPage.BACKUP -> {
                val auto = AutoBackup.folderName(context)
                val last = prefs.lastBackupAt
                val lastWords = if (last == 0L) "No backup yet" else "Last backup " + android.text.format.DateUtils.getRelativeTimeSpanString(last).toString().lowercase()
                group(keep("auto", if (auto == null) SettingsUi.link(context, "Automatic backups: off", "Pick a folder once; Vault saves a copy there after every change, and keeps 7 daily copies") { AutoBackup.choose(host) }
                    else Ui.row(context, "Automatic backups: on ✓", (prefs.backupError ?: "Saving to $auto after every change, keeping 7 daily copies") + " · $lastWords",
                        Ui.link(context, "Stop", Retro.DIM) { AutoBackup.stop(context); host.note("Automatic backups are off"); build() })))
                list.addView(note("Pick a folder a sync app (or Google Drive's app) keeps off the phone, so the backup survives losing it."), Ui.lp())
                group(
                    keep("save", SettingsUi.link(context, "Save a copy…", "A .vault file that opens only with your master password. Pick Drive in the file picker to keep it off the phone.") { backup() }),
                    keep("import", SettingsUi.link(context, "Import from Bitwarden or Google…", "Bitwarden: Tools → Export vault → .json. Google: passwords.google.com → Export.") { ImportFlow.start(host) }),
                )
                list.addView(note("Save a new copy after big changes, and after changing your master password."), Ui.lp())
            }
            SettingsPage.HELP -> {
                group(keep("update", SettingsUi.link(context, "Updates", Bloom.summary(context)) { host.push(UpdatesScreen(host)) }))
                gap()
                group(keep("demo", SettingsUi.link(context, if (Session.demo) "You're in the demo vault" else "Show the demo vault",
                    if (Session.demo) "Lock to leave it. Nothing in it is real." else "Made-up logins to try things on, and to take screenshots of. Your vault locks while it's open.") {
                    if (!Session.demo) Session.openDemo(context)
                }))
                gap()
                group(keep("shots", Ui.row(context, "Allow screenshots until Vault locks",
                    "For showing a layout bug. Everything on screen will be in the picture.",
                    Toggle(context, prefs.allowScreenshots) { v -> prefs.allowScreenshots = v; host.applySecure() })))
                gap()
                val crash = CrashLog.read(context)
                if (crash.isNotEmpty()) {
                    group(
                        keep("crash", SettingsUi.link(context, "Copy crash log", "Error kinds and where they happened, nothing from your vault. Paste it to Claude.") {
                            Clip.copy(context, "Vault crash log", crash, sensitive = false)
                            host.note("Crash log copied")
                        }),
                        SettingsUi.link(context, "Clear crash log", null) { CrashLog.clear(context); build() },
                    )
                } else group(keep("crash", Ui.row(context, "No crashes", "If Vault ever crashes, the details show up here to copy")))
            }
        }
    }

    private fun backup() = Backups.saveCopy(host)
}

/** Deleted items: bring one back, or hold to delete it for good. */
@SuppressLint("ViewConstructor")
class TrashScreen(host: MainActivity) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)

    init {
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        bar.addView(Ui.text(context, "Deleted items stay for 30 days", 14f, Fonts.body, Retro.DIM), LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP).apply { leftMargin = (14 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    override fun onShown() = build()

    private fun build() {
        val col = page.content
        col.removeAllViews()
        val head = Ui.vbox(context)
        head.setPadding((4 * d).toInt(), (28 * d).toInt(), 0, (18 * d).toInt())
        head.addView(Ui.title(context, "Trash", 30f))
        col.addView(head, Ui.lp())
        val items = Session.data?.trash().orEmpty().sortedByDescending { it.deleted }
        if (items.isEmpty()) col.addView(Ui.text(context, "Nothing in Trash", 15f, Fonts.body, Retro.DIM), Ui.lp(bottom = (12 * d).toInt()))
        for (it in items) {
            val left = ((it.deleted!! + 30L * 86400_000 - System.currentTimeMillis()) / 86400_000).coerceAtLeast(0)
            val box = Ui.vbox(context)
            box.background = Glass(22 * d, d)
            box.setPadding((18 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
            box.addView(Ui.text(context, it.name.ifEmpty { "Untitled" }, 16.5f))
            box.addView(Ui.text(context, "${it.username.ifEmpty { it.kind.name.lowercase() }} · gone in $left days", 13f, Fonts.body, Retro.DIM), Ui.lp(top = (2 * d).toInt()))
            val row = Ui.hbox(context)
            row.addView(Ui.button(context, "Restore", filled = true) { _ ->
                it.deleted = null
                Session.save(context)
                host.note("Restored")
                build()
            }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = (10 * d).toInt() })
            row.addView(HoldPill(context, "Hold to delete", Retro.BRICK, 700L, { m -> host.note(m) }) {
                Session.data?.items?.remove(it)
                Session.save(context)
                host.note("Deleted for good")
                build()
            }, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            box.addView(row, Ui.lp(top = (12 * d).toInt()))
            col.addView(box, Ui.lp(bottom = (10 * d).toInt()))
        }
    }
}

/** New master password: checks the old one first, then re-seals everything under a new key. */
@SuppressLint("ViewConstructor")
class ChangePasswordScreen(host: MainActivity) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)
    private val old = Ui.input(context, "Current master password", secret = true, mono = true)
    private val new = Ui.input(context, "New master password", secret = true, mono = true)
    private val again = Ui.input(context, "New one again", secret = true, mono = true)
    private val error = Ui.text(context, "", 14f, Fonts.body, Retro.BRICK)
    private val dial = Dial(context)
    private var busy = false

    init {
        val col = page.content
        val head = Ui.vbox(context)
        head.setPadding((4 * d).toInt(), (28 * d).toInt(), 0, (10 * d).toInt())
        head.addView(Ui.title(context, "Master password", 30f))
        head.addView(Ui.text(context, "Everything is re-sealed with a new key. Old backups still open only with the old password, so save a new one after. You'll be asked for your fingerprint again.",
            14f, Fonts.body, Retro.DIM), Ui.lp(top = (6 * d).toInt()))
        col.addView(head, Ui.lp(bottom = (10 * d).toInt()))
        dial.keyhole = true
        col.addView(dial, LinearLayout.LayoutParams((96 * d).toInt(), (96 * d).toInt()).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = (14 * d).toInt() })
        col.addView(Ui.pill(context, null, old).apply { minimumHeight = (56 * d).toInt() }, Ui.lp(bottom = (10 * d).toInt()))
        col.addView(Ui.pill(context, null, new).apply { minimumHeight = (56 * d).toInt() }, Ui.lp(bottom = (10 * d).toInt()))
        col.addView(Ui.pill(context, null, again).apply { minimumHeight = (56 * d).toInt() }, Ui.lp(bottom = (6 * d).toInt()))
        col.addView(error, Ui.lp())
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        bar.addView(Ui.button(context, "Change it", filled = true) { submit() }.apply { minHeight = (52 * d).toInt() },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    override fun onShown() = host.showKeyboard(old)

    private fun chars(e: android.widget.EditText) = CharArray(e.text.length) { e.text[it] }

    private fun submit() {
        if (busy) return
        val o = chars(old); val n = chars(new); val a = chars(again)
        if (!n.contentEquals(a)) { error.text = "The new ones don't match"; Crypto.wipe(o); Crypto.wipe(n); Crypto.wipe(a); return }
        Crypto.wipe(a)
        if (n.size < 8) { error.text = "Use at least 8 characters"; Crypto.wipe(o); Crypto.wipe(n); return }
        busy = true; dial.mode = Dial.Mode.BUSY; error.text = ""
        host.hideKeyboard()
        val app = context.applicationContext
        Thread {
            var msg: String? = null
            try {
                Session.changePassword(app, o, n)
            } catch (e: VaultFile.WrongPassword) {
                msg = "The current password isn't right"
            } catch (e: Exception) {
                msg = "Couldn't change it: ${e.javaClass.simpleName}"
            } finally {
                Crypto.wipe(o); Crypto.wipe(n)
            }
            post {
                busy = false
                if (msg != null) { dial.mode = Dial.Mode.IDLE; error.text = msg; Ui.shake(dial) }
                else dial.open {
                    host.pop()
                    host.note("Master password changed. Save a new backup.")
                    host.offerFingerprint()
                }
            }
        }.start()
    }
}

/** Import: pick the export file, see what's in it, then add it. Exact duplicates are skipped. */
object ImportFlow {
    fun start(host: MainActivity) {
        if (Session.demo) { host.note("That's the demo vault. Lock it to import into your real one."); return }
        host.openFile { uri ->
            if (uri == null) return@openFile
            try {
                val text = host.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
                if (BitwardenEncrypted.isPasswordProtected(text)) { host.push(ImportPasswordScreen(host, text)); return@openFile }
                val result = Importer.read(text, Session.data?.items.orEmpty())
                host.push(ImportScreen(host, result))
            } catch (e: Importer.Unreadable) {
                host.note(e.message ?: "Couldn't read that file")
            } catch (e: Exception) {
                host.note("Couldn't read that file")
            }
        }
    }
}

@SuppressLint("ViewConstructor")
class ImportScreen(host: MainActivity, private val result: Importer.Result) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val page = Page(context, bottomAlign = true)

    init {
        val col = page.content
        val head = Ui.vbox(context)
        head.setPadding((4 * d).toInt(), (28 * d).toInt(), 0, (14 * d).toInt())
        head.addView(Ui.title(context, "Import", 30f))
        col.addView(head, Ui.lp())
        val box = Ui.vbox(context)
        box.background = Glass(22 * d, d)
        box.setPadding((18 * d).toInt(), (16 * d).toInt(), (18 * d).toInt(), (16 * d).toInt())
        box.addView(Ui.text(context, result.summary(), 22f, Fonts.display))
        if (result.skipped > 0) box.addView(Ui.text(context, "${result.skipped} skipped (already in Vault, or in Bitwarden's trash)", 14f, Fonts.body, Retro.DIM), Ui.lp(top = (6 * d).toInt()))
        if (result.folders.isNotEmpty()) box.addView(Ui.text(context, "Folders: ${result.folders.joinToString(", ")}", 14f, Fonts.body, Retro.DIM), Ui.lp(top = (6 * d).toInt()))
        if (result.passkeys > 0) box.addView(Ui.text(context, "Passkeys are kept with their logins, but Vault can't sign in with them yet.", 14f, Fonts.body, Retro.DIM), Ui.lp(top = (6 * d).toInt()))
        col.addView(box, Ui.lp(bottom = (12 * d).toInt()))
        col.addView(Ui.text(context, "The export file isn't encrypted. Once this is done, delete it from Downloads (and empty the Files app's Trash) and from your PC.",
            14f, Fonts.bodyMedium, Retro.ORANGE), Ui.lp(bottom = (6 * d).toInt()))
        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        if (result.items.isNotEmpty()) {
            bar.addView(Ui.button(context, "Import ${result.items.size}", filled = true) { run() }.apply { minHeight = (52 * d).toInt() },
                LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        }
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    private fun run() {
        val data = Session.data ?: return
        data.items.addAll(result.items)
        for (f in result.folders) if (f !in data.folders) data.folders.add(f)
        Session.save(context)
        host.popTo { it is ListScreen }
        host.note("Imported ${result.items.size}. Now delete the export file.")
    }
}
