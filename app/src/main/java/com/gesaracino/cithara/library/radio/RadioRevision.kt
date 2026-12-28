package com.gesaracino.cithara.library.radio

import com.gesaracino.cithara.library.sync.AnswerOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * A per-server counter, in memory, of the writes to the radio cache and mapping that the epoch does not see (an
 * acknowledgement, [RadioOutbox.keepOnDevice], [RadioOutbox.resolveCandidate], a discard). Every writer bumps it inside
 * the server's commit fence. A station-list read captures it with the epoch before its request and writes the cache only
 * if both are unchanged, so an older answer never undoes an acknowledged change (the `PlaylistRevision` pattern).
 * Which of two list reads answered with the newer list is kept beside it ([order]).
 */
class RadioRevision {
    private val counters = ConcurrentHashMap<String, AtomicLong>()
    private val orders = ConcurrentHashMap<String, AnswerOrder>()
    /** The order of the station-list reads of the server, for every repository. */
    fun order(server: String): AnswerOrder = orders.computeIfAbsent(server) { AnswerOrder() }
    fun current(server: String): Long = counters.computeIfAbsent(server) { AtomicLong() }.get()
    fun bump(server: String) { counters.computeIfAbsent(server) { AtomicLong() }.incrementAndGet() }
}
