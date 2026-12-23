package com.gesaracino.cithara.database.userstate

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * A per-server counter, in memory, bumped when a rating answer is confirmed ([UserItemStateDao.confirm]). A read of the
 * server's ratings captures it before its request and [UserItemStateDao.recordServerRatings] applies the answer only if
 * it is unchanged, so an older answer never overwrites a confirmed rating (the `FavoriteMutationVersion` pattern). It
 * orders operations logically: it does not depend on the wall clock, so a tie or a clock stepped back cannot reorder them.
 */
object RatingConfirmationVersion {
    private val versions = ConcurrentHashMap<String, AtomicLong>()
    fun current(server: String): Long = versions[server]?.get() ?: 0L
    fun changed(server: String) { versions.computeIfAbsent(server) { AtomicLong() }.incrementAndGet() }
}
