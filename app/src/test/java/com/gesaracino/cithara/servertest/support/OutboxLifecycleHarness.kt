package com.gesaracino.cithara.servertest.support

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxHandler
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.runOutboxInProcess
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The small piece that INTEG-029's cases share: the production outbox objects of ONE server row over an in-memory
 * database that is the app's `AppDatabase` instance for the life of the harness, the app's in-process trigger
 * (`runOutboxInProcess`) and bounded waits. It is the set-up the rating case of INTEG-027 writes inline, written once. It is
 * not a framework: the handler of each kind (rating, bookmark, share, podcast, play, queue, likes, playlist) is built by the
 * case with its production constructor over [db], [store], [changes] and [writer]; nothing here knows a kind.
 *
 * Faults are the route's (`LiveRoute`); the backoff is crossed by advancing [clock], never by waiting. No preference is
 * written by the harness; the server profile of [serverId] is cleared at the start and at [close] so that an earlier case's
 * capability records do not leak.
 */
class OutboxLifecycleHarness private constructor(
    val serverId: String,
    val db: AppDatabase,
    private val previousInstance: Any?,
    val clock: RadioOutboxHarness.HarnessClock,
) : AutoCloseable {

    val changes = ServerChangeCounter()
    val store = OutboxStore(db, changes)
    val factory = LibraryRemoteDataSourceFactory(db.serverDao())

    /** The production write client of the server row (what every handler of the app is given). */
    val writer = OutboxWriteClient(factory)

    /** The scope the delivery passes (and a case's own production writers, such as the likes') run in. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The server row's own value (credentials of the account the case was opened with). */
    val server: Server get() = checkNotNull(db.serverDao().getById(serverId)) { "the server row is gone" }

    private val failure = AtomicReference<String?>()

    /** The epoch handlers' `enqueue` calls take (the server's commit fence). */
    fun epoch(): Long = changes.current(serverId)

    /** The production processor over [handlers], on this harness's clock. */
    fun processor(vararg handlers: OutboxHandler): OutboxProcessor =
        OutboxProcessor(db.outboxDao(), store, changes, handlers.toList(), clock = clock::now)

    /**
     * The in-process trigger the app uses after a save and on reconnect (`runOutboxInProcess`), started now: one pass of
     * [processor]. Returns the running pass; [awaitPass] waits for it and names a failure by its class only.
     */
    fun pass(processor: OutboxProcessor): Job = launchPass { runOutboxInProcess({ serverId }, { false }, processor) }

    /** A pass that is not the processor's (the playlist outbox runs its own loop, the likes theirs). */
    fun launchPass(block: suspend () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            failure.set(e.javaClass.simpleName)
        }
    }

    /** [pass], then wait (bounded) until it has ended. */
    fun deliver(processor: OutboxProcessor, seconds: Long = PASS_SECONDS) = awaitPass(pass(processor), seconds)

    fun awaitPass(job: Job, seconds: Long = PASS_SECONDS) {
        await("a delivery pass to end", seconds) { job.isCompleted }
        failure.getAndSet(null)?.let { throw AssertionError("a delivery pass failed with $it") }
    }

    /** Polls (the main looper runs meanwhile) until [condition] holds; a bounded wait, never a sleep for its own sake. */
    fun await(what: String, seconds: Long = WAIT_SECONDS, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            if (System.nanoTime() > deadline) throw AssertionError("timed out after $seconds s waiting for $what")
            Thread.sleep(POLL_MILLIS)
        }
    }

    /** The rows of one handler kind of this server (the rows of the confirmed markers some kinds leave have kinds of their own). */
    fun rows(kind: String): List<OutboxEntry> = db.outboxDao().forKindSync(serverId, kind)

    /** Compact, secret-free description of the rows of [kind] for a failure message. */
    fun describe(kind: String): String = rows(kind).joinToString { "${it.state}/attempts=${it.attempts}" }.ifEmpty { "no row" }

    override fun close() {
        try {
            scope.cancel()
        } catch (_: Exception) {
        }
        ServerProfileStore().remove(serverId)
        INSTANCE_FIELD.set(null, previousInstance)
        try {
            db.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val PASS_SECONDS = 90L
        private const val WAIT_SECONDS = 60L
        private const val POLL_MILLIS = 25L
        private val INSTANCE_FIELD = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }

        /** Opens the harness for [account] on [live]'s route: the account's `server` row is the only one of the database. */
        fun open(
            live: LiveRoute,
            account: ServerUnderTest.Account,
            context: Context = ApplicationProvider.getApplicationContext(),
            clock: RadioOutboxHarness.HarnessClock = RadioOutboxHarness.HarnessClock(),
        ): OutboxLifecycleHarness {
            val server = live.server(account)
            // Bind LibraryGraph.database (a lazy that keeps its first value for the whole JVM) to the app's own database
            // before it is swapped for a test one that is closed later.
            com.gesaracino.cithara.library.LibraryGraph.database
            val previous = INSTANCE_FIELD.get(null)
            val database = TestDatabases.inMemory(context)
            INSTANCE_FIELD.set(null, database)
            val harness = OutboxLifecycleHarness(server.serverId, database, previous, clock)
            try {
                ServerProfileStore().remove(server.serverId)
                database.serverDao().insertNew(server)
            } catch (t: Throwable) {
                harness.close()
                throw t
            }
            return harness
        }
    }
}
