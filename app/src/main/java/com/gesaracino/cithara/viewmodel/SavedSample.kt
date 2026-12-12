package com.gesaracino.cithara.viewmodel

import java.util.Random

/**
 * The random sample a Library section shows out of everything that is saved (the Playlist and
 * Genres sections). The pick is a pure function of the list and the seed, so it does not change
 * when the table is written again with the same content, and a new seed gives another pick. The
 * list it is given is never changed.
 */
internal object SavedSample {
    /**
     * Up to [size] items of [all] in a random order decided by [seed].
     *
     * @param order puts [all] in a fixed order before the pick, for a list that comes out of the
     *   database in no particular order (a rewrite of the table can move its rows); null keeps the
     *   order [all] has
     */
    @JvmStatic
    fun <T> pick(all: List<T>?, seed: Long, size: Int, order: Comparator<T>?): List<T> {
        if (all.isNullOrEmpty()) return emptyList()
        val base = if (order == null) all else all.sortedWith(order)
        return base.shuffled(Random(seed)).take(size)
    }
}
