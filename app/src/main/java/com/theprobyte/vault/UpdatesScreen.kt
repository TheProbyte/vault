package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.widget.LinearLayout

/**
 * Updates. Vault has no internet permission on purpose (nothing can leave the phone), so it can't look
 * for new versions by itself; this makes getting one as short as possible instead: "Get the latest"
 * opens the newest release in your browser (what's new is listed there), you tap the .apk, then
 * Install. It installs over this one and keeps your vault. Android only accepts it if it's signed with
 * Vault's own key, so nobody else's build can replace it.
 */
@SuppressLint("ViewConstructor")
class UpdatesScreen(host: MainActivity) : Screen(host) {
    private val d = resources.displayMetrics.density

    companion object {
        const val LATEST = "https://github.com/TheProbyte/vault/releases/latest"
        const val ALL = "https://github.com/TheProbyte/vault/releases"
    }

    init {
        val page = Page(context, bottomAlign = true)
        val col = page.content
        val head = Ui.vbox(context)
        head.gravity = Gravity.CENTER_HORIZONTAL
        head.setPadding(0, (28 * d).toInt(), 0, (18 * d).toInt())
        val dial = Dial(context).apply { keyhole = true }
        head.addView(dial, LinearLayout.LayoutParams((120 * d).toInt(), (120 * d).toInt()).apply { bottomMargin = (14 * d).toInt() })
        head.addView(Ui.title(context, "Vault ${BuildInfo.version(context)}", 30f).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP))
        val built = try {
            val t = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
            "Installed " + android.text.format.DateUtils.getRelativeTimeSpanString(t).toString().lowercase()
        } catch (e: Exception) { "" }
        head.addView(Ui.text(context, built, 14f, Fonts.body, Retro.DIM).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, top = (2 * d).toInt()))
        col.addView(head, Ui.lp())

        val steps = Ui.vbox(context)
        steps.background = Glass(22 * d, d)
        steps.setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
        for ((i, s) in listOf(
            "Tap Get the latest: the newest version opens in your browser, with what's new",
            "If its number is higher than yours, tap the Vault-0.1….apk file",
            "Tap Install. It goes over this one and keeps your vault",
        ).withIndex()) {
            val r = Ui.hbox(context)
            r.minimumHeight = (48 * d).toInt()
            r.addView(Ui.text(context, "${i + 1}", 18f, Fonts.display, Retro.MUSTARD), LinearLayout.LayoutParams((30 * d).toInt(), Ui.WRAP))
            r.addView(Ui.text(context, s, 15f), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            steps.addView(r, Ui.lp())
        }
        col.addView(steps, Ui.lp(bottom = (10 * d).toInt()))
        col.addView(SettingsUi.group(context, listOf(
            SettingsUi.link(context, "All versions", "Every build, newest first, with what changed in each") { open(ALL) },
        )), Ui.lp(bottom = (8 * d).toInt()))
        col.addView(Ui.text(context, "Why not by itself? Vault can't use the internet at all, so nothing in it can ever be sent anywhere. Bloom can check for Vault and install updates for you once it's taught to.",
            13f, Fonts.body, Retro.DIM).apply { setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt()) }, Ui.lp())

        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        bar.addView(Ui.button(context, "Get the latest", filled = true) { open(LATEST) }.apply { minHeight = (52 * d).toInt() },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    private fun open(url: String) = host.launchOutside(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}
