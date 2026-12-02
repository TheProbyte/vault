package com.theprobyte.vault

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.LruCache

/**
 * The real icons of apps on this phone, read from the phone itself (no internet). An app login
 * (androidapp://…) shows its app's icon; a website login shows the icon of the matching app if it's
 * installed (instagram.com → Instagram, starbucks.com → Starbucks), found by [AppMatch]. Kept in small
 * caches so scrolling the list doesn't look them up again.
 */
object AppIcons {
    private val cache = LruCache<String, Any>(200)
    private val NONE = Any()

    /** The phone's launchable apps (package, name), read once in the background by [warm]. */
    @Volatile private var apps: List<Pair<String, String>> = emptyList()
    @Volatile private var readAt = 0L
    private val matched = HashMap<String, String>()

    fun forItem(ctx: Context, item: Item): Drawable? {
        val pkg = packageFor(item) ?: return null
        return get(ctx, pkg)
    }

    private fun packageFor(item: Item): String? {
        val uris = item.login?.uris.orEmpty().map { it.value }
        uris.firstNotNullOfOrNull { Domains.appPackage(it) }?.let { return it }
        val list = apps
        if (list.isEmpty()) return null
        val key = item.name + "\n" + uris.joinToString("\n")
        matched[key]?.let { return it.ifEmpty { null } }
        val hosts = uris.mapNotNull { Domains.hostOf(it) }
        val pkg = AppMatch.best(list, item.name, hosts.mapNotNull { Domains.registrable(it) })
        matched[key] = pkg ?: ""
        return pkg
    }

    /** Reads the list of apps in the background (again after a while, for apps installed since), then [done]. */
    fun warm(ctx: Context, done: () -> Unit) {
        val now = System.currentTimeMillis()
        if (now - readAt < 5 * 60_000L) return
        readAt = now
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            val list = try {
                val pm = app.packageManager
                val launch = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(launch, 0)
                    .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                    .filter { it.first != app.packageName }
                    .distinctBy { it.first }
            } catch (e: Exception) { emptyList() }
            main.post {
                apps = list
                matched.clear()
                done()
            }
        }.start()
    }

    /** Locked: drop what was matched (it names the vault's items). */
    fun forget() = matched.clear()

    fun get(ctx: Context, pkg: String): Drawable? {
        cache.get(pkg)?.let { return if (it === NONE) null else it as Drawable }
        val d = try { ctx.packageManager.getApplicationIcon(pkg) } catch (e: Exception) { null }
        cache.put(pkg, d ?: NONE)
        return d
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

    /** [apps] as (package, name); [domains] the item's registrable domains ("starbucks.com"). */
    fun best(apps: List<Pair<String, String>>, name: String, domains: List<String>): String? {
        val n = norm(name)
        if (domains.isEmpty()) {
            // No site (a note, a card): only an app with exactly the item's name.
            if (n.length < 3) return null
            return apps.firstOrNull { norm(it.second) == n }?.first
        }
        val labels = domains.map { it.substringBefore('.') }.filter { it.length >= 3 && it !in generic }.distinct()
        // The app's name is the site's name.
        for (l in labels) apps.firstOrNull { norm(it.second) == norm(l) }?.let { return it.first }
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
