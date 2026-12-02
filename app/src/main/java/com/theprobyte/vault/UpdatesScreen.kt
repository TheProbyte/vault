package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.widget.LinearLayout

/**
 * Updates. Vault has no internet permission on purpose (nothing can leave the phone), so it can't look
 * for new versions by itself. Bloom (the home screen) does it instead: it looks every few hours,
 * downloads a newer Vault, checks it's signed with Vault's own key, and installs it while you're on the
 * home screen. Without Bloom, "Get the latest" opens the newest release in your browser (what's new is
 * listed there), you tap the .apk, then Install. Either way Android only accepts a build signed with
 * Vault's own key, so nobody else's build can replace it, and your vault is kept.
 */
object Bloom {
    const val PKG = "tv.latentdiffusion.launcher"
    /** The first Bloom build that keeps Vault up to date. */
    const val FIRST_BUILD = 86L
    /** The first with "Check for Vault updates" in its Settings › Updates. */
    const val CHECK_BUILD = 88L

    fun build(ctx: android.content.Context): Long? =
        try { ctx.packageManager.getPackageInfo(PKG, 0).longVersionCode } catch (e: Exception) { null }

    enum class State { MISSING, OLD, READY, ON }

    /** MISSING: no Bloom. OLD: Bloom from before it knew Vault. READY: it will update Vault. ON: it has. */
    fun state(ctx: android.content.Context): State {
        val pm = ctx.packageManager
        val have = build(ctx) ?: return State.MISSING
        if (have < FIRST_BUILD) return State.OLD
        val installer = try { pm.getInstallSourceInfo(ctx.packageName).installingPackageName } catch (e: Exception) { null }
        return if (installer == PKG) State.ON else State.READY
    }

    /** The line under "Updates" in Settings. */
    fun summary(ctx: android.content.Context): String =
        "You have ${BuildInfo.version(ctx)} · " + when (state(ctx)) {
            State.ON, State.READY -> "Bloom keeps it up to date"
            else -> "get the latest"
        }
}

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

        val bloom = Bloom.state(context)
        if (bloom != Bloom.State.MISSING) {
            val (head2, body) = when (bloom) {
                Bloom.State.ON -> "Bloom keeps Vault up to date" to
                    "It looks every few hours and installs new versions while you're on the home screen. Nothing to do here."
                Bloom.State.READY -> "Bloom keeps Vault up to date" to
                    "It looks every few hours and installs new versions while you're on the home screen. The first time, Android asks you to confirm; after that it's quiet."
                else -> "Update Bloom, and it keeps Vault up to date too" to
                    "Newer Bloom looks for Vault every few hours and installs new versions while you're on the home screen. Until then, the steps below work."
            }
            val now = if ((Bloom.build(context) ?: 0L) >= Bloom.CHECK_BUILD)
                " To check right now: in Bloom, Settings › Updates › Check for Vault updates." else ""
            val card = Ui.vbox(context)
            card.background = Glass(22 * d, d).apply { if (bloom != Bloom.State.OLD) rimColor = Retro.withAlpha(Retro.MUSTARD, 0.5f) }
            card.setPadding((18 * d).toInt(), (16 * d).toInt(), (18 * d).toInt(), (16 * d).toInt())
            card.addView(Ui.text(context, head2, 17f, Fonts.bodyMedium), Ui.lp())
            card.addView(Ui.text(context, if (bloom == Bloom.State.OLD) body else body + now, 14f, Fonts.body, Retro.DIM), Ui.lp(top = (4 * d).toInt()))
            col.addView(card, Ui.lp(bottom = (10 * d).toInt()))
        }

        if (bloom != Bloom.State.ON) {
            if (bloom != Bloom.State.MISSING) {
                col.addView(Ui.text(context, if (bloom == Bloom.State.OLD) "By hand" else "Or by hand, right now", 13f, Fonts.body, Retro.DIM)
                    .apply { setPadding((6 * d).toInt(), (6 * d).toInt(), 0, (6 * d).toInt()) }, Ui.lp())
            }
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
        }
        col.addView(SettingsUi.group(context, listOf(
            SettingsUi.link(context, "All versions", "Every build, newest first, with what changed in each") { open(ALL) },
        )), Ui.lp(bottom = (8 * d).toInt()))
        val why = if (bloom == Bloom.State.MISSING)
            "Why not by itself? Vault can't use the internet at all, so nothing in it can ever be sent anywhere. With Bloom as your home screen, Bloom fetches Vault's updates for it."
        else
            "Why Bloom? Vault can't use the internet at all, so nothing in it can ever be sent anywhere. Bloom fetches the update, and Android only installs it if it's signed with Vault's own key."
        col.addView(Ui.text(context, why, 13f, Fonts.body, Retro.DIM)
            .apply { setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt()) }, Ui.lp())

        val bar = Ui.hbox(context)
        bar.addView(RoundButton(context, Glyphs.G.BACK) { host.pop() })
        bar.addView(Ui.button(context, "Get the latest", filled = true) { open(LATEST) }.apply { minHeight = (52 * d).toInt() },
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { leftMargin = (10 * d).toInt() })
        page.dock.addView(bar, Ui.lp())
        addView(page, LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    private fun open(url: String) = host.launchOutside(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}
