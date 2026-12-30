@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.network.NetworkCallbackConnectivityMonitor
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.ProbeProfile
import com.gesaracino.cithara.core.network.ServerReachability
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.UnsentChangesList
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingOutbox
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.library.LibraryWork
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * BS-002-011 (002-6): changes of several kinds made while the server cannot be reached are sent when it can be again,
 * with the app open, without a restart and without waiting for an earlier delay; each arrives once, a play with the time
 * it was listened to.
 *
 * The whole way is the app's: its database and outboxes, its HTTP client against a local server, its offline state, and
 * the collectors that `LibraryRuntime.start` (called by `App.onCreate`) starts. Nothing here asks for a delivery after
 * the server is back; the test only brings back what was missing.
 */
@RunWith(AndroidJUnit4::class)
class QueuedChangesReturnTest {
    private val serverId = "return-" + UUID.randomUUID()
    private val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    private var web: MockWebServer? = null

    /** The writes the server carried out. */
    private val written = CopyOnWriteArrayList<String>()

    /** How many ratings the server answers "not now" (429) before it takes one. */
    @Volatile private var ratingsToPutOff = 0
    private val putOff = CopyOnWriteArrayList<String>()

    /** The server lists the station once it has created it. */
    @Volatile private var station = ""

    @get:Rule
    val subsonic = SubsonicClientRule({ "http://127.0.0.1:$port" }, serverId = serverId)

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val network = OfflineModeState()
    private var scrobblingBefore = true
    private val database get() = LibraryGraph.database

    @Before
    fun setUp() {
        // Background work waits for a network that this test helper never grants: a delivery seen here is the app's own.
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        io { database.clearAllTables() }
        NetworkGraph.offlineMode // built before the network changes, so that its monitor hears of them
        network.establish(online = true)
        scrobblingBefore = Preferences.isScrobblingEnabled()
        App.getInstance().preferences.edit().putBoolean(SCROBBLING, true).commit()
        @Suppress("UNCHECKED_CAST")
        val reconnects = NetworkGraph.reconnects as MutableStateFlow<Long>
        until("the app collects the reconnects") { reconnects.subscriptionCount.value > 0 }
        io { database.serverDao().insertNew(subsonic.server()) }
        subsonic.signIn()
        observedServer(serverId)
        until("the app follows the new server") { knownServerOfReachability() == serverId }
    }

    @After
    fun tearDown() {
        observedServer(null)
        LibraryWork.end(serverId)
        network.restore()
        App.getInstance().preferences.edit().putBoolean(SCROBBLING, scrobblingBefore).commit()
        web?.shutdown()
    }

    @Test
    fun theChangesMadeWhileTheServerWasOutOfReachAreSentWhenItAnswersAgain() {
        // Nothing listens at the server's address yet.
        rate()
        failOnceAndWaitLong()
        assertTrue("set-up: the app knows that the server is out of reach", NetworkGraph.offlineMode.current())
        makeTheOtherChanges()

        startServer()
        // The server answers again: "Try again", with the app open.
        runBlocking { withTimeout(20_000) { NetworkGraph.serverReachability.probeNow(ProbeProfile.USER) } }

        awaitDelivery()
        assertEachArrivedOnce()
    }

    @Test
    fun theChangesMadeWithoutANetworkAreSentWhenItReturns() {
        startServer()
        ratingsToPutOff = 1
        rate()
        failOnceAndWaitLong()
        assertEquals("set-up: the server put the rating off once", 1, putOff.size)

        loseNetwork()
        assertTrue("set-up: the app is offline", NetworkGraph.offlineMode.current())
        makeTheOtherChanges()

        regainNetwork()

        awaitDelivery()
        assertEachArrivedOnce()
    }

    // ---- the changes ----------------------------------------------------------------------------------------------------------

    private fun rate() = io {
        assertTrue(LibraryGraph.ratingOutbox.enqueue(serverId, epoch(), RatingItemType.SONG, "s1", 4, System.currentTimeMillis()))
    }

    /** The rating was tried and failed, and waits as long as after many failures: longer than this test lasts. */
    private fun failOnceAndWaitLong() = io {
        LibraryGraph.outboxProcessor.run(serverId)
        val row = database.outboxDao().forServer(serverId).single { it.kind == RatingOutbox.KIND }
        assertEquals("set-up: the rating failed and waits", OutboxProcessor.RETRY, row.state)
        database.outboxDao().updateDelivery(serverId, row.operationId, row.revision, OutboxProcessor.RETRY, 6,
            System.currentTimeMillis() + OutboxProcessor.backoffMillis(6))
    }

    private fun makeTheOtherChanges() {
        var liked: Boolean? = null
        LibraryGraph.favoriteIntentWriter.enqueue(serverId, epoch(), "s2", null, null, true, null, Consumer { liked = it.saved })
        until("the like is saved") { liked != null }
        assertEquals(true, liked)
        io {
            assertTrue(LibraryGraph.playReportOutbox.enqueue(serverId, epoch(), "s3", LISTENED_AT))
            database.playlistDao().insertIfAbsentFor(serverId, Playlist("p1", "old"))
            assertTrue(LibraryGraph.playlistMetadataOutbox.enqueue(serverId, epoch(), "p1", "new", null, null))
            assertTrue(LibraryGraph.podcastOutbox.add(serverId, epoch(), "https://feed.test/new"))
            assertTrue(LibraryGraph.radioOutbox.create(serverId, epoch(), "station", "https://radio.test/stream", null) != null)
        }
        assertEquals("set-up: every change waits", 6, waiting())
    }

