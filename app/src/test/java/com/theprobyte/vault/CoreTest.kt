package com.theprobyte.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/** The parts that must never be wrong: crypto, the vault file, 2FA codes, domain matching and import. */
class CoreTest {

    companion object {
        /** Small Argon2 settings so the tests run fast; the format stores whatever was used. */
        val FAST = { Crypto.Kdf(1024, 1, 1, Crypto.random(16)) }

        @BeforeClass @JvmStatic
        fun loadSuffixList() {
            val f = listOf("src/main/assets/psl.txt", "app/src/main/assets/psl.txt").map { File(it) }.first { it.exists() }
            Domains.load(f.readLines().asSequence())
            val w = listOf("src/main/assets/eff_large_wordlist.txt", "app/src/main/assets/eff_large_wordlist.txt").map { File(it) }.first { it.exists() }
            Generator.words = w.readLines().filter { it.isNotBlank() }
        }

        fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    // ---- Argon2id ----

    @Test fun argon2idMatchesRfc9106Vector() {
        // RFC 9106 section 5.3: Argon2id, 32 KiB, 3 passes, 4 lanes, with secret and associated data.
        val out = Crypto.argon2id(
            password = ByteArray(32) { 1 }, salt = ByteArray(16) { 2 },
            memoryKiB = 32, iterations = 3, parallelism = 4,
            secret = ByteArray(8) { 3 }, associated = ByteArray(12) { 4 }, length = 32,
        )
        assertArrayEquals(hex("0d 64 0d f5 8d 78 76 6c 08 c0 37 a3 4a 8b 53 c9 d0 1e f0 45 2d 75 b6 5e b5 25 20 e9 6b 01 e6 59"), out)
    }

    @Test fun passwordKeyIsStableAndSaltMatters() {
        val kdf = FAST()
        val a = Crypto.passwordKey("correct horse".toCharArray(), kdf)
        val b = Crypto.passwordKey("correct horse".toCharArray(), kdf)
        val c = Crypto.passwordKey("correct horse".toCharArray(), Crypto.Kdf(1024, 1, 1, Crypto.random(16)))
        assertArrayEquals(a, b)
        assertFalse(a.contentEquals(c))
        assertEquals(32, a.size)
    }

    // ---- The vault file ----

    private fun sample(): VaultData {
        val d = VaultData()
        val i = Item(name = "GitHub", login = Login("me@example.com", "hunter2", "JBSWY3DPEHPK3PXP", mutableListOf(LoginUri("https://github.com"))))
        i.fields.add(CustomField("PIN", "1234", FieldType.HIDDEN))
        d.items.add(i)
        d.items.add(Item(kind = Kind.NOTE, name = "Wi-Fi", notes = "pässwörd ✓"))
        d.folders.add("Work")
        return d
    }

    @Test fun roundTrip() {
        val (file, key) = VaultFile.create("master pass".toCharArray(), sample().toBytes(), FAST())
        val reread = VaultFile.decode(file.encode())
        val k2 = reread.unlockWithPassword("master pass".toCharArray())
        assertArrayEquals(key, k2)
        val d = VaultData.fromBytes(reread.readItems(k2))
        assertEquals(2, d.items.size)
        assertEquals("hunter2", d.items[0].login!!.password)
        assertEquals("pässwörd ✓", d.items[1].notes)
        assertEquals(FieldType.HIDDEN, d.items[0].fields[0].type)
        assertEquals(listOf("Work"), d.folders)
    }

    @Test fun wrongPasswordFailsCleanly() {
        val (file, _) = VaultFile.create("right".toCharArray(), sample().toBytes(), FAST())
        try {
            VaultFile.decode(file.encode()).unlockWithPassword("wrong".toCharArray())
            fail("opened with the wrong password")
        } catch (e: VaultFile.WrongPassword) {
            // expected
        }
    }

    @Test fun everyFlippedByteIsCaught() {
        val (file, key) = VaultFile.create("pw".toCharArray(), sample().toBytes(), FAST())
        val bytes = file.encode()
        // Flip one byte at a time across the whole file: it must never open to wrong data.
        for (i in bytes.indices step 7) {
            val bad = bytes.copyOf()
            bad[i] = (bad[i].toInt() xor 0x01).toByte()
            try {
                val f = VaultFile.decode(bad)
                val k = try { f.unlockWithPassword("pw".toCharArray()) } catch (e: VaultFile.WrongPassword) { continue }
                f.readItems(k)
                fail("byte $i changed but the vault still opened")
            } catch (e: VaultFile.Damaged) {
                // expected
            }
        }
        // And the untouched file still opens.
        VaultFile.decode(bytes).readItems(key)
    }

    @Test fun truncatedFileIsDamaged() {
        val (file, key) = VaultFile.create("pw".toCharArray(), sample().toBytes(), FAST())
        val bytes = file.encode()
        try {
            VaultFile.decode(bytes.copyOf(bytes.size - 5)).readItems(key)
            fail()
        } catch (e: VaultFile.Damaged) {
        }
        try {
            VaultFile.decode(bytes.copyOf(10))
            fail()
        } catch (e: VaultFile.Damaged) {
        }
    }

    @Test fun backupDropsFingerprintKeyAndStillOpens() {
        val (file, key) = VaultFile.create("pw".toCharArray(), sample().toBytes(), FAST())
        val withBio = file.withBio(key, ByteArray(40) { 9 })
        assertNotNull(VaultFile.decode(withBio.encode()).bioWrapped)
        val backup = VaultFile.decode(withBio.backup(key).encode())
        assertNull(backup.bioWrapped)
        val k = backup.unlockWithPassword("pw".toCharArray())
        assertEquals(2, VaultData.fromBytes(backup.readItems(k)).items.size)
    }

    @Test fun changingMasterPasswordKeepsItems() {
        val (file, key) = VaultFile.create("old".toCharArray(), sample().toBytes(), FAST())
        val nf = VaultFile.decode(VaultFile.rewrap(file, key, "new".toCharArray(), null).encode())
        try { nf.unlockWithPassword("old".toCharArray()); fail() } catch (e: VaultFile.WrongPassword) {}
        val k = nf.unlockWithPassword("new".toCharArray())
        assertEquals("GitHub", VaultData.fromBytes(nf.readItems(k)).items[0].name)
    }

    @Test fun eachSaveUsesAFreshNonce() {
        val (file, key) = VaultFile.create("pw".toCharArray(), sample().toBytes(), FAST())
        val a = file.withItems(key, sample().toBytes()).body
        val b = file.withItems(key, sample().toBytes()).body
        assertFalse(a.copyOf(12).contentEquals(b.copyOf(12)))
    }

    // ---- TOTP (RFC 6238 appendix B) ----

    @Test fun totpRfc6238Vectors() {
        val sha1 = Totp("12345678901234567890".toByteArray(), 8, 30, "SHA1")
        val sha256 = Totp("12345678901234567890123456789012".toByteArray(), 8, 30, "SHA256")
        val sha512 = Totp("1234567890123456789012345678901234567890123456789012345678901234".toByteArray(), 8, 30, "SHA512")
        assertEquals("94287082", sha1.code(59_000))
        assertEquals("07081804", sha1.code(1111111109_000))
        assertEquals("14050471", sha1.code(1111111111_000))
        assertEquals("89005924", sha1.code(1234567890_000))
        assertEquals("69279037", sha1.code(2000000000_000))
        assertEquals("65353130", sha1.code(20000000000_000))
        assertEquals("46119246", sha256.code(59_000))
        assertEquals("90693936", sha512.code(59_000))
    }

    @Test fun totpParsesAddressesAndBareSecrets() {
        val t = Totp.parse("otpauth://totp/GitHub:me?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&digits=8&period=30&algorithm=SHA1")!!
        assertEquals(8, t.digits)
        assertEquals("94287082", t.code(59_000))
        val bare = Totp.parse("gezd gnbv gy3t qojq gezd gnbv gy3t qojq")!!
        assertEquals(6, bare.digits)
        assertEquals("287082", bare.code(59_000))
        assertNull(Totp.parse(""))
        assertNull(Totp.parse("not base32 at all!"))
        assertNull(Totp.parse("otpauth://hotp/x?secret=GEZDGNBV"))
    }

    // ---- Kite, the person's own browser ----

    @Test fun kiteIsTrustedOnlyWithVaultsOwnKey() {
        val own = listOf("aa11", "bb22")
        assertTrue(Browsers.sibling(Browsers.KITE, listOf("aa11"), own))
        assertFalse(Browsers.sibling(Browsers.KITE, listOf("cc33"), own))
        assertFalse(Browsers.sibling(Browsers.KITE, emptyList(), own))
        assertFalse(Browsers.sibling(Browsers.KITE, listOf("aa11"), emptyList()))
        // Another app signed with the same key still isn't a browser.
        assertFalse(Browsers.sibling("com.theprobyte.notes", listOf("aa11"), own))
        // An old key in Kite's history doesn't count: only the one it's signed with now.
        assertFalse(Browsers.sibling(Browsers.KITE, listOf("cc33", "aa11"), own))
    }

    // ---- Domain matching ----

    @Test fun registrableDomains() {
        assertEquals("google.com", Domains.registrable("accounts.google.com"))
        assertEquals("google.com", Domains.registrable("google.com"))
        assertEquals("evil.io", Domains.registrable("google.com.evil.io"))
        assertEquals("bbc.co.uk", Domains.registrable("www.bbc.co.uk"))
        assertEquals("someone.github.io", Domains.registrable("someone.github.io"))
        assertNull(Domains.registrable("co.uk"))
        assertEquals("localhost", Domains.registrable("localhost"))
        assertEquals("192.168.1.1", Domains.registrable("192.168.1.1"))
    }

    @Test fun lookAlikesDontMatch() {
        val google = LoginUri("https://google.com")
        assertTrue(Domains.matches(google, "accounts.google.com", "com.android.chrome"))
        assertTrue(Domains.matches(google, "mail.google.com", null))
        assertFalse(Domains.matches(google, "google.com.evil.io", null))
        assertFalse(Domains.matches(google, "googIe.com", null))
        assertFalse(Domains.matches(google, "evilgoogle.com", null))
        // Different people's github.io pages are different sites.
        assertFalse(Domains.matches(LoginUri("https://alice.github.io"), "bob.github.io", null))
        // Host match is exact.
        assertFalse(Domains.matches(LoginUri("https://accounts.google.com", Match.HOST), "mail.google.com", null))
        assertTrue(Domains.matches(LoginUri("accounts.google.com", Match.HOST), "accounts.google.com", null))
        assertFalse(Domains.matches(LoginUri("https://google.com", Match.NEVER), "google.com", null))
    }

    @Test fun appsMatchByPackageOnly() {
        val app = LoginUri("androidapp://com.example.app")
        assertTrue(Domains.matches(app, null, "com.example.app"))
        assertFalse(Domains.matches(app, null, "com.example.app.evil"))
        // A website in Chrome never matches an app login.
        assertFalse(Domains.matches(app, "example.app", "com.android.chrome"))
        assertFalse(Domains.matches(LoginUri("https://example.com"), null, "com.example"))
    }

    // ---- Generator ----

    @Test fun generatorUsesTheWordlistAndAllKinds() {
        assertEquals(7776, Generator.words.size)
        val p = Generator.passphrase(Generator.Options(wordCount = 5, separator = "-"))
        assertEquals(5, p.split("-").size)
        repeat(50) {
            val c = Generator.characters(Generator.Options(useWords = false, length = 12, digits = true, symbols = true))
            assertEquals(12, c.length)
            assertTrue(c.any { it.isDigit() } && c.any { !it.isLetterOrDigit() } && c.any { it.isUpperCase() })
        }
        assertTrue(Generator.bits(Generator.Options(wordCount = 5)) > 64)
        assertTrue(Generator.estimateBits("aaaaaaaa") < Generator.estimateBits("kT9#vR2!qW"))
        // Five random words is about 65 bits, not the 190 a letter-by-letter count would claim.
        val five = Generator.estimateBits("Antennae-Wound-Jockey-Atlas-Dedicator7")
        assertTrue(five in 60.0..72.0)
    }

    // ---- Import ----

    private fun fixture() = javaClass.classLoader!!.getResource("bitwarden_fake.json")!!.readText()

    @Test fun bitwardenImport() {
        val r = Importer.read(fixture(), emptyList())
        assertEquals(2, r.logins) // the duplicate GitHub and the deleted one are skipped
        assertEquals(1, r.cards)
        assertEquals(1, r.notes)
        assertEquals(1, r.identities)
        assertEquals(1, r.passkeys)
        assertEquals(2, r.skipped)
        val gh = r.items.first { it.name == "GitHub" }
        assertEquals("Work", gh.folder)
        assertTrue(gh.favorite)
        assertEquals("fake@example.com", gh.username)
        assertNotNull(Totp.parse(gh.login!!.totp))
        assertEquals(Match.BASE, gh.login!!.uris[0].match)
        assertEquals(FieldType.HIDDEN, gh.fields[0].type)
        assertEquals("older-fake", gh.history[0].password)
        val app = r.items.first { it.name == "Example app" }
        assertEquals(Match.NEVER, app.login!!.uris[0].match)
        assertEquals(Match.HOST, app.login!!.uris[1].match)
        assertEquals("4111111111111111", r.items.first { it.kind == Kind.CARD }.card!!.number)
        assertEquals("Test", r.items.first { it.kind == Kind.IDENTITY }.identity!!.getString("firstName"))
        assertEquals(listOf("Money", "Work"), r.folders)
        // Importing the same file again adds nothing.
        val again = Importer.read(fixture(), r.items)
        assertEquals(0, again.items.size)
    }

    @Test fun googleCsvImport() {
        val csv = "name,url,username,password,note\n" +
            "example.com,https://example.com/login,me,\"pa,ss\"\"word\",\n" +
            "Other,https://other.org,you,x,\"two\nlines\"\n"
        val r = Importer.read(csv, emptyList())
        assertEquals(2, r.logins)
        assertEquals("pa,ss\"word", r.items[0].login!!.password)
        assertEquals("two\nlines", r.items[1].notes)
    }

    @Test fun itemJsonRoundTrip() {
        val r = Importer.read(fixture(), emptyList())
        val d = VaultData(r.items.toMutableList(), r.folders.toMutableList())
        val back = VaultData.fromBytes(d.toBytes())
        assertEquals(d.toJson().toString(), back.toJson().toString())
    }

    @Test fun passwordHistoryKeepsFive() {
        val i = Item(login = Login(password = "p0"))
        for (n in 1..8) i.setPassword("p$n", n.toLong())
        assertEquals("p8", i.login!!.password)
        assertEquals(5, i.history.size)
        assertEquals("p7", i.history[0].password)
    }

    // ---- Security fixes ----

    @Test fun changingPasswordMakesANewKey() {
        val (file, oldKey) = VaultFile.create("old".toCharArray(), sample().toBytes(), FAST())
        val oldBackup = VaultFile.decode(file.backup(oldKey).encode())
        val (nf, newKey) = VaultFile.rekey(file, oldKey, "new".toCharArray())
        assertFalse(oldKey.contentEquals(newKey))
        // The old backup's key (what a leaked backup + old password would give) can't open the new vault.
        val leaked = oldBackup.unlockWithPassword("old".toCharArray())
        try { VaultFile.decode(nf.encode()).readItems(leaked); fail() } catch (e: VaultFile.Damaged) {}
        val k = VaultFile.decode(nf.encode()).unlockWithPassword("new".toCharArray())
        assertEquals(2, VaultData.fromBytes(VaultFile.decode(nf.encode()).readItems(k)).items.size)
        assertNull(nf.bioWrapped)
    }

    @Test fun weakSettingsAreSpotted() {
        assertTrue(VaultFile.weak(Crypto.Kdf(1024, 1, 1, ByteArray(16))))
        assertFalse(VaultFile.weak(Crypto.Kdf.fresh()))
    }

    @Test fun onlyWebAddressesAreSites() {
        assertNull(Domains.hostOf("android://abc@com.foo.mobile/"))
        assertNull(Domains.hostOf("ftp://example.com"))
        assertNull(Domains.hostOf("javascript:alert(1)//example.com"))
        assertEquals("example.com", Domains.hostOf("example.com/login"))
        assertEquals("example.com", Domains.hostOf("HTTPS://example.com"))
        assertFalse(Domains.matches(LoginUri("android://abc@com.foo.mobile/"), "foo.mobile", null))
        assertFalse(Domains.isWeb("intent://x#Intent;end"))
    }

    @Test fun googleAppLoginsBecomeAppLogins() {
        val hash = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { it.toByte() })
        val u = Domains.fromGoogleAndroid("android://$hash@com.example.bank/")!!
        assertEquals("androidapp://com.example.bank", u.value)
        assertEquals((0 until 32).joinToString("") { "%02x".format(it) }, u.certPin)
        assertTrue(Domains.matches(u, null, "com.example.bank"))
        val r = Importer.read("name,url,username,password,note\n,android://$hash@com.example.bank/,me,pw,\n", emptyList())
        assertEquals("androidapp://com.example.bank", r.items[0].login!!.uris[0].value)
    }

