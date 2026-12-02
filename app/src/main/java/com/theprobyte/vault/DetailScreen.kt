package com.theprobyte.vault

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DateFormat
import java.util.Date

/**
 * One item. Each field is its own glass pill: tap it to copy (one buzz and a small "Copied" pill).
 * Passwords stay as dots until you tap Show, and hide again after 10 seconds.
 */
@SuppressLint("ViewConstructor")
class DetailScreen(host: MainActivity, private val id: String) : Screen(host) {

    private val d = resources.displayMetrics.density
    private val col = Ui.vbox(context)
    private var seen = -1

    init {
        col.setPadding((16 * d).toInt(), (4 * d).toInt(), (16 * d).toInt(), (40 * d).toInt())
        addView(Ui.scroller(context, col), LayoutParams(Ui.MATCH, Ui.MATCH))
    }

    override fun onShown() {
        if (seen == Session.version) return
        seen = Session.version
        build()
    }

    private fun item(): Item? = Session.data?.byId(id)

    private fun build() {
        col.removeAllViews()
        val it = item() ?: run { post { host.pop() }; return }

        val head = Ui.hbox(context)
        head.addView(Ui.link(context, "‹ Back", Retro.DIM) { host.pop() })
        head.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(Ui.link(context, if (it.favorite) "★" else "☆", if (it.favorite) Retro.MUSTARD else Retro.DIM) { _ ->
            it.favorite = !it.favorite
            it.updated = System.currentTimeMillis()
            Session.save(context)
            host.note(if (it.favorite) "Added to favorites" else "Removed from favorites")
        }.apply { setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20f) })
        head.addView(Ui.link(context, "Edit", Retro.MUSTARD) { _ -> host.push(EditorScreen(host, id, it.kind)) })
        col.addView(head, Ui.lp(bottom = (6 * d).toInt()))

        col.addView(Ui.title(context, it.name.ifEmpty { "Untitled" }).apply { isSingleLine = false; maxLines = 3 }, Ui.lp())
        val kindWord = when (it.kind) { Kind.LOGIN -> "Login"; Kind.CARD -> "Card"; Kind.NOTE -> "Note"; Kind.IDENTITY -> "Identity" }
        col.addView(Ui.text(context, listOf(kindWord, it.folder).filter { s -> s.isNotEmpty() }.joinToString(" · "), 14f, Fonts.body, Retro.DIM),
            Ui.lp(top = (2 * d).toInt(), bottom = (18 * d).toInt()))

        it.login?.let { l ->
            if (l.username.isNotEmpty()) field("Username", l.username, sensitive = false)
            if (l.password.isNotEmpty()) secretField("Password", l.password)
            Totp.parse(l.totp)?.let { t -> totp(t) } ?: run {
                if (l.totp.isNotEmpty()) field("2FA", "Saved, but not a code Vault can make", copy = false)
            }
            for (u in l.uris) {
                val app = Domains.appPackage(u.value)
                if (app != null) field("App", app, sensitive = false)
                else field("Website", u.value, sensitive = false, extra = Ui.link(context, "Open", Retro.MUSTARD) { QuickActions.openSite(host, u.value) })
            }
        }
        it.card?.let { c ->
            if (c.holder.isNotEmpty()) field("Cardholder", c.holder, sensitive = false)
            if (c.number.isNotEmpty()) secretField("Number", c.number, display = { s -> s.chunked(4).joinToString(" ") })
            val exp = listOf(c.expMonth.padStart(2, '0').takeIf { c.expMonth.isNotEmpty() }, c.expYear.takeIf { y -> y.isNotEmpty() }).filterNotNull().joinToString(" / ")
            if (exp.isNotEmpty()) field("Expires", exp, sensitive = false)
            if (c.code.isNotEmpty()) secretField("Security code", c.code)
            if (c.brand.isNotEmpty()) field("Brand", c.brand, sensitive = false)
        }
        it.identity?.let { o ->
            for (k in o.keys()) {
                val v = o.optString(k)
                if (v.isNotEmpty()) field(k.replace(Regex("([a-z])([A-Z])"), "$1 $2").replaceFirstChar { ch -> ch.uppercase() }, v, sensitive = false)
            }
        }
        for (f in it.fields) {
            when (f.type) {
                FieldType.HIDDEN -> secretField(f.name.ifEmpty { "Field" }, f.value)
                FieldType.BOOLEAN -> field(f.name.ifEmpty { "Field" }, if (f.value == "true") "Yes" else "No", copy = false)
                FieldType.TEXT -> field(f.name.ifEmpty { "Field" }, f.value, sensitive = false)
            }
        }
        if (it.notes.isNotEmpty()) field("Notes", it.notes, sensitive = it.kind == Kind.NOTE, multiline = true)

        if (it.history.isNotEmpty()) {
            val box = Ui.vbox(context)
            box.visibility = View.GONE
            for (h in it.history) {
                val when_ = if (h.date > 0) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(h.date)) else "Earlier"
                box.addView(pillOf("Used until $when_", "••••••••••", mono = true) {
                    Clip.copy(context, "Old password", h.password); copied("Old password")
                }, Ui.lp(bottom = (8 * d).toInt()))
            }
            col.addView(Ui.link(context, "Password history (${it.history.size})", Retro.DIM) { v ->
                box.visibility = if (box.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                (v as TextView).text = if (box.visibility == View.VISIBLE) "Hide password history" else "Password history (${it.history.size})"
            }, Ui.lp(Ui.WRAP, top = (4 * d).toInt()))
            col.addView(box, Ui.lp())
        }

