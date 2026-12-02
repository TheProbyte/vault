package com.theprobyte.vault

import java.net.IDN

/**
 * Which saved login belongs to which site or app. This is where password managers get phished, so it's
 * strict: websites match by registrable domain (accounts.google.com and google.com match, but
 * google.com.evil.io is evil.io and matches nothing), using the Public Suffix List bundled in assets.
 * Apps match by package name, and the app's signing certificate is checked separately (see [AppCerts]).
 */
object Domains {
    private var rules: HashSet<String> = HashSet()
    private var wildcards: HashSet<String> = HashSet()
    private var exceptions: HashSet<String> = HashSet()
    @Volatile var loaded = false
        private set

    const val APP_SCHEME = "androidapp://"

    /** Loads the Public Suffix List (one rule per line, comments already stripped). */
    @Synchronized
    fun load(lines: Sequence<String>) {
        val r = HashSet<String>()
        val w = HashSet<String>()
        val e = HashSet<String>()
        for (raw in lines) {
            val line = raw.trim().substringBefore(' ')
            if (line.isEmpty() || line.startsWith("//")) continue
            when {
                line.startsWith("!") -> e.add(ascii(line.substring(1)))
                line.startsWith("*.") -> w.add(ascii(line.substring(2)))
                else -> r.add(ascii(line))
            }
        }
        rules = r; wildcards = w; exceptions = e
        loaded = true
    }

    private fun ascii(s: String): String = try {
        IDN.toASCII(s, IDN.ALLOW_UNASSIGNED).lowercase()
    } catch (e: Exception) {
        s.lowercase()
    }

    /** The part a person registers: "google.com" for accounts.google.com, "bbc.co.uk" for www.bbc.co.uk. */
    fun registrable(hostIn: String): String? {
        val host = ascii(hostIn.trim().trimEnd('.'))
        if (host.isEmpty()) return null
        if (isIp(host) || !host.contains('.')) return host
        val labels = host.split('.')
        // Find the public suffix: an exception rule wins, then the longest matching rule, else the last label.
        var suffixLen = 1
        for (i in labels.indices) {
            val candidate = labels.subList(i, labels.size).joinToString(".")
            if (exceptions.contains(candidate)) {
                suffixLen = labels.size - i - 1
                break
            }
            val parent = if (i + 1 < labels.size) labels.subList(i + 1, labels.size).joinToString(".") else ""
            val n = labels.size - i
            if (rules.contains(candidate) || (parent.isNotEmpty() && wildcards.contains(parent))) {
                if (n > suffixLen) suffixLen = n
            }
        }
        if (suffixLen >= labels.size) return null // the host is itself a public suffix ("co.uk")
        return labels.subList(labels.size - suffixLen - 1, labels.size).joinToString(".")
    }

    private fun isIp(h: String) = h.all { it.isDigit() || it == '.' } || h.contains(':')

    /** The host of a saved address; adds https:// when there's no scheme, like Bitwarden does. */
    fun hostOf(uri: String): String? {
        val u = uri.trim()
        if (u.isEmpty() || u.startsWith(APP_SCHEME)) return null
        val withScheme = if (u.contains("://")) u else "https://$u"
        val afterScheme = withScheme.substringAfter("://")
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val noUser = authority.substringAfterLast('@')
        val host = if (noUser.startsWith("[")) noUser.substringBefore(']').trimStart('[') else noUser.substringBefore(':')
        return host.lowercase().trimEnd('.').ifEmpty { null }
    }

    fun appPackage(uri: String): String? =
        if (uri.trim().startsWith(APP_SCHEME)) uri.trim().removePrefix(APP_SCHEME).trimEnd('/').ifEmpty { null } else null

    /** What to show for a saved address: the host for a site, the package for an app. */
    fun displayHost(uri: String): String = appPackage(uri) ?: hostOf(uri)?.removePrefix("www.") ?: uri

    /**
     * Does a saved address fit the screen asking? [webHost] is the site (from Chrome), [pkg] the app.
     * With only a host to go on, "starts with" and "exact" compare the host too.
     */
    fun matches(saved: LoginUri, webHost: String?, pkg: String?): Boolean {
        if (saved.match == Match.NEVER) return false
        val app = appPackage(saved.value)
        if (app != null) return webHost == null && pkg != null && app == pkg
        val want = webHost?.lowercase()?.trimEnd('.') ?: return false
        val have = hostOf(saved.value) ?: return false
        return when (saved.match) {
            Match.BASE -> {
                val a = registrable(have)
                val b = registrable(want)
                if (a == null || b == null) have == want else a == b
            }
            else -> have == want
        }
    }

    /** Does any of a login's addresses fit? */
    fun matches(item: Item, webHost: String?, pkg: String?): Boolean =
        item.login?.uris?.any { matches(it, webHost, pkg) } == true
}
