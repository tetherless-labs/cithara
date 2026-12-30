@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.repository

import android.content.Context
import android.net.ConnectivityManager
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.library.dao.YearRange
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Constants.SeedType
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import retrofit2.Retrofit
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer

/**
 * BS-000-504 for the reads that do not use one of the three classifiers ([ReadAnswerTableTest] holds those): each read of
 * a repository that judges its answer itself, against each kind of answer that is not a good one. The read reports a
 * failure and delivers no list. Real client, a local server.
 *
 * Every entry names the place in the sources that judges the answer.
 */
@RunWith(AndroidJUnit4::class)
class OtherReadAnswersTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "other-read-answers")

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    @get:Rule
    val specification = SpecificationRule()

    @Volatile private var answer: () -> MockResponse = { ok() }

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer()
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        mock.shutdown()
        OfflineModeState().forgetServer()
    }

    // ---- the reads

    /** A read that says how it ended. [keepsGone]: error 70 is not a failure, it says that the item is gone. */
    private class Told(val place: String, val goneIsAnAnswer: Boolean = false, val ask: (Consumer<Boolean>) -> LiveData<*>)

    /** A read that says nothing: all that can be seen is that it delivers no list. */
    private class Silent(val place: String, val ask: () -> LiveData<*>)

    private fun songs(needsSongsByGenre: Boolean = false) = SongRepository { needsSongsByGenre }

    private fun told(fromServer: Boolean = false): List<Told> = listOf(
        Told("SongRepository: random songs") { songs().getRandomSample(10, null, null, fromServer, it) },
        Told("SongRepository: random songs of a genre") { songs().getGenreSample(11, 2030, "Rock", fromServer, it) },
        Told("SongRepository: songs of a genre, shuffled") { songs(true).getGenreSample(12, 2030, "Rock", fromServer, it) },
        Told("SongRepository: songs of several genres") { songs().getSongsByGenres(arrayListOf("Rock"), fromServer, it) },
        Told("DirectoryRepository: music folders") { DirectoryRepository().getMusicFolders(fromServer, it) },
        Told("AlbumRepository: album list") { AlbumRepository().getAlbums("newest", 13, null, null, fromServer, it) },
        Told("AlbumRepository: decades") {
            AlbumRepository({ MutableLiveData(YearRange(null, null)) }, { }).getDecades(fromServer, it)
        },
    )

    private fun toldWithoutAChoice(): List<Told> = listOf(
        Told("SongRepository: a further page of a genre") { songs().getSongsByGenre("Rock", 1, it) },
        Told("SongRepository: instant mix") { songs().getInstantMixReporting("s1", SeedType.TRACK, 20, it) },
        Told("ArtistRepository: artists") { ArtistRepository().getArtists(false, -1, it) },
        Told("ArtistRepository: artist information") { ArtistRepository().getArtistFullInfo("ar1", it) },
        Told("ArtistRepository: top songs") { ArtistRepository().getTopSongs("ar1", "Artist", 14, it) },
        Told("ArtistRepository: random songs of an artist") {
            ArtistRepository().getRandomSong(ArtistID3(id = "ar-nothing-saved", name = "Nothing saved"), 15, it)
        },
        Told("DirectoryRepository: folder index") { DirectoryRepository().getIndexes("1", null, it) },
        Told("DirectoryRepository: directory") { DirectoryRepository().getMusicDirectory("d1", it) },
        Told("DirectoryRepository: folder index, pulled") { DirectoryRepository().getIndexesFromServer("1", it) },
        Told("DirectoryRepository: directory, pulled") { DirectoryRepository().getMusicDirectoryFromServer("d1", it) },
        Told("AlbumRepository: album notes") { AlbumRepository().getAlbumInfo("al1", it) },
        Told("PodcastRepository: podcast channels") { PodcastRepository().getPodcastChannels(it) },
        Told("PodcastRepository: newest episodes") { PodcastRepository().getNewestPodcastEpisodes(16, it) },
        Told("SharingRepository: shares") { SharingRepository().getShares(it) },
        Told("PlaylistRepository: playlist songs", goneIsAnAnswer = true) {
            PlaylistRepository().getPlaylistSongs("pl1", null, null, it)
        },
    )

    private fun allTold() = told() + toldWithoutAChoice()

    private fun silent(): List<Silent> = listOf(
        Silent("ArtistRepository: artist, or null") { ArtistRepository().getArtistInfo("ar1") },
        Silent("ArtistRepository: artist") { ArtistRepository().getArtist("ar1") },
        Silent("ArtistRepository: artist information, plain") { ArtistRepository().getArtistFullInfo("ar1") },
        Silent("DirectoryRepository: music folders, plain") { DirectoryRepository().getMusicFolders() },
        Silent("DirectoryRepository: folder index, plain") { DirectoryRepository().getIndexes("1", null) },
        Silent("DirectoryRepository: directory, plain") { DirectoryRepository().getMusicDirectory("d1") },
        Silent("AlbumRepository: album notes, plain") { AlbumRepository().getAlbumInfo("al1") },
        Silent("SongRepository: one song") { SongRepository().getSong("s1") },
    )

    // ---- the answers

    private fun ok(members: String = "") = json(200, """{"subsonic-response":{"status":"ok","version":"1.16.1"$members}}""")

    private fun failed(code: Int, status: Int = 200) = json(
        status, """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"scripted"}}}""",
    )

    private fun json(status: Int, body: String) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build()

    private fun errorsInsideA200(): Map<String, () -> MockResponse> =
        listOf(0, 40, 50, 70).associate { code -> "error $code inside a 200" to { failed(code) } }

    private fun httpErrors(): Map<String, () -> MockResponse> =
        listOf(404, 500, 501).associate { status -> "HTTP $status" to { json(status, "gateway text") } }

    private fun unreadable(): Map<String, () -> MockResponse> = mapOf(
        "not an answer of the protocol" to { json(200, "<html>a portal</html>") },
        "an answer without the wrapper" to { json(200, "{}") },
    )

    private fun noAnswer(): Map<String, () -> MockResponse> =
        mapOf("no answer" to { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build() })

    // ---- the tests

    @Test
    fun anErrorInsideA200IsAFailureOfEveryRead() = everyReadFails(errorsInsideA200())

    @Test
    fun anHttpErrorIsAFailureOfEveryRead() = everyReadFails(httpErrors())

    @Test
    fun anUnreadableAnswerIsAFailureOfEveryRead() = everyReadFails(unreadable())

    @Test
    fun noAnswerIsAFailureOfEveryRead() = everyReadFails(noAnswer())

    @Test
    fun aReadThatSaysNothingDeliversNoListForAnAnswerThatIsNotGood() {
        val wrong = mutableListOf<String>()
        for ((label, response) in errorsInsideA200() + httpErrors() + unreadable() + noAnswer()) {
            for (read in silent()) {
                nextCase(response)
                val asked = mock.requestCount
                val live = read.ask()
                live.observeForever { }
                await("${read.place}: $label") { mock.requestCount > asked && clientIsIdle() }
                if (live.value != null) wrong += "${read.place} delivered ${live.value} for $label"
            }
        }
        assertEquals("reads that delivered something", emptyList<String>(), wrong)
    }

    /** A read that has to ask the server, on a phone without a network that holds a stored answer of the same request. */
    @Test
    fun aStoredCopyIsNotAnAnswerForAReadThatAsksTheServer() {
        val members = ""","randomSongs":{"song":[{"id":"s1","year":1995}]},"songsByGenre":{"song":[{"id":"s1"}]},""" +
            """"musicFolders":{"musicFolder":[{"id":"1","name":"Music"}]},"albumList2":{"album":[{"id":"al1","name":"a","year":1995}]},""" +
            """"indexes":{},"directory":{"id":"d1"},"artistInfo2":{"biography":"text"},"albumInfo":{"notes":"text"},""" +
            """"topSongs":{"song":[{"id":"s1"}]},"playlist":{"id":"pl1","name":"p","songCount":1,"entry":[{"id":"s1"}]}"""
        val manager = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.getNetworkCapabilities(manager.activeNetwork)
        val wrong = mutableListOf<String>()
        fun reads(fromServer: Boolean) = told(fromServer) + toldWithoutAChoice().filter { read ->
            listOf("pulled", "artist information", "album notes", "top songs", "playlist songs").any { it in read.place }
        }

        try {
            for ((index, read) in reads(fromServer = false).withIndex()) {
                shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, network)
                nextCase { ok(members) }
                // The answer is stored: by the plain form of the request, which has the same address.
                val (stored, _) = ask(read)
                assertEquals("${read.place}: the answer to store", ListAnswer.LIST, stored)

                shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, null)
                val asked = mock.requestCount
                val (told, value, why) = askWithReason(reads(fromServer = true)[index])
                if (told == ListAnswer.LIST) wrong += "${read.place} took the stored copy for an answer: $value"
                if (value != null) wrong += "${read.place} delivered $value from the stored copy"
                assertEquals("${read.place}: the server is not reached", asked, mock.requestCount)
                if (why != null) assertEquals("${read.place}: why", NoListReason.CacheOnly, why)
            }
        } finally {
            shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, network)
        }
        assertEquals("reads that took a stored copy for the server's answer", emptyList<String>(), wrong)
    }

    /** The reads of one item: error 70 says that the server no longer has it. */
    private fun itemReads() = toldWithoutAChoice().filter { read ->
        listOf("artist information", "album notes", "top songs", "directory, pulled", "folder index, pulled").any { it in read.place }
    }

    @Test
    fun aCode70SaysThatTheItemIsGone() {
        for (read in itemReads()) {
            nextCase { failed(70) }
            assertEquals(read.place, NoListReason.Gone, askWithReason(read).third)
        }
    }

    @Test
    @KnownDeviation(
        "BS-000-504",
        "statuses under which code 70 does not say that the item is gone expected:<\\[\\]> but was:<\\[404, 410, 500\\]>",
    )
    fun aCode70SaysThatTheItemIsGoneUnderEveryOtherStatus() {
        val ignored = listOf(404, 410, 500).filter { status ->
            val gone = itemReads().map { read ->
                nextCase { failed(70, status) }
                val (told, value, why) = askWithReason(read)
                assertEquals("${read.place}: HTTP $status is a failure", false, told == ListAnswer.LIST)
                assertEquals("${read.place}: HTTP $status delivers nothing", null, value)
                why == NoListReason.Gone
            }
            gone.any { !it }
        }
        assertEquals("statuses under which code 70 does not say that the item is gone", emptyList<Int>(), ignored)
    }

    private fun everyReadFails(answers: Map<String, () -> MockResponse>) {
        val wrong = mutableListOf<String>()
        for ((label, response) in answers) {
            for (read in allTold()) {
                nextCase(response)
                val asked = mock.requestCount
                val (told, value) = ask(read)
                assertEquals("${read.place}: $label reached the server", true, mock.requestCount > asked)
                val gone = read.goneIsAnAnswer && label.startsWith("error 70")
                if (!gone && told == ListAnswer.LIST) wrong += "${read.place} took $label for an answer"
                if (value != null) wrong += "${read.place} delivered $value for $label"
            }
        }
        assertEquals("reads that did not fail", emptyList<String>(), wrong)
    }

    // ---- asking

    private fun nextCase(response: () -> MockResponse) {
        await("the requests of the case before") { clientIsIdle() }
        // No stored answer and no "server unreachable" from the case before: each answer is the server's.
        synchronized(RetrofitClient) { RetrofitClient.openCaches.values.forEach { it.evictAll() } }
        OfflineModeState().forgetServer()
        answer = response
    }

    private fun ask(read: Told): Pair<ListAnswer, Any?> = askWithReason(read).let { it.first to it.second }

    private fun askWithReason(read: Told): Triple<ListAnswer, Any?, NoListReason?> {
        val told = AtomicReference<ListAnswer>()
        val why = AtomicReference<NoListReason?>()
        val live = read.ask(ListOutcome({ why.set(it) }) { told.set(it) })
        live.observeForever { }
        await(read.place) { told.get() != null && clientIsIdle() }
        return Triple(told.get(), live.value, why.get())
    }

    /** No request of the screens' client is running or waiting, and what they posted has run. */
    private fun clientIsIdle(): Boolean {
        val idle = dispatchers.all { it.runningCallsCount() == 0 && it.queuedCallsCount() == 0 }
        shadowOf(Looper.getMainLooper()).idle()
        return idle
    }

    private val dispatchers: List<okhttp3.Dispatcher> by lazy {
        val client = App.getSubsonicClientInstance(false)
        client.javaClass.methods.filter { it.parameterCount == 0 && it.name.endsWith("Client") }.flatMap { getter ->
            val api = getter.invoke(client)!!
            api.javaClass.declaredFields.filter { it.name.endsWith("Service") }.map { field ->
                val service = field.apply { isAccessible = true }.get(api)!!
                val handler = Proxy.getInvocationHandler(service)
                val retrofit = handler.javaClass.getDeclaredField("this\$0").apply { isAccessible = true }.get(handler) as Retrofit
                (retrofit.callFactory() as OkHttpClient).dispatcher
            }
        }.distinct()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out: $what" }
            Thread.sleep(5)
        }
    }
}
