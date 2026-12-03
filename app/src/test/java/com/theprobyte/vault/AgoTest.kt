package com.theprobyte.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

/** The item page's "Changed …" words. */
class AgoTest {
    private val utc = TimeZone.getTimeZone("UTC")
    // Thursday Dec 3, 2026, 3:06 PM UTC.
    private val now = 1796310360000L
    private fun say(msAgo: Long) = Ago.say(now - msAgo, now, utc, Locale.US)

    @Test fun recentIsInWords() {
        assertEquals("just now", say(20_000))
        assertEquals("1 minute ago", say(70_000))
        assertEquals("42 minutes ago", say(42 * 60_000L))
    }

    @Test fun todayAndYesterdayKeepTheTime() {
        val today = say(3 * 3_600_000L)
        assertTrue(today, today.startsWith("today, ") && today.contains("12:06"))
        val yesterday = say(20 * 3_600_000L)
        assertTrue(yesterday, yesterday.startsWith("yesterday, ") && yesterday.contains("7:06"))
    }

    @Test fun thisWeekCountsDays() {
        assertEquals("3 days ago", say(3 * 86_400_000L))
        assertEquals("6 days ago", say(6 * 86_400_000L))
    }

    @Test fun olderIsADate() {
        assertEquals("Nov 3", say(30 * 86_400_000L))
        assertEquals("Dec 3, 2025", say(365 * 86_400_000L))
    }
}
