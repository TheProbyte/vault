package com.theprobyte.vault

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.Presentations
import android.service.autofill.SaveCallback
import android.service.autofill.SaveInfo
import android.service.autofill.SaveRequest
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.widget.RemoteViews

/**
 * The only part of Vault that touches other apps' text fields. It answers fast and never decrypts
 * anything: it finds matching logins in the sealed fill index and offers their labels. Each offer
 * carries an unlock step (FillActivity), which decrypts that one login only after you pick it.
 */
class VaultAutofillService : AutofillService() {

    override fun onFillRequest(request: FillRequest, cancellationSignal: CancellationSignal, callback: FillCallback) {
        try {
            callback.onSuccess(respond(request))
        } catch (e: Exception) {
            // Never throw from here: no answer is better than a crash in someone else's app.
            FillStatus.asked = FillStatus.Asked(System.currentTimeMillis(), "", "Vault couldn't answer (${FillStatus.kind(e)}).")
            callback.onSuccess(null)
        }
    }

    private fun respond(request: FillRequest): FillResponse? {
        // The lock timer may have run out while Vault was paused in the background.
        Session.checkExpiry(this)
        val structure = request.fillContexts.lastOrNull()?.structure ?: return null
        val form = FormParser.parse(structure) { Browsers.trusted(this, it) }
        if (form.pkg == packageName || form.pkg in NEVER_FILL) return null
        if (form.isEmpty()) {
            FillStatus.asked = FillStatus.Asked(System.currentTimeMillis(), form.pkg, "Vault found no sign-in fields there.")
            return null
        }

        val r = FillResponse.Builder()
        var count = 0
        // Suggestions can also show as chips on the keyboard (Gboard), when it asks for them.
        val inline = Inline(this, request)
        val locked = !Session.unlocked
        val matches = Session.readIndex(this).filter { e -> e.uris.any { Domains.matches(it, form.webDomain, form.pkg) } }
            .sortedBy { it.name.lowercase() }
        val loginIds = form.usernames + form.passwords
        if (loginIds.isNotEmpty()) {
            for (m in matches.take(8)) {
                val label = m.user.ifEmpty { m.name }
                val site = form.webDomain?.removePrefix("www.") ?: m.name
                val sub = if (m.user.isEmpty()) site else "${m.name} · $site"
                r.addDataset(dataset(this, label, sub, loginIds, FillActivity.intent(this, FillActivity.MODE_FILL, form, m.id), inline.next(label, sub)))
                count++
            }
        }
        if (form.otps.isNotEmpty()) {
            for (m in matches.filter { it.hasTotp }.take(3)) {
                r.addDataset(dataset(this, "2FA code", m.name, form.otps, FillActivity.intent(this, FillActivity.MODE_CODE, form, m.id), inline.next("2FA code", m.name)))
                count++
            }
        }
        // Signing up somewhere: a strong new password, filled in (and offered to save when you submit).
        if (form.newPassword && form.passwords.isNotEmpty()) {
            r.addDataset(dataset(this, "Use a strong new password", "Vault will offer to save it", form.passwords,
                FillActivity.intent(this, FillActivity.MODE_GENERATE, form, null), inline.next("Strong password", "New")))
        }
        // Always a way to find any login by hand, or to unlock first when nothing is known while locked.
        // A plain chip, never pinned: the keyboard squeezes a pinned one into its mic's spot, as a dot.
        val anyIds = (loginIds + form.otps).distinct()
        val title = if (locked && count == 0) "Unlock Vault" else "Search Vault"
        r.addDataset(dataset(this, title, if (count == 0) "Pick a login to fill" else "Something else",
            anyIds, FillActivity.intent(this, FillActivity.MODE_PICK, form, null), inline.next(title, null)))
        val found = if (count == 0) "nothing fit, so it offered $title" else if (count == 1) "1 login fit" else "$count logins fit"
        val where = if (inline.shown > 0) "on the keyboard" else "in a list under the field"
        FillStatus.asked = FillStatus.Asked(System.currentTimeMillis(), form.pkg,
            (if (locked) "Vault was locked and ${FillStatus.read ?: "its list wasn't read"}: " else "Vault was open: ") + "$found, $where. " +
                "It saw ${FillStatus.boxes(form.usernames.size, "username")} and ${FillStatus.boxes(form.passwords.size, "password")}.")

        if (form.passwords.isNotEmpty()) {
            val save = SaveInfo.Builder(
                SaveInfo.SAVE_DATA_TYPE_PASSWORD or (if (form.usernames.isNotEmpty()) SaveInfo.SAVE_DATA_TYPE_USERNAME else 0),
                form.passwords.toTypedArray(),
            )
            if (form.usernames.isNotEmpty()) save.setOptionalIds(form.usernames.toTypedArray())
            save.setFlags(SaveInfo.FLAG_SAVE_ON_ALL_VIEWS_INVISIBLE)
            r.setSaveInfo(save.build())
        }
        return r.build()
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        try {
            var user = ""
            var pass = ""
            var form: FormParser.Form? = null
            // A two-step login arrives as several screens: take the last value seen for each.
            for (ctx in request.fillContexts) {
                val f = FormParser.parse(ctx.structure) { Browsers.trusted(this, it) }
                if (form == null || f.webDomain != null) form = f
                f.usernameValue?.takeIf { it.isNotEmpty() }?.let { user = it }
                f.passwordValue?.takeIf { it.isNotEmpty() }?.let { pass = it }
            }
            val fm = form
            if (fm == null || pass.isEmpty()) { callback.onSuccess(); return }
            val i = FillActivity.saveIntent(this, fm, user, pass)
            // Hand off to the confirm screen: unlock, then encrypt and write. Nothing is written from here.
            val pi = PendingIntent.getActivity(this, nextCode(), i, PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            callback.onSuccess(pi.intentSender)
        } catch (e: Exception) {
            callback.onFailure("Vault couldn't read that form")
        }
    }

    companion object {
        /** Never offered: Vault itself, and the system's own lock and settings screens. */
        val NEVER_FILL = setOf("com.android.systemui", "com.android.settings")

        private var code = 0
        fun nextCode(): Int = synchronized(this) { ++code }

        /** Whatever is already in a field: Vault's offers show over it. */
        private val ANYTHING = java.util.regex.Pattern.compile(".*", java.util.regex.Pattern.DOTALL)

        @Suppress("DEPRECATION")
        fun dataset(ctx: Context, title: String, sub: String, ids: List<AutofillId>, auth: Intent,
                    inline: android.service.autofill.InlinePresentation? = null): Dataset {
            val rv = RemoteViews(ctx.packageName, R.layout.fill_row)
            rv.setTextViewText(R.id.title, title)
            rv.setTextViewText(R.id.subtitle, sub)
            val pb = Presentations.Builder().setMenuPresentation(rv)
            if (inline != null) pb.setInlinePresentation(inline)
            val pres = pb.build()
            val b = Dataset.Builder(pres)
            // No values here: they arrive from FillActivity after unlocking, and replace whatever is in
            // the fields. Each field matches any words already in it, so a remembered username doesn't
            // hide Vault: without a filter of its own, Android hides an offer that has no value yet as
            // soon as a field has anything in it.
            val any = android.service.autofill.Field.Builder().setFilter(ANYTHING).build()
            for (id in ids) b.setField(id, any)
            val pi = PendingIntent.getActivity(ctx, nextCode(), auth, PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE)
            b.setAuthentication(pi.intentSender)
            return b.build()
        }
    }
}

/**
 * What autofill last did, for Settings › Autofill, so an offer that never showed up can be explained.
 * Memory only: counts, times, the asking app and kinds of errors. Never a login's name, username or site.
 */
object FillStatus {
    /** The sealed list autofill reads while Vault is locked, written at unlock and on every save. */
    class Note(val ok: Boolean, val count: Int, val trouble: String?, val at: Long = System.currentTimeMillis())
    @Volatile var sealed: Note? = null

    /** How the last read of the sealed list went, in words ("its list had 143 logins"). */
    @Volatile var read: String? = null

    /** The last time an app asked for logins. */
    class Asked(val at: Long, val pkg: String, val what: String)
    @Volatile var asked: Asked? = null

    /** "no username box", "1 password box", "2 password boxes". */
    fun boxes(n: Int, what: String) = when (n) { 0 -> "no $what box"; 1 -> "1 $what box"; else -> "$n $what boxes" }

    /** An error as its kinds only ("InvalidKeyException ← KeyStoreException -26"): messages can quote data. */
    fun kind(e: Throwable): String {
        val parts = ArrayList<String>()
        var t: Throwable? = e
        while (t != null && parts.size < 4) {
            val code = (t as? android.security.KeyStoreException)?.numericErrorCode
            parts += t.javaClass.simpleName + (code?.let { " $it" } ?: "")
            t = t.cause?.takeIf { it !== t }
        }
        return parts.joinToString(" ← ")
    }
}

/**
 * Works out what's on screen: which fields take a username, a password or a one-time code, and who is
 * asking (the app's package, or the website Chrome reports). Signals in order of trust: autofill hints,
 * HTML attributes from the browser, the input type, then a last-resort look at the field's id and hint.
 */
object FormParser {
    class Form(
        val pkg: String,
        val webDomain: String?,
        val usernames: List<AutofillId>,
        val passwords: List<AutofillId>,
        val otps: List<AutofillId>,
        val usernameValue: String?,
        val passwordValue: String?,
        /** A sign-up or change-password form (it asks for a new password). */
        val newPassword: Boolean = false,
    ) {
        fun isEmpty() = usernames.isEmpty() && passwords.isEmpty() && otps.isEmpty()
    }

    private enum class Kind { USER, PASS, OTP, TEXT, NONE }

    /**
     * [trustWeb] says whether this app may say which website it's showing. Only real browsers may:
     * any other app could claim to be accounts.google.com. For everyone else Vault ignores the claim
     * and goes by the app itself.
     */
    fun parse(s: AssistStructure, trustWeb: (String) -> Boolean): Form {
        val pkg = s.activityComponent?.packageName.orEmpty()
        val nodes = ArrayList<Pair<AssistStructure.ViewNode, String?>>()
        for (w in 0 until s.windowNodeCount) walk(s.getWindowNodeAt(w).rootViewNode, null, nodes)
        val kinds = nodes.map { classify(it.first) }
        val browser = trustWeb(pkg)
        // In a browser, the site is the one the login fields belong to. Fields from any other site on
        // the page (an iframe, an ad) are left out, so they never receive this site's login.
        var web: String? = null
        if (browser) {
            fun firstDomain(k: Kind) = nodes.indices.firstOrNull { kinds[it] == k && nodes[it].second != null }?.let { nodes[it].second }
            web = firstDomain(Kind.PASS) ?: firstDomain(Kind.USER) ?: firstDomain(Kind.OTP)
        }
        val users = ArrayList<AutofillId>()
        val passes = ArrayList<AutofillId>()
        val otps = ArrayList<AutofillId>()
        var userVal: String? = null
        var passVal: String? = null
        var lastText: AssistStructure.ViewNode? = null
        var guessedUser: AssistStructure.ViewNode? = null
        for ((i, pair) in nodes.withIndex()) {
            val (n, domain) = pair
            if (browser && domain != web) continue
            val id = n.autofillId ?: continue
            when (kinds[i]) {
                Kind.USER -> { users.add(id); n.autofillValue?.takeIf { it.isText }?.textValue?.toString()?.let { userVal = it } }
                Kind.PASS -> {
                    passes.add(id)
                    n.autofillValue?.takeIf { it.isText }?.textValue?.toString()?.let { passVal = it }
                    if (guessedUser == null && users.isEmpty()) guessedUser = lastText
                }
                Kind.OTP -> otps.add(id)
                Kind.TEXT -> lastText = n
                Kind.NONE -> {}
            }
        }
        // No field said it was the username: the text field just before the password probably is.
        if (users.isEmpty()) guessedUser?.let { g ->
            g.autofillId?.let { users.add(it) }
            g.autofillValue?.takeIf { it.isText }?.textValue?.toString()?.let { userVal = it }
        }
        // A browser page with no site to go on gets nothing; an app is matched by its package.
        if (browser && web == null) return Form(pkg, null, emptyList(), emptyList(), emptyList(), null, null)
        val fresh = nodes.withIndex().any { (i, pair) -> kinds[i] == Kind.PASS && (!browser || pair.second == web) && isNewPassword(pair.first) }
        return Form(pkg, web?.lowercase()?.trimEnd('.'), users, passes, otps, userVal, passVal, fresh)
    }

    /** Every visible text field, with the website it sits in (a frame's domain passes down to its fields). */
    private fun walk(n: AssistStructure.ViewNode?, inherited: String?, out: MutableList<Pair<AssistStructure.ViewNode, String?>>) {
        if (n == null) return
        if (n.visibility != View.VISIBLE) return
        if (n.importantForAutofill == View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS) return
        val domain = n.webDomain?.takeIf { it.isNotEmpty() }?.lowercase() ?: inherited
        if (n.autofillId != null && n.autofillType == View.AUTOFILL_TYPE_TEXT) out.add(n to domain)
        for (i in 0 until n.childCount) walk(n.getChildAt(i), domain, out)
    }

    /** The field asks for a new password (autocomplete="new-password", or the app's hint says so). */
    private fun isNewPassword(n: AssistStructure.ViewNode): Boolean {
        if (n.autofillHints?.any { it.lowercase().replace("-", "").contains("newpassword") } == true) return true
        val ac = n.htmlInfo?.attributes?.firstOrNull { it.first.equals("autocomplete", true) }?.second.orEmpty().lowercase()
        if (ac.contains("new-password")) return true
        return has("${n.idEntry} ${n.hint}", "new_password", "newpassword", "new password", "create password", "confirm")
    }

    private fun has(words: String?, vararg any: String): Boolean {
        val w = words?.lowercase() ?: return false
        return any.any { w.contains(it) }
    }

    private fun classify(n: AssistStructure.ViewNode): Kind {
        // 1. Autofill hints the app set on purpose.
        n.autofillHints?.forEach { h ->
            val x = h.lowercase()
            when {
                x.contains("otp") || x.contains("one-time") || x.contains("2fa") -> return Kind.OTP
                x.contains("password") -> return Kind.PASS
                x.contains("username") || x.contains("email") -> return Kind.USER
            }
        }
        // 2. HTML attributes from the browser.
        n.htmlInfo?.let { h ->
            if (!h.tag.equals("input", true)) return Kind.NONE
            val attrs = h.attributes?.associate { it.first.lowercase() to (it.second ?: "").lowercase() }.orEmpty()
            val type = attrs["type"].orEmpty()
            val ac = attrs["autocomplete"].orEmpty()
            if (type in setOf("hidden", "submit", "button", "checkbox", "radio", "search")) return Kind.NONE
            when {
                ac.contains("one-time-code") -> return Kind.OTP
                type == "password" || ac.contains("current-password") || ac.contains("new-password") -> return Kind.PASS
                ac.contains("username") || ac == "email" || type == "email" -> return Kind.USER
            }
            val words = "${attrs["name"]} ${attrs["id"]} ${attrs["placeholder"]} ${attrs["aria-label"]}"
            if (has(words, "otp", "totp", "one-time", "2fa", "verification code", "authcode")) return Kind.OTP
            if (has(words, "user", "email", "login", "account", "identifier")) return Kind.USER
            return if (type.isEmpty() || type == "text" || type == "tel") Kind.TEXT else Kind.NONE
        }
        // 3. The input type.
        val it = n.inputType
        val cls = it and InputType.TYPE_MASK_CLASS
        val v = it and InputType.TYPE_MASK_VARIATION
        if (cls == InputType.TYPE_CLASS_TEXT) {
            if (v == InputType.TYPE_TEXT_VARIATION_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD && has(n.idEntry, "pass")) return Kind.PASS
            if (v == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || v == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS) return Kind.USER
        }
        if (cls == InputType.TYPE_CLASS_NUMBER && v == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return Kind.PASS
        // 4. Last resort: the field's id and hint text.
        val words = "${n.idEntry} ${n.hint}"
        if (has(words, "otp", "one-time", "2fa", "verification")) return Kind.OTP
        if (has(words, "pass", "pwd")) return Kind.PASS
        if (has(words, "user", "email", "login", "e-mail")) return Kind.USER
        return if (cls == InputType.TYPE_CLASS_TEXT || cls == InputType.TYPE_CLASS_PHONE) Kind.TEXT else Kind.NONE
    }
}

/**
 * The browsers whose word Vault takes for which website is open. A browser counts only when it's the
 * real one: preinstalled, or installed from Google Play. Its signing certificate is remembered the
 * first time, and a browser whose certificate later changes isn't trusted again.
 */
object Browsers {
    val KNOWN = setOf(
        "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary",
        "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix", "org.mozilla.focus",
        "com.brave.browser", "com.microsoft.emmx", "com.vivaldi.browser", "com.opera.browser",
        "com.sec.android.app.sbrowser", "com.duckduckgo.mobile.android", "app.vanadium.browser",
    )

    /**
     * The trusted browsers, written the way Android's passkey helper wants them, so it hands over the
     * website a browser says it's showing only when the browser is one of these.
     */
    /**
     * Kite, the person's own browser: sideloaded, so never "from a trusted source", but signed with the
     * very key Vault is signed with, so only their own builds count.
     */
    const val KITE = "com.theprobyte.browser"

    /** A sibling is trusted only when its current certificate is one Vault itself is signed with. */
    fun sibling(pkg: String, certs: List<String>, own: List<String>): Boolean =
        pkg == KITE && certs.isNotEmpty() && own.isNotEmpty() && certs.first() in own

    fun allowlistJson(ctx: Context): String {
        val apps = org.json.JSONArray()
        for (pkg in KNOWN + KITE) {
            if (!trusted(ctx, pkg)) continue
            val sigs = org.json.JSONArray()
            for (c in AppCerts.of(ctx, pkg)) sigs.put(org.json.JSONObject().put("build", "release")
                .put("cert_fingerprint_sha256", c.chunked(2).joinToString(":").uppercase()))
            apps.put(org.json.JSONObject().put("type", "android").put("info", org.json.JSONObject().put("package_name", pkg).put("signatures", sigs)))
        }
        return org.json.JSONObject().put("apps", apps).toString()
    }

    fun trusted(ctx: Context, pkg: String): Boolean {
        if (pkg == KITE) return sibling(pkg, AppCerts.of(ctx, pkg), AppCerts.of(ctx, ctx.packageName))
        if (pkg !in KNOWN) return false
        if (!AppCerts.fromTrustedSource(ctx, pkg)) return false
        val certs = AppCerts.of(ctx, pkg)
        if (certs.isEmpty()) return false
        val sp = ctx.getSharedPreferences("browser_pins", Context.MODE_PRIVATE)
        val pinned = sp.getString(pkg, null)
        if (pinned == null) {
            sp.edit().putString(pkg, certs.first()).apply()
            return true
        }
        return pinned in certs
    }
}

/**
 * Keyboard chips: when the keyboard (Gboard) asks for inline suggestions, each offer also gets a
 * chip in its suggestion strip, in Vault's look where the keyboard allows. Gives nothing when the
 * keyboard doesn't ask, and the dropdown is used instead.
 */
class Inline(private val ctx: Context, request: FillRequest) {
    private val specs = request.inlineSuggestionsRequest?.inlinePresentationSpecs.orEmpty()
    private val max = request.inlineSuggestionsRequest?.maxSuggestionCount ?: 0
    private var used = 0
    /** How many chips went to the keyboard. */
    val shown get() = used

    fun next(title: String, sub: String?): android.service.autofill.InlinePresentation? {
        if (specs.isEmpty() || used >= max) return null
        val spec = specs[minOf(used, specs.size - 1)]
        if (!androidx.autofill.inline.UiVersions.getVersions(spec.style).contains(androidx.autofill.inline.UiVersions.INLINE_UI_VERSION_1)) return null
        used++
        val attribution = PendingIntent.getActivity(ctx, VaultAutofillService.nextCode(), Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = androidx.autofill.inline.v1.InlineSuggestionUi.newContentBuilder(attribution)
            .setTitle(title)
            .setStartIcon(android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_fill))
            .setContentDescription(listOfNotNull(title, sub).joinToString(", "))
        if (sub != null) b.setSubtitle(sub)
        return android.service.autofill.InlinePresentation(b.build().slice, spec, false)
    }
}
