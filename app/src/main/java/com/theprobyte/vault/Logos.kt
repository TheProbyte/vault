package com.theprobyte.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The built-in logos: about 3,000 brands from Simple Icons (public domain), inside the app, so a
 * login for instagram.com or a Visa card shows its logo with no internet. Each one is a single
 * shape on a 24 x 24 grid, drawn on a tile in the brand's colour. The list (assets/logos/index.tsv)
 * is small and read once; the shapes (paths.tsv) are read only for the logos in use.
 * Built by tools/logos.py from a fixed Simple Icons release (see LOGOS.txt).
 */
object Logos {
    class Logo(val slug: String, val title: String, val color: Int, val keys: List<String>)

    @Volatile private var list: List<Logo>? = null
    @Volatile private var byKey: Map<String, String> = emptyMap()
    private val bySlug = HashMap<String, Logo>()
    /** Shapes read so far, by slug (only touched on the main thread). */
    private val shapes = HashMap<String, Path>()
    private val asked = HashSet<String>()
    private val main = Handler(Looper.getMainLooper())
    /** Reads still going (main thread only); views and callbacks to wake when they're all done. */
    private var running = 0
    private val waitingViews = HashSet<android.view.View>()
    private val waitingDone = ArrayList<() -> Unit>()

    /** The list of logos (name, colour, search words), read on first use. */
    fun all(ctx: Context): List<Logo> {
        list?.let { return it }
        synchronized(this) {
            list?.let { return it }
            val out = ArrayList<Logo>(3400)
            val keys = HashMap<String, String>()
            try {
                ctx.assets.open("logos/index.tsv").bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val p = line.split('\t')
                        if (p.size < 4) continue
                        val color = (0xFF000000L or p[2].toLong(16)).toInt()
                        val l = Logo(p[0], p[1], color, p[3].split(','))
                        out.add(l)
                        for (k in l.keys) keys.putIfAbsent(k, l.slug)
                    }
                }
            } catch (e: Exception) { }
            synchronized(bySlug) { for (l in out) bySlug[l.slug] = l }
            byKey = keys
            list = out
            return out
        }
    }

    /** True once the list of logos has been read (until then, [all] reads it, which takes a moment). */
    val loaded: Boolean get() = list != null

    fun bySlug(ctx: Context, slug: String): Logo? { all(ctx); return synchronized(bySlug) { bySlug[slug] } }

    /** The logo that goes with an item on its own (by its site, card brand or name), if any. */
    fun auto(ctx: Context, item: Item, domains: List<String>): String? = auto(ctx, item.name, item.card?.brand.orEmpty(), domains)

    /** The same, from an item's name and card brand (safe off the main thread). */
    fun auto(ctx: Context, name: String, brand: String, domains: List<String>): String? {
        all(ctx)
        return LogoMatch.best(byKey, name, domains, brand)
    }

    /** The logo's tile as a drawable, or null while its shape is still being read ([view] is redrawn once it is). */
    fun drawable(ctx: Context, slug: String, view: android.view.View? = null): Drawable? {
        val logo = bySlug(ctx, slug) ?: return null
        val path = shapes[slug]
        if (path == null) { want(ctx, listOf(slug), view); return null }
        return LogoDrawable(logo.color, path)
    }

    /** Reads the shapes for [slugs] in the background (one pass over the file), then redraws [view] and calls [done]. */
    fun want(ctx: Context, slugs: Collection<String>, view: android.view.View? = null, done: (() -> Unit)? = null) {
        val need = slugs.filter { it !in shapes && it !in asked }
        view?.let { waitingViews.add(it) }
        done?.let { waitingDone.add(it) }
        if (need.isEmpty()) { if (running == 0) flush(); return }
        asked.addAll(need)
        val app = ctx.applicationContext
        running++
        Thread {
            val found = HashMap<String, Path>()
            try {
                val set = need.toHashSet()
                app.assets.open("logos/paths.tsv").bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val tab = line.indexOf('\t')
                        if (tab < 0) continue
                        val slug = line.substring(0, tab)
                        if (slug !in set) continue
                        val p = Path()
                        try { SvgPath.parse(line.substring(tab + 1), AndroidSink(p)); found[slug] = p } catch (e: Exception) { }
                        set.remove(slug)
                        if (set.isEmpty()) break
                    }
                }
            } catch (e: Exception) { }
            main.post {
                shapes.putAll(found)
                running--
                if (running == 0) flush()
            }
        }.start()
    }

    private fun flush() {
        val views = ArrayList(waitingViews)
        val done = ArrayList(waitingDone)
        waitingViews.clear()
        waitingDone.clear()
        for (v in views) v.invalidate()
        for (f in done) f()
    }

    /** For the picker: logos whose name starts with (or contains) what's typed, best first. */
    fun search(ctx: Context, query: String, limit: Int = 24): List<Logo> {
        val q = LogoMatch.norm(query)
        if (q.isEmpty()) return emptyList()
        val scored = ArrayList<Pair<Int, Logo>>()
        for (l in all(ctx)) {
            var best = Int.MAX_VALUE
            for (k in l.keys) {
                val s = when {
                    k == q -> 0
                    k.startsWith(q) -> 1
                    k.contains(q) -> 3
                    else -> Int.MAX_VALUE
                }
                if (s < best) best = s
            }
            if (best == Int.MAX_VALUE && l.title.lowercase().split(' ', '-', '.').any { LogoMatch.norm(it).startsWith(q) }) best = 2
            if (best != Int.MAX_VALUE) scored.add(best to l)
        }
        return scored.sortedWith(compareBy({ it.first }, { it.second.title.length })).take(limit).map { it.second }
    }

    /** Locked: forget which logos were in use (that says which sites are in the vault). */
    fun forget() {
        shapes.clear()
        asked.clear()
        waitingViews.clear()
        waitingDone.clear()
    }
}

