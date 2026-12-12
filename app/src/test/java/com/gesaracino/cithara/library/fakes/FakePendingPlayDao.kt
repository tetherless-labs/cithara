package com.gesaracino.cithara.library.fakes

import com.gesaracino.cithara.database.dao.PendingPlayDao
import com.gesaracino.cithara.model.PendingPlay
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.ContinuationInterceptor

/**
 * An in-memory [PendingPlayDao]. [enqueue] is the interface's own (insert, then [trim]), so the
 * code under test runs the same two steps as on Room. The cap itself is proved on the real DAO
 * (`PendingPlayDaoTest`).
 */
class FakePendingPlayDao(initial: List<PendingPlay> = emptyList()) : PendingPlayDao {
    val rows = initial.toMutableList()
    private var nextId = (initial.maxOfOrNull { it.id } ?: 0L) + 1

    /** Server ids passed to [getForServer], in order. */
    val readsFor = mutableListOf<String>()

    /** The dispatcher (the coroutine's continuation interceptor) each call ran on, so a test can tell the IO one from the main one. */
    val dispatchersSeen = mutableListOf<Any?>()

    private suspend fun seen() {
        dispatchersSeen += currentCoroutineContext()[ContinuationInterceptor]
    }

    override suspend fun insert(play: PendingPlay): Long {
        seen()
        val id = if (play.id != 0L) play.id else nextId++
        rows += play.copy(id = id)
        return id
    }

    override suspend fun trim(serverId: String, keep: Int) {
        seen()
        val drop = rows.filter { it.serverId == serverId }
            .sortedWith(compareByDescending<PendingPlay> { it.playedAt }.thenByDescending { it.id })
            .drop(keep)
        rows.removeAll(drop.toSet())
    }

    override suspend fun getForServer(serverId: String): List<PendingPlay> {
        seen()
        readsFor += serverId
        return rows.filter { it.serverId == serverId }.sortedWith(compareBy<PendingPlay> { it.playedAt }.thenBy { it.id })
    }

    override suspend fun count(serverId: String): Int {
        seen()
        return rows.count { it.serverId == serverId }
    }

    override suspend fun setAttempts(id: Long, attempts: Int, nextAttemptAt: Long) {
        seen()
        val index = rows.indexOfFirst { it.id == id }
        if (index >= 0) rows[index] = rows[index].copy(attempts = attempts, nextAttemptAt = nextAttemptAt)
    }

    /** The `next_attempt_at` of every row of [serverId], oldest first (0 is due now). */
    fun notBefore(serverId: String): List<Long> =
        rows.filter { it.serverId == serverId }
            .sortedWith(compareBy<PendingPlay> { it.playedAt }.thenBy { it.id })
            .map { it.nextAttemptAt }

    override suspend fun delete(id: Long) {
        seen()
        rows.removeAll { it.id == id }
    }

    /** The (song id, played at, attempts) of every row of [serverId], oldest first, for short assertions. */
    fun summary(serverId: String): List<Triple<String, Long, Int>> =
        rows.filter { it.serverId == serverId }
            .sortedWith(compareBy<PendingPlay> { it.playedAt }.thenBy { it.id })
            .map { Triple(it.songId, it.playedAt, it.attempts) }
}
