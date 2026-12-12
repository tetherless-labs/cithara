package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.DEVICE_WAIT_MILLIS
import com.gesaracino.cithara.library.remote.LibraryApi
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.base.ApiResponse
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Timeout
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

/*
 * Test support for the tests that need a request to stay in flight: a gate that holds the answers
 * of a fake API until the test opens it. Fake data only.
 */

/**
 * Holds the answers of [GatedCall]s: each request is parked when it is made, and delivered when
 * [open] is called (or at once when the gate is already open). Thread-safe, because the sync runs
 * on a background dispatcher.
 */
internal class Gate {
    private val lock = Any()
    private var opened = false
    private val parked = ArrayList<() -> Unit>()
    private val arrived = AtomicInteger()

    /** Number of requests that reached the gate so far. */
    val arrivals: Int get() = arrived.get()

    fun hold(delivery: () -> Unit) {
        val deliverNow = synchronized(lock) {
            arrived.incrementAndGet()
            if (opened) true else { parked += delivery; false }
        }
        if (deliverNow) delivery()
    }

    fun open() {
        val toDeliver = synchronized(lock) {
            opened = true
            parked.toList().also { parked.clear() }
        }
        toDeliver.forEach { it() }
    }
}

/** A [Call] whose answer is [inner]'s, delivered only when [gate] lets it through. */
internal class GatedCall(private val inner: Call<ApiResponse>, private val gate: Gate) : Call<ApiResponse> {
    override fun enqueue(callback: Callback<ApiResponse>) = gate.hold { inner.enqueue(callback) }
    override fun execute(): Response<ApiResponse> = throw UnsupportedOperationException()
    override fun isExecuted(): Boolean = inner.isExecuted
    override fun cancel() = inner.cancel()
    override fun isCanceled(): Boolean = inner.isCanceled
    override fun clone(): Call<ApiResponse> = GatedCall(inner.clone(), gate)
    override fun request(): Request = inner.request()
    override fun timeout(): Timeout = Timeout.NONE
}

/** [api] with the `getAlbumList2` answers held by [gate]. Every other request is answered at once. */
internal class GatedAlbumListApi(private val api: LibraryApi, private val gate: Gate) : LibraryApi by api {
    override fun albumList2(type: String, size: Int, offset: Int, musicFolderId: String?): Call<ApiResponse> =
        GatedCall(api.albumList2(type, size, offset, musicFolderId), gate)
}

/**
 * A forced refresh that really fetches, for a test that has an observer open on the same page.
 * Observing launches a non-forced revalidation in the repository scope (rule D-1), and
 * [SyncCoordinator] is single-flight per key and ignores `force`: a forced call made while that job
 * is in flight joins it and gets `Skipped("fresh")` without fetching. So this waits until [key] has
 * no job, calls [refresh], and calls it again while the outcome is a `Skipped` (a skipped call
 * changed nothing, so repeating it is safe). Returns the first outcome that is not a `Skipped`;
 * fails if there is none within [timeoutMillis].
 */
internal fun forcedRefreshWhenIdle(
    coordinator: SyncCoordinator,
    key: SyncKey,
    timeoutMillis: Long = DEVICE_WAIT_MILLIS,
    refresh: suspend () -> SyncOutcome,
): SyncOutcome {
    val deadline = System.nanoTime() + timeoutMillis * 1_000_000
    var outcome: SyncOutcome
    do {
        awaitCondition("the revalidation launched by the observer to finish") { key !in coordinator.running.value }
        outcome = runBlocking { refresh() }
        if (outcome !is SyncOutcome.Skipped) return outcome
    } while (System.nanoTime() < deadline)
    throw AssertionError("the forced refresh never fetched, last outcome: $outcome")
}

/** Polls until [condition] holds, or fails with [what] after [timeoutMillis]. */
internal fun awaitCondition(what: String, timeoutMillis: Long = DEVICE_WAIT_MILLIS, condition: () -> Boolean) {
    val deadline = System.nanoTime() + timeoutMillis * 1_000_000
    while (!condition()) {
        if (System.nanoTime() > deadline) throw AssertionError("timed out waiting for: $what")
        Thread.sleep(5)
    }
}

/** Inserts a fake `server` row with the given id. */
internal fun AppDatabase.insertTestServer(id: String) {
    serverDao().insert(
        Server(
            serverId = id,
            serverName = "Server $id",
            username = "test-user",
            password = "test-pass",
            address = "https://music.test.invalid",            timestamp = 1L,
            isLowSecurity = false,
            clientCert = null,
        ),
    )
}
