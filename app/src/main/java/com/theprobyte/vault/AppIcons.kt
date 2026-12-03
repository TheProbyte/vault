package com.theprobyte.vault

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.LruCache

/**
 * What an item's tile shows, first that applies: your own picture; a logo you picked (or just the
 * letter, if you chose that); the app's real icon for an app login (androidapp://…); the icon of the
 * matching app on this phone for a website login (instagram.com → Instagram, found by [AppMatch]); a
 * built-in logo ([Logos]: the site, card brand or name); else the letter. All read from the phone and
 * the app itself, no internet. Kept in small caches so scrolling doesn't look them up again.
 */
object AppIcons {
    private val cache = LruCache<String, Any>(200)
    private val NONE = Any()
    private val pictures = LruCache<String, Drawable>(48)
    private val logos = HashMap<String, String>()

    /** The phone's launchable apps (package, name), read in the background by [prepare]. */
    @Volatile private var apps: List<Pair<String, String>> = emptyList()
    @Volatile private var readAt = 0L
    private val matched = HashMap<String, String>()

    /** The tile's picture, or null for the letter. [view] is redrawn when a logo's shape has been read. */
    fun forItem(ctx: Context, item: Item, view: android.view.View? = null): Drawable? = Perf.time("tile lookup") { lookup(ctx, item, view) }

    private fun lookup(ctx: Context, item: Item, view: android.view.View?): Drawable? {
        // While [prepare] is still working in the background, a tile being drawn shows only what's
        // already known (the letter for the rest, for a moment, and it's redrawn once it's ready): the
        // list never stops to read icons or logos itself.
        val waiting = busy > 0 && view != null
        val dr = if (waiting) known(ctx, item, view!!) else look(ctx, item, view)
        if (waiting && dr === LATER) { held[view] = true; return null }
        return dr
    }

    /** Stands for "not known yet" in [known]. */
    private val LATER: Drawable = android.graphics.drawable.ColorDrawable(0)

    /** Tiles drawn as their letter while [prepare] was busy, to redraw when it's done. */
    private val held = java.util.WeakHashMap<android.view.View, Boolean>()

    private fun look(ctx: Context, item: Item, view: android.view.View?): Drawable? {
        item.picture?.let { pic -> picture(item.id, pic)?.let { return it } }
        item.badge?.let { return badge(it) }
        when (val chosen = item.logo) {
            Item.NO_LOGO -> return null
            null -> {}
            else -> return Logos.drawable(ctx, chosen, view)
        }
        packageFor(item)?.let { pkg ->
            get(ctx, pkg)?.let { icon ->
                // Glass, mono and duotone draw the app's mark: make it now, in the background.
                if (IconStyle.wantsMarks) AppMarks.want(pkg, icon.full, view)
                return icon
            }
        }
        val slug = autoLogo(ctx, item) ?: return null
        return Logos.drawable(ctx, slug, view)
    }

    /** [look], from what's already known only: [LATER] where it would have to stop and find out. */
    private fun known(ctx: Context, item: Item, view: android.view.View): Drawable? {
        item.picture?.let { pic -> return pictures.get(item.id + ":" + pic.hashCode()) ?: LATER }
        item.badge?.let { return badge(it) }
        when (val chosen = item.logo) {
            Item.NO_LOGO -> return null
            null -> {}
            else -> return if (Logos.loaded) Logos.drawable(ctx, chosen, view) else LATER
        }
        val uris = item.login?.uris.orEmpty().map { it.value }
        val pkg = packageFor(item, knownOnly = true)
        if (pkg != null) {
            val c = cache.get(pkg) ?: return LATER
            if (c !== NONE) {
                val icon = c as AppIcon
                if (IconStyle.wantsMarks) AppMarks.want(pkg, icon.full, view)
                return icon
            }
        } else if (apps.isNotEmpty() && matched[item.name + "\n" + uris.joinToString("\n")] == null) return LATER
        val slug = logos[logoKey(item.name, item.card?.brand.orEmpty(), uris)] ?: return LATER
        if (slug.isEmpty()) return null
        return if (Logos.loaded) Logos.drawable(ctx, slug, view) else LATER
    }