/**
 * Which built-in logo goes with an item, strictly, so a wrong logo is rare: the site's name
 * (instagram.com → Instagram, booking.com → Booking.com), a card's brand (Visa, Amex), or the item's
 * own name ("Netflix"), never a word that's also an everyday name ("Passport", "Notes").
 */
object LogoMatch {
    private val generic = setOf("app", "apps", "mobile", "android", "www", "web", "my", "login", "signin", "account", "accounts",
        "online", "the", "com", "net", "org", "mail", "email", "home", "secure", "auth", "id")
    private val everyday = setOf("passport", "note", "notes", "vault", "files", "file", "home", "wifi", "email", "mail", "bank",
        "work", "school", "phone", "card", "license", "pin", "code", "key", "keys", "password", "passwords", "wallet", "router",
        "door", "alarm", "garage", "safe", "insurance", "doctor", "health", "car", "gym", "music", "photos", "cloud", "games",
        "shop", "store", "news", "maps", "drive", "travel", "movies", "books", "chat", "camera")
    /** Words that start plenty of names without being a brand there ("Line of credit", "Main account"). */
    private val leading = setOf("line", "credit", "family", "personal", "main", "backup", "test", "joint", "savings", "checking",
        "debit", "gift", "rewards", "member", "office", "guest", "kids", "planner", "server", "wedding", "church", "state",
        "city", "county", "portal", "student", "library", "old", "new")
    private val brands = mapOf("amex" to "americanexpress", "mc" to "mastercard", "master" to "mastercard")

    fun norm(s: String) = s.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }

    /** [keys]: search word → logo slug. [domains]: the item's registrable domains ("instagram.com"). */
    fun best(keys: Map<String, String>, name: String, domains: List<String>, cardBrand: String = ""): String? {
        for (dom in domains) {
            keys[norm(dom)]?.let { return it }
            val label = norm(dom.substringBefore('.'))
            if (label.isNotEmpty() && label !in generic) keys[label]?.let { return it }
        }
        val b = norm(cardBrand)
        if (b.isNotEmpty()) keys[brands[b] ?: b]?.let { return it }
        val n = norm(name)
        if (n.length >= 3 && n !in everyday) keys[n]?.let { return it }
        // Its first words name the brand ("Coinbase Market", "Amazon Prime").
        val words = name.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        for (k in words.size - 1 downTo 1) {
            val lead = norm(words.take(k).joinToString(""))
            if (lead.length >= 4 && lead !in everyday && lead !in generic && lead !in leading) keys[lead]?.let { return it }
        }
        return null
    }
}

