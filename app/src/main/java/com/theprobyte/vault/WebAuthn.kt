package com.theprobyte.vault

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.UUID

/**
 * Passkeys, the standard way (WebAuthn): an EC P-256 key pair per passkey, made on the phone and kept
 * inside the encrypted vault (so backups carry it), "none" attestation, and ES256 signatures. Stored
 * in Bitwarden's shape (login.passkeys), so imported passkeys work and an export could go back.
 */
object WebAuthn {
    /** Up, verified, backup-eligible, backed up; plus "attested data follows" when creating. */
    const val FLAGS_GET = 0x01 or 0x04 or 0x08 or 0x10
    const val FLAGS_CREATE = FLAGS_GET or 0x40
    /** Vault doesn't claim a make or model. */
    val AAGUID = ByteArray(16)

    // ---- Base64url ----

    fun b64url(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun unb64(s: String): ByteArray {
        val t = s.trim().replace('+', '-').replace('/', '_').trimEnd('=')
        return Base64.getUrlDecoder().decode(t)
    }

    fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    // ---- A stored passkey ----

    class Passkey(val json: JSONObject) {
        val rpId get() = json.optString("rpId")
        val rpName get() = json.optString("rpName").ifEmpty { rpId }
        val userName get() = json.optString("userName")
        val userDisplayName get() = json.optString("userDisplayName")
        val credentialIdText get() = json.optString("credentialId")
        /** The raw credential id: Bitwarden keeps it as a UUID's 16 bytes, written as the UUID. */
        val credentialId: ByteArray get() = idBytes(credentialIdText)
        val userHandle: ByteArray get() = try { unb64(json.optString("userHandle")) } catch (e: Exception) { ByteArray(0) }
        fun privateKey(): PrivateKey =
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(unb64(json.getString("keyValue"))))
    }

    fun idBytes(text: String): ByteArray = try {
        val u = UUID.fromString(text)
        java.nio.ByteBuffer.allocate(16).putLong(u.mostSignificantBits).putLong(u.leastSignificantBits).array()
    } catch (e: Exception) {
        unb64(text)
    }

    fun idText(raw: ByteArray): String = if (raw.size == 16) {
        val bb = java.nio.ByteBuffer.wrap(raw)
        UUID(bb.long, bb.long).toString()
    } else b64url(raw)

    // ---- Making one ----

    class Made(val passkey: Passkey, val publicKey: ECPublicKey)

    fun make(rpId: String, rpName: String, userHandle: ByteArray, userName: String, displayName: String, now: Long = System.currentTimeMillis()): Made {
        val g = KeyPairGenerator.getInstance("EC")
        g.initialize(ECGenParameterSpec("secp256r1"), Crypto.rng)
        val kp = g.generateKeyPair()
        val id = UUID.randomUUID().toString()
        val o = JSONObject()
            .put("credentialId", id)
            .put("keyType", "public-key")
            .put("keyAlgorithm", "ECDSA")
            .put("keyCurve", "P-256")
            .put("keyValue", b64url(kp.private.encoded))
            .put("rpId", rpId)
            .put("rpName", rpName)
            .put("userHandle", b64url(userHandle))
            .put("userName", userName)
            .put("userDisplayName", displayName)
            .put("counter", "0")
            .put("discoverable", "true")
            .put("creationDate", java.time.Instant.ofEpochMilli(now).toString())
        return Made(Passkey(o), kp.public as ECPublicKey)
    }

    // ---- The bytes a site checks ----

