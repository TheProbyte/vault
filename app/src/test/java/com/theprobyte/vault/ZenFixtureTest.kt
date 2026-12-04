package com.theprobyte.vault

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * Makes what Vault for Zen (zen/) is checked against: a backup file made by this code, with made-up
 * items and a made-up password, plus what this code says about it (2FA codes, which sites match,
 * search order). zen/test/run.mjs opens the file in the browser's way and must agree with every line.
 * Written to app/build/zen-fixture/, never committed.
 */
class ZenFixtureTest {

    companion object {
        const val PASSWORD = "correct horse battery staple · ünïcode"

        @BeforeClass @JvmStatic
        fun load() = CoreTest.loadSuffixList()

        private fun out(): File {
            val f = if (File("src/main").exists()) File("build/zen-fixture") else File("app/build/zen-fixture")
            f.mkdirs()
            return f
        }

        fun items(): VaultData {
            val d = VaultData()
            fun login(name: String, user: String, pass: String, vararg uris: String, totp: String = "", fav: Boolean = false, folder: String = "") =
                Item(name = name, folder = folder, favorite = fav,
                    login = Login(user, pass, totp).also { l -> uris.forEach { l.uris.add(LoginUri(it)) } }).also { d.items.add(it) }
            login("GitHub", "sam.rivera", "gh-made-up-1", "https://github.com", totp = "JBSWY3DPEHPK3PXP", fav = true, folder = "Work")
            login("Google", "sam.rivera@example.com", "goo-made-up-2", "accounts.google.com",
                totp = "otpauth://totp/Google:sam?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&algorithm=SHA256&digits=8&period=60")
            login("Acme Bank", "sam", "bank-made-up-3", "https://www.acmebank.example.com/login", folder = "Money")
            login("BBC", "sam", "bbc-made-up-4", "https://www.bbc.co.uk")
            login("Router", "admin", "router-made-up-5", "http://192.168.1.1")
            login("Amazon", "sam", "amz-made-up-6", "https://www.amazon.com", "androidapp://com.amazon.mShop.android.shopping")
            login("Exact only", "sam", "exact-made-up-7", "https://login.example.org").also { it.login!!.uris[0].match = Match.HOST }
            login("Never", "sam", "never-made-up-8", "https://never.example.net").also { it.login!!.uris[0].match = Match.NEVER }
            login("Old site", "sam", "trash-made-up-9", "https://github.com").also { it.deleted = 1_700_000_000_000L }
            login("Not a site", "sam", "js-made-up-10", "javascript:alert(1)")
            d.items.add(Item(kind = Kind.NOTE, name = "Wi-Fi at home", notes = "Network: Made Up\nPassword: also-made-up"))
            d.items.add(Item(kind = Kind.CARD, name = "Made-up Visa", card = Card("Sam Rivera", "4111111111111111", "Visa", "4", "2030", "123")))
            d.items.add(Item(kind = Kind.IDENTITY, name = "Me", identity = JSONObject().put("firstName", "Sam").put("lastName", "Rivera")))
            d.items.last().fields.add(CustomField("Member no.", "A-123", FieldType.TEXT))
            d.items.last().fields.add(CustomField("PIN", "9876", FieldType.HIDDEN))
            d.folders.addAll(listOf("Money", "Work"))
            return d
        }
    }

    @Test fun writeFixture() {
        val d = items()
        val (file, key) = VaultFile.create(PASSWORD.toCharArray(), d.toBytes())
        val bytes = file.backup(key).encode()
        val dir = out()
        File(dir, "fixture.vault").writeBytes(bytes)

        val expect = JSONObject()
        expect.put("password", PASSWORD)
        expect.put("json", String(file.readItems(key), Charsets.UTF_8))

        // 2FA codes at fixed moments.
        val times = listOf(59_000L, 1_111_111_109_000L, 1_234_567_890_000L, 2_000_000_000_000L)
        val totp = JSONArray()
        for (it in d.items) {
            val t = Totp.parse(it.login?.totp.orEmpty()) ?: continue
            totp.put(JSONObject().put("totp", it.login!!.totp).put("codes", JSONArray(times.map { ms -> JSONArray().put(ms).put(t.code(ms)) })))
        }
        expect.put("totp", totp)

        // Where each host's registrable part ends.
        val hosts = listOf("accounts.google.com", "google.com", "google.com.evil.io", "www.bbc.co.uk", "co.uk", "localhost",
            "192.168.1.1", "foo.github.io", "github.io", "a.b.kawasaki.jp", "city.kawasaki.jp", "b.city.kawasaki.jp",
            "münchen.de", "WWW.Example.COM.", "sub.example.co.jp", "s3.amazonaws.com", "x.s3.amazonaws.com", "com")
        val reg = JSONArray()
        for (h in hosts) reg.put(JSONArray().put(h).put(Domains.registrable(h) ?: JSONObject.NULL))
        expect.put("registrable", reg)

        val uris = listOf("https://github.com/login", "github.com", "example.com:8080/x", "javascript:alert(1)",
            "androidapp://com.example", "https://user:pw@host.example.com:443/a?b#c", "http://[::1]:8080/", "ftp://files.example.com",
            "mailto:sam@example.com", "HTTPS://WWW.Example.COM./", "")
        val hostOf = JSONArray()
        for (u in uris) hostOf.put(JSONArray().put(u).put(Domains.hostOf(u) ?: JSONObject.NULL))
        expect.put("hostOf", hostOf)

        // Which logins fit which site.
        val sites = listOf("github.com", "gist.github.com", "github.com.evil.io", "accounts.google.com", "mail.google.com",
            "acmebank.example.com", "www.bbc.co.uk", "bbc.co.uk", "192.168.1.1", "192.168.1.2", "www.amazon.com",
            "login.example.org", "www.login.example.org", "never.example.net", "evil.io")
        val m = JSONArray()
        for (s in sites) m.put(JSONArray().put(s).put(JSONArray(d.live().filter { Domains.matches(it, s, null) }.map { it.id })))
        expect.put("matches", m)

        // Forgiving search, best first.
        val queries = listOf("gthb", "amazom", "bank", "sam", "acme bank", "work", "g", "zzz")
        val q = JSONArray()
        for (s in queries) q.put(JSONArray().put(s).put(JSONArray(Search.matches(d.live(), s).map { it.id })))
        expect.put("search", q)

        File(dir, "expect.json").writeText(expect.toString(2))
        assertTrue(File(dir, "fixture.vault").length() > 100)
    }
}
