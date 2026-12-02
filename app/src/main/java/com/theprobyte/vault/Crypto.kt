package com.theprobyte.vault

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The only crypto Vault does, all standard pieces: AES-256-GCM to seal things, Argon2id to turn the
 * master password into a key, and SecureRandom for everything random. Nothing here is home-made.
 */
object Crypto {
    val rng = SecureRandom()

    const val KEY_BYTES = 32
    const val NONCE_BYTES = 12
    private const val TAG_BITS = 128

    fun random(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }

    /** How hard the master password is to guess at: Argon2id settings, kept in the vault's header. */
    class Kdf(val memoryKiB: Int, val iterations: Int, val parallelism: Int, val salt: ByteArray) {
        companion object {
            /** 64 MiB, 3 passes, 1 lane: about half a second to a second on a recent phone. */
            fun fresh() = Kdf(64 * 1024, 3, 1, random(16))
        }
    }

    /** The master password's key. The password's bytes are wiped as soon as they're used. */
    fun passwordKey(password: CharArray, kdf: Kdf): ByteArray {
        val pw = utf8(password)
        try {
            return argon2id(pw, kdf.salt, kdf.memoryKiB, kdf.iterations, kdf.parallelism)
        } finally {
            wipe(pw)
        }
    }

    fun argon2id(
        password: ByteArray, salt: ByteArray, memoryKiB: Int, iterations: Int, parallelism: Int,
        secret: ByteArray? = null, associated: ByteArray? = null, length: Int = KEY_BYTES,
    ): ByteArray {
        val b = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withMemoryAsKB(memoryKiB)
            .withIterations(iterations)
            .withParallelism(parallelism)
            .withSalt(salt)
        if (secret != null) b.withSecret(secret)
        if (associated != null) b.withAdditional(associated)
        val gen = Argon2BytesGenerator()
        gen.init(b.build())
        val out = ByteArray(length)
        gen.generateBytes(password, out)
        return out
    }

    /** Seals [plain] with a fresh random nonce. Result: nonce ‖ ciphertext ‖ tag. */
    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray? = null): ByteArray {
        val nonce = random(NONCE_BYTES)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        if (aad != null) c.updateAAD(aad)
        val ct = c.doFinal(plain)
        return nonce + ct
    }

    /** Opens what [seal] made. Throws (AEADBadTagException) if the key is wrong or a single byte changed. */
    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray? = null): ByteArray {
        require(sealed.size >= NONCE_BYTES + TAG_BITS / 8) { "too short" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_BYTES))
        if (aad != null) c.updateAAD(aad)
        return c.doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
    }

    fun wipe(b: ByteArray?) { b?.fill(0) }
    fun wipe(c: CharArray?) { c?.fill('\u0000') }

    /** UTF-8 bytes of a password without making a String of it. */
    fun utf8(chars: CharArray): ByteArray {
        val bb: ByteBuffer = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars))
        val out = ByteArray(bb.remaining())
        bb.get(out)
        if (bb.hasArray()) bb.array().fill(0)
        return out
    }
}
