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
}
