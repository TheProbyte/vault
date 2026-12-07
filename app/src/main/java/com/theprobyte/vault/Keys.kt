package com.theprobyte.vault

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keys that live in the phone's secure hardware (Android Keystore) and never leave it.
 *
 * The fingerprint key wraps a second copy of the vault key. It only works inside a fingerprint prompt,
 * and adding a new fingerprint destroys it, so Vault falls back to the master password.
 *
 * The index key needs no fingerprint: it seals the small list autofill uses to find matches while
 * Vault is locked (names, usernames and sites; never passwords, notes or codes), so the file is useless
 * off this phone. Both keys only work while the phone itself is unlocked.
 */
object Keys {
    private const val BIO = "vault.bio.v1"
    private const val INDEX = "vault.index.v2"
    private const val OLD_INDEX = "vault.index.v1"
    private const val GCM = "AES/GCM/NoPadding"

    private fun store(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** Fingerprint (or strong face unlock) is set up and usable. */
    fun bioReady(ctx: Context): Boolean {
        val bm = ctx.getSystemService(BiometricManager::class.java) ?: return false
        return bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
    }

    private fun spec(alias: String, bio: Boolean, strongBox: Boolean): KeyGenParameterSpec {
        val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setIsStrongBoxBacked(strongBox)
            .setUnlockedDeviceRequired(true)
        if (bio) {
            b.setUserAuthenticationRequired(true)
            b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            b.setInvalidatedByBiometricEnrollment(true)
        }
        return b.build()
    }

    private fun generate(ctx: Context, alias: String, bio: Boolean, strongBox: Boolean = true): SecretKey {
        val strong = strongBox && ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        if (strong) {
            try {
                val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                g.init(spec(alias, bio, true))
                return g.generateKey()
            } catch (e: StrongBoxUnavailableException) {
                // fall through to the regular secure hardware
            } catch (e: java.security.ProviderException) {
            }
        }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(spec(alias, bio, false))
        return g.generateKey()
    }

    // ---- Fingerprint key ----

    /** A fresh fingerprint key, ready to wrap the vault key once the prompt passes. */
    fun bioEncryptCipher(ctx: Context): Cipher {
        deleteBio()
        val key = generate(ctx, BIO, bio = true)
        return Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, key) }
    }

    /**
     * The cipher the fingerprint prompt unlocks, for the wrapped copy saved in the vault ([wrapped] = IV ‖
     * ciphertext). Null when the key is gone, for example after a new fingerprint was added.
     */
    fun bioDecryptCipher(wrapped: ByteArray): Cipher? {
        val key = store().getKey(BIO, null) as? SecretKey ?: return null
        return try {
            Cipher.getInstance(GCM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, wrapped, 0, 12)) }
        } catch (e: KeyPermanentlyInvalidatedException) {
            deleteBio()
            null
        }
    }

    fun wrapWithBio(cipher: Cipher, vaultKey: ByteArray): ByteArray = cipher.iv + cipher.doFinal(vaultKey)

    fun unwrapWithBio(cipher: Cipher, wrapped: ByteArray): ByteArray = cipher.doFinal(wrapped, 12, wrapped.size - 12)

    fun deleteBio() {
        try { store().deleteEntry(BIO) } catch (e: Exception) {}
    }

    // ---- Index key ----

    private fun indexKey(ctx: Context): SecretKey {
        val ks = store()
        (ks.getKey(INDEX, null) as? SecretKey)?.let { return it }
        try { ks.deleteEntry(OLD_INDEX) } catch (e: Exception) {}
        return generate(ctx, INDEX, bio = false)
    }

    private fun seal(key: SecretKey, plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(GCM)
        c.init(Cipher.ENCRYPT_MODE, key)
        return c.iv + c.doFinal(plain)
    }

    /**
     * Seals the list autofill reads while Vault is locked. If the key stopped working (the screen lock
     * changed, or the secure chip turned it away), a new one takes its place: the list is rebuilt from the
     * open vault every time, so nothing is lost. First in the secure chip again, then in the phone's
     * regular secure hardware. [trouble] hears what went wrong with the old key.
     */
    fun sealIndex(ctx: Context, plain: ByteArray, trouble: (Exception) -> Unit = {}): ByteArray {
        try {
            return seal(indexKey(ctx), plain)
        } catch (e: Exception) {
            trouble(e)
        }
        var last: Exception? = null
        for (strongBox in listOf(true, false)) {
            try { store().deleteEntry(INDEX) } catch (e: Exception) {}
            try {
                return seal(generate(ctx, INDEX, bio = false, strongBox = strongBox), plain)
            } catch (e: Exception) {
                last = e
            }
        }
        throw last!!
    }

    /** No index key yet (or it was lost): nothing sealed can be opened until Vault is unlocked again. */
    class NoIndexKey : Exception()

    /** Opens the sealed list. Never makes a key: autofill must answer fast, and a new key opens nothing. */
    fun openIndex(sealed: ByteArray): ByteArray {
        val key = store().getKey(INDEX, null) as? SecretKey ?: throw NoIndexKey()
        val c = Cipher.getInstance(GCM)
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12))
        return c.doFinal(sealed, 12, sealed.size - 12)
    }
}

/** An app's signing certificates, so a sideloaded look-alike with the same package name can't get a login. */
object AppCerts {
    /** SHA-256 (hex) of every certificate the app is or was signed with; the newest first. */
    fun of(ctx: Context, pkg: String): List<String> {
        return try {
            val pi = ctx.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            val si = pi.signingInfo ?: return emptyList()
            val certs = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
            certs.map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.reversed()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /** Preinstalled on the phone, or installed from Google Play (not sideloaded from somewhere unknown). */
    fun fromTrustedSource(ctx: Context, pkg: String): Boolean = try {
        val ai = ctx.packageManager.getApplicationInfo(pkg, 0)
        val system = (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
        system || installer(ctx, pkg) == PLAY
    } catch (e: Exception) {
        false
    }

    const val PLAY = "com.android.vending"

    fun installer(ctx: Context, pkg: String): String? = try {
        ctx.packageManager.getInstallSourceInfo(pkg).installingPackageName
    } catch (e: Exception) {
        null
    }

    /** Where an app came from, in words: "Google Play", "preinstalled", or the installer's name. */
    fun sourceWords(ctx: Context, pkg: String): String {
        val pm = ctx.packageManager
        return try {
            val ai = pm.getApplicationInfo(pkg, 0)
            if ((ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) return "preinstalled on this phone"
            when (val i = installer(ctx, pkg)) {
                PLAY -> "installed from Google Play"
                null -> "installed from a file, not an app store"
                else -> "installed by " + try { pm.getApplicationLabel(pm.getApplicationInfo(i, 0)).toString() } catch (e: Exception) { i }
            }
        } catch (e: Exception) {
            "not found on this phone"
        }
    }
}
