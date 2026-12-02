package com.theprobyte.vault

/**
 * How healthy the passwords are, worked out entirely on the phone: which are used for more than one
 * login, which are weak, and which haven't changed in two years. A score out of 100 for the dial.
 */
object Health {
    class Report(
        /** Groups of logins sharing one password (each group 2 or more). */
        val reused: List<List<Item>>,
        val weak: List<Item>,
        val old: List<Item>,
        val total: Int,
    ) {
        val reusedCount get() = reused.sumOf { it.size }
        val problems get() = (reused.flatten() + weak + old).map { it.id }.toSet().size
        /** 100 when nothing needs fixing. */
        val score: Int get() = if (total == 0) 100 else (100 - (problems * 100 / total)).coerceIn(0, 100)
        fun isFine(it: Item) = it.id !in (reused.flatten() + weak + old).map { x -> x.id }.toSet()
    }

    const val WEAK_BITS = 50.0
    private const val OLD_MS = 2L * 365 * 86_400_000

    /** When the current password was set: the last time an old one went to history, or when it was made. */
    fun changedAt(it: Item): Long = it.history.maxOfOrNull { h -> h.date }?.takeIf { d -> d > 0 } ?: it.created

    fun check(items: List<Item>, now: Long = System.currentTimeMillis()): Report {
        val logins = items.filter { it.deleted == null && it.login?.password?.isNotEmpty() == true }
        val reused = logins.groupBy { it.login!!.password }.values.filter { it.size > 1 }
            .map { g -> g.sortedBy { it.name.lowercase() } }.sortedByDescending { it.size }
        val weak = logins.filter { Generator.estimateBits(it.login!!.password) < WEAK_BITS }.sortedBy { it.name.lowercase() }
        val old = logins.filter { now - changedAt(it) > OLD_MS }.sortedBy { changedAt(it) }
        return Report(reused, weak, old, logins.size)
    }
}
