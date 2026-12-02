package com.theprobyte.vault

import org.json.JSONObject

/** Reads a Bitwarden .json export or a Google Password Manager .csv into Vault items. */
object Importer {

    class Result(val items: List<Item>, val folders: List<String>, val skipped: Int) {
        val logins get() = items.count { it.kind == Kind.LOGIN }
        val cards get() = items.count { it.kind == Kind.CARD }
        val notes get() = items.count { it.kind == Kind.NOTE }
        val identities get() = items.count { it.kind == Kind.IDENTITY }
        val passkeys get() = items.sumOf { it.login?.passkeys?.size ?: 0 }

        /** "412 logins, 9 cards, 23 notes, 3 passkeys". */
        fun summary(): String {
            val parts = ArrayList<String>()
            fun add(n: Int, one: String, many: String) { if (n > 0) parts.add("$n ${if (n == 1) one else many}") }
            add(logins, "login", "logins")
            add(cards, "card", "cards")
            add(notes, "note", "notes")
            add(identities, "identity", "identities")
            add(passkeys, "passkey", "passkeys")
            return if (parts.isEmpty()) "Nothing new to add" else parts.joinToString(", ")
        }
    }

    class Unreadable(msg: String) : Exception(msg)

    /** Works out which kind of file it is from what's in it. */
    fun read(text: String, existing: List<Item>): Result {
        val t = text.trimStart('﻿', ' ', '\n', '\r', '\t')
        return when {
            t.startsWith("{") -> bitwarden(t, existing)
            t.lowercase().startsWith("name,url") || t.lowercase().startsWith("\"name\",\"url\"") -> googleCsv(t, existing)
            else -> throw Unreadable("That file isn't a Bitwarden .json or Google Passwords .csv export")
        }
    }

    private fun matchOf(m: Any?): Match = when ((m as? Number)?.toInt()) {
        null, 0 -> Match.BASE
        1 -> Match.HOST
        2 -> Match.STARTS
        3, 4 -> Match.EXACT // 4 is a regular expression; Vault treats it as exact
        5 -> Match.NEVER
        else -> Match.BASE
    }

    private fun dupKey(i: Item) = listOf(i.kind.name, i.name.trim().lowercase(), i.username.trim().lowercase(),
        i.login?.uris?.firstOrNull()?.value?.trim()?.lowercase().orEmpty(), i.card?.number.orEmpty()).joinToString("\u0001")