    /** Redraws the tiles that showed their letter while [prepare] was busy. */
    private fun release() {
        if (busy > 0) return
        val vs = held.keys.toList()
        held.clear()
        for (v in vs) v.invalidate()
    }

    /** How many [prepare]s are still working in the background. */
    private var busy = 0
    /** Asked for while one was working: what to get ready next, and who to tell. */
    private var next: List<Item>? = null
    private val nextDone = ArrayList<() -> Unit>()

    private fun again(app: Context) {
        val items = next ?: return
        val tell = ArrayList(nextDone)
        next = null
        nextDone.clear()
        prepare(app, items) { for (t in tell) t() }
    }

    private fun badge(b: Badge): Drawable {
        val key = "badge:" + b.toJson().toString()
        pictures.get(key)?.let { return it }
        return BadgeDrawable(b).also { pictures.put(key, it) }
    }

    private fun picture(id: String, pic: String): Drawable? {
        val key = id + ":" + pic.hashCode()
        pictures.get(key)?.let { return it }
        val bmp = Pictures.decode(pic) ?: return null
        val dr = PictureDrawable(bmp)
        pictures.put(key, dr)
        return dr
    }

    /** The built-in logo an item gets on its own, if any (remembered until it changes). */
    fun autoLogo(ctx: Context, item: Item): String? {
        val uris = item.login?.uris.orEmpty().map { it.value }
        val brand = item.card?.brand.orEmpty()
        val key = logoKey(item.name, brand, uris)
        logos[key]?.let { return it.ifEmpty { null } }
        val slug = logoFor(ctx, item.name, brand, uris)
        logos[key] = slug ?: ""
        return slug
    }

    private fun logoKey(name: String, brand: String, uris: List<String>) = name + "\n" + brand + "\n" + uris.joinToString("\n")
    private fun logoFor(ctx: Context, name: String, brand: String, uris: List<String>): String? =
        Logos.auto(ctx, name, brand, uris.mapNotNull { Domains.hostOf(it) }.mapNotNull { Domains.registrable(it) }.distinct())

    /** Bumped on lock, so work started before it can't fill the caches after. */
    private var generation = 0

    /** True when the phone's apps haven't been read for a while (an app may have been installed since). */
    fun stale(): Boolean = System.currentTimeMillis() - readAt >= 5 * 60_000L

    /**
     * Gets the list's tiles ready in the background, so scrolling never waits on them: the phone's
     * apps (read again when [stale]), which app or logo each item goes with, the apps' icons, your
     * pictures, and the logos' shapes. Then [done] (the list redraws).
     */
    fun prepare(ctx: Context, items: List<Item>, done: () -> Unit) {
        // One at a time: asked again meanwhile (the list opening as the vault unlocks), it runs once this one is done.
        if (busy > 0) { next = items; nextDone.add(done); return }
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val gen = generation
        val reread = apps.isEmpty() || stale()
        if (reread) readAt = System.currentTimeMillis()
        val known = apps
        // What each tile needs, copied here on the main thread.
        class Want(val id: String, val name: String, val brand: String, val uris: List<String>, val logo: String?, val picture: String?)
        val wants = items.filter { it.badge == null }.map { i ->
            Want(i.id, i.name, i.card?.brand.orEmpty(), i.login?.uris.orEmpty().map { it.value }, i.logo, i.picture)
        }
        busy++
        Thread {
            try {
                val list = if (reread) readApps(app) else known
                Logos.all(app)
                val apped = HashMap<String, String>()
                val logoed = HashMap<String, String>()
                val icons = HashMap<String, Drawable?>()
                val pics = HashMap<String, Drawable>()
                val slugs = HashSet<String>()
                for (w in wants) {
                    if (w.picture != null) {
                        val key = w.id + ":" + w.picture.hashCode()
                        if (pictures.get(key) == null) Pictures.decode(w.picture)?.let { pics[key] = PictureDrawable(it) }
                        continue
                    }
                    when (w.logo) {
                        Item.NO_LOGO -> continue
                        null -> {}
                        else -> { slugs.add(w.logo); continue }
                    }
                    val saved = w.uris.mapNotNull { Domains.appPackage(it) }
                    val pkg = if (list.isEmpty()) saved.firstOrNull()
                        else saved.firstOrNull { s -> list.any { it.first == s } }
                            ?: matchFor(list, w.name, w.uris, saved).also { apped[w.name + "\n" + w.uris.joinToString("\n")] = it ?: "" }
                    val icon = pkg?.let { p ->
                        if (p !in icons) icons[p] = cache.get(p)?.let { c -> (c as? AppIcon)?.full } ?: try { app.packageManager.getApplicationIcon(p) } catch (e: Exception) { null }
                        icons[p]
                    }
                    if (icon != null) continue
                    val slug = logoFor(app, w.name, w.brand, w.uris)
                    logoed[logoKey(w.name, w.brand, w.uris)] = slug ?: ""
                    if (slug != null) slugs.add(slug)
                }
                main.post {
                    busy--
                    // Locked meanwhile: none of it is kept.
                    if (gen != generation) { release(); again(app); return@post }
                    if (reread) { apps = list; matched.clear() }
                    matched.putAll(apped)
                    logos.putAll(logoed)
                    for ((p, dr) in icons) if (cache.get(p) == null) cache.put(p, dr?.let { AppIcon(p, it) } ?: NONE)
                    for ((k, dr) in pics) pictures.put(k, dr)
                    done()
                    release()
                    Logos.want(app, slugs, done = done)
                    again(app)
                }
            } catch (e: Exception) {
                // Whatever it couldn't do, the tiles look up as they're drawn.
                main.post { busy--; done(); release(); again(app) }
            }
        }.start()
    }