    fun authData(rpId: String, flags: Int, counter: Long = 0, attested: ByteArray? = null): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(sha256(rpId.toByteArray(Charsets.UTF_8)))
        out.write(flags)
        out.write(byteArrayOf((counter shr 24).toByte(), (counter shr 16).toByte(), (counter shr 8).toByte(), counter.toByte()))
        if (attested != null) out.write(attested)
        return out.toByteArray()
    }

    /** AAGUID, the credential id, and the public key as COSE. */
    fun attestedData(credId: ByteArray, pub: ECPublicKey): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(AAGUID)
        out.write(credId.size shr 8); out.write(credId.size and 0xFF)
        out.write(credId)
        out.write(coseKey(pub))
        return out.toByteArray()
    }

    fun coseKey(pub: ECPublicKey): ByteArray {
        val c = Cbor()
        c.mapHeader(5)
        c.int(1); c.int(2)        // kty: EC2
        c.int(3); c.int(-7)       // alg: ES256
        c.int(-1); c.int(1)       // crv: P-256
        c.int(-2); c.bytes(fixed32(pub.w.affineX))
        c.int(-3); c.bytes(fixed32(pub.w.affineY))
        return c.done()
    }

    fun attestationObject(authData: ByteArray): ByteArray {
        val c = Cbor()
        c.mapHeader(3)
        c.text("fmt"); c.text("none")
        c.text("attStmt"); c.mapHeader(0)
        c.text("authData"); c.bytes(authData)
        return c.done()
    }

    private fun fixed32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }

    fun sign(key: PrivateKey, authData: ByteArray, clientDataHash: ByteArray): ByteArray {
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(key)
        s.update(authData)
        s.update(clientDataHash)
        return s.sign()
    }

    /** The client data a site gets, when Vault is the one making it (for apps; browsers make their own). */
    fun clientDataJson(type: String, challengeB64: String, origin: String, packageName: String?): ByteArray {
        val o = JSONObject().put("type", type).put("challenge", challengeB64).put("origin", origin).put("crossOrigin", false)
        if (packageName != null) o.put("androidPackageName", packageName)
        return o.toString().toByteArray(Charsets.UTF_8)
    }

    // ---- The answers, as JSON ----

    fun registrationJson(credId: ByteArray, clientDataJson: ByteArray, authData: ByteArray, pub: ECPublicKey): String {
        val resp = JSONObject()
            .put("clientDataJSON", b64url(clientDataJson))
            .put("attestationObject", b64url(attestationObject(authData)))
            .put("authenticatorData", b64url(authData))
            .put("transports", JSONArray(listOf("internal", "hybrid")))
            .put("publicKey", b64url(pub.encoded))
            .put("publicKeyAlgorithm", -7)
        return JSONObject()
            .put("id", b64url(credId)).put("rawId", b64url(credId)).put("type", "public-key")
            .put("authenticatorAttachment", "platform")
            .put("response", resp)
            .put("clientExtensionResults", JSONObject().put("credProps", JSONObject().put("rk", true)))
            .toString()
    }

    fun assertionJson(credId: ByteArray, clientDataJson: ByteArray, authData: ByteArray, signature: ByteArray, userHandle: ByteArray): String {
        val resp = JSONObject()
            .put("clientDataJSON", b64url(clientDataJson))
            .put("authenticatorData", b64url(authData))
            .put("signature", b64url(signature))
            .put("userHandle", b64url(userHandle))
        return JSONObject()
            .put("id", b64url(credId)).put("rawId", b64url(credId)).put("type", "public-key")
            .put("authenticatorAttachment", "platform")
            .put("response", resp)
            .put("clientExtensionResults", JSONObject())
            .toString()
    }

    /** A website's origin fits the passkey's site: the same host, or a subdomain of it, over https. */
    fun originFits(origin: String, rpId: String): Boolean {
        if (!origin.startsWith("https://")) return false
        val host = origin.removePrefix("https://").substringBefore('/').substringBefore(':').lowercase()
        val rp = rpId.lowercase()
        return host == rp || host.endsWith(".$rp")
    }
}

/** Just enough CBOR (RFC 8949) for WebAuthn: small maps, integers, byte and text strings. */
class Cbor {
    private val out = ByteArrayOutputStream()
    private fun head(major: Int, n: Long) {
        val m = major shl 5
        when {
            n < 24 -> out.write(m or n.toInt())
            n < 0x100 -> { out.write(m or 24); out.write(n.toInt()) }
            n < 0x10000 -> { out.write(m or 25); out.write((n shr 8).toInt()); out.write((n and 0xFF).toInt()) }
            else -> { out.write(m or 26); for (s in intArrayOf(24, 16, 8, 0)) out.write(((n shr s) and 0xFF).toInt()) }
        }
    }
    fun int(v: Long) { if (v >= 0) head(0, v) else head(1, -1 - v) }
    fun int(v: Int) = int(v.toLong())
    fun bytes(b: ByteArray) { head(2, b.size.toLong()); out.write(b) }
    fun text(s: String) { val b = s.toByteArray(Charsets.UTF_8); head(3, b.size.toLong()); out.write(b) }
    fun mapHeader(n: Int) = head(5, n.toLong())
    fun done(): ByteArray = out.toByteArray()
}
