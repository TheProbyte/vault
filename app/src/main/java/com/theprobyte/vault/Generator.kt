package com.theprobyte.vault

import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min

/** New passwords and passphrases, always from SecureRandom, and a rough strength for any password. */
object Generator {
    private const val LOWER = "abcdefghijkmnopqrstuvwxyz"
    private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val DIGITS = "23456789"
    private const val SYMBOLS = "!@#$%^&*-_=+?"

    /** The EFF large wordlist (7,776 words, about 12.9 bits each). */
    var words: List<String> = emptyList()

    class Options(
        val useWords: Boolean = true,
        val wordCount: Int = 5,
        val separator: String = "-",
        val capitalize: Boolean = true,
        val addNumber: Boolean = true,
        val length: Int = 20,
        val digits: Boolean = true,
        val symbols: Boolean = true,
        /** A PIN: digits only. */
        val pin: Boolean = false,
        val pinLength: Int = 6,
    )

    fun generate(o: Options): String = when {
        o.pin -> pin(o.pinLength)
        o.useWords && words.isNotEmpty() -> passphrase(o)
        else -> characters(o)
    }

    fun pin(length: Int): String {
        val r = Crypto.rng
        return String(CharArray(length.coerceIn(4, 16)) { ('0' + r.nextInt(10)) })
    }

    fun passphrase(o: Options): String {
        val r = Crypto.rng
        val n = o.wordCount.coerceIn(3, 12)
        val numberAt = if (o.addNumber) r.nextInt(n) else -1
        return (0 until n).joinToString(o.separator) { i ->
            var w = words[r.nextInt(words.size)]
            if (o.capitalize) w = w.replaceFirstChar { it.uppercase() }
            if (i == numberAt) w += r.nextInt(10)
            w
        }
    }

    fun characters(o: Options): String {
        val r = Crypto.rng
        val len = o.length.coerceIn(8, 128)
        val sets = ArrayList<String>()
        sets.add(LOWER); sets.add(UPPER)
        if (o.digits) sets.add(DIGITS)
        if (o.symbols) sets.add(SYMBOLS)
        val all = sets.joinToString("")
        while (true) {
            val chars = CharArray(len) { all[r.nextInt(all.length)] }
            // Every chosen kind of character appears at least once.
            if (sets.all { s -> chars.any { s.indexOf(it) >= 0 } }) return String(chars)
        }
    }

    /** Bits of entropy for the generator's own output. */
    fun bits(o: Options): Double = if (o.pin) o.pinLength.coerceIn(4, 16) * log2(10.0) else if (o.useWords && words.isNotEmpty()) {
        val n = o.wordCount.coerceIn(3, 12)
        n * log2(words.size.toDouble()) + (if (o.addNumber) log2(10.0 * n) else 0.0)
    } else {
        var pool = LOWER.length + UPPER.length
        if (o.digits) pool += DIGITS.length
        if (o.symbols) pool += SYMBOLS.length
        o.length.coerceIn(8, 128) * log2(pool.toDouble())
    }

    /**
     * A rough guess at bits for a typed password: pool size from the kinds of characters used, minus a
     * lot for repeats and runs. Only meant to tell "weak" from "fine" from "strong".
     */
    fun estimateBits(p: String): Double {
        if (p.isEmpty()) return 0.0
        // Words joined by - _ . or spaces: count it as a passphrase from a wordlist (about 12.9 bits a word),
        // not as a long string of random letters.
        val parts = p.split('-', '_', '.', ' ', '+').filter { it.isNotEmpty() }
        if (parts.size >= 3 && parts.all { w -> w.trimEnd { it.isDigit() }.let { it.length >= 2 && it.all(Char::isLetter) } }) {
            val digits = if (parts.any { it.last().isDigit() }) log2(10.0 * parts.size) else 0.0
            return parts.size * 12.9 + digits
        }
        var pool = 0
        if (p.any { it.isLowerCase() }) pool += 26
        if (p.any { it.isUpperCase() }) pool += 26
        if (p.any { it.isDigit() }) pool += 10
        if (p.any { !it.isLetterOrDigit() }) pool += 20
        pool = max(pool, 10)
        val distinct = p.toSet().size
        var effective = min(p.length.toDouble(), distinct * 1.5)
        // Runs like "aaaa" or "1234" count once.
        var runs = 0
        for (i in 2 until p.length) {
            val a = p[i - 2].code; val b = p[i - 1].code; val c = p[i].code
            if ((b - a == c - b) && kotlin.math.abs(c - b) <= 1) runs++
        }
        effective = max(1.0, effective - runs)
        return effective * ln(pool.toDouble()) / ln(2.0)
    }

    /** 0 (weak) to 1 (very strong), for the strength arc. */
    fun strength(bits: Double): Float = (bits / 100.0).coerceIn(0.0, 1.0).toFloat()

    fun strengthWord(bits: Double): String = when {
        bits < 40 -> "Weak"
        bits < 60 -> "Fair"
        bits < 80 -> "Strong"
        else -> "Very strong"
    }
}