    /** The installed app an item goes with (its saved app, or one named like it), as (package, name). */
    fun appOf(item: Item): Pair<String, String>? {
        val pkg = packageFor(item) ?: return null
        return pkg to (apps.firstOrNull { it.first == pkg }?.second ?: pkg)
    }

    private fun packageFor(item: Item, knownOnly: Boolean = false): String? {
        val uris = item.login?.uris.orEmpty().map { it.value }
        val saved = uris.mapNotNull { Domains.appPackage(it) }
        val list = apps
        if (list.isEmpty()) return saved.firstOrNull()
        // Its saved app, if it's on the phone; else one named like it (a saved app that's gone, Mint
        // say, may have a successor that is).
        saved.firstOrNull { s -> list.any { it.first == s } }?.let { return it }
        val key = item.name + "\n" + uris.joinToString("\n")
        matched[key]?.let { return it.ifEmpty { null } }
        if (knownOnly) return null
        val pkg = matchFor(list, item.name, uris, saved)
        matched[key] = pkg ?: ""
        return pkg
    }

    /** The app named like an item (by its sites, or its name), else its saved app. Safe off the main thread. */
    private fun matchFor(list: List<Pair<String, String>>, name: String, uris: List<String>, saved: List<String>): String? =
        AppMatch.best(list, name, uris.mapNotNull { Domains.hostOf(it) }.mapNotNull { Domains.registrable(it) }) ?: saved.firstOrNull()