    fun bitwarden(text: String, existing: List<Item>): Result {
        val root = try { JSONObject(text) } catch (e: Exception) { throw Unreadable("That file isn't valid JSON") }
        if (root.optBoolean("encrypted")) {
            throw Unreadable(if (root.optBoolean("passwordProtected")) "That export needs its password"
                else "That's an account-locked export. In Bitwarden, export as .json with \"Password protected\" instead")
        }
        val folderNames = HashMap<String, String>()
        root.optJSONArray("folders")?.let { fa ->
            for (i in 0 until fa.length()) {
                val f = fa.getJSONObject(i)
                folderNames[f.optString("id")] = f.optString("name")
            }
        }
        val seen = HashSet<String>()
        for (e in existing) seen.add(dupKey(e))
        val out = ArrayList<Item>()
        var skipped = 0
        val now = System.currentTimeMillis()
        val ia = root.optJSONArray("items") ?: throw Unreadable("No items in that file")
        for (i in 0 until ia.length()) {
            val bi = ia.getJSONObject(i)
            val kind = when (bi.optInt("type")) {
                1 -> Kind.LOGIN
                2 -> Kind.NOTE
                3 -> Kind.CARD
                4 -> Kind.IDENTITY
                else -> { skipped++; null }
            } ?: continue
            if (!bi.isNull("deletedDate") && bi.optString("deletedDate").isNotEmpty()) { skipped++; continue }
            val item = Item(
                kind = kind,
                name = bi.optString("name"),
                folder = folderNames[bi.optString("folderId")].orEmpty(),
                favorite = bi.optBoolean("favorite"),
                notes = if (bi.isNull("notes")) "" else bi.optString("notes"),
                created = parseDate(bi.optString("creationDate")) ?: now,
            )
            item.updated = parseDate(bi.optString("revisionDate")) ?: item.created
            if (kind == Kind.LOGIN) {
                val bl = bi.optJSONObject("login") ?: JSONObject()
                val l = Login(str(bl, "username"), str(bl, "password"), str(bl, "totp"))
                bl.optJSONArray("uris")?.let { ua ->
                    for (k in 0 until ua.length()) {
                        val u = ua.getJSONObject(k)
                        val v = str(u, "uri")
                        if (v.isNotEmpty()) l.uris.add(Domains.fromGoogleAndroid(v) ?: LoginUri(v, matchOf(if (u.isNull("match")) null else u.opt("match"))))
                    }
                }
                bl.optJSONArray("fido2Credentials")?.let { pa -> for (k in 0 until pa.length()) l.passkeys.add(pa.getJSONObject(k)) }
                item.login = l
            }
            if (kind == Kind.CARD) {
                val bc = bi.optJSONObject("card") ?: JSONObject()
                item.card = Card(str(bc, "cardholderName"), str(bc, "number"), str(bc, "brand"),
                    str(bc, "expMonth"), str(bc, "expYear"), str(bc, "code"))
            }
            if (kind == Kind.IDENTITY) {
                val id = bi.optJSONObject("identity") ?: JSONObject()
                val clean = JSONObject()
                for (k in id.keys()) if (!id.isNull(k) && id.optString(k).isNotEmpty()) clean.put(k, id.optString(k))
                item.identity = clean
            }
            bi.optJSONArray("fields")?.let { fa ->
                for (k in 0 until fa.length()) {
                    val f = fa.getJSONObject(k)
                    val type = when (f.optInt("type")) { 1 -> FieldType.HIDDEN; 2 -> FieldType.BOOLEAN; else -> FieldType.TEXT }
                    item.fields.add(CustomField(str(f, "name"), str(f, "value"), type))
                }
            }
            bi.optJSONArray("passwordHistory")?.let { ha ->
                for (k in 0 until minOf(ha.length(), 5)) {
                    val h = ha.getJSONObject(k)
                    item.history.add(PastPassword(str(h, "password"), parseDate(h.optString("lastUsedDate")) ?: 0L))
                }
            }
            val key = dupKey(item)
            if (!seen.add(key)) { skipped++; continue }
            out.add(item)
        }
        val folders = folderNames.values.filter { it.isNotEmpty() }.distinct().sorted()
        return Result(out, folders, skipped)
    }

    private fun str(o: JSONObject, k: String) = if (o.isNull(k)) "" else o.optString(k)

    /** passwords.google.com → Export gives name,url,username,password,note. */
    fun googleCsv(text: String, existing: List<Item>): Result {
        val rows = csv(text)
        if (rows.isEmpty()) throw Unreadable("No rows in that file")
        val head = rows[0].map { it.trim().lowercase() }
        fun col(n: String) = head.indexOf(n)
        val cName = col("name"); val cUrl = col("url"); val cUser = col("username"); val cPass = col("password"); val cNote = col("note")
        if (cUrl < 0 || cPass < 0) throw Unreadable("That CSV doesn't have url and password columns")
        val seen = HashSet<String>()
        for (e in existing) seen.add(dupKey(e))
        val out = ArrayList<Item>()
        var skipped = 0
        for (r in rows.drop(1)) {
            fun at(i: Int) = if (i >= 0 && i < r.size) r[i] else ""
            if (r.all { it.isBlank() }) continue
            val url = at(cUrl)
            val name = at(cName).ifEmpty { Domains.fromGoogleAndroid(url)?.let { Domains.displayHost(it.value) } ?: Domains.displayHost(url) }
            val item = Item(kind = Kind.LOGIN, name = name, notes = at(cNote))
            val l = Login(at(cUser), at(cPass))
            if (url.isNotEmpty()) l.uris.add(Domains.fromGoogleAndroid(url) ?: LoginUri(url))
            item.login = l
            if (!seen.add(dupKey(item))) { skipped++; continue }
            out.add(item)
        }
        return Result(out, emptyList(), skipped)
    }

    /** A small CSV reader: quoted fields, doubled quotes, commas and newlines inside quotes. */
    fun csv(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val f = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') { f.append('"'); i++ } else quoted = false
                } else f.append(c)
            } else when (c) {
                '"' -> quoted = true
                ',' -> { row.add(f.toString()); f.setLength(0) }
                '\r' -> {}
                '\n' -> { row.add(f.toString()); f.setLength(0); rows.add(row); row = ArrayList() }
                else -> f.append(c)
            }
            i++
        }
        if (f.isNotEmpty() || row.isNotEmpty()) { row.add(f.toString()); rows.add(row) }
        return rows
    }

    private fun parseDate(s: String?): Long? {
        if (s.isNullOrEmpty() || s == "null") return null
        return try { java.time.Instant.parse(s).toEpochMilli() } catch (e: Exception) { null }
    }
}

