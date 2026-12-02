package com.theprobyte.vault

import java.net.URLDecoder
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** 2FA codes (RFC 6238), from an otpauth://totp/… address or a bare Base32 secret. No library needed. */
class Totp(val secret: ByteArray, val digits: Int = 6, val period: Int = 30, val algorithm: String = "SHA1") {

    fun code(timeMillis: Long = System.currentTimeMillis()): String = codeAt(timeMillis / 1000 / period)

    /** Seconds until the code changes. */
    fun remaining(timeMillis: Long = System.currentTimeMillis()): Float {
        val s = timeMillis / 1000.0
        return (period - (s % period)).toFloat()
    }

    fun codeAt(counter: Long): String {
        val mac = Mac.getInstance("Hmac$algorithm")
        mac.init(SecretKeySpec(secret, "RAW"))
        val msg = ByteArray(8)
        var c = counter
        for (i in 7 downTo 0) { msg[i] = (c and 0xFF).toByte(); c = c shr 8 }
        val h = mac.doFinal(msg)
        val o = h[h.size - 1].toInt() and 0x0F
        val bin = ((h[o].toInt() and 0x7F) shl 24) or ((h[o + 1].toInt() and 0xFF) shl 16) or
            ((h[o + 2].toInt() and 0xFF) shl 8) or (h[o + 3].toInt() and 0xFF)
        var mod = 1L
        repeat(digits) { mod *= 10 }
        return (bin % mod).toString().padStart(digits, '0')
    }

    companion object {
        /** Reads what's saved in a login's 2FA field, or null if it isn't a usable TOTP secret. */
        fun parse(text: String): Totp? = try {
            parseOrThrow(text)
        } catch (e: Exception) {
            // A malformed address is just "not a code", never a crash.
            null
        }

        private fun parseOrThrow(text: String): Totp? {
            val t = text.trim()
            if (t.isEmpty()) return null
            if (t.startsWith("otpauth://", ignoreCase = true)) {
                val q = t.substringAfter('?', "")
                val params = HashMap<String, String>()
                for (p in q.split('&')) {
                    val k = p.substringBefore('=').lowercase()
                    val v = URLDecoder.decode(p.substringAfter('=', ""), "UTF-8")
                    params[k] = v
                }
                if (!t.substring(10).startsWith("totp", ignoreCase = true)) return null
                val secret = base32(params["secret"] ?: return null) ?: return null
                val digits = params["digits"]?.toIntOrNull()?.takeIf { it in 6..10 } ?: 6
                val period = params["period"]?.toIntOrNull()?.takeIf { it in 1..300 } ?: 30
                val alg = when (params["algorithm"]?.uppercase()) {
                    "SHA256" -> "SHA256"
                    "SHA512" -> "SHA512"
                    else -> "SHA1"
                }
                return Totp(secret, digits, period, alg)
            }
            if (t.startsWith("steam://", ignoreCase = true)) return null
            return base32(t)?.let { Totp(it) }
        }

        /** Decodes Base32 (RFC 4648), ignoring spaces, dashes, padding and case. */
        fun base32(s: String): ByteArray? {
            val clean = s.uppercase().filter { it != ' ' && it != '-' && it != '=' }
            if (clean.isEmpty()) return null
            val out = java.io.ByteArrayOutputStream()
            var buffer = 0
            var bits = 0
            for (ch in clean) {
                val v = when (ch) {
                    in 'A'..'Z' -> ch - 'A'
                    in '2'..'7' -> ch - '2' + 26
                    else -> return null
                }
                buffer = (buffer shl 5) or v
                bits += 5
                if (bits >= 8) {
                    out.write((buffer shr (bits - 8)) and 0xFF)
                    bits -= 8
                }
            }
            val b = out.toByteArray()
            return if (b.isEmpty()) null else b
        }
    }
}
