package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.autofill.AutofillManager
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Settings, in Bloom's rows: autofill, locking, fingerprint, clipboard, vibration, backup, import, Trash. */
@SuppressLint("ViewConstructor")
class SettingsScreen(host: MainActivity) : Screen(host) {

    private val d = resources.displayMetrics.density
    private val col = Ui.vbox(context)
    private var seen = -1

    init {
        col.setPadding((16 * d).toInt(), (4 * d).toInt(), (16 * d).toInt(), (60 * d).toInt())
        addView(Ui.scroller(context, col), LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    override fun onShown() {
        // Autofill can be switched on in system settings while we're away, so this always rebuilds.
        seen = Session.version
        build()
    }

    private fun section(name: String) {
        col.addView(Ui.label(context, name), Ui.lp(top = (22 * d).toInt(), bottom = (2 * d).toInt()))
    }

    private fun build() {
        col.removeAllViews()
        val prefs = VaultApp.prefs(context)
        val head = Ui.hbox(context)
        head.addView(Ui.link(context, "‹ Back", Retro.DIM) { host.pop() })
        col.addView(head, Ui.lp())
        col.addView(Ui.title(context, "Settings"), Ui.lp(bottom = (4 * d).toInt()))

        // ---- Autofill ----
        section("Autofill")
        val am = context.getSystemService(AutofillManager::class.java)
        val on = am?.hasEnabledAutofillServices() == true
        col.addView(Ui.row(context, if (on) "System autofill: on ✓" else "System autofill: off",
            if (on) "Vault fills logins in apps" else "Tap to make Vault your autofill service", null) {
            if (!on) {
                host.launchOutside(Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData(Uri.parse("package:${context.packageName}")))
            } else {
                host.launchOutside(Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData(Uri.parse("package:${context.packageName}")))
            }
        })
        col.addView(Ui.row(context, "Chrome: one more step",
            "In Chrome, open Settings → Autofill services → \"Autofill using another service\", then restart Chrome. Without it, Chrome keeps its own passwords."))

        // ---- Locking ----
        section("Locking")
        val lockOpts = listOf(0 to "Right away", 60 to "1 min", 300 to "5 min", 900 to "15 min", -1 to "Screen off only")
        col.addView(Ui.pillsRow(context, "Lock after leaving Vault", lockOpts.map { it.second },
            lockOpts.indexOfFirst { it.first == prefs.lockAfterSec }.coerceAtLeast(0)) { prefs.lockAfterSec = lockOpts[it].first }, Ui.lp())
        col.addView(Ui.text(context, "Vault always locks when the screen turns off.", 13f, Fonts.body, Retro.DIM), Ui.lp(top = (6 * d).toInt()))

        val bioOn = Session.hasBio(context)
        col.addView(Ui.row(context, "Fingerprint unlock",
            if (Keys.bioReady(context)) "Adding a new fingerprint turns this off until you unlock with your password" else "Set up a fingerprint in system settings first",
            Toggle(context, bioOn) { want ->
                if (want) host.offerFingerprint(quiet = false) else { Session.disableBio(context); host.note("Fingerprint unlock is off") }
            }), Ui.lp(top = (8 * d).toInt()))
        col.addView(Ui.row(context, "Hide sites until unlocked",
            "Autofill shows only \"Unlock Vault\" while locked, so nothing about which sites you use is readable",
            Toggle(context, prefs.hideSitesWhenLocked) { v -> prefs.hideSitesWhenLocked = v; Session.writeIndex(context) }))
        col.addView(Ui.row(context, "Change master password", null, null) { host.push(ChangePasswordScreen(host)) })
        col.addView(Ui.row(context, "Lock now", null, null) { Session.lock(context) })

        // ---- Copying and feel ----
        section("Copying")
        val clipOpts = listOf(30 to "30 s", 60 to "60 s", 120 to "2 min", 0 to "Never")
        col.addView(Ui.pillsRow(context, "Clear the clipboard after", clipOpts.map { it.second },
            clipOpts.indexOfFirst { it.first == prefs.clipboardClearSec }.coerceAtLeast(1)) { prefs.clipboardClearSec = clipOpts[it].first }, Ui.lp())
        col.addView(Ui.pillsRow(context, "Vibration", listOf("Off", "One buzz", "A ripple"), prefs.haptics) { prefs.haptics = it }, Ui.lp())

        // ---- Backup ----
        section("Backup")
        col.addView(Ui.row(context, "Save a copy…",
            "A .vault file that opens only with your master password. Pick Drive in the file picker to keep it off the phone.", null) { backup() })
        col.addView(Ui.row(context, "Import from Bitwarden or Google…",
            "Bitwarden: Tools → Export vault → .json. Google: passwords.google.com → Export.", null) { ImportFlow.start(host) })

        // ---- Trash ----
        val trash = Session.data?.trash().orEmpty()
        section("Trash")
        col.addView(Ui.row(context, if (trash.isEmpty()) "Trash is empty" else "Trash (${trash.size})",
            "Deleted items stay for 30 days", null) { if (trash.isNotEmpty()) host.push(TrashScreen(host)) })

        // ---- Help ----
        section("Help")
        col.addView(Ui.row(context, "Allow screenshots until Vault locks",
            "For showing a layout bug. Everything on screen will be in the picture.",
            Toggle(context, prefs.allowScreenshots) { v -> prefs.allowScreenshots = v; host.applySecure() }))
        val crash = CrashLog.read(context)
        if (crash.isNotEmpty()) {
            col.addView(Ui.row(context, "Crash log", "Stack traces only, no vault contents. Tap to copy, to paste to Claude.", null) {
                Clip.copy(context, "Vault crash log", crash, sensitive = false)
                host.note("Crash log copied")
            })
            col.addView(Ui.row(context, "Clear crash log", null, null) { CrashLog.clear(context); build() })
        }
        col.addView(Ui.text(context, "Vault ${BuildInfo.version(context)} · no internet permission", 12f, Fonts.body, Retro.FAINT),
            Ui.lp(top = (24 * d).toInt()))
    }

    private fun backup() {
        val name = "vault-backup-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) + ".vault"
        host.createFile(name) { uri ->
            if (uri == null) return@createFile
            try {
                val bytes = Session.backupBytes()
                context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
                host.note("Backup saved")
            } catch (e: Exception) {
                host.note("Couldn't save the backup")
            }
        }
    }
}

/** Deleted items: bring one back, or delete it for good (tap twice). */
@SuppressLint("ViewConstructor")
class TrashScreen(host: MainActivity) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val col = Ui.vbox(context)

    init {
        col.setPadding((16 * d).toInt(), (4 * d).toInt(), (16 * d).toInt(), (60 * d).toInt())
        addView(Ui.scroller(context, col), LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    override fun onShown() = build()

    private fun build() {
        col.removeAllViews()
        col.addView(Ui.link(context, "‹ Back", Retro.DIM) { host.pop() }, Ui.lp(Ui.WRAP))
        col.addView(Ui.title(context, "Trash"), Ui.lp(bottom = (12 * d).toInt()))
        val items = Session.data?.trash().orEmpty().sortedByDescending { it.deleted }
        if (items.isEmpty()) col.addView(Ui.text(context, "Nothing in Trash", 15f, Fonts.body, Retro.DIM))
        for (it in items) {
            val left = ((it.deleted!! + 30L * 86400_000 - System.currentTimeMillis()) / 86400_000).coerceAtLeast(0)
            val restore = Ui.link(context, "Restore", Retro.MUSTARD) { _ ->
                it.deleted = null
                Session.save(context)
                host.note("Restored")
                build()
            }
            var armed = false
            val forever = Ui.link(context, "Delete", Retro.BRICK) { v ->
                if (!armed) {
                    armed = true
                    (v as TextView).text = "Tap again"
                    v.postDelayed({ armed = false; v.text = "Delete" }, 3000)
                } else {
                    Session.data?.items?.remove(it)
                    Session.save(context)
                    host.note("Deleted for good")
                    build()
                }
            }
            val box = Ui.vbox(context)
            box.addView(Ui.text(context, it.name.ifEmpty { "Untitled" }, 16f))
            box.addView(Ui.text(context, "${it.username.ifEmpty { it.kind.name.lowercase() }} · gone in $left days", 13f, Fonts.body, Retro.DIM))
            col.addView(Ui.pill(context, null, box, restore, forever), Ui.lp(bottom = (8 * d).toInt()))
        }
    }
}

/** New master password: checks the old one first. Same vault key, new salt and wrapping. */
@SuppressLint("ViewConstructor")
class ChangePasswordScreen(host: MainActivity) : Screen(host) {
    private val d = resources.displayMetrics.density
    private val old = Ui.input(context, "Current master password", secret = true, mono = true)
    private val new = Ui.input(context, "New master password", secret = true, mono = true)
    private val again = Ui.input(context, "New one again", secret = true, mono = true)
    private val error = Ui.text(context, "", 14f, Fonts.body, Retro.BRICK)
    private val ring = RingView(context)
    private var busy = false

    init {
        val col = Ui.vbox(context)
        col.setPadding((16 * d).toInt(), (4 * d).toInt(), (16 * d).toInt(), (40 * d).toInt())
        col.addView(Ui.link(context, "‹ Back", Retro.DIM) { host.pop() }, Ui.lp(Ui.WRAP))
        col.addView(Ui.title(context, "Master password"), Ui.lp(bottom = (6 * d).toInt()))
        col.addView(Ui.text(context, "Everything is re-sealed with a new key. Old backups still open only with the old password, so save a new one after. You'll be asked for your fingerprint again.", 14f, Fonts.body, Retro.DIM),
            Ui.lp(bottom = (16 * d).toInt()))
        col.addView(Ui.pill(context, null, old), Ui.lp(bottom = (10 * d).toInt()))
        col.addView(Ui.pill(context, null, new), Ui.lp(bottom = (10 * d).toInt()))
        col.addView(Ui.pill(context, null, again), Ui.lp(bottom = (10 * d).toInt()))
        col.addView(error, Ui.lp())
        val row = Ui.hbox(context)
        row.addView(Ui.button(context, "Change it", filled = true) { submit() })
        ring.visibility = View.INVISIBLE
        row.addView(ring, LinearLayout.LayoutParams((26 * d).toInt(), (26 * d).toInt()).apply { leftMargin = (14 * d).toInt() })
        col.addView(row, Ui.lp(top = (10 * d).toInt()))
        addView(Ui.scroller(context, col), LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    private fun chars(e: android.widget.EditText) = CharArray(e.text.length) { e.text[it] }

    private fun submit() {
        if (busy) return
        val o = chars(old); val n = chars(new); val a = chars(again)
        if (!n.contentEquals(a)) { error.text = "The new ones don't match"; Crypto.wipe(o); Crypto.wipe(n); Crypto.wipe(a); return }
        Crypto.wipe(a)
        if (n.size < 8) { error.text = "Use at least 8 characters"; Crypto.wipe(o); Crypto.wipe(n); return }
        busy = true; ring.visibility = View.VISIBLE; ring.spinning = true; error.text = ""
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
                busy = false; ring.spinning = false; ring.visibility = View.INVISIBLE
                if (msg != null) error.text = msg
                else {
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
        host.openFile { uri ->
            if (uri == null) return@openFile
            try {
                val text = host.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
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

    init {
        val col = Ui.vbox(context)
        col.setPadding((16 * d).toInt(), (4 * d).toInt(), (16 * d).toInt(), (40 * d).toInt())
        col.addView(Ui.link(context, "‹ Back", Retro.DIM) { host.pop() }, Ui.lp(Ui.WRAP))
        col.addView(Ui.title(context, "Import"), Ui.lp(bottom = (10 * d).toInt()))
        col.addView(Ui.text(context, result.summary(), 22f, Fonts.display), Ui.lp())
        if (result.skipped > 0) col.addView(Ui.text(context, "${result.skipped} skipped (already in Vault, or in Bitwarden's trash)", 14f, Fonts.body, Retro.DIM), Ui.lp(top = (6 * d).toInt()))
        if (result.folders.isNotEmpty()) col.addView(Ui.text(context, "Folders: ${result.folders.joinToString(", ")}", 14f, Fonts.body, Retro.DIM), Ui.lp(top = (6 * d).toInt()))
        if (result.passkeys > 0) col.addView(Ui.text(context, "Passkeys are kept with their logins, but Vault can't sign in with them yet.", 14f, Fonts.body, Retro.DIM), Ui.lp(top = (6 * d).toInt()))
        if (result.items.isNotEmpty()) {
            col.addView(Ui.button(context, "Import", filled = true) { run() }, Ui.lp(Ui.WRAP, top = (20 * d).toInt()))
        }
        col.addView(Ui.text(context, "The export file isn't encrypted. Once this is done, delete it from Downloads and from your PC.",
            14f, Fonts.bodyMedium, Retro.ORANGE).apply { gravity = Gravity.START }, Ui.lp(top = (22 * d).toInt()))
        addView(Ui.scroller(context, col), LayoutParams(Ui.MATCH, Ui.MATCH))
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
