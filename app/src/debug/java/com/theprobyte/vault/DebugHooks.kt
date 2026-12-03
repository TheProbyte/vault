package com.theprobyte.vault

import android.content.Intent

/**
 * Debug builds only (never in what's installed from Releases): CI opens each screen over the demo
 * vault with `am start ... --es shot <name>` and takes a screenshot, so every build can be looked at
 * before it reaches the phone.
 */
object DebugHooks {
    fun handle(a: MainActivity, i: Intent?) {
        // Slow work on the main thread goes to the log, for the screenshots job's timings.
        if (Perf.report == null) Perf.report = { what, ms -> android.util.Log.w("VaultPerf", what + " " + String.format(java.util.Locale.US, "%.1f", ms) + "ms") }
        val shot = i?.getStringExtra("shot") ?: return
        a.hideKeyboard()
        a.undo.dismiss()
        IconStyle.now = VaultApp.prefs(a).iconStyle
        IconShape.now = VaultApp.prefs(a).iconShape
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
            // Scrolled to the middle, rows under the dock: its buttons bend them at their edges.
            "dock_glass" -> { val l = list(); l.postDelayed({ l.demoScroll(300) }, 600) }
            // Pulled down past the top: the padlock part-way closed, and clicked shut (let go to lock).
            "pull_mid" -> { val l = list(); l.postDelayed({ l.demoPull(0.6f) }, 700) }
            "pull_lock" -> { val l = list(); l.postDelayed({ l.demoPull(1.15f) }, 700) }
            // Trashed: a row part-way through folding into the bin.
            "trash_fold" -> { val l = list(); l.postDelayed({ l.demoFold(Session.data!!.live().sortedBy { it.name.lowercase() }[1].name, 0.42f) }, 700) }
            "list_ring" -> { val l = list(); l.postDelayed({ l.demoRing() }, 900) }
            "ring_hover" -> { val l = list(); l.postDelayed({ l.demoRing(hover = 1) }, 900) }
            "add_ring" -> { val l = list(); l.postDelayed({ l.demoAddRing() }, 900) }
            // Caught part-way through the rows gliding to a new sort (the script slows animations for it).
            "reflow" -> { val l = a.top() as? ListScreen ?: list(); l.demoSort(ListOrder.ADDED, reflow = true) }
            "sorted" -> { val l = list(); l.postDelayed({ l.demoSort(ListOrder.ADDED) }, 600) }
            "not_web" -> { val l = list(); l.postDelayed({ l.demoView("Not a website") }, 600) }
            "show" -> { val l = list(); l.postDelayed({ l.demoShow() }, 900) }
            "detail" -> { list(); a.push(DetailScreen(a, loginWithCode().id)) }
            // A thumb resting on Copy password: light gathered under it, the sheen pressed flat.
            "pressed" -> { list(); val dt = DetailScreen(a, loginWithCode().id); a.push(dt)
                dt.postDelayed({ firstButton(dt)?.let { b -> Motion.squeeze(b, 0.93f); Press.light(b, b.width * 0.3f, b.height * 0.55f, true) } }, 900) }
            // Copied from the hold ring: the clipboard pill, its ring counting down (it folds after a few seconds).
            "clip_pill" -> { list(); val dt = DetailScreen(a, loginWithCode().id); a.push(dt)
                dt.postDelayed({ Clip.copy(a, "Password", "not a real password"); a.copied("Password") }, 2200) }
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
            // For measuring smoothness (animations at normal speed): an item opened from its row and
            // closed again, 3 times; or left open for the script's swipes into the editor and back.
            "motion_open", "motion_open_plain" -> {
                // "_plain": the same, with the dock's liquid glass off, to see what it costs.
                LiquidGlass.enabled = shot == "motion_open"
                val l = list()
                for (k in 0 until 3) {
                    l.postDelayed({ l.demoOpen("Bike Share") }, 900L + k * 2400L)
                    l.postDelayed({ if (a.top() is DetailScreen) a.pop() }, 2100L + k * 2400L)
                }
            }
            "motion_detail" -> { val l = list(); l.postDelayed({ l.demoOpen("Bike Share") }, 900) }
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
            // Swiping up on the item page: the editor grows under the thumb. Swiping down in it: it folds back.
            "edit_swipe" -> {
                list()
                val dt = DetailScreen(a, loginWithCode().id)
                a.push(dt)
                dt.postDelayed({ dt.demoRaise(0.35f) }, 900)
            }
            // The same swipe caught at several points (edit_at_15 is 15% of the way), to see it as it goes.
            "edit_at_15", "edit_at_30", "edit_at_60", "edit_at_85" -> {
                list()
                val dt = DetailScreen(a, loginWithCode().id)
                a.push(dt)
                val k = shot.removePrefix("edit_at_").toInt() / 100f
                dt.postDelayed({ dt.demoRaise(k) }, 900)
            }
            "edit_sink" -> {
                list()
                val dt = DetailScreen(a, loginWithCode().id)
                a.push(dt)
                dt.postDelayed({ dt.demoEdit() }, 900)
                dt.postDelayed({ (a.top() as? EditorScreen)?.demoSink(dt.height * 0.25f) }, 1700)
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
            // Edit picked from the hold ring on a row: the editor over the frosted list, as from the item page.
            "ring_edit" -> {
                val l = list()
                l.postDelayed({ l.demoRing() }, 900)
                l.postDelayed({ l.demoRingPick("Edit") }, 1500)
            }
            "picture" -> { list(); val e = EditorScreen(a, loginWithCode().id, Kind.LOGIN); a.push(e); e.postDelayed({ e.showPicture("bank") }, 600) }
            "badge" -> {
                list()
                val e = EditorScreen(a, Session.data!!.live().first { it.name == "Garden Supply" }.id, Kind.LOGIN)
                a.push(e)
                e.postDelayed({ e.showBadge() }, 600)
            }
            // A new password part-way through rolling in, like a slot machine.
            "generator_roll" -> { list(); val e = EditorScreen(a, loginWithCode().id, Kind.LOGIN); a.push(e); e.postDelayed({ e.demoRoll(0.2f) }, 600) }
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
            // The list in each of Settings › Look › Icons' styles, with a few of the phone's own apps
            // among the demo logins (just for the picture; nothing is saved).
            "icons_original" -> { demo(); withApps(); list() }
            "icons_theme" -> { demo(); withApps(); IconStyle.now = IconStyle.THEME; list() }
            "icons_glass" -> { demo(); withApps(); IconStyle.now = IconStyle.GLASS; list() }
            "icons_mono" -> { demo(); withApps(); IconStyle.now = IconStyle.MONO; list() }
            "icons_duotone" -> { demo(); withApps(); IconStyle.now = IconStyle.DUOTONE; list() }
            "icons_letters" -> { demo(); withApps(); IconStyle.now = IconStyle.LETTERS; list() }
            "icons_round" -> { demo(); withApps(); IconStyle.now = IconStyle.GLASS; IconShape.now = IconShape.ROUND; list() }
            "settings_icons" -> { demo(); withApps(); IconStyle.now = IconStyle.GLASS; list(); a.push(SettingsPageScreen(a, SettingsPage.LOOK, "icons")) }
            "settings_security" -> { list(); a.push(SettingsPageScreen(a, SettingsPage.SECURITY)) }
            "trash" -> { list(); a.push(TrashScreen(a)) }
            else -> extraShot(a, shot)
        }
    }

    /**
     * Logins for apps the test phone has (its clock, contacts, settings, files, camera), named to sit at
     * the top of the list, so the icon styles show real app icons next to the logos and letters.
     */
    private fun firstButton(v: android.view.View): LensButton? {
        if (v is LensButton) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) firstButton(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun withApps() {
        val d = Session.data ?: return
        if (d.items.any { it.name == "Alarms" }) return
        listOf("Alarms" to "com.android.deskclock", "Address Book" to "com.android.contacts", "Android Settings" to "com.android.settings",
            "Archive Files" to "com.android.documentsui", "Album Camera" to "com.android.camera2").forEach { (name, pkg) ->
            val pw = Generator.characters(Generator.Options(useWords = false, length = 18))
            d.items.add(Item(name = name, login = Login("sam", pw).apply { uris.add(LoginUri("androidapp://$pkg")) }))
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
