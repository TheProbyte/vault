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
            callback.onSuccess(null)
        }
    }

    private fun respond(request: FillRequest): FillResponse? {
        val structure = request.fillContexts.lastOrNull()?.structure ?: return null
        val form = FormParser.parse(structure)
        if (form.pkg == packageName || form.isEmpty()) return null
        if (form.pkg in NEVER_FILL) return null

        val r = FillResponse.Builder()
        var count = 0
        val matches = Session.readIndex(this).filter { e -> e.uris.any { Domains.matches(it, form.webDomain, form.pkg) } }
            .sortedBy { it.name.lowercase() }
        val loginIds = form.usernames + form.passwords
        if (loginIds.isNotEmpty()) {
            for (m in matches.take(8)) {
                val label = m.user.ifEmpty { m.name }
                val site = form.webDomain?.removePrefix("www.") ?: m.name
                val ds = dataset(this, label, if (m.user.isEmpty()) site else "${m.name} · $site", loginIds,
                    FillActivity.intent(this, FillActivity.MODE_FILL, form, m.id))
                r.addDataset(ds); count++
            }
        }
        if (form.otps.isNotEmpty()) {
            for (m in matches.filter { it.hasTotp }.take(3)) {
                r.addDataset(dataset(this, "2FA code", m.name, form.otps, FillActivity.intent(this, FillActivity.MODE_CODE, form, m.id)))
                count++
            }
        }
        // Always a way to find any login by hand (or just unlock, when sites are hidden).
        val anyIds = (loginIds + form.otps).distinct()
        val hidden = !Session.unlocked && VaultApp.prefs(this).hideSitesWhenLocked
        r.addDataset(dataset(this, if (hidden) "Unlock Vault" else "Search Vault", if (count == 0) "Pick a login to fill" else "Something else",
            anyIds, FillActivity.intent(this, FillActivity.MODE_PICK, form, null)))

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
                val f = FormParser.parse(ctx.structure)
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
        val NEVER_FILL = setOf("com.android.systemui", "com.android.settings", "com.google.android.gms")

        private var code = 0
        fun nextCode(): Int = synchronized(this) { ++code }

        @Suppress("DEPRECATION")
        fun dataset(ctx: Context, title: String, sub: String, ids: List<AutofillId>, auth: Intent): Dataset {
            val rv = RemoteViews(ctx.packageName, R.layout.fill_row)
            rv.setTextViewText(R.id.title, title)
            rv.setTextViewText(R.id.subtitle, sub)
            val pres = Presentations.Builder().setMenuPresentation(rv).build()
            val b = Dataset.Builder(pres)
            // No values here: they arrive from FillActivity after unlocking.
            for (id in ids) b.setValue(id, null)
            val pi = PendingIntent.getActivity(ctx, nextCode(), auth, PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE)
            b.setAuthentication(pi.intentSender)
            return b.build()
        }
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
    ) {
        fun isEmpty() = usernames.isEmpty() && passwords.isEmpty() && otps.isEmpty()
    }

    private enum class Kind { USER, PASS, OTP, TEXT, NONE }

    fun parse(s: AssistStructure): Form {
        val pkg = s.activityComponent?.packageName.orEmpty()
        val nodes = ArrayList<AssistStructure.ViewNode>()
        var web: String? = null
        for (w in 0 until s.windowNodeCount) walk(s.getWindowNodeAt(w).rootViewNode, nodes)
        for (n in nodes) if (web == null && !n.webDomain.isNullOrEmpty()) web = n.webDomain
        val users = ArrayList<AutofillId>()
        val passes = ArrayList<AutofillId>()
        val otps = ArrayList<AutofillId>()
        var userVal: String? = null
        var passVal: String? = null
        var lastText: AssistStructure.ViewNode? = null
        var guessedUser: AssistStructure.ViewNode? = null
        for (n in nodes) {
            val id = n.autofillId ?: continue
            when (classify(n)) {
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
        return Form(pkg, web?.lowercase(), users, passes, otps, userVal, passVal)
    }

    private fun walk(n: AssistStructure.ViewNode?, out: MutableList<AssistStructure.ViewNode>) {
        if (n == null) return
        if (n.visibility != View.VISIBLE) return
        if (n.importantForAutofill == View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS) return
        if (n.autofillId != null && n.autofillType == View.AUTOFILL_TYPE_TEXT) out.add(n)
        for (i in 0 until n.childCount) walk(n.getChildAt(i), out)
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
