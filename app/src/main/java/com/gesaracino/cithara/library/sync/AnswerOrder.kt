package com.gesaracino.cithara.library.sync

/**
 * Which of the answers to the reads of one list still counts, when two reads can be out at once. A read gets a number
 * when it is sent. Its answer is used only if no newer answer was used before it: a newer read that is still out, or
 * that failed, does not count, so an older answer is better than none. A change that makes the list out of date refuses
 * every read sent before it. The same order decides what is shown and what is saved.
 *
 * It sends, stores and repeats nothing. Safe for several threads; a caller that saves an answer asks inside the fence
 * that also keeps the writes apart.
 */
class AnswerOrder {
    private var sent = 0L
    private var used = 0L
    // The oldest read whose answer may still be used.
    private var floor = 0L

    /** The number of the answer used last. */
    val lastUsed: Long @Synchronized get() = used

    /** Moves with every change: a read that takes no number of its own compares it with what it was when it was sent. */
    val oldestAllowed: Long @Synchronized get() = floor

    /** The number of the read sent last. */
    val lastSent: Long @Synchronized get() = sent

    /** The number of a read that is sent now. */
    @Synchronized fun send(): Long = ++sent

    /**
     * The list asked for so far is out of date. Returns the oldest number that is still allowed: a read numbered
     * below it was sent before this change.
     */
    @Synchronized fun changed(): Long {
        floor = ++sent + 1
        return floor
    }

    /** True when the answer of [read] may be used; it then counts as used. */
    @Synchronized fun use(read: Long): Boolean {
        if (read < floor || read < used) return false
        used = read
        return true
    }

    /** True when [read] is the read sent last, so that its outcome is the list's. */
    @Synchronized fun isLast(read: Long): Boolean = read == sent
}
