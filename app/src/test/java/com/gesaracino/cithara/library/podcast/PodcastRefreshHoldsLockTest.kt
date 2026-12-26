package com.gesaracino.cithara.library.podcast

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import kotlinx.coroutines.*
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * API-012 (REM-003): the podcast list reads send their request with no lock held. A local commit of the same server
 * (an outbox enqueue) completes while `getPodcasts` or `getNewestPodcasts` is deliberately held (a barrier, not timing),
 * and a purge during the held read discards its answer: nothing is delivered and no capability is recorded.
 * Isolated: a local [ServerChangeCounter], database and server; no process-wide singleton is used (the refresher is
 * given its collaborators), and the server's capability profile is removed before and after.
 */
@RunWith(AndroidJUnit4::class)
@kotlin.OptIn(ExperimentalOkHttpApi::class)
@OptIn(markerClass = [UnstableApi::class])
class PodcastRefreshHoldsLockTest {
    @get:Rule val instantTaskExecutor = InstantTaskExecutorRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val web = MockWebServer()
    private val db = TestDatabases.inMemory(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = ServerChangeCounter(scope)
    private val id = "podcast-holds-lock"
    private val reached = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()
    private var holdPath = "getPodcasts"
    private val seen = CopyOnWriteArrayList<String>()
    private val io = object : com.gesaracino.cithara.core.coroutines.DispatcherProvider {
        override val main = Dispatchers.IO; override val default = Dispatchers.IO; override val io = Dispatchers.IO
    }

    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var networkBefore: NetworkCapabilities? = null

    @Before fun start() {
        // The list reads ask the server and may store its answer: without a device network they stay in the HTTP cache.
        networkBefore = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        val online = ShadowNetworkCapabilities.newInstance()
        shadowOf(online).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(online).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, online)
        ServerProfileStore().remove(id)
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringBefore('?'); seen += path.substringAfterLast('/')
                if (path.endsWith(holdPath) && !reached.isCompleted) { reached.complete(Unit); runBlocking { release.await() } }
                return MockResponse.Builder().addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","podcasts":{},"newestPodcasts":{}}}""").build()
            }
        }
        web.start(InetAddress.getByName("127.0.0.1"), 0)
        db.serverDao().insertNew(Server(id, id, "user", "secret", "http://127.0.0.1:${web.port}", 0, false, null))
    }
    @After fun stop() {
        release.complete(Unit); scope.cancelAndJoinBlocking(); web.close(); db.close(); ServerProfileStore().remove(id)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, networkBefore)
    }

    private fun refresher(): PodcastRefresher {
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        return PodcastRefresher(changes, { id }, factory::clientForServer, { ServerOperations.forServer(it) })
    }
    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (true) { shadowOf(Looper.getMainLooper()).idle(); if (condition()) return; check(System.nanoTime() < deadline) { "Timed out waiting for $what" }; Thread.sleep(10) }
    }

    /** A local commit on the server while the read is held completes (the barrier is released only afterwards). */
    private suspend fun assertEnqueueCompletesWhileHeld() {
        withTimeout(30_000) { reached.await() }
        val saved = withTimeout(10_000) { OutboxStore(db, changes, io).enqueue(id, changes.current(id), "op", "test-kind", "op", "x", 1) {} }
        assertTrue("the local commit completed while the read was held", saved)
        assertFalse("the read is still held", release.isCompleted)
    }

    @Test fun anEnqueueCompletesWhileGetPodcastsIsHeld() = runBlocking {
        val outcomes = CopyOnWriteArrayList<Boolean>(); var shown: List<*>? = null
        refresher().refreshChannels(false, null, Consumer { outcomes += it }).observeForever { shown = it }
        assertEnqueueCompletesWhileHeld()
        release.complete(Unit)
        waitFor("the outcome") { outcomes.isNotEmpty() }
        assertEquals("the answer was delivered", listOf(false), outcomes.toList()); assertEquals(emptyList<Any>(), shown)
    }

    @Test fun anEnqueueCompletesWhileGetNewestPodcastsIsHeld() = runBlocking {
        holdPath = "getNewestPodcasts"
        val outcomes = CopyOnWriteArrayList<Boolean>(); var shown: List<*>? = null
        refresher().refreshNewest(Consumer { outcomes += it }).observeForever { shown = it }
        assertEnqueueCompletesWhileHeld()
        release.complete(Unit)
        waitFor("the outcome") { outcomes.isNotEmpty() }
        assertEquals(listOf(false), outcomes.toList()); assertEquals(emptyList<Any>(), shown)
    }

    private fun assertDiscarded(outcomes: List<Boolean>, shown: List<*>?) {
        assertEquals("the answer is not an answer for the screen", listOf(true), outcomes)
        assertNull("nothing was delivered", shown)
        val profile = ServerProfileStore().get(id)
        assertTrue("no capability learnt from the replaced library: ${profile.supportedOperations.keys}", profile.supportedOperations.isEmpty())
        assertTrue(profile.unsupportedOperations.isEmpty())
    }

    @Test fun aPurgeDuringHeldGetPodcastsDiscardsItsAnswer() = runBlocking {
        val outcomes = CopyOnWriteArrayList<Boolean>(); var shown: List<*>? = null
        refresher().refreshChannels(false, null, Consumer { outcomes += it }).observeForever { shown = it }
        withTimeout(30_000) { reached.await() }
        changes.beginPurge(id); changes.endPurge(id)
        release.complete(Unit)
        waitFor("the outcome") { outcomes.isNotEmpty() }
        assertDiscarded(outcomes, shown)
    }

    @Test fun aPurgeDuringHeldGetNewestPodcastsDiscardsItsAnswer() = runBlocking {
        holdPath = "getNewestPodcasts"
        val outcomes = CopyOnWriteArrayList<Boolean>(); var shown: List<*>? = null
        refresher().refreshNewest(Consumer { outcomes += it }).observeForever { shown = it }
        withTimeout(30_000) { reached.await() }
        changes.beginPurge(id); changes.endPurge(id)
        release.complete(Unit)
        waitFor("the outcome") { outcomes.isNotEmpty() }
        assertDiscarded(outcomes, shown)
    }
}
