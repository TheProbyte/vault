package com.theprobyte.vault

import android.content.Context
import android.content.SharedPreferences

/** Vault's settings. Nothing secret lives here: only choices like how soon to lock. */
class Prefs(ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("vault_settings", Context.MODE_PRIVATE)

    private fun int(k: String, d: Int) = sp.getInt(k, d)
    private fun bool(k: String, d: Boolean) = sp.getBoolean(k, d)
    private fun put(k: String, v: Int) = sp.edit().putInt(k, v).apply()
    private fun put(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()

    /** Seconds after leaving Vault before it locks; 0 = right away, -1 = only when the screen turns off. */
    var lockAfterSec: Int
        get() = int("lockAfter", 60)
        set(v) = put("lockAfter", v)

    /** Seconds before a copied password or code is cleared from the clipboard. */
    var clipboardClearSec: Int
        get() = int("clipClear", 60)
        set(v) = put("clipClear", v)

    /** 0 = off, 1 = one buzz, 2 = a ripple (stronger). */
    var haptics: Int
        get() = int("haptics", 1)
        set(v) = put("haptics", v)

    /** Don't keep a list of which sites you use readable while locked (autofill shows "Unlock Vault"). */
    var hideSitesWhenLocked: Boolean
        get() = bool("hideSites", false)
        set(v) = put("hideSites", v)

    /** How the list is sorted (Show › Sort): see [ListOrder]. */
    var listSort: Int
        get() = int("listSort", 0)
        set(v) = put("listSort", v)

    /** Allow screenshots until the next lock, for showing a layout bug. Never saved across a lock. */
    var allowScreenshots = false

    // The generator remembers how you like it.
    var genWords: Boolean
        get() = bool("genWords", true)
        set(v) = put("genWords", v)
    var genWordCount: Int
        get() = int("genWordCount", 5)
        set(v) = put("genWordCount", v)
    var genLength: Int
        get() = int("genLength", 20)
        set(v) = put("genLength", v)
    var genDigits: Boolean
        get() = bool("genDigits", true)
        set(v) = put("genDigits", v)
    var genSymbols: Boolean
        get() = bool("genSymbols", true)
        set(v) = put("genSymbols", v)

    var genPin: Boolean
        get() = bool("genPin", false)
        set(v) = put("genPin", v)
    var genPinLength: Int
        get() = int("genPinLength", 6)
        set(v) = put("genPinLength", v)

    /** The setup card on the home screen: Chrome's step (it can't be detected), hidden by hand. */
    var chromeDone: Boolean
        get() = bool("chromeDone", false)
        set(v) = put("chromeDone", v)
    var setupHidden: Boolean
        get() = bool("setupHidden", false)
        set(v) = put("setupHidden", v)

    /** When a backup was last saved (by hand or automatically). */
    var lastBackupAt: Long
        get() = sp.getLong("lastBackupAt", 0L)
        set(v) = sp.edit().putLong("lastBackupAt", v).apply()

    /** The folder automatic backups go to (a document-tree address), or null when they're off. */
    var backupTree: String?
        get() = sp.getString("backupTree", null)
        set(v) = sp.edit().putString("backupTree", v).apply()
    var backupError: String?
        get() = sp.getString("backupError", null)
        set(v) = sp.edit().putString("backupError", v).apply()

    /** Minutes without a touch before Vault locks while it's open; 0 = never. */
    var idleLockMin: Int
        get() = int("idleLockMin", 10)
        set(v) = put("idleLockMin", v)

    var pureBlack: Boolean
        get() = bool("pureBlack", false)
        set(v) = put("pureBlack", v)

    /** The titles' font: one of Bloom's five ([Fonts.NAMES]), Soft serif by default. */
    var appFont: Int
        get() = int("appFont", 0)
        set(v) = put("appFont", v)

    /** Colours from the wallpaper instead of the default ones (see [WallPalette]). */
    var wallColors: Boolean
        get() = bool("wallColors", false)
        set(v) = put("wallColors", v)

    /**
     * The colours [WallPalette] found in the wallpaper photo you picked (never the photo itself), or
     * null before one is picked.
     */
    var wallPhotoColors: IntArray?
        get() = sp.getString("wallPhoto", null)?.split(',')?.mapNotNull { it.toLongOrNull(16)?.toInt() }
            ?.takeIf { it.size >= 4 }?.toIntArray()
        set(v) = sp.edit().putString("wallPhoto", v?.joinToString(",") { Integer.toHexString(it) }).apply()

    /** How icons are coloured: see [IconStyle]. */
    var iconStyle: Int
        get() = int("iconStyle", IconStyle.ORIGINAL)
        set(v) = put("iconStyle", v)

    /** The tiles' shape: see [IconShape]. */
    var iconShape: Int
        get() = int("iconShape", IconShape.ROUNDED)
        set(v) = put("iconShape", v)

    /** The list shows softly through the bottom bar, blurred, as through frosted glass. */
    var frostedDock: Boolean
        get() = bool("frostedDock", true)
        set(v) = put("frostedDock", v)

    /** Open straight into search after unlocking. */
    var startInSearch: Boolean
        get() = bool("startInSearch", false)
        set(v) = put("startInSearch", v)

    fun genOptions() = Generator.Options(
        useWords = genWords, wordCount = genWordCount, length = genLength, digits = genDigits, symbols = genSymbols,
        pin = genPin, pinLength = genPinLength,
    )
}