/** Something that takes an SVG path's moves (an android Path, or a test's recorder). */
interface PathSink {
    fun moveTo(x: Float, y: Float)
    fun lineTo(x: Float, y: Float)
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float)
    fun quadTo(x1: Float, y1: Float, x: Float, y: Float)
    fun close()
}

class AndroidSink(private val p: Path) : PathSink {
    override fun moveTo(x: Float, y: Float) = p.moveTo(x, y)
    override fun lineTo(x: Float, y: Float) = p.lineTo(x, y)
    override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float) = p.cubicTo(x1, y1, x2, y2, x, y)
    override fun quadTo(x1: Float, y1: Float, x: Float, y: Float) = p.quadTo(x1, y1, x, y)
    override fun close() = p.close()
}

/** Reads SVG path data (every command, arcs turned into curves), as Simple Icons writes it. */
object SvgPath {
    fun parse(d: String, out: PathSink) {
        val r = Reader(d)
        var cmd = ' '
        var cx = 0f; var cy = 0f        // where the pen is
        var sx = 0f; var sy = 0f        // where this shape started
        var kx = 0f; var ky = 0f        // the last control point, for S and T
        var last = ' '
        while (true) {
            r.skipSep()
            if (r.end()) break
            val ch = r.peek()
            if (ch.isLetter()) { cmd = ch; r.i++ }
            else if (cmd == ' ' || cmd == 'z' || cmd == 'Z') throw IllegalArgumentException("number without a command at ${r.i}")
            val rel = cmd.isLowerCase()
            val ox = if (rel) cx else 0f
            val oy = if (rel) cy else 0f
            when (cmd.uppercaseChar()) {
                'M' -> {
                    cx = ox + r.num(); cy = oy + r.num()
                    out.moveTo(cx, cy); sx = cx; sy = cy
                    // More pairs after a move are lines.
                    cmd = if (rel) 'l' else 'L'
                    last = 'M'
                }
                'L' -> { cx = ox + r.num(); cy = oy + r.num(); out.lineTo(cx, cy); last = 'L' }
                'H' -> { cx = ox + r.num(); out.lineTo(cx, cy); last = 'L' }
                'V' -> { cy = oy + r.num(); out.lineTo(cx, cy); last = 'L' }
                'C' -> {
                    val x1 = ox + r.num(); val y1 = oy + r.num()
                    val x2 = ox + r.num(); val y2 = oy + r.num()
                    cx = ox + r.num(); cy = oy + r.num()
                    out.cubicTo(x1, y1, x2, y2, cx, cy); kx = x2; ky = y2; last = 'C'
                }
                'S' -> {
                    val x1 = if (last == 'C') 2 * cx - kx else cx
                    val y1 = if (last == 'C') 2 * cy - ky else cy
                    val x2 = ox + r.num(); val y2 = oy + r.num()
                    cx = ox + r.num(); cy = oy + r.num()
                    out.cubicTo(x1, y1, x2, y2, cx, cy); kx = x2; ky = y2; last = 'C'
                }
                'Q' -> {
                    val x1 = ox + r.num(); val y1 = oy + r.num()
                    cx = ox + r.num(); cy = oy + r.num()
                    out.quadTo(x1, y1, cx, cy); kx = x1; ky = y1; last = 'Q'
                }
                'T' -> {
                    val x1 = if (last == 'Q') 2 * cx - kx else cx
                    val y1 = if (last == 'Q') 2 * cy - ky else cy
                    cx = ox + r.num(); cy = oy + r.num()
                    out.quadTo(x1, y1, cx, cy); kx = x1; ky = y1; last = 'Q'
                }
                'A' -> {
                    val rx = r.num(); val ry = r.num(); val rot = r.num()
                    val large = r.flag(); val sweep = r.flag()
                    val x = ox + r.num(); val y = oy + r.num()
                    arc(out, cx, cy, rx, ry, rot, large, sweep, x, y)
                    cx = x; cy = y; last = 'A'
                }
                'Z' -> { out.close(); cx = sx; cy = sy; last = 'Z' }
                else -> throw IllegalArgumentException("unknown command $cmd")
            }
        }
    }