/**
 * Bitwarden's password-protected export ("encrypted": true, "passwordProtected": true): opened on
 * the phone with the export's own password, so an unencrypted file never has to exist. The format is
 * Bitwarden's, built from standard pieces: PBKDF2-SHA256 or Argon2id makes a key from the password,
 * HKDF-Expand splits it into an encryption and a MAC key, and each value is AES-256-CBC with an
 * HMAC-SHA256 checked before anything is decrypted.
 */
object BitwardenEncrypted {
    class WrongPassword : Exception("wrong password")

    fun isPasswordProtected(text: String): Boolean = try {
        val o = org.json.JSONObject(text.trimStart('﻿', ' ', '\n', '\r', '\t'))
        o.optBoolean("encrypted") && o.optBoolean("passwordProtected")
    } catch (e: Exception) {
        false
    }

    /** The export's contents as plain JSON. Slow on purpose (the key stretching); off the main thread. */
    fun decrypt(text: String, password: CharArray): String {
        val o = org.json.JSONObject(text.trimStart('﻿', ' ', '\n', '\r', '\t'))
        val salt = o.getString("salt").toByteArray(Charsets.UTF_8)
        val iterations = o.optInt("kdfIterations", 600_000)
        val pw = Crypto.utf8(password)
        val master = try {
            when (o.optInt("kdfType", 0)) {
                0 -> pbkdf2Sha256(pw, salt, iterations)
                1 -> Crypto.argon2id(pw, java.security.MessageDigest.getInstance("SHA-256").digest(salt),
                    o.optInt("kdfMemory", 64) * 1024, iterations, o.optInt("kdfParallelism", 4))
                else -> throw Importer.Unreadable("That export uses a key setting Vault doesn't know")
            }
        } finally {
            Crypto.wipe(pw)
        }
        val enc = hkdfExpand(master, "enc")
        val mac = hkdfExpand(master, "mac")
        Crypto.wipe(master)
        try {
            decryptString(o.getString("encKeyValidation_DO_NOT_EDIT"), enc, mac)
            return String(decryptString(o.getString("data"), enc, mac), Charsets.UTF_8)
        } finally {
            Crypto.wipe(enc); Crypto.wipe(mac)
        }
    }

    fun pbkdf2Sha256(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        val g = org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator(org.bouncycastle.crypto.digests.SHA256Digest())
        g.init(password, salt, iterations)
        return (g.generateDerivedParameters(256) as org.bouncycastle.crypto.params.KeyParameter).key
    }

    /** HKDF-Expand (RFC 5869) for one 32-byte block, as Bitwarden uses to split its key. */
    fun hkdfExpand(prk: ByteArray, info: String): ByteArray {
        val m = javax.crypto.Mac.getInstance("HmacSHA256")
        m.init(javax.crypto.spec.SecretKeySpec(prk, "HmacSHA256"))
        m.update(info.toByteArray(Charsets.UTF_8))
        m.update(1)
        return m.doFinal()
    }

    /** One "2.iv|data|mac" value: the MAC is checked first; a wrong password fails here, cleanly. */
    fun decryptString(s: String, enc: ByteArray, mac: ByteArray): ByteArray {
        if (!s.startsWith("2.")) throw Importer.Unreadable("That export is in a format Vault doesn't know")
        val parts = s.substring(2).split('|')
        if (parts.size != 3) throw Importer.Unreadable("That export looks damaged")
        val dec = java.util.Base64.getDecoder()
        val iv = dec.decode(parts[0]); val ct = dec.decode(parts[1]); val tag = dec.decode(parts[2])
        val m = javax.crypto.Mac.getInstance("HmacSHA256")
        m.init(javax.crypto.spec.SecretKeySpec(mac, "HmacSHA256"))
        m.update(iv); m.update(ct)
        if (!java.security.MessageDigest.isEqual(m.doFinal(), tag)) throw WrongPassword()
        val c = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        c.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(enc, "AES"), javax.crypto.spec.IvParameterSpec(iv))
        return c.doFinal(ct)
    }
}