    /** The phone's launchable apps as (package, name), other than Vault. Slow: call it off the main thread. */
    private fun readApps(app: Context): List<Pair<String, String>> = try {
        val pm = app.packageManager
        val launch = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(launch, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { it.first != app.packageName }
            .distinctBy { it.first }
    } catch (e: Exception) { emptyList() }

    /** The main colour of what an item's tile shows (for the glow behind its page), or null in the Letters style. */
    fun tone(ctx: Context, item: Item): Int? {
        if (IconStyle.now == IconStyle.LETTERS) return null
        val dr = forItem(ctx, item) ?: return IconStyle.tone(IconStyle.letterColor(item.name))
        if (dr is FlatArt) return dr.tone?.let { IconStyle.tone(it) }
        val key = "tone:" + (packageFor(item) ?: return null)
        val raw = tones[key] ?: (AppMarks.ready(key.removePrefix("tone:"))?.tone ?: Tone.of(dr)).also { tones[key] = it }
        return IconStyle.tone(raw)
    }
    private val tones = HashMap<String, Int>()

    /** Locked: drop what was matched and drawn (it names the vault's items). */
    fun forget() {
        generation++
        next = null
        nextDone.clear()
        readAt = 0L
        tones.clear()
        matched.clear()
        logos.clear()
        pictures.evictAll()
        cache.evictAll()
        Logos.forget()
        AppMarks.forget()
        SiteHints.forget()
    }

    fun get(ctx: Context, pkg: String): AppIcon? {
        cache.get(pkg)?.let { return if (it === NONE) null else it as AppIcon }
        val d = try { ctx.packageManager.getApplicationIcon(pkg) } catch (e: Exception) { null }
        val icon = d?.let { AppIcon(pkg, it) }
        cache.put(pkg, icon ?: NONE)
        return icon
    }
}

/**
 * Which installed app goes with a website login, for its icon. Strict, so a wrong icon is rare: the
 * app's name is the site's name ("Chase" for chase.com) or the item's name when the app's package
 * names the site too; or the app's package is the site's address backwards (com.starbucks.mobilecard
 * for starbucks.com). Only for looks: it never changes what's filled where.
 */
object AppMatch {
    private val generic = setOf("app", "apps", "mobile", "android", "www", "web", "my", "login", "account", "accounts", "online", "the", "com", "net", "org")

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    private fun words(s: String) = s.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    /** [apps] as (package, name); [domains] the item's registrable domains ("starbucks.com"). */
    fun best(apps: List<Pair<String, String>>, name: String, domains: List<String>): String? {
        val n = norm(name)
        // Named after the app's package itself ("com.xogrp.planner").
        apps.firstOrNull { it.first.equals(name.trim(), ignoreCase = true) }?.let { return it.first }
        if (domains.isEmpty()) {
            // No site (a note, a card): an app with exactly the item's name, or whose name is the
            // item's first words ("Coinbase" for "Coinbase Market"), or the other way round.
            if (n.length < 3) return null
            apps.firstOrNull { norm(it.second) == n }?.let { return it.first }
            val words = words(name)
            for (k in words.size - 1 downTo 1) {
                val lead = norm(words.take(k).joinToString(""))
                if (lead.length >= 5 && lead !in generic) apps.firstOrNull { norm(it.second) == lead }?.let { return it.first }
            }
            if (n.length >= 5) apps.firstOrNull { a -> words(a.second).let { w -> (1 until w.size).any { k -> norm(w.take(k).joinToString("")) == n } } }?.let { return it.first }
            return null
        }
        val labels = domains.map { it.substringBefore('.') }.filter { it.length >= 3 && it !in generic }.distinct()
        // The app's name is the site's name.
        for (l in labels) apps.firstOrNull { norm(it.second) == norm(l) }?.let { return it.first }
        // The site's name starts with the app's ("Planning Center" for planningcenteronline.com).
        for (l in labels) apps.firstOrNull { norm(it.second).let { a -> a.length >= 6 && norm(l).startsWith(a) } }?.let { return it.first }
        // The app's name is the item's name, and its package names the site.
        if (n.length >= 3) apps.firstOrNull { a -> norm(a.second) == n && labels.any { l -> a.first.split('.').contains(l) } }?.let { return it.first }
        // The app's package is the site's address backwards; of several, the one named most like the site.
        for (dom in domains.distinct()) {
            val rev = dom.split('.').reversed().joinToString(".")
            val hits = apps.filter { it.first == rev || it.first.startsWith("$rev.") }
            if (hits.isEmpty()) continue
            val label = norm(dom.substringBefore('.'))
            return hits.sortedWith(compareBy({ !norm(it.second).startsWith(label) && !(n.length >= 3 && norm(it.second).startsWith(n)) }, { it.second.length }))
                .first().first
        }
        return null
    }
}

/** Saving a backup copy by hand, through the system's file picker (Drive works from there too). */
object Backups {
    fun saveCopy(host: MainActivity) {
        if (Session.demo) { host.note("That's the demo vault. Lock it to back up your real one."); return }
        val name = "vault-backup-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) + ".vault"
        host.createFile(name) { uri ->
            if (uri == null) return@createFile
            try {
                val bytes = Session.backupBytes()
                host.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
                VaultApp.prefs(host).lastBackupAt = System.currentTimeMillis()
                host.note("Backup saved")
            } catch (e: Exception) {
                host.note("Couldn't save the backup")
            }
        }
    }
}