    @Test fun malformedTotpIsNotACrash() {
        assertNull(Totp.parse("otpauth://totp/x?secret=%ZZ"))
        assertNull(Totp.parse("otpauth://totp/x?secret=JBSWY3DP&digits=%"))
    }

    // ---- Search and recent ----

    private fun named(n: String, user: String = "", site: String = "", folder: String = "") =
        Item(name = n, folder = folder, login = Login(user, "x", "", if (site.isEmpty()) mutableListOf() else mutableListOf(LoginUri(site))))

    @Test fun searchForgivesAndRanks() {
        val items = listOf(named("GitHub", "me", "https://github.com"), named("Gmail", "me@gmail.com", "https://mail.google.com"),
            named("Amazon", "shopper", "https://amazon.com", "Money"), named("Bank of Example", "acct", "https://bank.example", "Money"))
        assertEquals("GitHub", Search.matches(items, "git").first().name)
        assertEquals("GitHub", Search.matches(items, "gthb").first().name)      // letters in order
        assertEquals("Bank of Example", Search.matches(items, "bnk").first().name) // letters in order, inside a name
        assertEquals("Amazon", Search.matches(items, "amazom").first().name)    // one typo
        assertEquals("Gmail", Search.matches(items, "google").first().name)    // by site
        assertEquals(setOf("Amazon", "Bank of Example"), Search.matches(items, "money").map { it.name }.toSet()) // by folder
        assertTrue(Search.matches(items, "zzzz").isEmpty())
        assertTrue(Search.matches(items, "git money").isEmpty())                 // every word must match
        assertTrue(Search.oneTypo("amazon", "amzaon"))
        assertFalse(Search.oneTypo("amazon", "azmaon"))
    }