    /** An elliptical arc as up to four cubic curves (SVG 1.1, appendix F.6). */
    private fun arc(out: PathSink, x1: Float, y1: Float, rxIn: Float, ryIn: Float, rotDeg: Float,
                    large: Boolean, sweep: Boolean, x2: Float, y2: Float) {
        if (x1 == x2 && y1 == y2) return
        var rx = abs(rxIn).toDouble()
        var ry = abs(ryIn).toDouble()
        if (rx == 0.0 || ry == 0.0) { out.lineTo(x2, y2); return }
        val phi = Math.toRadians(rotDeg.toDouble())
        val cp = cos(phi); val sp = sin(phi)
        val dx = (x1 - x2) / 2.0; val dy = (y1 - y2) / 2.0
        val x1p = cp * dx + sp * dy
        val y1p = -sp * dx + cp * dy
        val lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry)
        if (lambda > 1) { val s = sqrt(lambda); rx *= s; ry *= s }
        val num = rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p
        val den = rx * rx * y1p * y1p + ry * ry * x1p * x1p
        var k = if (den == 0.0) 0.0 else sqrt(max(0.0, num / den))
        if (large == sweep) k = -k
        val cxp = k * rx * y1p / ry
        val cyp = -k * ry * x1p / rx
        val ccx = cp * cxp - sp * cyp + (x1 + x2) / 2.0
        val ccy = sp * cxp + cp * cyp + (y1 + y2) / 2.0
        val ux = (x1p - cxp) / rx; val uy = (y1p - cyp) / ry
        val vx = (-x1p - cxp) / rx; val vy = (-y1p - cyp) / ry
        val start = atan2(uy, ux)
        var sweepAngle = atan2(ux * vy - uy * vx, ux * vx + uy * vy)
        if (!sweep && sweepAngle > 0) sweepAngle -= 2 * PI
        else if (sweep && sweepAngle < 0) sweepAngle += 2 * PI
        val n = ceil(abs(sweepAngle) / (PI / 2) - 1e-9).toInt().coerceAtLeast(1)
        val step = sweepAngle / n
        val t = 4.0 / 3.0 * tan(step / 4)
        var a = start
        for (i in 0 until n) {
            val b = a + step
            val ca = cos(a); val sa = sin(a); val cb = cos(b); val sb = sin(b)
            val p1x = ca - t * sa; val p1y = sa + t * ca
            val p2x = cb + t * sb; val p2y = sb - t * cb
            fun mx(px: Double, py: Double) = (cp * rx * px - sp * ry * py + ccx).toFloat()
            fun my(px: Double, py: Double) = (sp * rx * px + cp * ry * py + ccy).toFloat()
            val endX = if (i == n - 1) x2 else mx(cb, sb)
            val endY = if (i == n - 1) y2 else my(cb, sb)
            out.cubicTo(mx(p1x, p1y), my(p1x, p1y), mx(p2x, p2y), my(p2x, p2y), endX, endY)
            a = b
        }
    }

    private class Reader(val s: String) {
        var i = 0
        fun end() = i >= s.length
        fun peek() = s[i]
        fun skipSep() { while (i < s.length && (s[i] == ' ' || s[i] == ',' || s[i] == '\n' || s[i] == '\t' || s[i] == '\r')) i++ }

        fun num(): Float {
            skipSep()
            val start = i
            if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
            var digits = false
            while (i < s.length && s[i].isDigit()) { i++; digits = true }
            if (i < s.length && s[i] == '.') { i++; while (i < s.length && s[i].isDigit()) { i++; digits = true } }
            if (!digits) throw IllegalArgumentException("expected a number at $start")
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                val save = i
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                var exp = false
                while (i < s.length && s[i].isDigit()) { i++; exp = true }
                if (!exp) i = save
            }
            return s.substring(start, i).toFloat()
        }

        /** An arc's 0/1 flag, which may sit right against the next number ("a1 1 0 011 1"). */
        fun flag(): Boolean {
            skipSep()
            if (end() || (s[i] != '0' && s[i] != '1')) throw IllegalArgumentException("expected a flag at $i")
            return s[i++] == '1'
        }
    }
}

