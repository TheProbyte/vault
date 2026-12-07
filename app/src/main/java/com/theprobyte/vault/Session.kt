package com.theprobyte.vault

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.crypto.Cipher

/**
 * The open vault, while it's open. Unlocking puts the vault key and the items in memory; locking
 * overwrites the key bytes and lets the items go. Every save writes the whole file (temp file, then
 * rename) and refreshes the autofill index.
 */
object Session {
    private var file: VaultFile? = null
    private var key: ByteArray? = null
    var data: VaultData? = null
        private set

    /** Goes up on every change, so screens know to re-read. */
    var version = 0
        private set

    private val listeners = ArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private val lockLater = Runnable { appContext?.let { lock(it) } }

    val unlocked get() = key != null && data != null

    /** The demo vault is open: made-up items in memory only. Nothing is read from or written to disk. */
    var demo = false
        private set

    /** Opens the demo vault (locking the real one first). Screenshots are allowed while it's open. */
    fun openDemo(ctx: Context) {
        lock(ctx)
        appContext = ctx.applicationContext
        demo = true
        key = Crypto.random(Crypto.KEY_BYTES)
        data = DemoData.make()
        changed()
    }

    fun vaultFile(ctx: Context) = File(ctx.noBackupFilesDir, "vault.bin")
    fun exists(ctx: Context) = vaultFile(ctx).exists()

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    private fun changed() {
        version++
        for (l in listeners.toList()) l()
    }

    // ---- Writing ----

