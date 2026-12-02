package com.theprobyte.vault

import android.content.Intent

/** Release builds: nothing. The screenshot hooks exist only in debug builds (src/debug). */
object DebugHooks {
    @Suppress("UNUSED_PARAMETER")
    fun handle(a: MainActivity, i: Intent?) {}
}
