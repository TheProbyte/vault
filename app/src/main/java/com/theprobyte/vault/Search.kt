package com.theprobyte.vault

/**
 * Search that forgives: every word you type has to match something (the name, the username, a site,
 * the folder), but it can be the start of a word, anywhere in it, its letters in order ("gthb" finds
 * GitHub), or one typo away ("amazom"). Better matches come first.
 */
object Search {

    fun matches(items: List<Item>, query: String): List<Item> {
        val words = words(query)
        if (words.isEmpty()) return items
        return items.map { it to score(it, words) }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Item, Int>> { it.second }.thenBy { it.first.name.lowercase() })
            .map { it.first }
    }

    fun words(q: String) = q.lowercase().split(' ', '.', '@', '/', '-').filter { it.isNotBlank() }

    /** 0 when some word matches nothing; otherwise higher for better matches. */
    fun score(item: Item, words: List<String>): Int {
        val name = item.name.lowercase()
        val user = item.username.lowercase()
        val sites = item.login?.uris?.map { Domains.displayHost(it.value).lowercase() }.orEmpty()
        val folder = item.folder.lowercase()
        var total = 0
        for (w in words) {
            var best = 0
            best = maxOf(best, field(name, w, 100))
            best = maxOf(best, field(user, w, 55))
            for (s in sites) best = maxOf(best, field(s, w, 70))
            if (folder.isNotEmpty()) best = maxOf(best, field(folder, w, 35))
            if (best == 0) return 0
            total += best
        }
        if (item.favorite) total += 3
        return total
    }

    /** How well [w] fits [text], scaled by [weight]: start of a word, inside, letters in order, one typo. */
    private fun field(text: String, w: String, weight: Int): Int {
        if (text.isEmpty()) return 0
        val tokens = text.split(' ', '.', '@', '/', '-', '_').filter { it.isNotEmpty() }
        return when {
            text.startsWith(w) -> weight
            tokens.any { it.startsWith(w) } -> weight * 9 / 10
            text.contains(w) -> weight * 7 / 10
            // Letters in order within one word ("bnk" → Bank), or across the whole name from its start.
            w.length >= 3 && (tokens.any { inOrder(it, w) } || inOrder(text.replace(" ", ""), w)) -> weight * 4 / 10
            w.length >= 4 && tokens.any { oneTypo(it.take(w.length + 1), w) || oneTypo(it.take(w.length), w) } -> weight * 35 / 100
            else -> 0
        }
    }

    /** Every letter of [w] appears in [text], in order (not necessarily together). */
    fun inOrder(text: String, w: String): Boolean {
        var i = 0
        for (ch in text) { if (i < w.length && ch == w[i]) i++ }
        return i == w.length && text.firstOrNull() == w.firstOrNull()
    }

    /** At most one letter added, missing, swapped or changed. */
    fun oneTypo(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) { i++; j++; continue }
            if (++edits > 1) return false
            when {
                a.length > b.length -> i++
                a.length < b.length -> j++
                // A swap of two neighbours counts as one.
                i + 1 < a.length && j + 1 < b.length && a[i] == b[j + 1] && a[i + 1] == b[j] -> { i += 2; j += 2 }
                else -> { i++; j++ }
            }
        }
        edits += (a.length - i) + (b.length - j)
        return edits <= 1
    }
}
