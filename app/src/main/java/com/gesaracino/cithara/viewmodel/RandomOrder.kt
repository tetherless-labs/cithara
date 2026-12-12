package com.gesaracino.cithara.viewmodel

import java.util.Random

/**
 * The random order of a catalogue list (Albums, Artists, Genres). The order is a pure function of
 * the rows and the seed the screen's ViewModel keeps, so it stays across emissions, `onResume` and
 * returns from a page, and a new seed (the user picks Random again) gives another order. The list
 * it is given is never changed: a copy is shuffled.
 */
object RandomOrder {
    /** A new seed for [shuffled]. */
    @JvmStatic
    fun newSeed(): Long = Random().nextLong()

    /**
     * [rows] in a random order decided by [seed]. [stableOrder] puts the rows in a fixed order
     * first, because the rows can arrive in any order (a rewrite of the table moves them).
     */
    @JvmStatic
    fun <T> shuffled(rows: List<T>?, seed: Long, stableOrder: Comparator<T>): List<T> {
        if (rows.isNullOrEmpty()) return emptyList()
        return rows.sortedWith(stableOrder).shuffled(Random(seed))
    }
}
