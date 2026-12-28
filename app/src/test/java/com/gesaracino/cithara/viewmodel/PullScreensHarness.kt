package com.gesaracino.cithara.viewmodel

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A signed-in server over a `MockWebServer`, with the production HTTP client, library graph and offline state, for tests
 * that drive the production view models. Each request is named by its operation (the album lists also by their type).
 *
 * The app's ping for the server's profile gets no answer while a test runs: it is sent after a real second, and any
 * answer to it ends an unreachable state that the test made, so that the screens are read again by themselves.
 */
@OptIn(ExperimentalOkHttpApi::class)
internal class PullScreensHarness(private val mock: MockWebServer, private val subsonic: SubsonicClientRule) {
    private val offlineMode = OfflineModeState()
    private val requests = CopyOnWriteArrayList<String>()
    private val named = CopyOnWriteArrayList<String>()
    private val sizes = CopyOnWriteArrayList<Pair<String, Int>>()
    private val stored = CopyOnWriteArrayList<String>()

    /** Requests that the server has taken and not answered yet: one whose answer a test holds back counts. */
    private val answering = AtomicInteger()

    /** False: the server takes the request and drops the connection without an answer. */
    @Volatile
    var serverAnswers = true

    /**
     * How a request is answered instead of the usual way; null is the usual answer. It runs on the server's thread, so
     * it can hold an answer back.
     */
    @Volatile
    var otherwise: (operation: String) -> MockResponse? = { null }
    private var shutDown = false

    class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    val owner = Owner()