    @Test fun recentIsNewestLastAndRoundTrips() {
        val d = VaultData()
        val a = named("A"); val b = named("B"); val c = named("C")
        d.items.addAll(listOf(a, b, c))
        a.touch(1_000L); c.touch(3_000L)
        assertEquals(listOf("A", "C"), d.recent(now = 4_000L).map { it.name })
        val back = VaultData.fromBytes(d.toBytes())
        assertEquals(3_000L, back.items[2].used)
        assertEquals(1, back.items[2].uses)
    }

    // ---- Password health ----

    @Test fun healthFindsReusedWeakAndOld() {
        val now = 10L * 365 * 86_400_000
        fun login(n: String, pw: String, created: Long = now) = Item(name = n, created = created, login = Login("u", pw))
        val items = listOf(
            login("A", "kT9#vR2!qWzX8\$mN4p"), login("B", "kT9#vR2!qWzX8\$mN4p"),
            login("C", "password1"), login("D", "Gq7&xL0@pZr3#Wv9!s", created = now - 3L * 365 * 86_400_000),
            login("E", "Hy6^cB1*eTn5%Ju8)a"),
        )
        val r = Health.check(items, now)
        assertEquals(1, r.reused.size)
        assertEquals(listOf("A", "B"), r.reused[0].map { it.name })
        assertEquals(listOf("C"), r.weak.map { it.name })
        assertEquals(listOf("D"), r.old.map { it.name })
        assertEquals(4, r.problems)
        assertEquals(20, r.score)
        assertEquals(100, Health.check(emptyList(), now).score)
    }