        val updated = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it.updated))
        col.addView(Ui.text(context, "Changed $updated", 12f, Fonts.body, Retro.FAINT), Ui.lp(top = (18 * d).toInt()))
        col.addView(Ui.link(context, "Move to Trash", Retro.BRICK) { _ -> trash() }.apply { setPadding(0, (14 * d).toInt(), 0, (14 * d).toInt()) },
            Ui.lp(Ui.WRAP, top = (6 * d).toInt()))
    }

    private fun trash() {
        val it = item() ?: return
        it.deleted = System.currentTimeMillis()
        Session.save(context)
        host.pop()
        host.undo.show("Moved to Trash") {
            Session.data?.byId(id)?.let { back -> back.deleted = null; Session.save(context) }
        }
    }

    private fun copied(what: String) {
        val secs = VaultApp.prefs(context).clipboardClearSec
        host.note(if (secs > 0) "$what copied · clears in $secs s" else "$what copied")
    }

    private fun pillOf(caption: String, value: String, mono: Boolean = false, multiline: Boolean = false, extra: View? = null, onTap: (() -> Unit)?): LinearLayout {
        val t = Ui.text(context, value, if (mono) 16f else 16f, if (mono) Fonts.mono else Fonts.body)
        t.setTextIsSelectable(false)
        if (!multiline) { t.isSingleLine = true; t.ellipsize = android.text.TextUtils.TruncateAt.END }
        val p = if (extra != null) Ui.pill(context, caption, t, extra) else Ui.pill(context, caption, t)
        p.minimumHeight = (58 * d).toInt()
        if (onTap != null) {
            Ui.pressable(p, 0.97f)
            p.setOnClickListener { Buzz.buzz(it, Buzz.Kind.CONFIRM); flash(p); onTap() }
        }
        return p
    }

    private fun flash(p: View) {
        val g = p.background as? Glass ?: return
        g.fill = Retro.withAlpha(Retro.MUSTARD, 0.22f)
        p.postDelayed({ g.fill = Retro.withAlpha(Retro.SHEET, 0.97f) }, 220)
    }

    private fun field(caption: String, value: String, sensitive: Boolean = true, copy: Boolean = true, multiline: Boolean = false, extra: View? = null) {
        val tap: (() -> Unit)? = if (copy) ({ Clip.copy(context, caption, value, sensitive); copied(caption) }) else null
        val p = pillOf(caption, value, multiline = multiline, extra = extra, onTap = tap)
        col.addView(p, Ui.lp(bottom = (10 * d).toInt()))
    }

    private fun secretField(caption: String, value: String, display: (String) -> String = { it }) {
        val dots = "•".repeat(value.length.coerceIn(8, 14))
        val t = Ui.text(context, dots, 17f, Fonts.mono)
        t.isSingleLine = true
        t.ellipsize = android.text.TextUtils.TruncateAt.END
        val hide = Runnable { t.text = dots }
        var shown = false
        val show = Ui.link(context, "Show", Retro.DIM) { v ->
            shown = !shown
            t.removeCallbacks(hide)
            if (shown) {
                t.text = display(value)
                (v as TextView).text = "Hide"
                // It hides again on its own.
                t.postDelayed({ hide.run(); v.text = "Show"; shown = false }, 10_000)
            } else {
                hide.run()
                (v as TextView).text = "Show"
            }
        }
        val p = Ui.pill(context, caption, t, show)
        p.minimumHeight = (58 * d).toInt()
        Ui.pressable(p, 0.97f)
        p.setOnClickListener { Buzz.buzz(it, Buzz.Kind.CONFIRM); flash(p); Clip.copy(context, caption, value); copied(caption) }
        col.addView(p, Ui.lp(bottom = (10 * d).toInt()))
    }

    private fun totp(t: Totp) {
        val v = TotpView(context, t)
        val box = Ui.vbox(context)
        box.background = Glass(22 * d, d)
        box.setPadding((18 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
        box.addView(Ui.label(context, "2FA code"))
        box.addView(v, Ui.lp(h = (54 * d).toInt()))
        Ui.pressable(box, 0.97f)
        box.setOnClickListener { Buzz.buzz(it, Buzz.Kind.CONFIRM); flash(box); Clip.copy(context, "Code", t.code()); copied("Code") }
        col.addView(box, Ui.lp(bottom = (10 * d).toInt()))
    }
}

/** A 2FA code in big monospace digits with a thin ring draining around the time left. */
class TotpView(ctx: Context, private val totp: Totp) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val digits = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.mono; textSize = 30f * d; color = Retro.INK; letterSpacing = 0.06f }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d; strokeCap = Paint.Cap.ROUND }
    private val secs = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bodyMedium; textSize = 12f * d; color = Retro.DIM; textAlign = Paint.Align.CENTER }
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        val now = System.currentTimeMillis()
        val code = totp.code(now)
        val shown = if (code.length == 6) code.substring(0, 3) + " " + code.substring(3) else code
        c.drawText(shown, 0f, height / 2f + digits.textSize * 0.36f, digits)
        val left = totp.remaining(now)
        val f = left / totp.period
        val rad = 17 * d
        val cx = width - rad - 4 * d
        val cy = height / 2f
        r.set(cx - rad, cy - rad, cx + rad, cy + rad)
        ring.color = Retro.withAlpha(Retro.INK, 0.12f)
        c.drawOval(r, ring)
        ring.color = if (left < 6) Retro.BRICK else Retro.MUSTARD
        c.drawArc(r, -90f, 360f * f, false, ring)
        c.drawText(left.toInt().coerceAtLeast(1).toString(), cx, cy + secs.textSize * 0.36f, secs)
        if (isShown) postInvalidateDelayed(50)
    }
}
