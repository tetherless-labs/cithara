@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.search.SearchSuggestionSource
import com.gesaracino.cithara.database.library.dao.YearRange
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.LyricsList
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.viewmodel.LyricsAnswer
import com.gesaracino.cithara.viewmodel.PlayerLyricsFetch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import retrofit2.Retrofit
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * BS-000-504 for the reads that [OtherReadAnswersTest] does not hold: one album, artist, song or playlist, the queue saved
 * on the server, continuous play, the player's lyrics and the search. With nothing saved on the phone, an answer that is
 * not a good one ends each read as a failure, or delivers nothing when the read says nothing; it is never an empty list
 * that looks like an answer. Real client, a local server, the app's repositories.
 */
@RunWith(AndroidJUnit4::class)
class ItemAndPlayerReadAnswersTest {
    private val mock = MockWebServer()

    /** A server of its own for each test: what one test saved in the database must not answer for the next. */
    private val serverId = "item-read-answers-${System.nanoTime()}"

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = serverId)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    @get:Rule
    val specification = SpecificationRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile private var answer: () -> MockResponse = { ok() }
    @Volatile private var stillGood: (RecordedRequest) -> Boolean = { false }

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = if (stillGood(request)) ok() else answer()
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        scope.cancel()
        mock.shutdown()
        OfflineModeState().forgetServer()
    }

    // ---- the reads

    /**
     * [ask] starts the read; what it returns says how the read ended, or null while it has not. [stillGood]: the requests
     * of the read that are answered well also when the others are not.
     */
    private class Read(
        val place: String,
        val stillGood: (RecordedRequest) -> Boolean = { false },
        val ask: () -> () -> String?,
    )

    private val albumTracks = Read("AlbumRepository: the tracks of an album") {
        val ended = AtomicReference<String>()
        AlbumRepository().getAlbumTracksOrGone(
            "al1", { ended.set("listed ${it.size}") }, { ended.set(GONE) }, { ended.set("saved") }, { ended.set(FAILED) },
        )
        ({ ended.get() })
    }

    private fun <T> link(place: String, ask: () -> LiveData<AssetLookup<T>>) = Read(place) {
        val live = ask()
        live.observeForever { }
        ({
            live.value?.let { lookup ->
                when (lookup.status) {
                    AssetLookup.Status.UNREACHABLE -> FAILED
                    AssetLookup.Status.NOT_FOUND -> GONE
                    else -> "found"
                }
            }
        })
    }

    private val playlistSongs = Read("PlaylistRepository: the songs of a playlist") {
        val missing = AtomicBoolean()
        val live = PlaylistRepository().getPlaylistSongs("pl1", true) { missing.set(true) }
        live.observeForever { }
        ({ if (missing.get()) GONE else if (live.value != null) "listed" else FAILED })
    }

    private val playlistOpening = Read("PlaylistRepository: the songs of a playlist being opened") {
        val missing = AtomicBoolean()
        val failed = AtomicReference<Boolean>()
        val live = PlaylistRepository().getPlaylistSongsOrSaved("pl1", { missing.set(true) }, null) { failed.set(it) }
        live.observeForever { }
        ({
            when {
                failed.get() == null -> null
                missing.get() -> GONE
                live.value != null -> "listed"
                // Neither failed nor listed: the server said it is gone, and the page is told a moment later.
                failed.get() == true -> FAILED
                else -> null
            }
        })
    }

    /** The reads of one item: error 70 says that the server no longer has it. */
    private val goneReads = listOf(
        albumTracks,
        link("AlbumRepository: the album of a link") { AlbumRepository().lookupAlbum("al1") },
        link("ArtistRepository: the artist of a link") { ArtistRepository().lookupArtist("ar1") },
        link("SongRepository: the song of a link") { SongRepository().lookupSong("s1") },
        link("PlaylistRepository: the playlist of a link") { PlaylistRepository().lookupPlaylist("pl1") },
        playlistSongs,
        playlistOpening,
    )

    private fun artistSongs(place: String, stillGood: (RecordedRequest) -> Boolean) = Read(place, stillGood) {
        val ended = AtomicReference<String>()
        ArtistRepository().getArtistAllSongs("ar1", object : ArtistRepository.ArtistSongsCallback {
            override fun onSongsCollected(songs: List<Child>) = ended.set("collected ${songs.size}")
            override fun onFailed(songs: List<Child>) = ended.set(if (songs.isEmpty()) FAILED else "failed with songs")
        })
        ({ ended.get() })
    }

    private val playQueue = Read("QueueRepository: the queue saved on the server") {
        val ended = AtomicReference<ActionResult>()
        val live = QueueRepository().getPlayQueue { ended.set(it) }
        live.observeForever { }
        ({ ended.get()?.let { if (it == ActionResult.FAILED && live.value == null) FAILED else it.name } })
    }

    private fun continuousMix(place: String, artistId: String?) = Read(place) {
        val live = SongRepository().getContinuousMix("s1", artistId, 5)
        live.observeForever { }
        ({ live.value?.let { if (it.isEmpty()) FAILED else "listed" } })
    }

    /** The second of the two requests of the decades: the first one is answered. */
    private val newestYear = Read(
        "AlbumRepository: the newest year of the decades",
        stillGood = { it.requestUrl!!.queryParameter("fromYear") == "1900" },
    ) {
        val failed = AtomicReference<Boolean>()
        val live = AlbumRepository({ MutableLiveData(YearRange(null, null)) }, { }).getDecades(false) { failed.set(it) }
        live.observeForever { }
        ({ failed.get()?.let { if (it && live.value.isNullOrEmpty()) FAILED else "listed" } })
    }

    private fun search(place: String, ask: suspend (SearchSuggestionSource) -> String) = Read(place) {
        val result = scope.async { ask(SearchSuggestionSource(SearchingRepository(), PlaylistRepository(), { serverId })) }
        ({ if (result.isCompleted) runBlocking { result.await() } else null })
    }

    /** The player's lyrics, in the order the app asks for them. */
    private fun lyrics(place: String, extension: Boolean) = Read(place) {
        val ended = AtomicReference<LyricsAnswer>()
        val song = Child("s1").apply {
            artist = "Artist"
            title = "Title"
        }
        PlayerLyricsFetch.run<LyricsList>(
            extension,
            true,
            { done -> OpenRepository().getLyricsBySongId("s1") { list, failed -> done.accept(list, failed) } },
            { done -> SongRepository().getSongLyrics(song) { text, failed -> done.accept(text, failed) } },
            { it != null },
            { },
            { },
            { ended.set(it) },
        )
        ({ ended.get()?.let { if (it == LyricsAnswer.FAILED) FAILED else it.name } })
    }

    private val lyricsReads = listOf(
        lyrics("the lyrics of the player", extension = true),
        lyrics("the lyrics of the player, from a server without the extension", extension = false),
    )

    private val otherReads = listOf(
        artistSongs("ArtistRepository: all the songs of an artist") { false },
        artistSongs("ArtistRepository: the songs of one album of an artist") {
            it.requestUrl!!.pathSegments.last() == "getArtist"
        },
        playQueue,
        continuousMix("SongRepository: continuous play from the artist", "ar1"),
        continuousMix("SongRepository: continuous play from the song", null),
        newestYear,
        search("SearchSuggestionSource: the suggestions while typing") { if (it.load("title") == null) FAILED else "listed" },
        search("SearchSuggestionSource: the results page") { if (it.results("title") == null) FAILED else "listed" },
        search("SearchSuggestionSource: every song, for Play all") { if (it.allSongs("title").isEmpty()) FAILED else "listed" },
    )

    private val allReads get() = goneReads + otherReads + lyricsReads

    // ---- the answers

    private fun ok() = json(
        200,
        """{"subsonic-response":{"status":"ok","version":"1.16.1",""" +
            """"album":{"id":"al1","name":"a","song":[{"id":"s1","title":"t"}]},""" +
            """"artist":{"id":"ar1","name":"Artist","album":[{"id":"al1","name":"a"}]},""" +
            """"song":{"id":"s1","title":"t"},""" +
            """"playlist":{"id":"pl1","name":"p","songCount":1,"entry":[{"id":"s1","title":"t"}]},""" +
            """"playQueue":{"current":"s1","position":0,"entry":[{"id":"s1","title":"t"}]},""" +
            """"similarSongs":{"song":[{"id":"s2","title":"t"}]},"similarSongs2":{"song":[{"id":"s2","title":"t"}]},""" +
            """"lyricsList":{},"lyrics":{"value":"words"},""" +
            """"albumList2":{"album":[{"id":"al1","name":"a","year":1995}]},""" +
            """"searchResult3":{"song":[{"id":"s1","title":"title"}]}}}""",
    )

    private fun failed(code: Int, status: Int = 200) = json(
        status, """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"scripted"}}}""",
    )

    private fun json(status: Int, body: String) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build()

    private fun errorsInsideA200(): Map<String, () -> MockResponse> =
        listOf(0, 40, 50, 70).associate { code -> "error $code inside a 200" to { failed(code) } }

    // ---- the tests

    @Test
    fun aGoodAnswerIsNotAFailureOfAnyRead() {
        val wrong = mutableListOf<String>()
        for (read in allReads) {
            nextCase(read) { ok() }
            if (end(read) == FAILED) wrong += read.place
        }
        assertEquals("reads that failed on a good answer", emptyList<String>(), wrong)
    }

    @Test
    fun anErrorInsideA200IsAFailureOfEveryRead() {
        // Code 70 of one item is its own case below. What the lyrics make of an error is the marked test.
        everyReadFails(errorsInsideA200()) { read, label ->
            read in lyricsReads || (read in goneReads && label.startsWith("error 70"))
        }
    }

    @Test
    fun anHttpErrorIsAFailureOfEveryRead() =
        everyReadFails(listOf(404, 500, 501).associate { status -> "HTTP $status" to { json(status, "gateway text") } })

    @Test
    fun anUnreadableAnswerIsAFailureOfEveryRead() {
        everyReadFails(mapOf(PORTAL to { json(200, "<html>a portal</html>") }))
        everyReadFails(mapOf(NO_WRAPPER to { json(200, "{}") })) { read, _ -> read in lyricsReads }
    }

    @Test
    fun noAnswerIsAFailureOfEveryRead() =
        everyReadFails(mapOf("no answer" to { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build() }))

    @Test
    fun aCode70SaysThatTheItemIsGone() {
        for (read in goneReads) {
            nextCase(read) { failed(70) }
            val ended = read.ask()
            await("${read.place}: gone") { clientIsIdle() && ended() == GONE }
        }
    }

    @Test
    @KnownDeviation(
        "BS-000-504",
        "statuses under which code 70 does not say that the item is gone expected:<\\[\\]> but was:<\\[404, 410, 500\\]>",
    )
    fun aCode70SaysThatTheItemIsGoneUnderEveryOtherStatus() {
        val ignored = listOf(404, 410, 500).filter { status ->
            goneReads.map { read ->
                nextCase(read) { failed(70, status) }
                val ended = end(read)
                assertTrue("${read.place}: HTTP $status is not a list: $ended", ended == FAILED || ended == GONE)
                ended == GONE
            }.any { !it }
        }
        assertEquals("statuses under which code 70 does not say that the item is gone", emptyList<Int>(), ignored)
    }

    @Test
    @KnownDeviation(
        "BS-000-504",
        "lyrics answers that were not a failure expected:<\\[\\]> but was:<\\[error 0 inside a 200, error 40 inside a 200, " +
            "error 50 inside a 200, an answer without the wrapper\\]>",
    )
    fun aFailedLyricsAnswerIsNotTakenForNoLyrics() {
        val answers = errorsInsideA200().filterKeys { !it.startsWith("error 70") } + (NO_WRAPPER to { json(200, "{}") })
        val wrong = answers.filter { (label, response) ->
            lyricsReads.map { read ->
                nextCase(read, response)
                val asked = mock.requestCount
                val ended = end(read)
                assertTrue("${read.place}: $label reached the server", mock.requestCount > asked)
                ended != FAILED
            }.any { it }
        }.keys.toList()
        assertEquals("lyrics answers that were not a failure", emptyList<String>(), wrong)
    }

    /** The one read of this class that saves what it got: the songs of a playlist. */
    @Test
    fun aFailedAnswerReplacesNothingSavedOfAPlaylist() {
        nextCase(playlistSongs) { ok() }
        assertEquals("listed", end(playlistSongs))
        await("the songs are saved") { savedSongs() == listOf("s1") }

        val answers = errorsInsideA200().filterKeys { !it.startsWith("error 70") } + mapOf(
            "HTTP 500" to { json(500, "gateway text") },
            PORTAL to { json(200, "<html>a portal</html>") },
            NO_WRAPPER to { json(200, "{}") },
            "no answer" to { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build() },
        )
        for ((label, response) in answers) {
            for (read in listOf(playlistSongs, playlistOpening)) {
                nextCase(read, response)
                val asked = mock.requestCount
                end(read)
                assertTrue("${read.place}: $label reached the server", mock.requestCount > asked)
                assertEquals("${read.place}: what is saved after $label", listOf("s1"), savedSongs())
            }
        }
    }

    private fun savedSongs(): List<String> {
        val ended = AtomicReference<List<String>>()
        PlaylistRepository().getSavedPlaylistSongs("pl1", { songs -> ended.set(songs.map { it.id }) }, { ended.set(emptyList()) })
        await("the saved songs") { ended.get() != null }
        return ended.get()
    }

    private fun everyReadFails(
        answers: Map<String, () -> MockResponse>,
        leftOut: (Read, String) -> Boolean = { _, _ -> false },
    ) {
        val wrong = mutableListOf<String>()
        for ((label, response) in answers) {
            for (read in allReads.filterNot { leftOut(it, label) }) {
                nextCase(read, response)
                val asked = mock.requestCount
                val ended = end(read)
                assertTrue("${read.place}: $label reached the server", mock.requestCount > asked)
                if (ended != FAILED) wrong += "${read.place} ended \"$ended\" for $label"
            }
        }
        assertEquals("reads that did not fail", emptyList<String>(), wrong)
    }

    // ---- asking

    private fun nextCase(read: Read, response: () -> MockResponse) {
        await("the requests of the case before") { clientIsIdle() }
        // No stored answer and no "server unreachable" from the case before: each answer is the server's.
        synchronized(RetrofitClient) { RetrofitClient.openCaches.values.forEach { it.evictAll() } }
        OfflineModeState().forgetServer()
        stillGood = read.stillGood
        answer = response
    }

    private fun end(read: Read): String {
        val ended = read.ask()
        // Twice: what the first look ran may have sent the next request of the same read.
        await(read.place) { clientIsIdle() && clientIsIdle() && ended() != null }
        return ended()!!
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out: $what" }
            Thread.sleep(5)
        }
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

    private companion object {
        const val FAILED = "failed"
        const val GONE = "gone"
        const val PORTAL = "not an answer of the protocol"
        const val NO_WRAPPER = "an answer without the wrapper"
    }
}
