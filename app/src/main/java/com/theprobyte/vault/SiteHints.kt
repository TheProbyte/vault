package com.theprobyte.vault

import android.content.Context

/**
 * Websites for logins that have none, found on the phone (nothing is looked up online): the site a
 * login's passkey was made for, a web address in its notes or fields, or a website its app has proved
 * is its own (an app from Google Play or the phone's maker, named like the login). Autofill offers a
 * login on a site only once it's saved with one, so nothing is added until you say so, and it can be
 * undone.
 */
object SiteHints {
    class Hint(val item: Item, val site: String, val why: String) {
        /** How it's saved: a plain https address, matched by its registrable domain like any other. */
        val address get() = "https://$site"
    }

    private val URL = Regex("""https?://[^\s<>"'()\[\]{}]+""", RegexOption.IGNORE_CASE)

    private fun norm(s: String) = s.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }

    /** A login with no website saved (an app, or nothing, or an address that isn't a site). */
    fun needsSite(it: Item): Boolean =
        it.deleted == null && it.kind == Kind.LOGIN &&
            it.login?.uris.orEmpty().none { u -> Domains.isWeb(u.value) && Domains.addressProblem(u.value) == null }

    /** Every login that needs a site and has one found for it. */
    fun find(ctx: Context, items: List<Item>): List<Hint> = items.filter { needsSite(it) }.mapNotNull { forItem(ctx, it) }

    /**
     * What was found for each login, until it changes: asking an app which websites it has proved is
     * slow-ish, and an item page opening shouldn't wait on it twice. Forgotten on lock.
     */
    private val found = HashMap<String, Hint?>()
    private val NOTHING = Hint(Item(), "", "")

    fun forget() = found.clear()

    /** The site found for [it], or null. */
    fun forItem(ctx: Context, it: Item): Hint? {
        if (!needsSite(it)) return null
        val key = it.id + ":" + it.updated + ":" + it.notes.hashCode()
        found[key]?.let { h -> return if (h === NOTHING) null else Hint(it, h.site, h.why) }
        val h = look(ctx, it)
        found[key] = h ?: NOTHING
        return h
    }

    private fun look(ctx: Context, it: Item): Hint? {
        own(it)?.let { (site, why) -> return Hint(it, site, why) }
        val (pkg, label) = AppIcons.appOf(it) ?: return null
        if (!AppCerts.fromTrustedSource(ctx, pkg)) return null
        val saved = it.login?.uris.orEmpty().any { u -> Domains.appPackage(u.value) == pkg }
        val site = fromApp(it.name, label, verifiedHosts(ctx, pkg), saved) ?: return null
        return Hint(it, site, "From the $label app")
    }

    /** From the login itself: the site its passkey was made for, or a web address in its notes or fields. */
    fun own(it: Item): Pair<String, String>? {
        for (pk in it.login?.passkeys.orEmpty()) {
            val rp = pk.optString("rpId").trim().lowercase()
            if (rp.isNotEmpty() && Domains.isWeb(rp) && Domains.addressProblem(rp) == null) return rp to "From its passkey"
        }
        URL.findAll(it.notes).firstNotNullOfOrNull { m -> siteOf(m.value) }?.let { s -> return s to "From its notes" }
        for (f in it.fields) {
            if (f.type == FieldType.HIDDEN) continue
            URL.findAll(f.value).firstNotNullOfOrNull { m -> siteOf(m.value) }?.let { s -> return s to "From its ${f.name.ifEmpty { "own" }} field" }
        }
        return null
    }

    private fun siteOf(url: String): String? {
        val host = Domains.hostOf(url.trimEnd('.', ',', ';', ':', '!', '?')) ?: return null
        if (Domains.addressProblem(host) != null || !host.contains('.')) return null
        return host.removePrefix("www.")
    }

    /**
     * From an app: of the websites it has proved are its own ([hosts]), the one named like the login or
     * the app. When the login was saved from that app ([saved]) and the app has only one site, that one.
     */
    fun fromApp(name: String, appName: String, hosts: List<String>, saved: Boolean): String? {
        val domains = hosts.map { it.removePrefix("*.") }.mapNotNull { Domains.registrable(it) }
            .filter { it.contains('.') && Domains.addressProblem(it) == null }.distinct()
        if (domains.isEmpty()) return null
        val names = listOf(norm(name), norm(appName)).filter { it.length >= 3 }.distinct()
        val named = domains.filter { d -> norm(d.substringBefore('.')) in names }
        // Of several (chase.com, chase.co.uk), the shortest.
        if (named.isNotEmpty()) return named.minWith(compareBy({ it.length }, { it }))
        if (saved && domains.size == 1) return domains[0]
        return null
    }

    /** The websites [pkg] has proved are its own (Android checked them when it was installed). */
    private fun verifiedHosts(ctx: Context, pkg: String): List<String> = try {
        val dvm = ctx.getSystemService(android.content.pm.verify.domain.DomainVerificationManager::class.java)
        dvm?.getDomainVerificationUserState(pkg)?.hostToStateMap
            ?.filterValues { it == android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_VERIFIED }
            ?.keys?.toList().orEmpty()
    } catch (e: Exception) {
        emptyList()
    }

    /** Saves [hints]' sites into their logins; the undo pill takes them out again. */
    fun add(host: MainActivity, hints: List<Hint>) {
        if (hints.isEmpty()) return
        val added = ArrayList<Pair<String, LoginUri>>()
        for (h in hints) {
            val l = Session.data?.byId(h.item.id)?.login ?: continue
            val u = LoginUri(h.address)
            l.uris.add(u)
            Session.data?.byId(h.item.id)?.updated = System.currentTimeMillis()
            added.add(h.item.id to u)
        }
        Session.save(host)
        Buzz.buzz(host.window.decorView, Buzz.Kind.CONFIRM)
        host.undo.show(if (added.size == 1) "Website added" else "${added.size} websites added") {
            for ((id, u) in added) Session.data?.byId(id)?.login?.uris?.remove(u)
            Session.save(host)
            host.top()?.onShown()
        }
        host.top()?.onShown()
    }
}
