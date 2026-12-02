package com.theprobyte.vault

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.LruCache

/**
 * The real icons of apps on this phone, for app logins (androidapp://…). Read from the phone itself,
 * no internet. Kept in a small cache so scrolling the list doesn't load them again.
 */
object AppIcons {
    private val cache = LruCache<String, Any>(200)
    private val NONE = Any()

    fun forItem(ctx: Context, item: Item): Drawable? {
        val pkg = item.login?.uris?.firstNotNullOfOrNull { Domains.appPackage(it.value) } ?: return null
        return get(ctx, pkg)
    }

    fun get(ctx: Context, pkg: String): Drawable? {
        cache.get(pkg)?.let { return if (it === NONE) null else it as Drawable }
        val d = try { ctx.packageManager.getApplicationIcon(pkg) } catch (e: Exception) { null }
        cache.put(pkg, d ?: NONE)
        return d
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