    private fun epoch() = LibraryGraph.serverChangeCounter.current(serverId)

    private fun waiting(): Int = io { UnsentChangesList().list(serverId).size }

    private fun awaitDelivery() =
        until("every change is delivered") { written.size >= EXPECTED.size && waiting() == 0 }

    private fun stillWaiting() = io { UnsentChangesList().list(serverId).map { "${it.kind} ${it.state}" } }

    private fun assertEachArrivedOnce() = assertEquals(EXPECTED.sorted(), written.sorted())

    // ---- the network and the server -------------------------------------------------------------------------------------------

    private fun loseNetwork() {
        val (manager, callback) = platform()
        val active = manager.activeNetwork!!
        callback.onCapabilitiesChanged(active, capabilities(internet = true)) // the network the app knows
        shadowOf(manager).setNetworkCapabilities(active, capabilities(internet = false))
        callback.onLost(active)
    }

    private fun regainNetwork() {
        val (manager, callback) = platform()
        val active = manager.activeNetwork!!
        shadowOf(manager).setNetworkCapabilities(active, capabilities(internet = true))
        callback.onCapabilitiesChanged(active, capabilities(internet = true))
    }

    /** The platform's connectivity service and the callback that the app registered with it. */
    private fun platform(): Pair<ConnectivityManager, ConnectivityManager.NetworkCallback> {
        val monitor = (NetworkGraph::class.java.getDeclaredField("connectivityMonitor\$delegate")
            .apply { isAccessible = true }.get(NetworkGraph) as Lazy<*>).value
        val callback = NetworkCallbackConnectivityMonitor::class.java.getDeclaredField("callback")
            .apply { isAccessible = true }.get(monitor) as ConnectivityManager.NetworkCallback
        return app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager to callback
    }

    private fun capabilities(internet: Boolean): NetworkCapabilities {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (internet) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        return capabilities
    }

    private fun startServer() {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val operation = url.pathSegments.last()
                val named = PARAMETERS[operation] ?: return ok(read(operation))
                val line = operation + named.joinToString("") { " $it=${url.queryParameter(it)}" }
                if (operation == "setRating" && ratingsToPutOff > 0) {
                    ratingsToPutOff--
                    putOff += line
                    return MockResponse.Builder().code(429).build()
                }
                if (operation == "createInternetRadioStation") {
                    station = """{"id":"r1","name":"${url.queryParameter("name")}",""" +
                        """"streamUrl":"${url.queryParameter("streamUrl")}"}"""
                }
                written += line
                return ok("")
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), port)
        web = server
    }

    private fun read(operation: String): String = when (operation) {
        "getPlaylists" -> ""","playlists":{"playlist":[]}"""
        "getPlaylist" -> ""","playlist":{"id":"p1","name":"old","songCount":0,"public":false}"""
        "getPodcasts" -> ""","podcasts":{"channel":[]}"""
        "getInternetRadioStations" -> ""","internetRadioStations":{"internetRadioStation":[$station]}"""
        "getStarred2" -> ""","starred2":{}"""
        else -> ""
    }

    private fun ok(extra: String) = MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}""").build()

    // ---- the process ------------------------------------------------------------------------------------------------------------

    private fun knownServerOfReachability(): Any? = ServerReachability::class.java.getDeclaredField("knownServerId")
        .apply { isAccessible = true }.get(NetworkGraph.serverReachability)

    /** The process-wide observer keeps the preferences of the first application it saw, which Robolectric replaces. */
    private fun observedServer(id: String?) {
        Preferences.setServerId(id)
        val observer = ActiveServer::class.java.declaredMethods.first { it.name.contains("getObserver") }
            .apply { isAccessible = true }.invoke(ActiveServer)!!
        val preferences = observer.javaClass.declaredFields.first { SharedPreferences::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }.get(observer) as SharedPreferences
        preferences.edit().putString(Preferences.SERVER_ID, id).commit()
        ShadowLooper.idleMainLooper()
    }

    private fun <T> io(body: suspend () -> T): T = runBlocking(Dispatchers.IO) { withTimeout(20_000) { body() } }

    private fun until(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            check(System.nanoTime() < deadline) { "timed out: $what; the server carried out $written; waiting: ${stillWaiting()}" }
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
    }

    private companion object {
        const val SCROBBLING = "scrobbling"
        const val LISTENED_AT = 1_700_000_000_000L

        /** The writes and the parameters that say which change arrived. */
        val PARAMETERS = mapOf(
            "setRating" to listOf("id", "rating"),
            "star" to listOf("id"),
            "unstar" to listOf("id"),
            "scrobble" to listOf("id", "time", "submission"),
            "createPlaylist" to listOf("playlistId", "name"),
            "updatePlaylist" to listOf("playlistId", "name"),
            "createPodcastChannel" to listOf("url"),
            "createInternetRadioStation" to listOf("name", "streamUrl"),
        )

        val EXPECTED = listOf(
            "setRating id=s1 rating=4",
            "star id=s2",
            "scrobble id=s3 time=$LISTENED_AT submission=true",
            "updatePlaylist playlistId=p1 name=new",
            "createPodcastChannel url=https://feed.test/new",
            "createInternetRadioStation name=station streamUrl=https://radio.test/stream",
        )
    }
}
