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
        CrashLog.install(this)
        try {
            assets.open("psl.txt").bufferedReader().useLines { Domains.load(it) }
        } catch (e: Exception) {
            // Without the list, matching falls back to comparing whole hosts.
        }
        // Screen-off only arrives to receivers registered in code.
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                Session.lock(c)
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

/** Copying: marked sensitive (Android hides it in the clipboard preview) and cleared after a while. */
object Clip {
    private val main = Handler(Looper.getMainLooper())
    private var clear: Runnable? = null

    fun copy(ctx: Context, label: String, text: String, sensitive: Boolean = true) {
        val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(label, text)
        if (sensitive) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        cm.setPrimaryClip(clip)
        clear?.let { main.removeCallbacks(it) }
        val secs = VaultApp.prefs(ctx).clipboardClearSec
        if (sensitive && secs > 0) {
            val app = ctx.applicationContext
            val r = Runnable {
                // This may also clear something copied afterwards; that's the trade for not leaving secrets about.
                try { app.getSystemService(ClipboardManager::class.java)?.clearPrimaryClip() } catch (e: Exception) {}
            }
            clear = r
            main.postDelayed(r, secs * 1000L)
        }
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
                e.printStackTrace(PrintWriter(sw))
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
