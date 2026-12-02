package com.theprobyte.vault

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import javax.crypto.AEADBadTagException

/**
 * The vault on disk: one file. A small header (format version, Argon2 settings, salt, the vault key
 * wrapped by the master password, and optionally a second copy wrapped by the fingerprint key), then
 * one AES-GCM blob of the items as JSON. The header is the blob's associated data, so changing any
 * byte of either makes the vault refuse to open rather than open wrong.
 *
 * A backup (.vault) is the same file without the fingerprint copy, which only works on this phone.
 */
class VaultFile(
    val kdf: Crypto.Kdf,
    /** The vault key sealed with the master password's key. */
    val passwordWrapped: ByteArray,
    /** The vault key sealed by the Keystore fingerprint key (its IV first), or null. */
    val bioWrapped: ByteArray?,
    /** The items: nonce ‖ AES-GCM(JSON) with the header as associated data. */
    val body: ByteArray,
) {
    class WrongPassword : Exception("wrong password")
    class Damaged(cause: Throwable? = null) : Exception("this vault is damaged", cause)

    fun header(): ByteArray = header(kdf, passwordWrapped, bioWrapped)

    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        val h = header()
        out.write(h)
        out.write(body)
        return out.toByteArray()
    }

    /** Unwraps the vault key with the master password. Slow on purpose (Argon2id). */
    fun unlockWithPassword(password: CharArray): ByteArray {
        val pk = Crypto.passwordKey(password, kdf)
        try {
            return Crypto.open(pk, passwordWrapped, PW_AAD)
        } catch (e: AEADBadTagException) {
            throw WrongPassword()
        } finally {
            Crypto.wipe(pk)
        }
    }

    /** The items' JSON. Throws [Damaged] if the file was changed or cut short. */
    fun readItems(vaultKey: ByteArray): ByteArray = try {
        Crypto.open(vaultKey, body, header())
    } catch (e: Exception) {
        throw Damaged(e)
    }

    /** The same vault with new items, sealed with a fresh nonce. */
    fun withItems(vaultKey: ByteArray, json: ByteArray): VaultFile =
        VaultFile(kdf, passwordWrapped, bioWrapped, Crypto.seal(vaultKey, json, header(kdf, passwordWrapped, bioWrapped)))

    /** A copy with a different fingerprint key (or none), re-sealed because the header changed. */
    fun withBio(vaultKey: ByteArray, bio: ByteArray?): VaultFile {
        val json = readItems(vaultKey)
        try {
            return VaultFile(kdf, passwordWrapped, bio, Crypto.seal(vaultKey, json, header(kdf, passwordWrapped, bio)))
        } finally {
            Crypto.wipe(json)
        }
    }

    /** The backup copy: no fingerprint key, so it opens anywhere with the master password and nowhere without it. */
    fun backup(vaultKey: ByteArray): VaultFile = withBio(vaultKey, null)

    companion object {
        private val MAGIC = byteArrayOf('V'.code.toByte(), 'L'.code.toByte(), 'T'.code.toByte(), '1'.code.toByte())
        const val FORMAT = 1
        val PW_AAD = "vault-key/password".toByteArray()

        /** A brand-new vault: a random vault key, wrapped by the master password. Returns the file and the key. */
        fun create(password: CharArray, json: ByteArray, kdf: Crypto.Kdf = Crypto.Kdf.fresh()): Pair<VaultFile, ByteArray> {
            val vaultKey = Crypto.random(Crypto.KEY_BYTES)
            val pk = Crypto.passwordKey(password, kdf)
            try {
                val wrapped = Crypto.seal(pk, vaultKey, PW_AAD)
                val body = Crypto.seal(vaultKey, json, header(kdf, wrapped, null))
                return VaultFile(kdf, wrapped, null, body) to vaultKey
            } finally {
                Crypto.wipe(pk)
            }
        }

        /**
         * A new master password with a brand-new vault key: the items are re-sealed, so an old backup
         * plus the old password can't open anything saved from now on. The fingerprint copy is dropped
         * (it wrapped the old key) and made again by the next fingerprint prompt.
         */
        fun rekey(old: VaultFile, oldKey: ByteArray, newPassword: CharArray): Pair<VaultFile, ByteArray> {
            val json = old.readItems(oldKey)
            try {
                return create(newPassword, json)
            } finally {
                Crypto.wipe(json)
            }
        }

        /** Below these, a vault (or a backup) is re-wrapped with today's settings the next time it's opened. */
        fun weak(k: Crypto.Kdf) = k.memoryKiB < 64 * 1024 || k.iterations < 3

        /** A new master password: same vault key and items, new salt and wrapping. */
        fun rewrap(old: VaultFile, vaultKey: ByteArray, newPassword: CharArray, bio: ByteArray?): VaultFile {
            val kdf = Crypto.Kdf.fresh()
            val pk = Crypto.passwordKey(newPassword, kdf)
            val json = old.readItems(vaultKey)
            try {
                val wrapped = Crypto.seal(pk, vaultKey, PW_AAD)
                return VaultFile(kdf, wrapped, bio, Crypto.seal(vaultKey, json, header(kdf, wrapped, bio)))
            } finally {
                Crypto.wipe(pk); Crypto.wipe(json)
            }
        }

        fun header(kdf: Crypto.Kdf, pw: ByteArray, bio: ByteArray?): ByteArray {
            val bo = ByteArrayOutputStream()
            val o = DataOutputStream(bo)
            o.write(MAGIC)
            o.writeByte(FORMAT)
            o.writeInt(kdf.memoryKiB)
            o.writeInt(kdf.iterations)
            o.writeByte(kdf.parallelism)
            o.writeByte(kdf.salt.size)
            o.write(kdf.salt)
            o.writeShort(pw.size)
            o.write(pw)
            o.writeShort(bio?.size ?: 0)
            if (bio != null) o.write(bio)
            o.flush()
            return bo.toByteArray()
        }

        fun decode(bytes: ByteArray): VaultFile {
            try {
                val i = DataInputStream(bytes.inputStream())
                val magic = ByteArray(4)
                i.readFully(magic)
                if (!magic.contentEquals(MAGIC)) throw Damaged()
                val format = i.readUnsignedByte()
                if (format != FORMAT) throw Damaged()
                val mem = i.readInt()
                val it = i.readInt()
                val par = i.readUnsignedByte()
                if (mem < 8 || mem > 4 * 1024 * 1024 || it < 1 || it > 100 || par < 1) throw Damaged()
                val salt = ByteArray(i.readUnsignedByte()).also { s -> i.readFully(s) }
                val pw = ByteArray(i.readUnsignedShort()).also { s -> i.readFully(s) }
                val bioLen = i.readUnsignedShort()
                val bio = if (bioLen == 0) null else ByteArray(bioLen).also { s -> i.readFully(s) }
                val body = i.readBytes()
                if (body.size < Crypto.NONCE_BYTES + 16) throw Damaged()
                return VaultFile(Crypto.Kdf(mem, it, par, salt), pw, bio, body)
            } catch (e: Damaged) {
                throw e
            } catch (e: Exception) {
                throw Damaged(e)
            }
        }

        /** Writes to a temporary file, then renames it over the old one: a crash never leaves half a vault. */
        fun writeAtomic(target: File, bytes: ByteArray) {
            val tmp = File(target.parentFile, target.name + ".tmp")
            FileOutputStream(tmp).use { o ->
                o.write(bytes)
                o.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                throw java.io.IOException("Couldn't save the vault")
            }
        }
    }
}
