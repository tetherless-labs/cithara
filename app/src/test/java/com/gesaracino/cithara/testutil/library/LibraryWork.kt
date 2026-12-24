package com.gesaracino.cithara.testutil.library

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.repository.DownloadRepository
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.repository.ResumeBookmarkSync
import com.gesaracino.cithara.service.MediaManager
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * What the app's process-wide objects do for a test: the writer threads, the timer of the queue edits, the outbox and the
 * likes. They outlive the test, and the tests use the same server ids, so a test waits for them here instead of for a
 * time, and ends what it has started before the next one uses the database.
 */
@OptIn(UnstableApi::class)
object LibraryWork {
    private const val LIMIT_MILLIS = 20_000L

    /** The writes asked for so far, of the queue, the downloads and the positions of [server], have run. */
    fun localWritesDone(server: String) {
        for ((owner, name) in listOf(
            MediaManager::class.java to "backgroundExecutor",
            QueueRepository::class.java to "dbExecutor",
            DownloadRepository::class.java to "DOWNLOAD_WRITE_EXECUTOR",
        )) {
            executor(owner, name).submit {}.get(LIMIT_MILLIS, TimeUnit.MILLISECONDS)
        }
        io { ResumeBookmarkSync.local.enqueue(server) {}.join() }
    }

    /** The timer that sends a series of queue edits, if one runs, has ended and asked for the send. */
    fun queueEditTimerDone() = io { queueEditTimer()?.join() }

    /** The documented names of a thread that was given none, and of the thread of an executor made without a factory. */
    const val PLAIN_THREAD = "Thread-"
    const val OWN_EXECUTOR = "pool-"

    /**
     * Runs [action] and returns when the threads that the app has started meanwhile for one task each have ended:
     * plain ones, or those of an executor ([named]) that the app makes for the task and shuts down.
     */
    fun withItsThreads(named: String = PLAIN_THREAD, action: () -> Unit) {
        val before = Thread.getAllStackTraces().keys
        action()
        for (thread in Thread.getAllStackTraces().keys - before) if (thread.name.startsWith(named)) {
            thread.join(LIMIT_MILLIS)
            check(!thread.isAlive) { "a thread of the app did not end" }
        }
    }

    /**
     * Empties the database behind the fence the app itself closes when it leaves a library: a send that is still under
     * way, whose answer comes later, then writes nothing for the next test.
     */
    fun emptyDatabase(vararg alsoOf: String) {
        val servers = serversOf(alsoOf)
        io {
            val fence = LibraryGraph.serverChangeCounter
            servers.forEach { fence.beginPurge(it) }
            try {
                LibraryGraph.database.clearAllTables()
            } finally {
                servers.forEach { fence.endPurge(it) }
            }
        }
    }

    /** Nothing that was started for the saved servers and [alsoOf] goes on after this, and the database is empty. */
    fun end(vararg alsoOf: String) {
        val servers = serversOf(alsoOf)
        servers.forEach(::localWritesDone)
        io { queueEditTimer()?.cancelAndJoin() }
        emptyDatabase(*alsoOf)
        for (server in servers) {
            // One pass runs at a time: each of these has nothing to send, and returns once a pass still under way has ended.
            io { LibraryGraph.playlistMetadataOutbox.run(server) }
            io { LibraryGraph.outboxProcessor.run(server) }
            io {
                LibraryGraph.syncCoordinator.run(SyncKey(server, SyncResource.FAVORITE_OUTBOX, SyncScopes.ALL)) {
                    SyncOutcome.Skipped("test ended")
                }
            }
        }
    }

    private fun serversOf(alsoOf: Array<out String>): List<String> =
        (io { LibraryGraph.database.serverDao().allSync.map { it.serverId } } + alsoOf).distinct()

    private fun queueEditTimer(): Job? =
        LibraryGraph::class.java.getDeclaredField("queueEditSend").apply { isAccessible = true }.get(LibraryGraph) as Job?

    private fun executor(owner: Class<*>, name: String) =
        owner.getDeclaredField(name).apply { isAccessible = true }.get(null) as ExecutorService

    private fun <T> io(body: suspend () -> T): T = runBlocking(Dispatchers.IO) { withTimeout(LIMIT_MILLIS) { body() } }
}
