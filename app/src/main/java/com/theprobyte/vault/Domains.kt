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

    /** Set while the list is being read in the background at start; whatever needs it waits for it. */
    @Volatile private var loading: java.util.concurrent.CountDownLatch? = null

    /** Reads the list off the main thread (it's long), so Vault opens without waiting for it. */
    fun loadInBackground(open: () -> java.io.BufferedReader) {
        val latch = java.util.concurrent.CountDownLatch(1)
        loading = latch
        Thread({
            try { open().useLines { load(it) } } catch (e: Exception) {
                // Without the list, matching falls back to comparing whole hosts.
            } finally { latch.countDown() }
        }, "suffix-list").start()
    }

    /** Waits (briefly, and only the first time) for the list to finish reading. */
    private fun ready() {
        if (loaded) return
        try { loading?.await(5, java.util.concurrent.TimeUnit.SECONDS) } catch (e: InterruptedException) {}
    }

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
        ready()
        // Without the suffix list, only the exact same host counts (never a looser guess).
        if (!loaded) return host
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

    /**
     * The host of a saved website address; adds https:// when there's no scheme, like Bitwarden does.
     * Anything that isn't a web address (android://, ftp://, an app) has no host: it never matches a site.
     */
    fun hostOf(uri: String): String? {
        val u = uri.trim()
        if (u.isEmpty() || u.startsWith(APP_SCHEME)) return null
        // Anything that starts with a scheme ("mailto:", "javascript:", "android://") must be http or https.
        // A bare host with a port ("example.com:8080") isn't a scheme.
        Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):(.?)").find(u)?.let { m ->
            val scheme = m.groupValues[1].lowercase()
            val next = m.groupValues[2]
            val isPort = next.isNotEmpty() && next[0].isDigit()
            if (!isPort && !((scheme == "http" || scheme == "https") && u.substring(m.range.first + scheme.length).startsWith("://"))) return null
        }
        val withScheme = if (u.contains("://")) u else "https://$u"
        val afterScheme = withScheme.substringAfter("://")
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val noUser = authority.substringAfterLast('@')
        val host = if (noUser.startsWith("[")) noUser.substringBefore(']').trimStart('[') else noUser.substringBefore(':')
        return host.lowercase().trimEnd('.').ifEmpty { null }
    }

    /** Endings only found at home (a router, a NAS): fine, even though they're not on the internet. */
    private val HOME_ENDINGS = setOf("local", "lan", "home", "internal", "localdomain", "localhost", "router", "box")
    /** The endings most addresses use, for "did you mean .com?". */
    private val COMMON_ENDINGS = listOf("com", "org", "net", "io", "co", "uk", "de", "ca", "au", "edu", "gov", "app", "dev", "me", "us", "info")

    /**
     * Why a saved website address can't be a real website, in a few words, or null when it looks fine.
     * Worked out on the phone from the address alone: a made-up or misspelt ending (".con"), no ending
     * at all, spaces or symbols, or a non-web start like ftp:. Addresses at home (192.168.1.1, router.lan)
     * and apps are fine. It can't tell whether a real-looking site still exists: that needs the internet.
     */
    fun addressProblem(uri: String): String? {
        val u = uri.trim()
        if (u.isEmpty() || u.startsWith(APP_SCHEME)) return null
        ready()
        if (!loaded) return null
        val host = hostOf(u)
        if (host == null) {
            val scheme = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):").find(u)?.groupValues?.get(1)?.lowercase()
            return when (scheme) {
                null -> "Isn't written like a website address"
                "http", "https" -> "Has no site name after $scheme://"
                else -> "Starts with “$scheme:”, so it isn't a website"
            }
        }
        if (host == "localhost" || isIp(host)) return null
        if (host.any { it.isWhitespace() }) return "Has spaces, which a website address can't have"
        val a = ascii(host)
        if (!a.all { (it.code < 128 && it.isLetterOrDigit()) || it == '-' || it == '.' || it == '_' })
            return "Has symbols a website address can't have"
        val labels = a.split('.')
        if (labels.any { it.isEmpty() || it.length > 63 || it.startsWith('-') || it.endsWith('-') })
            return "Isn't written like a website address"
        if (labels.size == 1) return if (a in HOME_ENDINGS) null else "Missing an ending like .com"
        val end = labels.last()
        if (end in HOME_ENDINGS) return null
        if (!rules.contains(end) && !wildcards.contains(end)) {
            val near = COMMON_ENDINGS.firstOrNull { oneOff(it, end) }
            return "“.${host.substringAfterLast('.')}” isn't a real website ending" + (near?.let { ". Did you mean .$it?" } ?: "")
        }
        if (registrable(a) == null) return "“$host” is only an ending, with no site name"
        return null
    }

    /** One letter added, missing, changed or swapped with its neighbour ("con", "cmo", "comm" for "com"). */
    private fun oneOff(a: String, b: String): Boolean {
        if (a == b || kotlin.math.abs(a.length - b.length) > 1) return false
        if (a.length == b.length) {
            val diff = a.indices.filter { a[it] != b[it] }
            return diff.size == 1 || (diff.size == 2 && diff[1] == diff[0] + 1 && a[diff[0]] == b[diff[1]] && a[diff[1]] == b[diff[0]])
        }
        val (long, short) = if (a.length > b.length) a to b else b to a
        return long.indices.any { long.removeRange(it, it + 1) == short }
    }

    fun appPackage(uri: String): String? =
        if (uri.trim().startsWith(APP_SCHEME)) uri.trim().removePrefix(APP_SCHEME).trimEnd('/').ifEmpty { null } else null

    /** Is this an address a browser can open? Only those are offered as "Open site". */
    fun isWeb(uri: String) = hostOf(uri) != null

    /**
     * Google Passwords writes app logins as android://<certificate hash>@<package>/. Turns that into
     * Vault's androidapp://<package>, keeping the certificate (as hex) so it's checked from the first fill.
     */
    fun fromGoogleAndroid(uri: String): LoginUri? {
        val u = uri.trim()
        if (!u.startsWith("android://", ignoreCase = true)) return null
        val rest = u.substring(10)
        val at = rest.lastIndexOf('@')
        val pkg = (if (at >= 0) rest.substring(at + 1) else rest).trimEnd('/').substringBefore('/')
        if (pkg.isEmpty()) return null
        var pin: String? = null
        if (at > 0) {
            val hash = rest.substring(0, at)
            val bytes = try { java.util.Base64.getUrlDecoder().decode(hash.trimEnd('=')) } catch (e: Exception) {
                try { java.util.Base64.getDecoder().decode(hash) } catch (e2: Exception) { null }
            }
            if (bytes != null && bytes.size == 32) pin = bytes.joinToString("") { "%02x".format(it) }
        }
        return LoginUri(APP_SCHEME + pkg, Match.BASE, pin)
    }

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
