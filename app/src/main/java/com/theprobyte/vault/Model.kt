package com.theprobyte.vault

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/*
 * What's in the vault. The shape mirrors Bitwarden's on purpose, so imports map one to one and an
 * export could go back there. Saved as JSON (org.json, built into Android) inside the sealed blob.
 */

enum class Kind { LOGIN, NOTE, CARD, IDENTITY }

/** How a saved address is matched against the site or app asking, same choices as Bitwarden. */
enum class Match { BASE, HOST, STARTS, EXACT, NEVER }

enum class FieldType { TEXT, HIDDEN, BOOLEAN }

class LoginUri(
    var value: String,
    var match: Match = Match.BASE,
    /** For app logins: SHA-256 of the app's signing certificate, saved the first time Vault fills it. */
    var certPin: String? = null,
)

class Login(
    var username: String = "",
    var password: String = "",
    /** An otpauth:// address or a bare Base32 secret. */
    var totp: String = "",
    val uris: MutableList<LoginUri> = ArrayList(),
    /** Passkeys as they came in (kept whole so nothing is lost; Vault doesn't use them yet). */
    val passkeys: MutableList<JSONObject> = ArrayList(),
)

class Card(
    var holder: String = "",
    var number: String = "",
    var brand: String = "",
    var expMonth: String = "",
    var expYear: String = "",
    var code: String = "",
)

class CustomField(var name: String, var value: String, var type: FieldType = FieldType.TEXT)

class PastPassword(val password: String, val date: Long)

class Item(
    val id: String = UUID.randomUUID().toString(),
    var kind: Kind = Kind.LOGIN,
    var name: String = "",
    var folder: String = "",
    var favorite: Boolean = false,
    var login: Login? = null,
    var card: Card? = null,
    /** An identity's fields as they came in (name, address, phone…), shown as a list. */
    var identity: JSONObject? = null,
    val fields: MutableList<CustomField> = ArrayList(),
    var notes: String = "",
    val history: MutableList<PastPassword> = ArrayList(),
    val created: Long = System.currentTimeMillis(),
    var updated: Long = created,
    /** Set when moved to Trash; emptied after 30 days. */
    var deleted: Long? = null,
) {
    /** When it was last copied or filled, and how often: for "Recent" at the bottom of the list. */
    var used: Long = 0L
    var uses: Int = 0
    /** Your own picture for its tile (a small WebP, as text), kept in the vault like everything else. */
    var picture: String? = null
    /** A built-in logo picked for it by hand, or [NO_LOGO] for just the letter; null = found on its own. */
    var logo: String? = null

    /** Copied or filled just now. */
    fun touch(now: Long = System.currentTimeMillis()) { used = now; uses++ }

    val username get() = login?.username.orEmpty()

    /** The site shown under the name: the first address, without https:// or a trailing slash. */
    val site: String
        get() {
            val u = login?.uris?.firstOrNull()?.value ?: return ""
            return Domains.displayHost(u)
        }

    /**
     * The site as the list shows it under the name: left out when the name already says it (Facebook
     * at facebook.com, Instagram's app), so the line under the name is mostly the username.
     */
    val quietSite: String
        get() {
            val s = site
            if (s.isEmpty()) return ""
            val n = name.lowercase().filter { it.isLetterOrDigit() }
            if (n.length < 3) return s
            val u = login?.uris?.firstOrNull()?.value.orEmpty()
            val words = if (Domains.appPackage(u) != null)
                s.lowercase().split('.').filter { it !in PACKAGE_FILLER }
            else listOf((Domains.registrable(s) ?: s).lowercase().substringBefore('.'))
            val said = words.map { w -> w.filter { it.isLetterOrDigit() } }.any { w ->
                (w.length >= 3 && n.contains(w)) || (n.length >= 4 && w.contains(n))
            }
            return if (said) "" else s
        }

    /** A new password is set: the old one goes to history (the last 5). */
    fun setPassword(new: String, now: Long = System.currentTimeMillis()) {
        val l = login ?: return
        if (l.password == new) return
        if (l.password.isNotEmpty()) {
            history.add(0, PastPassword(l.password, now))
            while (history.size > 5) history.removeAt(history.size - 1)
        }
        l.password = new
    }

    fun copy(): Item = fromJson(toJson())

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("kind", kind.name)
        o.put("name", name)
        if (folder.isNotEmpty()) o.put("folder", folder)
        if (favorite) o.put("favorite", true)
        login?.let { l ->
            val lo = JSONObject()
            lo.put("username", l.username)
            lo.put("password", l.password)
            if (l.totp.isNotEmpty()) lo.put("totp", l.totp)
            val ua = JSONArray()
            for (u in l.uris) {
                val uo = JSONObject().put("value", u.value).put("match", u.match.name)
                u.certPin?.let { uo.put("cert", it) }
                ua.put(uo)
            }
            lo.put("uris", ua)
            if (l.passkeys.isNotEmpty()) lo.put("passkeys", JSONArray(l.passkeys))
            o.put("login", lo)
        }
        card?.let { c ->
            o.put("card", JSONObject().put("holder", c.holder).put("number", c.number).put("brand", c.brand)
                .put("expMonth", c.expMonth).put("expYear", c.expYear).put("code", c.code))
        }
        identity?.let { o.put("identity", it) }
        if (fields.isNotEmpty()) {
            val fa = JSONArray()
            for (f in fields) fa.put(JSONObject().put("name", f.name).put("value", f.value).put("type", f.type.name))
            o.put("fields", fa)
        }
        if (notes.isNotEmpty()) o.put("notes", notes)
        if (history.isNotEmpty()) {
            val ha = JSONArray()
            for (h in history) ha.put(JSONObject().put("password", h.password).put("date", h.date))
            o.put("history", ha)
        }
        o.put("created", created)
        o.put("updated", updated)
        if (used > 0) o.put("used", used)
        if (uses > 0) o.put("uses", uses)
        picture?.let { o.put("picture", it) }
        logo?.let { o.put("logo", it) }
        deleted?.let { o.put("deleted", it) }
        return o
    }

    companion object {
        const val NO_LOGO = "none"
        /** Parts of an app's package name that say nothing about which app it is. */
        private val PACKAGE_FILLER = setOf("com", "org", "net", "io", "co", "app", "apps", "android", "mobile", "client", "www")

        fun fromJson(o: JSONObject): Item {
            val it = Item(
                id = o.getString("id"),
                kind = enumOr(o.optString("kind"), Kind.LOGIN),
                name = o.optString("name"),
                folder = o.optString("folder"),
                favorite = o.optBoolean("favorite"),
                created = o.optLong("created", System.currentTimeMillis()),
                notes = o.optString("notes"),
            )
            it.updated = o.optLong("updated", it.created)
            it.used = o.optLong("used", 0L)
            it.uses = o.optInt("uses", 0)
            it.picture = o.optString("picture").ifEmpty { null }
            it.logo = if (o.has("logo")) o.optString("logo") else null
            it.deleted = if (o.has("deleted")) o.getLong("deleted") else null
            o.optJSONObject("login")?.let { lo ->
                val l = Login(lo.optString("username"), lo.optString("password"), lo.optString("totp"))
                lo.optJSONArray("uris")?.let { ua ->
                    for (i in 0 until ua.length()) {
                        val uo = ua.getJSONObject(i)
                        l.uris.add(LoginUri(uo.optString("value"), enumOr(uo.optString("match"), Match.BASE),
                            uo.optString("cert").ifEmpty { null }))
                    }
                }
                lo.optJSONArray("passkeys")?.let { pa -> for (i in 0 until pa.length()) l.passkeys.add(pa.getJSONObject(i)) }
                it.login = l
            }
            o.optJSONObject("card")?.let { c ->
                it.card = Card(c.optString("holder"), c.optString("number"), c.optString("brand"),
                    c.optString("expMonth"), c.optString("expYear"), c.optString("code"))
            }
            it.identity = o.optJSONObject("identity")
            o.optJSONArray("fields")?.let { fa ->
                for (i in 0 until fa.length()) {
                    val f = fa.getJSONObject(i)
                    it.fields.add(CustomField(f.optString("name"), f.optString("value"), enumOr(f.optString("type"), FieldType.TEXT)))
                }
            }
            o.optJSONArray("history")?.let { ha ->
                for (i in 0 until ha.length()) {
                    val h = ha.getJSONObject(i)
                    it.history.add(PastPassword(h.optString("password"), h.optLong("date")))
                }
            }
            return it
        }

        inline fun <reified E : Enum<E>> enumOr(name: String, fallback: E): E =
            enumValues<E>().firstOrNull { it.name == name } ?: fallback
    }
}