    /** `ActiveServer` reads the preferences of the Application of the first test that touched it, in the whole JVM. */
    private val activeServerPreferences: SharedPreferences by lazy {
        val observer = (ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>).value as ServerIdObserver
        ServerIdObserver::class.java.getDeclaredField("prefs").apply { isAccessible = true }.get(observer) as SharedPreferences
    }
    private var activeServerBefore: String? = null
    private var sharingBefore = false
    private var network: NetworkCapabilities? = null

    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // No reachability check, whose request alone forbids keeping the answer (no-store). It is not recorded,
                // and its answer is held until the test has ended: the app has cancelled it by then.
                if (request.requestUrl!!.pathSegments.last().removeSuffix(".view") == "ping" &&
                    request.headers["Cache-Control"]?.contains("no-store") != true
                ) {
                    profilePings.incrementAndGet()
                    ended.await()
                    return dropped()
                }
                answering.incrementAndGet()
                return try {
                    answer(request)
                } finally {
                    answering.decrementAndGet()
                }
            }

            private fun answer(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val operation = url.pathSegments.last().removeSuffix(".view")
                val type = url.queryParameter("type")
                // Flashback asks for one album of a year; the New releases list asks for many and is saved.
                val oneOfAYear = type == "byYear" && url.queryParameter("size") == "1"
                val asked = if (operation == "getAlbumList2") "$operation:$type" else operation
                requests += asked
                url.queryParameter("size")?.toInt()?.let { sizes += asked to it }
                val of = NAMING.firstNotNullOfOrNull { url.queryParameter(it) }
                named += if (of == null) asked else "$asked($of)"
                if (request.headers["Cache-Control"]?.contains("no-cache") != true) stored += named.last()
                if (!serverAnswers) return dropped()
                otherwise(operation)?.let { return it }
                // One page of albums: a later offset is past the end, which is how a full read of the list ends.
                val pastTheEnd = operation == "getAlbumList2" && (url.queryParameter("offset")?.toInt() ?: 0) > 0
                return ok(if (pastTheEnd) ""","albumList2":{}""" else members(operation, oneOfAYear || albumsHaveAYear))
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        offlineMode.establish(online = true)
        activeServerBefore = activeServerPreferences.getString(Preferences.SERVER_ID, null)
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, subsonic.serverId).commit()
        sharingBefore = Preferences.isSharingEnabled()
        App.getInstance().preferences.edit().putBoolean("share", true).commit()
        network = connectivity().getNetworkCapabilities(connectivity().activeNetwork)
        runBlocking(Dispatchers.IO) { LibraryGraph.database.serverDao().insert(subsonic.server()) }
        owner.registry.currentState = Lifecycle.State.STARTED
    }

    /** The usual "ok" answer with these members. */
    fun ok(members: String): MockResponse = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$members}}""").build()

    /** The request is taken and the connection closed without an answer. */
    fun dropped(): MockResponse = MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()

    /** The server is gone: a connection to it is refused. */
    fun refuseConnections() {
        shutDown = true
        ended.countDown()
        mock.shutdown()
    }

    fun tearDown() {
        owner.registry.currentState = Lifecycle.State.DESTROYED
        // A LiveData built from a flow goes on collecting for a few seconds without an observer. The main looper's own
        // clock ends that: the next test is not asked by this one's screen.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, activeServerBefore).commit()
        App.getInstance().preferences.edit().putBoolean("share", sharingBefore).commit()
        offlineMode.restore()
        // A saved server stays for the whole run, and the sign-in screen of a later test asks every one of them: with
        // hundreds of them the process ran out of threads.
        runBlocking(Dispatchers.IO) { LibraryGraph.database.serverDao().delete(subsonic.server()) }
        // After the active server changed above, which cancels the app's waiting profile ping.
        ended.countDown()
        if (!shutDown) mock.shutdown()
    }

    /** A server names one album the same way everywhere: an answer without it would take the year from the catalogue. */
    private val year get() = if (albumsHaveAYear) ""","year":1995""" else ""

    /**
     * An album has a year only in the answers to Flashback's two questions, which are not saved: no saved list gives the
     * saved album a year, so Flashback asks the server for the first and the last one on every load, whatever was saved
     * last.
     */
    private fun members(operation: String, oneOfAYear: Boolean): String = when (operation) {
        "getAlbumList2" ->
            ""","albumList2":{"album":[{"id":"al1","name":"${mark}Album"${if (oneOfAYear) ""","year":1995""" else ""}}]}"""
        "getAlbum" -> ""","album":{"id":"al1"$year,"name":"${mark}Album","songCount":1,"artistId":"ar1","song":[{"id":"s1","albumId":"al1","title":"${mark}Song"}]}"""
        "getArtists" -> ""","artists":{"index":[{"name":"A","artist":[{"id":"ar1","name":"${mark}Artist"}]}]}"""
        "getArtist" -> ""","artist":{"id":"ar1","name":"${mark}Artist","albumCount":1,"album":[{"id":"al1","name":"${mark}Album","artistId":"ar1"$year}]}"""
        "getStarred2" -> ""","starred2":{"song":[{"id":"s1","albumId":"al1","title":"${mark}Song","starred":"$STARRED"}],"album":[{"id":"al1","name":"${mark}Album","starred":"$STARRED"$year}],""" +
            """"artist":[{"id":"ar1","name":"${mark}Artist","starred":"$STARRED"}]}"""
        "getArtistInfo2" -> ""","artistInfo2":{"biography":"Text"}"""
        "getAlbumInfo2" -> ""","albumInfo":{"notes":"Text"}"""
        "getTopSongs" -> ""","topSongs":{"song":[{"id":"s1","albumId":"al1","title":"${mark}Song"}]}"""
        "getRandomSongs" -> ""","randomSongs":{"song":[{"id":"s1","albumId":"al1","title":"${mark}Song","year":1995}]}"""
        "getSongsByGenre" -> ""","songsByGenre":{"song":[{"id":"s1","albumId":"al1","title":"${mark}Song"}]}"""
        "getGenres" -> ""","genres":{"genre":[{"value":"${mark}Rock","songCount":1,"albumCount":1}]}"""
        "getPlaylists" -> ""","playlists":{"playlist":[{"id":"p1","name":"${mark}List","songCount":1}]}"""
        "getPlaylist" -> ""","playlist":{"id":"p1","name":"${mark}List","songCount":1,"entry":[{"id":"s1","albumId":"al1","title":"${mark}Song"}]}"""
        "getBookmarks" -> ""","bookmarks":{}"""
        "getInternetRadioStations" -> ""","internetRadioStations":{"internetRadioStation":[{"id":"r1","name":"${mark}Radio","streamUrl":"http://radio.example/s"}]}"""
        "getMusicFolders" -> ""","musicFolders":{"musicFolder":[{"id":"1","name":"Music"}]}"""
        "getPodcasts" -> ""","podcasts":{"channel":[{"id":"ch1","title":"${mark}Show","status":"completed",""" +
            """"episode":[{"id":"e1","title":"${mark}Episode","status":"completed"}]}]}"""
        "getIndexes" -> ""","indexes":{"index":[{"name":"A","artist":[{"id":"d1","name":"${mark}Artist"}]}]}"""
        "getMusicDirectory" -> ""","directory":{"id":"d1","name":"${mark}Artist","child":[{"id":"s1","albumId":"al1","title":"${mark}Song"}]}"""
        "getNewestPodcasts" -> ""","newestPodcasts":{"episode":[{"id":"e1","title":"${mark}Episode","status":"completed"}]}"""
        "getShares" -> ""","shares":{"share":[{"id":"sh1","url":"http://share.example/1"}]}"""
        else -> ""
    }

    private fun connectivity() = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    /** The network the tests run on declares internet and was never validated: a LAN without internet. */
    fun networkIsValidated(): Boolean =
        connectivity().getNetworkCapabilities(connectivity().activeNetwork)!!.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

    fun deviceHasNetwork(has: Boolean) {
        // Through the helper's own writers: the offline state of the process follows, not only the platform shadow.
        offlineMode.restore()
        offlineMode.establish(online = has)
    }

    /** The server is marked unreachable; it goes on answering, so the next answer ends the state. */
    fun markServerUnreachable() {
        NetworkGraph.serverReachability.recordUnreachable()
        await("the offline state follows") { NetworkGraph.offlineMode.isOffline.value }
    }

    private val profilePings = AtomicInteger()
    private val ended = CountDownLatch(1)

    /** How many times the app has asked for the server's profile. */
    fun profilePings() = profilePings.get()

    fun requests(): List<String> = requests.toList()

    /** As [requests], each with what it names: the folder, channel, album, artist, playlist or genre asked for. */
    fun named(): List<String> = named.toList()

    fun forget() {
        requests.clear()
        named.clear()
        sizes.clear()
        stored.clear()
    }

    /** The requests that the HTTP cache may answer. */
    fun cacheable(): List<String> = stored.toList()

    /** How many times [request] asked for [size] entries, to tell a page's own list from Home's short one. */
    fun askedWithSize(request: String, size: Int) = sizes.count { it == request to size }

    /** Put before every name in the answers from now on, so that a test can tell a new answer from an earlier one. */
    @Volatile
    var mark = ""

    /** The saved albums have a year, as on a phone whose album catalogue was read: Flashback then asks nothing. */
    @Volatile
    var albumsHaveAYear = false

    /** Waits on the condition itself, running what is posted to the main looper meanwhile. */
    fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out: $what; requests ${requests.toList()}" }
            Thread.sleep(5)
        }
    }

    /**
     * Waits until nothing is at work that could still send a request: no request waits for its answer, no check is to
     * come after a network's return, and neither a further request arrived nor did the work in the application scope change meanwhile. The screen's own collectors run for
     * as long as it is observed, so it is their number standing still that says the passes have ended.
     *
     * The clock goes on by [STEP] with each look: where a test holds the frames back, a frame that waits blocks what
     * is posted to the main looper, and work held back there is not finished. The looks together last a frame.
     */
    fun awaitQuiet() = awaitStill("the app is quiet", STEP) {
        answering.get() == 0 && !offlineMode.isNetworkRecheckPending() && atWork(waitingAtMost = profilePings.get()) == 0
    }

    /**
     * Waits, while a test holds an answer back, until the app has done what it can without it: nothing works but the
     * requests that wait for the server, one for each answer it still owes at most.
     */
    fun awaitHeld() = awaitStill("the app waits for the held answer") {
        atWork(waitingAtMost = answering.get() + profilePings.get()) == 0
    }

    /**
     * Waits until [idle] holds, and neither a further request arrived nor did the work in the application scope change,
     * for [STILL_LOOKS] looks in a row: the looks cover what passes from one thread to the next. The screen's own
     * collectors run for as long as it is observed, so it is their number standing still that says the passes have ended.
     */
    private fun awaitStill(what: String, step: Duration = Duration.ZERO, idle: () -> Boolean) {
        var seen: Pair<Int, Set<Job>>? = null
        var still = 0
        await(what) {
            if (!step.isZero) shadowOf(Looper.getMainLooper()).idleFor(step)
            val now = mock.requestCount to
                AppCoroutines.applicationScope.coroutineContext.job.children.filterNot { it.isCompleted }.toSet()
            still = if (now == seen && idle()) still + 1 else 0
            seen = now
            still >= STILL_LOOKS
        }
    }

    /**
     * How many of the app's threads are running: those of the coroutines, of the databases and other executors, of the
     * HTTP client and the ones made for one task. A parked thread waits for something to do. A call that waits for its
     * answer is in a socket read, which counts as running: [waitingAtMost] of those are left out.
     */
    private fun atWork(waitingAtMost: Int = 0): Int {
        var group = Thread.currentThread().threadGroup!!
        while (group.parent != null) group = group.parent
        var threads = arrayOfNulls<Thread>(group.activeCount() * 2 + 16)
        var count = group.enumerate(threads, true)
        while (count == threads.size) {
            threads = arrayOfNulls(count * 2)
            count = group.enumerate(threads, true)
        }
        var working = 0
        var waiting = 0
        for (index in 0 until count) {
            val thread = threads[index]!!
            if (thread === Thread.currentThread() || WORKERS.none { thread.name.startsWith(it) }) continue
            val state = thread.state
            if (state != Thread.State.RUNNABLE && state != Thread.State.BLOCKED) continue
            if (waitingAtMost > 0 && thread.name.startsWith("OkHttp") && thread.readsASocket()) waiting++ else working++
        }
        return working + (waiting - waitingAtMost).coerceAtLeast(0)
    }

    private fun Thread.readsASocket() = stackTrace.any { it.className.startsWith("sun.nio.ch.") }

    private companion object {
        const val STILL_LOOKS = 8
        val STEP: Duration = Duration.ofMillis(2)
        val WORKERS = listOf("DefaultDispatcher-worker", "arch_disk_io", "pool-", "Thread-", "OkHttp ", "server-writes")
        val NAMING = listOf("id", "musicFolderId", "genre", "artist")
        const val STARRED = "2026-01-01T00:00:00Z"
    }
}