    // ---- Bitwarden's password-protected export: the standard pieces against their published vectors ----

    @Test fun pbkdf2Sha256Vector() {
        // RFC 7914 / widely published: PBKDF2-HMAC-SHA256("password", "salt", 1, 32).
        assertArrayEquals(hex("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b"),
            BitwardenEncrypted.pbkdf2Sha256("password".toByteArray(), "salt".toByteArray(), 1))
    }

    @Test fun hkdfExpandVector() {
        // RFC 5869 test case 1: the first 32 bytes of OKM from the given PRK and info.
        val prk = hex("077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5")
        val m = javax.crypto.Mac.getInstance("HmacSHA256")
        m.init(javax.crypto.spec.SecretKeySpec(prk, "HmacSHA256"))
        m.update(hex("f0f1f2f3f4f5f6f7f8f9")); m.update(1)
        assertArrayEquals(hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf"), m.doFinal())
    }

    /** Builds a password-protected export the way Bitwarden does, to check Vault opens it (and refuses a wrong password). */
    @Test fun passwordProtectedExportOpens() {
        val salt = "c2FsdHNhbHRzYWx0c2FsdA=="
        val pw = "export pass"
        val master = BitwardenEncrypted.pbkdf2Sha256(pw.toByteArray(), salt.toByteArray(), 1000)
        val enc = BitwardenEncrypted.hkdfExpand(master, "enc")
        val mac = BitwardenEncrypted.hkdfExpand(master, "mac")
        fun seal(plain: String): String {
            val iv = Crypto.random(16)
            val c = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
            c.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(enc, "AES"), javax.crypto.spec.IvParameterSpec(iv))
            val ct = c.doFinal(plain.toByteArray())
            val m = javax.crypto.Mac.getInstance("HmacSHA256")
            m.init(javax.crypto.spec.SecretKeySpec(mac, "HmacSHA256")); m.update(iv); m.update(ct)
            val b = java.util.Base64.getEncoder()
            return "2." + b.encodeToString(iv) + "|" + b.encodeToString(ct) + "|" + b.encodeToString(m.doFinal())
        }
        val inner = fixture()
        val export = org.json.JSONObject().put("encrypted", true).put("passwordProtected", true).put("salt", salt)
            .put("kdfType", 0).put("kdfIterations", 1000).put("encKeyValidation_DO_NOT_EDIT", seal("validation"))
            .put("data", seal(inner)).toString()
        assertTrue(BitwardenEncrypted.isPasswordProtected(export))
        val opened = BitwardenEncrypted.decrypt(export, pw.toCharArray())
        assertEquals(2, Importer.read(opened, emptyList()).logins)
        try { BitwardenEncrypted.decrypt(export, "nope".toCharArray()); fail() } catch (e: BitwardenEncrypted.WrongPassword) {}
    }

