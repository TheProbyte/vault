package com.theprobyte.vault

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.View
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Starts once per process (the app and the autofill service share it): loads the suffix list, locks the
 * vault when the screen turns off, and keeps a small local crash log (Vault has no network to send one).
 */
class VaultApp : Application() {

    private lateinit var prefsInstance: Prefs

    override fun onCreate() {
        super.onCreate()
        prefsInstance = Prefs(this)
        Retro.pureBlack(prefsInstance.pureBlack)
        if (prefsInstance.wallColors) Retro.applyRing(WallPalette.read(this))
        Page.frosted = prefsInstance.frostedDock
        IconStyle.now = prefsInstance.iconStyle.coerceIn(0, IconStyle.NAMES.size - 1)
        IconShape.now = prefsInstance.iconShape.coerceIn(0, IconShape.NAMES.size - 1)
        CrashLog.install(this)
        // The website-ending list is long: it's read in the background, and site matching waits for it.
        Domains.loadInBackground { assets.open("psl.txt").bufferedReader() }
        // Screen-off only arrives to receivers registered in code.
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                Session.lock(c)
                Clip.wipe(c)
            }
        }, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
    }

    companion object {
        /** Local debug builds only (CI ships release builds): screenshots allowed, for testing on an emulator. */
        fun debuggable(ctx: Context) = (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

        fun prefs(ctx: Context): Prefs = (ctx.applicationContext as VaultApp).prefsInstance

        /** The EFF wordlist, read the first time the generator needs it. */
        fun loadWords(ctx: Context) {
            if (Generator.words.isNotEmpty()) return
            Generator.words = ctx.assets.open("eff_large_wordlist.txt").bufferedReader().readLines().filter { it.isNotBlank() }
        }
    }
}

/** What every Vault window gets: no other app drawing over it, and secrets hidden from accessibility apps. */
object Secure {
    fun window(a: android.app.Activity, root: View) {
        // A see-through window from another app can't sit over Vault and relabel its buttons.
        a.window.setHideOverlayWindows(true)
        // Only real accessibility tools (screen readers) may read what's on screen, not any app with that permission.
        if (Build.VERSION.SDK_INT >= 34) root.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        root.filterTouchesWhenObscured = true
    }
}

/**
 * Copying: marked sensitive (Android hides it in the clipboard preview) and cleared after a while.
 * The clear is booked twice: a timer while Vault is running, and a system alarm in case Android has
 * paused Vault by then. Locking the vault, and the screen turning off, clear it straight away.
 */
object Clip {
    private val main = Handler(Looper.getMainLooper())
    private var clear: Runnable? = null
    /** A secret of Vault's may still be on the clipboard. */
    @Volatile private var ours = false
    /** When the secret on the clipboard is cleared (elapsedRealtime), or 0 if none is waiting to be. */
    @Volatile var clearsAt = 0L
        private set

    fun copy(ctx: Context, label: String, text: String, sensitive: Boolean = true) {
        val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(label, text)
        if (sensitive) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        cm.setPrimaryClip(clip)
        clear?.let { main.removeCallbacks(it) }
        val secs = VaultApp.prefs(ctx).clipboardClearSec
        clearsAt = 0L
        if (!sensitive) return
        ours = true
        if (secs <= 0) return
        clearsAt = android.os.SystemClock.elapsedRealtime() + secs * 1000L
        val app = ctx.applicationContext
        val r = Runnable { wipe(app) }
        clear = r
        main.postDelayed(r, secs * 1000L)
        try {
            val am = app.getSystemService(android.app.AlarmManager::class.java)
            am?.setAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                android.os.SystemClock.elapsedRealtime() + secs * 1000L, alarm(app))
        } catch (e: Exception) {
        }
    }

    private fun alarm(ctx: Context) = android.app.PendingIntent.getBroadcast(ctx, 7,
        Intent(ctx, ClipClearReceiver::class.java), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)

    /** Clears the clipboard if Vault put a secret there. This may also clear something copied afterwards; that's the trade. */
    fun wipe(ctx: Context) {
        clearsAt = 0L
        if (!ours) return
        ours = false
        clear?.let { main.removeCallbacks(it) }
        try { ctx.getSystemService(ClipboardManager::class.java)?.clearPrimaryClip() } catch (e: Exception) {}
        try { ctx.getSystemService(android.app.AlarmManager::class.java)?.cancel(alarm(ctx.applicationContext)) } catch (e: Exception) {}
    }
}

/** The system alarm behind [Clip]: runs even if Vault was paused when the time came. */
class ClipClearReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        // A fresh process doesn't know whether the secret is still there, so it clears either way.
        try { c.getSystemService(ClipboardManager::class.java)?.clearPrimaryClip() } catch (e: Exception) {}
    }
}

/** The four buzzes, as in Bloom: soft, tick, long and confirm. Off, one buzz, or a stronger ripple. */
object Buzz {
    enum class Kind { SOFT, TICK, LONG, CONFIRM, REJECT }

    fun buzz(v: View, k: Kind) {
        val mode = VaultApp.prefs(v.context).haptics
        if (mode == 0) return
        if (mode == 2) {
            val vib = v.context.getSystemService(Vibrator::class.java)
            val e = when (k) {
                Kind.SOFT -> VibrationEffect.EFFECT_TICK
                Kind.TICK -> VibrationEffect.EFFECT_CLICK
                Kind.LONG -> VibrationEffect.EFFECT_HEAVY_CLICK
                Kind.CONFIRM -> VibrationEffect.EFFECT_DOUBLE_CLICK
                Kind.REJECT -> VibrationEffect.EFFECT_DOUBLE_CLICK
            }
            vib?.vibrate(VibrationEffect.createPredefined(e))
            return
        }
        v.performHapticFeedback(when (k) {
            Kind.SOFT -> HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
            Kind.TICK -> HapticFeedbackConstants.SEGMENT_TICK
            Kind.LONG -> HapticFeedbackConstants.LONG_PRESS
            Kind.CONFIRM -> HapticFeedbackConstants.CONFIRM
            Kind.REJECT -> HapticFeedbackConstants.REJECT
        })
    }
}

/** Stack traces only, never anything from the vault. Readable and copyable in Settings to paste to Claude. */
object CrashLog {
    fun file(ctx: Context) = File(ctx.filesDir, "crash.txt")

    fun install(ctx: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        val app = ctx.applicationContext
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                // Only what kind of error and where: an error's message could quote vault contents.
                var x: Throwable? = e
                var depth = 0
                while (x != null && depth < 5) {
                    sw.append(if (depth == 0) "" else "Caused by: ").append(x.javaClass.name).append('\n')
                    for (f in x.stackTrace.take(40)) sw.append("    at ").append(f.toString()).append('\n')
                    x = x.cause; depth++
                }
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val head = "Vault ${BuildInfo.version(app)} · Android ${Build.VERSION.RELEASE} · ${Build.MODEL} · $stamp · ${t.name}\n"
                val f = file(app)
                val old = if (f.exists()) f.readText().takeLast(20_000) else ""
                f.writeText(old + "\n" + head + sw.toString())
            } catch (x: Exception) {
            }
            prev?.uncaughtException(t, e)
        }
    }

    fun read(ctx: Context): String = file(ctx).takeIf { it.exists() }?.readText().orEmpty()
    fun clear(ctx: Context) { file(ctx).delete() }
}

object BuildInfo {
    fun version(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) { "?" }
}
