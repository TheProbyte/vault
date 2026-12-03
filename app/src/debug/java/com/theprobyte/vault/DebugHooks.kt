package com.theprobyte.vault

import android.content.Intent

/**
 * Debug builds only (never in what's installed from Releases): CI opens each screen over the demo
 * vault with `am start ... --es shot <name>` and takes a screenshot, so every build can be looked at
 * before it reaches the phone.
 */
object DebugHooks {
    fun handle(a: MainActivity, i: Intent?) {
        val shot = i?.getStringExtra("shot") ?: return
        a.hideKeyboard()
        a.undo.dismiss()
        IconStyle.now = VaultApp.prefs(a).iconStyle
        Retro.applyRing(if (VaultApp.prefs(a).wallColors) WallPalette.read(a) else null)
        Retro.pureBlack(VaultApp.prefs(a).pureBlack)
        Fonts.init(a)
        fun demo() { if (!Session.demo) Session.openDemo(a) }
        fun list(): ListScreen { demo(); val l = ListScreen(a); a.replaceAll(l); return l }
        fun loginWithCode() = Session.data!!.live().first { it.login?.totp?.isNotEmpty() == true && it.favorite } 
        when (shot) {
            "create" -> { Session.lock(a); a.replaceAll(LockScreen(a, LockScreen.Mode.CREATE)) }
            "unlock" -> { Session.lock(a); a.replaceAll(UnlockScreen(a)) }
            "unlock_password" -> { Session.lock(a); val u = UnlockScreen(a); a.replaceAll(u); u.postDelayed({ u.showPassword(); u.demoType("not a real password") }, 600) }
            "list" -> list()
            "list_ring" -> { val l = list(); l.postDelayed({ l.demoRing() }, 900) }
            "add_ring" -> { val l = list(); l.postDelayed({ l.demoAddRing() }, 900) }
            // Caught part-way through the rows gliding to a new sort (the script slows animations for it).
            "reflow" -> { val l = a.top() as? ListScreen ?: list(); l.demoSort(ListOrder.ADDED, reflow = true) }
            "sorted" -> { val l = list(); l.postDelayed({ l.demoSort(ListOrder.ADDED) }, 600) }
            "not_web" -> { val l = list(); l.postDelayed({ l.demoView("Not a website") }, 600) }
            "show" -> { val l = list(); l.postDelayed({ l.demoShow() }, 900) }
            "detail" -> { list(); a.push(DetailScreen(a, loginWithCode().id)) }
            // Hold to see: the password part-way through decoding itself, and landed.
            "reveal_mid" -> { list(); val dt = DetailScreen(a, loginWithCode().id); a.push(dt); dt.postDelayed({ dt.demoReveal(0.16f) }, 900) }
            "revealed" -> { list(); val dt = DetailScreen(a, loginWithCode().id); a.push(dt); dt.postDelayed({ dt.demoReveal(2f) }, 900) }
            // The item page's More menu, tapped open; then with Move to Trash part-way through a hold.
            "more" -> {
                list()
                val dt = DetailScreen(a, loginWithCode().id)
                a.push(dt)
                dt.postDelayed({ dt.demoMore() }, 900)
            }
            "hold" -> {
                list()
                val dt = DetailScreen(a, loginWithCode().id)
                a.push(dt)
                dt.postDelayed({ dt.demoMore() }, 900)
                dt.postDelayed({ dt.demoMoreHold(0.6f) }, 1600)
            }
            // The item page as glass over the list, opened from its row.
            "glass" -> { val l = list(); l.postDelayed({ l.demoOpen("Bike Share") }, 900) }
            // Held part-way: the tile and name between the row and the page, the name crossfading.
            "glass_mid" -> {
                val l = list()
                l.postDelayed({ l.demoOpen("Bike Share") }, 900)
                l.postDelayed({ (a.top() as? DetailScreen)?.demoAt(0.4f) }, 1500)
            }
            // Edit from the item page: its dock grown into the editor, and held part-way.
            "edit_glass" -> { list(); val dt = DetailScreen(a, loginWithCode().id); a.push(dt); dt.postDelayed({ dt.demoEdit() }, 900) }
            "edit_mid" -> {
                list()
                val dt = DetailScreen(a, loginWithCode().id)
                a.push(dt)
                dt.postDelayed({ dt.demoEdit() }, 900)
                dt.postDelayed({ (a.top() as? EditorScreen)?.demoAt(0.45f) }, 1500)
            }
            "copied" -> {
                list()
                val dt = DetailScreen(a, Session.data!!.live().first { it.name == "Bike Share" }.id)
                a.push(dt)
                // Late, so the screenshot (4 s in) falls while it still says "Copied".
                dt.postDelayed({ dt.demoCopy() }, 2800)
            }
            "address" -> { list(); a.push(DetailScreen(a, Session.data!!.live().first { it.name == "Forum" }.id)) }
            "editor" -> { list(); a.push(EditorScreen(a, loginWithCode().id, Kind.LOGIN)) }
            "picture" -> { list(); val e = EditorScreen(a, loginWithCode().id, Kind.LOGIN); a.push(e); e.postDelayed({ e.showPicture("bank") }, 600) }
            "badge" -> {
                list()
                val e = EditorScreen(a, Session.data!!.live().first { it.name == "Garden Supply" }.id, Kind.LOGIN)
                a.push(e)
                e.postDelayed({ e.showBadge() }, 600)
            }
            "generator" -> { list(); val e = EditorScreen(a, loginWithCode().id, Kind.LOGIN); a.push(e); e.postDelayed({ e.showGenerator() }, 600) }
            "settings" -> { list(); a.push(SettingsScreen(a)) }
            "settings_feel" -> { list(); a.push(SettingsPageScreen(a, SettingsPage.FEEL)) }
            // Settings › Look, and the list, in a made-up seaside photo's colours (just for the picture).
            "settings_look" -> { Retro.applyRing(seaside()); list(); a.push(SettingsPageScreen(a, SettingsPage.LOOK)) }
            "wall_list" -> { Retro.applyRing(seaside()); list() }
            "wall_detail" -> { Retro.applyRing(seaside()); list(); a.push(DetailScreen(a, loginWithCode().id)) }
            "wall_settings" -> { Retro.applyRing(seaside()); list(); a.push(SettingsScreen(a)) }
            // Settings › Look › Font: the item page in Retro, the list in Thin (just for the picture).
            "font_retro" -> { Fonts.init(a, 1); list(); a.push(DetailScreen(a, loginWithCode().id)) }
            "font_thin" -> { Fonts.init(a, 4); list() }
            // The list in each of Settings › Icon colours' styles (just for the picture; nothing is saved).
            "icons_theme" -> { IconStyle.now = IconStyle.THEME; list() }
            "icons_soft" -> { IconStyle.now = IconStyle.SOFT; list() }
            "icons_mono" -> { IconStyle.now = IconStyle.MONO; list() }
            "settings_security" -> { list(); a.push(SettingsPageScreen(a, SettingsPage.SECURITY)) }
            "trash" -> { list(); a.push(TrashScreen(a)) }
            else -> extraShot(a, shot)
        }
    }

    /**
     * The colours [WallPalette] finds in a made-up seaside photo (pale sky, deep sea, a teal shallows
     * band, sunlit grass), so the screenshots show the real picking at work.
     */
    private fun seaside(): IntArray? {
        val b = android.graphics.Bitmap.createBitmap(90, 160, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        val p = android.graphics.Paint()
        fun band(top: Float, bottom: Float, from: String, to: String) {
            p.shader = android.graphics.LinearGradient(0f, top, 0f, bottom, android.graphics.Color.parseColor(from),
                android.graphics.Color.parseColor(to), android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, top, 90f, bottom, p)
        }
        band(0f, 62f, "#A9D3EE", "#5E9FD0")
        band(62f, 104f, "#2B5F86", "#17384F")
        band(104f, 124f, "#2F9C93", "#46B3A0")
        band(124f, 160f, "#B5C85A", "#7F9A38")
        return WallPalette.extract(b).also { b.recycle() }
    }

    /** Screens added later register here. */
    private fun extraShot(a: MainActivity, shot: String) {
        ExtraShots.open(a, shot)
    }
}