/** Everything in the vault: the items and the folder names. */
class VaultData(val items: MutableList<Item> = ArrayList(), val folders: MutableList<String> = ArrayList()) {

    fun live(): List<Item> = items.filter { it.deleted == null }

    /** The few used most recently (in the last 30 days), newest last: they sit right above the dock. */
    fun recent(n: Int = 5, now: Long = System.currentTimeMillis()): List<Item> =
        live().filter { it.used > 0 && it.used > now - 30L * 86_400_000 }.sortedByDescending { it.used }.take(n).reversed()
    fun trash(): List<Item> = items.filter { it.deleted != null }
    fun byId(id: String): Item? = items.firstOrNull { it.id == id }

    /** Trash older than 30 days is gone for good. */
    fun purgeTrash(now: Long = System.currentTimeMillis()): Boolean {
        val cutoff = now - 30L * 24 * 3600 * 1000
        return items.removeAll { d -> d.deleted?.let { it < cutoff } == true }
    }

    fun toJson(): JSONObject {
        val ia = JSONArray()
        for (i in items) ia.put(i.toJson())
        return JSONObject().put("v", 1).put("items", ia).put("folders", JSONArray(folders))
    }

    fun toBytes(): ByteArray = toJson().toString().toByteArray(Charsets.UTF_8)

    companion object {
        fun fromBytes(b: ByteArray): VaultData {
            val o = JSONObject(String(b, Charsets.UTF_8))
            val d = VaultData()
            o.optJSONArray("items")?.let { ia -> for (i in 0 until ia.length()) d.items.add(Item.fromJson(ia.getJSONObject(i))) }
            o.optJSONArray("folders")?.let { fa -> for (i in 0 until fa.length()) d.folders.add(fa.getString(i)) }
            return d
        }
    }
}
