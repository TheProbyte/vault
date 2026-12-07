package com.theprobyte.vault

/** More screenshot screens, as features arrive (debug builds only). */
object ExtraShots {
    fun open(a: MainActivity, shot: String) {
        fun list(): ListScreen { if (!Session.demo) Session.openDemo(a); val l = ListScreen(a); a.replaceAll(l); return l }
        when (shot) {
            "health" -> { list(); a.push(HealthScreen(a)) }
            // A login with no website, and the one found in its notes, ready to add.
            "site_hint" -> { list(); a.push(DetailScreen(a, Session.data!!.live().first { it.name == "Library" }.id)) }
            "folders" -> { list(); a.push(FoldersScreen(a)) }
            // The password tapped twice: shown big in groups of 4, and then with the second group lit.
            "big", "big_step" -> {
                list()
                val dt = DetailScreen(a, Session.data!!.live().first { it.login?.totp?.isNotEmpty() == true && it.favorite }.id)
                a.push(dt)
                dt.postDelayed({ dt.demoBig() }, 900)
                if (shot == "big_step") dt.postDelayed({ (a.top() as? BigTypeScreen)?.demoStep(1) }, 1900)
            }
            "chrome" -> { list(); a.push(ChromeSetupScreen(a)) }
            // Two rows part-way through a swipe: one just started, one far enough to copy.
            "swipe" -> { val l = list(); l.postDelayed({ l.demoSwipe() }, 700) }
            "search" -> { val l = list(); l.postDelayed({ l.demoSearch("bnk") }, 500) }
            // A search that finds nothing among the cards, with a login outside them that it would match.
            "search_empty" -> {
                val l = list()
                val login = Session.data!!.live().first { it.kind == Kind.LOGIN }.name
                l.postDelayed({ l.demoView("Cards"); l.demoSearch(login) }, 500)
            }
            "select" -> { val l = list(); l.postDelayed({ Session.data?.live()?.take(3)?.forEach { l.demoSelect(it) } }, 500) }
            "backup" -> { list(); a.push(SettingsPageScreen(a, SettingsPage.BACKUP)) }
            "updates" -> { list(); a.push(UpdatesScreen(a)) }
            else -> a.note("No screen called $shot")
        }
    }
}