    /**
     * Saves reach the disk here, one at a time and in the order they were made, so a save never holds
     * up what's moving on screen (a copy's "Copied", a swipe settling). What's written is already
     * encrypted; the autofill index is sealed here, and its plain bytes wiped once it is.
     */
    private val disk = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "vault-disk") }
    /** On the main thread, when a save couldn't be written (the next save writes everything again). */
    var onWriteFailed: (() -> Unit)? = null

    /** Waits for saves still on their way to disk, before the file is read back or written another way. */
    fun drain() {
        try { disk.submit {}.get(10, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) {}
    }

    private fun writeLater(ctx: Context, bytes: ByteArray) {
        val app = ctx.applicationContext
        disk.execute {
            try { VaultFile.writeAtomic(vaultFile(app), bytes) } catch (e: Exception) { main.post { onWriteFailed?.invoke() } }
        }
    }

    /** Writes now, after any saves still on their way (making, restoring, rekeying, fingerprint changes). */
    private fun writeNow(ctx: Context, bytes: ByteArray) {
        drain()
        VaultFile.writeAtomic(vaultFile(ctx), bytes)
    }

    /** The file as it is on disk (to see whether a fingerprint key is saved, and its settings). */
    fun onDisk(ctx: Context): VaultFile {
        drain()
        return VaultFile.decode(vaultFile(ctx).readBytes())
    }

    fun hasBio(ctx: Context): Boolean = try { onDisk(ctx).bioWrapped != null } catch (e: Exception) { false }

    private fun onMain(f: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) f() else main.post(f)
    }

    // ---- Opening ----

    /** Makes a brand-new, empty vault. Slow (Argon2id): call off the main thread. */
    fun create(ctx: Context, password: CharArray) {
        val (f, k) = VaultFile.create(password, VaultData().toBytes())
        writeNow(ctx, f.encode())
        Keys.deleteBio()
        open(ctx, f, k)
    }

    /** Puts a backup in place of the vault (first run, or after losing the phone). Slow: off the main thread. */
    fun restore(ctx: Context, backup: ByteArray, password: CharArray) {
        val f = VaultFile.decode(backup)
        val k = f.unlockWithPassword(password)
        f.readItems(k) // must open before it replaces anything
        // A backup made with weaker settings gets today's, so the vault on the phone is never weaker.
        val clean = if (VaultFile.weak(f.kdf)) VaultFile.rewrap(f, k, password, null) else f.backup(k)
        writeNow(ctx, clean.encode())
        Keys.deleteBio()
        open(ctx, clean, k)
    }

    /** Slow (Argon2id): call off the main thread. Throws [VaultFile.WrongPassword] or [VaultFile.Damaged]. */
    fun unlockWithPassword(ctx: Context, password: CharArray) {
        var f = onDisk(ctx)
        val k = f.unlockWithPassword(password)
        if (VaultFile.weak(f.kdf)) {
            f = VaultFile.rewrap(f, k, password, f.bioWrapped)
            writeNow(ctx, f.encode())
        }
        open(ctx, f, k)
    }

    /** Is this the master password? Slow (Argon2id): off the main thread. Changes nothing. */
    fun checkPassword(ctx: Context, password: CharArray): Boolean = try {
        Crypto.wipe(onDisk(ctx).unlockWithPassword(password))
        true
    } catch (e: VaultFile.WrongPassword) {
        false
    }

    /** The cipher to hand to the fingerprint prompt, or null when there's no usable fingerprint key. */
    fun bioUnlockCipher(ctx: Context): Cipher? {
        val f = try { onDisk(ctx) } catch (e: Exception) { return null }
        val w = f.bioWrapped ?: return null
        val c = Keys.bioDecryptCipher(w)
        if (c == null) {
            // The key was destroyed (a new fingerprint was added): forget the wrapped copy.
            forgetBio(ctx)
        }
        return c
    }

    /** After the fingerprint prompt passed. */
    fun unlockWithBio(ctx: Context, cipher: Cipher) {
        val f = onDisk(ctx)
        val k = Keys.unwrapWithBio(cipher, f.bioWrapped ?: throw IllegalStateException("no fingerprint key"))
        open(ctx, f, k)
    }

    private fun open(ctx: Context, f: VaultFile, k: ByteArray) {
        val json = f.readItems(k)
        val d = try { VaultData.fromBytes(json) } finally { Crypto.wipe(json) }
        onMain {
            appContext = ctx.applicationContext
            file = f
            key?.let { Crypto.wipe(it) }
            key = k
            data = d
            var dirty = d.purgeTrash()
            // App logins that came in as android://hash@package (from Google) become androidapp://package.
            for (i in d.items) i.login?.uris?.let { us ->
                for ((n, u) in us.withIndex()) Domains.fromGoogleAndroid(u.value)?.let { fixed -> us[n] = fixed; dirty = true }
            }
            if (dirty) save(ctx)
            // A fingerprint copy whose key was destroyed (a new fingerprint was added) is dropped now.
            if (f.bioWrapped != null && Keys.bioDecryptCipher(f.bioWrapped) == null) disableBio(ctx)
            writeIndex(ctx)
            changed()
        }
    }

    // ---- Changing ----

    fun save(ctx: Context) {
        if (demo) { changed(); return }
        val f = file ?: return
        val k = key ?: return
        val d = data ?: return
        val json = d.toBytes()
        val nf = try { f.withItems(k, json) } finally { Crypto.wipe(json) }
        file = nf
        writeLater(ctx, nf.encode())
        writeIndex(ctx)
        AutoBackup.soon(ctx)
        changed()
    }

    /**
     * Saves without telling the screens (for small things like "last used"), so nothing on screen jumps.
     * Screens notice next time they come back into view.
     */
    fun saveQuiet(ctx: Context) {
        if (demo) { version++; return }
        val f = file ?: return
        val k = key ?: return
        val d = data ?: return
        val json = d.toBytes()
        val nf = try { f.withItems(k, json) } finally { Crypto.wipe(json) }
        file = nf
        writeLater(ctx, nf.encode())
        version++
    }

    /** An item was copied or filled: it moves into "Recent". */
    fun used(ctx: Context, item: Item) {
        item.touch()
        try { saveQuiet(ctx) } catch (e: Exception) {}
    }

    /** Wraps the vault key with the fingerprint key the prompt just unlocked. */
    fun enableBio(ctx: Context, encrypt: Cipher) {
        val f = file ?: return
        val k = key ?: return
        val wrapped = Keys.wrapWithBio(encrypt, k)
        val nf = f.withBio(k, wrapped)
        writeNow(ctx, nf.encode())
        file = nf
        changed()
    }

    fun disableBio(ctx: Context) {
        val f = file ?: return
        val k = key ?: return
        Keys.deleteBio()
        val nf = f.withBio(k, null)
        writeNow(ctx, nf.encode())
        file = nf
        changed()
    }

    /** Drops a fingerprint copy whose key is gone. Needs the vault key, so while locked it waits for the next unlock. */
    private fun forgetBio(ctx: Context) {
        if (unlocked) disableBio(ctx)
    }

    /**
     * Checks the old password, then makes a new vault key and re-seals everything under the new password.
     * Fingerprint unlock is turned off (it wrapped the old key) until the next fingerprint prompt.
     * Slow: off the main thread.
     */
    fun changePassword(ctx: Context, old: CharArray, new: CharArray) {
        val f = file ?: throw IllegalStateException("locked")
        val k = key ?: throw IllegalStateException("locked")
        val check = f.unlockWithPassword(old)
        Crypto.wipe(check)
        val (nf, nk) = VaultFile.rekey(f, k, new)
        writeNow(ctx, nf.encode())
        Keys.deleteBio()
        onMain {
            file = nf
            key?.let { Crypto.wipe(it) }
            key = nk
            writeIndex(ctx)
            changed()
        }
    }

    /** The backup copy: no fingerprint key, opens anywhere with the master password. */
    fun backupBytes(): ByteArray {
        val f = file ?: throw IllegalStateException("locked")
        val k = key ?: throw IllegalStateException("locked")
        return f.backup(k).encode()
    }

    // ---- Locking ----

    fun lock(ctx: Context) {
        main.removeCallbacks(lockLater)
        if (key == null && data == null) return
        AutoBackup.flush(ctx)
        key?.let { Crypto.wipe(it) }
        key = null
        data = null
        file = null
        demo = false
        leftAt = 0
        VaultApp.prefs(ctx).allowScreenshots = false
        Clip.wipe(ctx)
        AppIcons.forget()
        changed()
    }

    private var leftAt = 0L
    /** Time the phone had spent asleep when Vault went out of sight. */
    private var sleptAt = 0L
    private fun slept() = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()

    /**
     * Locks if the time ran out while Vault was paused, or if the phone slept since Vault was last in
     * sight (it only sleeps with the screen off, and screen off always locks). Run before anything is
     * shown or filled, because Android can hold back both the timer and the screen-off notice.
     */
    fun checkExpiry(ctx: Context) {
        if (!unlocked || leftAt == 0L) return
        val after = VaultApp.prefs(ctx).lockAfterSec
        val timeUp = after >= 0 && SystemClock.elapsedRealtime() - leftAt >= after * 1000L
        val sleptSince = slept() - sleptAt > 2000
        if (timeUp || sleptSince) lock(ctx)
    }

    /** Vault went out of sight (the app, or the fill screen). Locks after the chosen time. */
    fun left(ctx: Context) {
        appContext = ctx.applicationContext
        leftAt = SystemClock.elapsedRealtime()
        sleptAt = slept()
        main.removeCallbacks(lockLater)
        if (!unlocked) return
        val after = VaultApp.prefs(ctx).lockAfterSec
        when {
            after == 0 -> lock(ctx)
            after > 0 -> main.postDelayed(lockLater, after * 1000L)
        }
    }

    /** Vault is back in sight: lock first if the time ran out while the process was frozen. */
    fun returned(ctx: Context) {
        main.removeCallbacks(lockLater)
        checkExpiry(ctx)
        leftAt = 0
    }

    // ---- The autofill index ----

    fun indexFile(ctx: Context) = File(ctx.noBackupFilesDir, "fill-index.bin")

    /** Rewrites the small sealed list autofill reads while locked: names, usernames and sites. No passwords. */
    fun writeIndex(ctx: Context) {
        if (demo) return
        val d = data ?: return
        val f = indexFile(ctx)
        if (VaultApp.prefs(ctx).hideSitesWhenLocked) {
            FillStatus.sealed = null
            disk.execute { f.delete() }
            return
        }
        val arr = JSONArray()
        for (i in d.live()) {
            val l = i.login ?: continue
            if (l.uris.isEmpty() && l.passkeys.isEmpty()) continue
            val ua = JSONArray()
            for (u in l.uris) {
                val uo = JSONObject().put("v", u.value).put("m", u.match.name)
                u.certPin?.let { uo.put("c", it) }
                ua.put(uo)
            }
            // Passkeys: only which site and account, never the key.
            val pa = JSONArray()
            for (p in l.passkeys) pa.put(JSONObject().put("rp", p.optString("rpId")).put("user", p.optString("userName")).put("cred", p.optString("credentialId")))
            arr.put(JSONObject().put("id", i.id).put("name", i.name).put("user", l.username).put("uris", ua)
                .put("totp", l.totp.isNotEmpty()).put("pk", pa))
        }
        val count = arr.length()
        val plain = arr.toString().toByteArray()
        val app = ctx.applicationContext
        disk.execute {
            var trouble: String? = null
            FillStatus.sealed = try {
                VaultFile.writeAtomic(f, Keys.sealIndex(app, plain) { trouble = FillStatus.kind(it) })
                FillStatus.Note(true, count, trouble)
            } catch (e: Exception) {
                f.delete()
                FillStatus.Note(false, count, FillStatus.kind(e))
            } finally {
                Crypto.wipe(plain)
            }
        }
    }

    class PasskeyMeta(val rpId: String, val user: String, val credentialId: String)
    class IndexEntry(val id: String, val name: String, val user: String, val uris: List<LoginUri>, val hasTotp: Boolean,
                     val passkeys: List<PasskeyMeta> = emptyList())

    /** What autofill can see while locked. Empty when there's no index (or sites are hidden). */
    fun readIndex(ctx: Context): List<IndexEntry> {
        // The demo's made-up logins are never offered to other apps.
        if (demo) return emptyList()
        if (unlocked) {
            return data!!.live().filter { it.login != null && (it.login!!.uris.isNotEmpty() || it.login!!.passkeys.isNotEmpty()) }.map {
                IndexEntry(it.id, it.name, it.username, it.login!!.uris, it.login!!.totp.isNotEmpty(),
                    it.login!!.passkeys.map { p -> PasskeyMeta(p.optString("rpId"), p.optString("userName"), p.optString("credentialId")) })
            }
        }
        val f = indexFile(ctx)
        if (VaultApp.prefs(ctx).hideSitesWhenLocked) { FillStatus.read = "sites are hidden until unlocked"; return emptyList() }
        if (!f.exists()) { FillStatus.read = "no list was saved for it"; return emptyList() }
        val arr = try {
            JSONArray(String(Keys.openIndex(f.readBytes())))
        } catch (e: Exception) {
            FillStatus.read = "its list couldn't be opened (${FillStatus.kind(e)})"
            return emptyList()
        }
        // One odd entry leaves out that login, not every other one.
        val out = (0 until arr.length()).mapNotNull { n ->
            try {
                val o = arr.getJSONObject(n)
                val ua = o.getJSONArray("uris")
                val uris = (0 until ua.length()).map { k ->
                    val u = ua.getJSONObject(k)
                    LoginUri(u.getString("v"), Item.enumOr(u.optString("m"), Match.BASE), u.optString("c").ifEmpty { null })
                }
                val pa = o.optJSONArray("pk")
                val pks = if (pa == null) emptyList() else (0 until pa.length()).map { k ->
                    val p = pa.getJSONObject(k)
                    PasskeyMeta(p.optString("rp"), p.optString("user"), p.optString("cred"))
                }
                IndexEntry(o.getString("id"), o.optString("name"), o.optString("user"), uris, o.optBoolean("totp"), pks)
            } catch (e: Exception) {
                null
            }
        }
        FillStatus.read = if (out.size == arr.length()) "its list had ${out.size} logins" else "its list had ${out.size} of ${arr.length()} logins readable"
        return out
    }
}