/** Something drawn edge to edge in a tile (a logo, your own picture), not an app icon with its own margins. */
interface FlatArt {
    /** Its main colour, for the soft glow behind the item page's header; null for none. */
    val tone: Int? get() = null
}

/** A logo's tile: the brand's colour, the shape in white (or near-black on a light colour). */
class LogoDrawable(private val color: Int, private val path: Path) : Drawable(), FlatArt {
    override val tone: Int get() = color
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The shape's own bounds (in its 24-unit box), so it's drawn the same size as every other mark. */
    private val box = android.graphics.RectF().also { path.computeBounds(it, true) }

    override fun draw(c: Canvas) {
        val b = bounds
        if (IconStyle.glassy) {
            // Glass and mono: just the mark, on the tile's frosted glass.
            ink.color = IconStyle.mark(color)
        } else if (IconStyle.active == IconStyle.DUOTONE) {
            // Duotone: the mark in a pale tone of its colour, on a deep one.
            val hi = IconStyle.duoLight(color)
            fill.color = IconStyle.duoDark(hi)
            c.drawRect(b, fill)
            ink.color = hi
        } else {
            val bg = IconStyle.fill(color)
            fill.color = bg
            c.drawRect(b, fill)
            val r = ((bg shr 16) and 0xFF) / 255f
            val g = ((bg shr 8) and 0xFF) / 255f
            val bl = (bg and 0xFF) / 255f
            val light = 0.2126f * r + 0.7152f * g + 0.0722f * bl > 0.62f
            ink.color = if (light) 0xFF15120F.toInt() else 0xFFFFFFFF.toInt()
        }
        val k = if (box.isEmpty) b.width() * 0.54f / 24f else MarkFit.scale(box.width(), box.height(), b.width().toFloat())
        c.save()
        val mx = if (box.isEmpty) 12f else box.centerX()
        val my = if (box.isEmpty) 12f else box.centerY()
        c.translate(b.exactCenterX() - mx * k, b.exactCenterY() - my * k)
        c.scale(k, k)
        c.drawPath(path, ink)
        c.restore()
    }

    override fun setAlpha(alpha: Int) { fill.alpha = alpha; ink.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { ink.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}

/** Your own picture for an item, kept in the vault (encrypted with everything else). */
class PictureDrawable(private val bmp: Bitmap) : Drawable(), FlatArt {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    override val tone: Int by lazy { Tone.of(this) }
    override fun draw(c: Canvas) = c.drawBitmap(bmp, null, bounds, p)
    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}

/**
 * Your own pictures: a photo or screenshot you pick, cut to a square and made small (160 px, WebP)
 * entirely in memory, then kept inside the vault item. Nothing is written to the phone's storage.
 */
object Pictures {
    private const val SIZE = 160

    /** The picked image as the text kept in the item, or null if it couldn't be read. */
    fun fromUri(ctx: Context, uri: Uri): String? {
        val src = android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)
        val full = android.graphics.ImageDecoder.decodeBitmap(src) { dec, info, _ ->
            dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val short = minOf(info.size.width, info.size.height)
            var sample = 1
            while (short / (sample * 2) >= SIZE * 2) sample *= 2
            dec.setTargetSampleSize(sample)
        }
        val side = minOf(full.width, full.height)
        val square = Bitmap.createBitmap(full, (full.width - side) / 2, (full.height - side) / 2, side, side)
        val small = Bitmap.createScaledBitmap(square, SIZE, SIZE, true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, out)
        if (small !== square) small.recycle()
        if (square !== full) square.recycle()
        full.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    fun decode(text: String): Bitmap? = try {
        val bytes = Base64.decode(text, Base64.NO_WRAP)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (e: Exception) { null }
}