    // ---- Passkeys ----

    @Test fun passkeySignsAndVerifies() {
        val m = WebAuthn.make("example.com", "Example", byteArrayOf(1, 2, 3), "sam", "Sam")
        val pk = WebAuthn.Passkey(org.json.JSONObject(m.passkey.json.toString()))   // through storage and back
        assertEquals(16, pk.credentialId.size)
        assertEquals(pk.credentialIdText, WebAuthn.idText(pk.credentialId))
        val auth = WebAuthn.authData("example.com", WebAuthn.FLAGS_GET)
        assertEquals(37, auth.size)
        assertEquals(0x1D, auth[32].toInt() and 0xFF)
        assertArrayEquals(WebAuthn.sha256("example.com".toByteArray()), auth.copyOf(32))
        val cdh = WebAuthn.sha256("{}".toByteArray())
        val sig = WebAuthn.sign(pk.privateKey(), auth, cdh)
        val v = java.security.Signature.getInstance("SHA256withECDSA")
        v.initVerify(m.publicKey); v.update(auth); v.update(cdh)
        assertTrue(v.verify(sig))
        assertArrayEquals(byteArrayOf(1, 2, 3), pk.userHandle)
    }

    @Test fun registrationDataHasTheRightShape() {
        val m = WebAuthn.make("example.com", "Example", byteArrayOf(9), "sam", "Sam")
        val att = WebAuthn.attestedData(m.passkey.credentialId, m.publicKey)
        val auth = WebAuthn.authData("example.com", WebAuthn.FLAGS_CREATE, 0, att)
        // rpIdHash 32 | flags 1 | counter 4 | aaguid 16 | idLen 2 | id 16 | COSE key
        assertEquals(0x5D, auth[32].toInt() and 0xFF)
        assertEquals(16, ((auth[53].toInt() and 0xFF) shl 8) or (auth[54].toInt() and 0xFF))
        assertArrayEquals(m.passkey.credentialId, auth.copyOfRange(55, 71))
        val cose = auth.copyOfRange(71, auth.size)
        assertEquals(0xA5, cose[0].toInt() and 0xFF)                 // a map of 5
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03, 0x26, 0x20, 0x01, 0x21, 0x58, 0x20), cose.copyOfRange(1, 10))
        val att2 = WebAuthn.attestationObject(auth)
        assertEquals(0xA3, att2[0].toInt() and 0xFF)                 // {"fmt","attStmt","authData"}
        val json = org.json.JSONObject(WebAuthn.registrationJson(m.passkey.credentialId, "{}".toByteArray(), auth, m.publicKey))
        assertEquals(WebAuthn.b64url(m.passkey.credentialId), json.getString("id"))
    }

    @Test fun passkeyOriginsMustFit() {
        assertTrue(WebAuthn.originFits("https://example.com", "example.com"))
        assertTrue(WebAuthn.originFits("https://login.example.com", "example.com"))
        assertFalse(WebAuthn.originFits("https://example.com.evil.io", "example.com"))
        assertFalse(WebAuthn.originFits("http://example.com", "example.com"))
        assertFalse(WebAuthn.originFits("https://notexample.com", "example.com"))
        assertArrayEquals(WebAuthn.unb64("AQID"), byteArrayOf(1, 2, 3))
    }

    @Test fun websiteLoginsFindTheirApp() {
        val apps = listOf(
            "com.instagram.android" to "Instagram",
            "com.starbucks.mobilecard" to "Starbucks",
            "com.amazon.kindle" to "Kindle",
            "com.amazon.mShop.android.shopping" to "Amazon Shopping",
            "com.netflix.mediaclient" to "Netflix",
            "com.chase.sig.android" to "Chase",
            "com.example.bank" to "Bank",
        )
        assertEquals("com.instagram.android", AppMatch.best(apps, "Insta", listOf("instagram.com")))
        assertEquals("com.starbucks.mobilecard", AppMatch.best(apps, "Coffee", listOf("starbucks.com")))
        assertEquals("com.amazon.mShop.android.shopping", AppMatch.best(apps, "Amazon", listOf("amazon.com")))
        assertEquals("com.chase.sig.android", AppMatch.best(apps, "Chase", listOf("chase.com")))
        // A note or card with exactly an app's name.
        assertEquals("com.netflix.mediaclient", AppMatch.best(apps, "Netflix", emptyList()))
        // Nothing that only looks alike: a different site, a too-short name, a generic word.
        assertNull(AppMatch.best(apps, "Bank", listOf("mybank.com")))
        assertNull(AppMatch.best(apps, "Go", emptyList()))
        assertNull(AppMatch.best(apps, "Shop", listOf("app.com")))
        // A login named for more than the app ("Netflix Family"), an app named for more than the login,
        // a login named after the app's package, a site named longer than its app.
        val more = apps + listOf("com.coinbase.android" to "Coinbase", "com.cronometer.android" to "Cronometer Pro",
            "com.xogrp.planner" to "The Knot", "com.ministrycentered.services" to "Planning Center")
        assertEquals("com.netflix.mediaclient", AppMatch.best(more, "Netflix Family", emptyList()))
        assertEquals("com.coinbase.android", AppMatch.best(more, "Coinbase Market", emptyList()))
        assertEquals("com.cronometer.android", AppMatch.best(more, "Cronometer", emptyList()))
        assertEquals("com.xogrp.planner", AppMatch.best(more, "com.xogrp.planner", emptyList()))
        assertEquals("com.ministrycentered.services", AppMatch.best(more, "Church", listOf("planningcenteronline.com")))
        assertNull(AppMatch.best(more, "Bank of somewhere", emptyList()))
    }

    @Test fun initialsTellLettersApart() {
        assertEquals("CK", Initials.of("Credit Karma"))
        assertEquals("CG", Initials.of("California Gov"))
        assertEquals("XP", Initials.of("com.xogrp.planner"))
        assertEquals("C", Initials.of("Cronometer"))
        assertEquals("BA", Initials.of("Bank of America"))
        assertEquals("KN", Initials.of("Kade's Netflix"))
        assertEquals("•", Initials.of("  "))
    }

    @Test fun theListSortsByDateAndUseInSections() {
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val now = 1_780_000_000_000L // a Tuesday afternoon, 2026
        val day = 86_400_000L
        fun at(name: String, ago: Long, uses: Int = 0) = Item(name = name, created = now - ago).apply { this.uses = uses; used = if (uses > 0) now - ago else 0 }
        val items = listOf(at("Old", 400 * day), at("Week", 3 * day, uses = 2), at("Now", 60_000L, uses = 9),
            at("Yday", day), at("Month", 20 * day, uses = 2), at("Also now", 120_000L))
        val added = ListOrder.sections(items, ListOrder.ADDED, now, utc)
        assertEquals(listOf("Today", "Yesterday", "Past 7 days", "Past 30 days"), added.take(4).map { it.first })
        assertEquals(listOf("Now", "Also now"), added[0].second.map { it.name })
        assertEquals(5, added.size)
        assertEquals(listOf("Old"), added.last().second.map { it.name })
        // Most used first; a tie goes to the one used last; never-used ones after, A–Z.
        val used = ListOrder.sections(items, ListOrder.USED, now, utc)
        assertEquals(listOf("Used most", "Not used yet"), used.map { it.first })
        assertEquals(listOf("Now", "Week", "Month"), used[0].second.map { it.name })
        assertEquals(listOf("Also now", "Old", "Yday"), used[1].second.map { it.name })
        // Changed goes by the last change, not when it was made.
        val edited = at("Edited", 300 * day).apply { updated = now - 1000 }
        assertEquals("Edited", ListOrder.sections(items + edited, ListOrder.CHANGED, now, utc)[0].second[0].name)
    }

    @Test fun addressesThatCantBeWebsitesAreFlagged() {
        // Fine: real endings, subdomains, ports and paths, other countries, home addresses, apps, nothing.
        for (ok in listOf("https://www.facebook.com/login", "accounts.google.com", "http://bbc.co.uk:8080/x", "shop.example.com",
                "https://münchen.de", "сайт.рф", "https://192.168.1.1", "http://router.lan", "nas.local", "localhost:3000",
                "router", "androidapp://com.instagram.android", "", "  "))
            assertNull(ok, Domains.addressProblem(ok))
        assertEquals("“.con” isn't a real website ending. Did you mean .com?", Domains.addressProblem("facebook.con"))
        assertEquals("“.cmo” isn't a real website ending. Did you mean .com?", Domains.addressProblem("https://chase.cmo/login"))
        assertEquals("“.example” isn't a real website ending", Domains.addressProblem("https://bank.example"))
        assertEquals("Missing an ending like .com", Domains.addressProblem("facebook"))
        assertEquals("Has spaces, which a website address can't have", Domains.addressProblem("my bank login"))
        assertEquals("Has symbols a website address can't have", Domains.addressProblem("facebook.com,"))
        assertEquals("Isn't written like a website address", Domains.addressProblem("face..book.com"))
        assertEquals("Starts with “ftp:”, so it isn't a website", Domains.addressProblem("ftp://files.example.com"))
        assertEquals("Starts with “android:”, so it isn't a website", Domains.addressProblem("android://abc@com.example.app/"))
        assertEquals("Has no site name after https://", Domains.addressProblem("https://"))
        assertEquals("“co.uk” is only an ending, with no site name", Domains.addressProblem("co.uk"))

        // Password health lists them (once per login), without counting them against the passwords.
        val bad = Item(name = "Forum", login = Login("me", "correct-horse-battery-staple-42", uris = mutableListOf(LoginUri("forum.con"))))
        val good = Item(name = "Mail", login = Login("me", "another-long-and-quiet-passphrase", uris = mutableListOf(LoginUri("mail.example.com"))))
        val r = Health.check(listOf(bad, good))
        assertEquals(listOf(bad.id), r.addresses.map { it.first.id })
        assertEquals(1, r.toLookAt)
        assertEquals(0, r.problems)
    }

    @Test fun madeIconsKeepTheirWordsAndLook() {
        assertEquals("F", Badge.letter("facebook"))
        assertEquals("EG", Badge.initials("Epic Games"))
        assertEquals("FS", Badge.initials("FreeSound"))
        assertEquals("N", Badge.initials("Netflix"))
        assertEquals("BOA", Badge.initials("Bank of America Online"))
        assertEquals(listOf("Free", "Sound"), Badge.lines("FreeSound"))
        assertEquals(listOf("Epic", "Games"), Badge.lines("Epic Games"))
        assertEquals(listOf("Bank of", "America"), Badge.lines("Bank of America"))
        assertEquals(listOf("Netflix"), Badge.lines("Netflix"))
        assertEquals(listOf("EG"), Badge.lines("EG"))

        val i = Item(name = "Epic Games").apply { badge = Badge("EG", Badge.COLORS[2], Badge.SOFT, Badge.MONO) }
        val back = Item.fromJson(i.toJson()).badge!!
        assertEquals("EG", back.text)
        assertEquals(Badge.COLORS[2], back.color)
        assertEquals(Badge.SOFT, back.look)
        assertEquals(Badge.MONO, back.font)
        // Anything odd in the file is ignored rather than drawn wrong.
        assertNull(Badge.fromJson(org.json.JSONObject().put("text", " ").put("color", "#123456")))
        assertNull(Badge.fromJson(org.json.JSONObject().put("text", "A").put("color", "blue")))
        val odd = Badge.fromJson(org.json.JSONObject().put("text", "A".repeat(40)).put("color", "#3E9E94").put("look", "neon"))!!
        assertEquals(Badge.MAX, odd.text.length)
        assertEquals(Badge.FILL, odd.look)
        assertNull(Item.fromJson(Item(name = "x").toJson()).badge)
    }

    @Test fun theListLeavesOutASiteTheNameAlreadySays() {
        fun at(name: String, uri: String) = Item(name = name, login = Login(uris = mutableListOf(LoginUri(uri)))).quietSite
        assertEquals("", at("Facebook", "https://www.facebook.com/login"))
        assertEquals("", at("Epic Games", "https://store.epicgames.com"))
        assertEquals("", at("Amazon UK", "https://www.amazon.co.uk"))
        assertEquals("", at("Steam", "https://store.steampowered.com"))
        assertEquals("", at("Instagram", "androidapp://com.instagram.android"))
        // A name that doesn't say where it is keeps its site.
        assertEquals("accounts.google.com", at("Gmail", "https://accounts.google.com"))
        assertEquals("sony.com", at("PlayStation", "https://sony.com"))
        assertEquals("com.chase.sig.android", at("Bank", "androidapp://com.chase.sig.android"))
        assertEquals("x.com", at("X", "https://x.com"))
        assertEquals("", at("Nothing", ""))
    }

    /** Records what a path does, and how far its points reach. */
    private class Rec : PathSink {
        val ops = ArrayList<String>()
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var endX = 0f; var endY = 0f
        private fun at(x: Float, y: Float) { minX = minOf(minX, x); maxX = maxOf(maxX, x); minY = minOf(minY, y); maxY = maxOf(maxY, y); endX = x; endY = y }
        override fun moveTo(x: Float, y: Float) { ops.add("M"); at(x, y) }
        override fun lineTo(x: Float, y: Float) { ops.add("L"); at(x, y) }
        override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) { ops.add("C"); at(x, y) }
        override fun quadTo(x1: Float, y1: Float, x: Float, y: Float) { ops.add("Q"); at(x, y) }
        override fun close() { ops.add("Z") }
    }

    @Test fun svgPathsReadEveryCommand() {
        val r = Rec()
        SvgPath.parse("M0 0h24v24H0z", r)
        assertEquals(listOf("M", "L", "L", "L", "Z"), r.ops)
        // Packed numbers and arc flags, the way Simple Icons writes them.
        val a = Rec()
        SvgPath.parse("M12 0a12 12 0 110 24A12 12 0 0112 0zm-.5.5l1-1", a)
        assertEquals(12f, a.maxX - 12f, 0.01f)       // the circle reaches x = 24
        assertEquals(0f, a.minX, 0.01f)
        assertEquals(24f, a.maxY, 0.01f)
        assertEquals("M", a.ops[a.ops.size - 2])     // after z, the m starts again from 12,0
        assertEquals(12.5f, a.endX, 0.001f)
        assertEquals(-0.5f, a.endY, 0.001f)
        val q = Rec()
        SvgPath.parse("M0 0Q5 5 10 0T20 0s5 5 10 0", q)
        assertEquals(listOf("M", "Q", "Q", "C"), q.ops)
        assertEquals(30f, q.endX, 0.001f)
    }

    @Test fun everyBuiltInLogoReads() {
        val f = listOf("src/main/assets/logos/paths.tsv", "app/src/main/assets/logos/paths.tsv").map { File(it) }.first { it.exists() }
        var n = 0
        f.forEachLine { line ->
            val (slug, d) = line.split('\t', limit = 2)
            val r = Rec()
            try { SvgPath.parse(d, r) } catch (e: Exception) { fail("$slug: ${e.message}") }
            assertTrue(slug, r.ops.isNotEmpty() && r.minX > -1f && r.maxX < 25f && r.minY > -1f && r.maxY < 25f)
            n++
        }
        assertTrue(n > 3000)
    }

    @Test fun logosMatchStrictly() {
        val keys = mapOf("instagram" to "instagram", "bookingcom" to "bookingdotcom", "visa" to "visa",
            "americanexpress" to "americanexpress", "netflix" to "netflix", "passport" to "passport", "x" to "x")
        assertEquals("instagram", LogoMatch.best(keys, "Insta", listOf("instagram.com")))
        assertEquals("bookingdotcom", LogoMatch.best(keys, "Trips", listOf("booking.com")))
        assertEquals("x", LogoMatch.best(keys, "Twitter", listOf("x.com")))
        assertEquals("americanexpress", LogoMatch.best(keys, "Blue card", emptyList(), "Amex"))
        assertEquals("visa", LogoMatch.best(keys, "Debit", emptyList(), "VISA"))
        assertEquals("netflix", LogoMatch.best(keys, "Netflix", emptyList()))
        // Everyday names and other sites don't get a logo.
        assertNull(LogoMatch.best(keys, "Passport", emptyList()))
        assertNull(LogoMatch.best(keys, "Bank", listOf("mybank.com")))
        // A name that starts with the brand, but not with an everyday word.
        val more = keys + mapOf("coinbase" to "coinbase", "line" to "line")
        assertEquals("coinbase", LogoMatch.best(more, "Coinbase Market", emptyList()))
        assertEquals("netflix", LogoMatch.best(more, "Netflix family plan", emptyList()))
        assertNull(LogoMatch.best(more, "Line of credit", emptyList()))
        assertNull(LogoMatch.best(more, "Passport renewal", emptyList()))
    }

    @Test fun picturesAndLogosAreKept() {
        val i = Item(name = "Coffee")
        i.picture = "UklGRg=="
        i.logo = "starbucks"
        val back = Item.fromJson(i.toJson())
        assertEquals("UklGRg==", back.picture)
        assertEquals("starbucks", back.logo)
        val plain = Item.fromJson(Item(name = "Plain").toJson())
        assertNull(plain.picture)
        assertNull(plain.logo)
        val letter = Item(name = "L").apply { logo = Item.NO_LOGO }
        assertEquals(Item.NO_LOGO, Item.fromJson(letter.toJson()).logo)
    }

    @Test fun websitesFoundOnThePhone() {
        // The site a passkey was made for, then a web address in the notes (www. and a full stop dropped).
        val pk = Item(name = "Shop", login = Login("sam", "pw")).apply { login!!.passkeys.add(org.json.JSONObject().put("rpId", "shop.example.com")) }
        assertEquals("shop.example.com", SiteHints.own(pk)?.first)
        val notes = Item(name = "Library", login = Login("s", "p"), notes = "Renew at https://www.library.example.com/account.")
        assertEquals("library.example.com", SiteHints.own(notes)?.first)
        // Only real web addresses: not mailto:, not a made-up ending; a later good one still counts.
        assertNull(SiteHints.own(Item(name = "X", login = Login(), notes = "mailto:a@b.com or https://thing.con")))
        assertEquals("good.example.org", SiteHints.own(Item(name = "Y", login = Login(), notes = "https://thing.con then https://good.example.org/x"))?.first)
        // An app's proved sites: the one named like the login (the shortest of several)...
        assertEquals("chase.com", SiteHints.fromApp("Chase", "Chase", listOf("www.chase.com", "secure.chase.com", "chase.co.uk", "jpmorgan.com"), false))
        // ...never one named otherwise, unless the login was saved from that app and it has just one.
        assertNull(SiteHints.fromApp("Bank", "Mobile Banking", listOf("evil.example.com"), false))
        assertEquals("example.com", SiteHints.fromApp("Bank", "Mobile Banking", listOf("app.example.com"), true))
        assertNull(SiteHints.fromApp("Bank", "Mobile Banking", listOf("one.com", "two.com"), true))
        // A login that has a website needs none; one with only an app does.
        assertFalse(SiteHints.needsSite(Item(name = "A", login = Login().apply { uris.add(LoginUri("https://a.com")) })))
        assertTrue(SiteHints.needsSite(Item(name = "B", login = Login().apply { uris.add(LoginUri("androidapp://com.b.app")) })))
        // So does one whose only address can't be a website.
        assertTrue(SiteHints.needsSite(Item(name = "C", login = Login().apply { uris.add(LoginUri("library card portal")) })))
    }
}
