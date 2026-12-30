@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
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
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * BS-000-504 for the lists the car asks of the server ([OtherReadAnswersTest] holds the phone's reads): with nothing saved
 * on the phone, an answer that is not a good one is a failure and never an empty list. The car's radio node is not here:
 * it has its own approved rule (BS-000-710). Real client, a local server, an empty database.
 */
@RunWith(AndroidJUnit4::class)
class CarReadAnswerTableTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "car-read-answers")

    @get:Rule
    val specification = SpecificationRule()

    @Volatile private var answer: () -> MockResponse = { failed(0) }
    private lateinit var database: AppDatabase
    private var databaseBefore: AppDatabase? = null
    private lateinit var car: AutomotiveRepository

    private val instance get() = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer()
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        // The library graph keeps the database it met first: that must not be the one of this test.
        LibraryGraph.database
        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        databaseBefore = instance.get(null) as AppDatabase?
        instance.set(null, database)
        car = AutomotiveRepository(
            OperationCapabilities(ServerProfileStore(FakeSharedPreferences()), { SERVER }, { 1_700_000_000_000L }, ServerOperations.MANAGED),
            RoomCarSavedLibrary(database = { database }, activeServer = { SERVER }, folderIdFor = { null }),
            { false },
            { false },
        )
    }

    @After
    fun tearDown() {
        mock.shutdown()
        OfflineModeState().forgetServer()
        instance.set(null, databaseBefore)
        database.close()
    }

    private class Read(val place: String, val ask: () -> ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>)

    private fun reads() = listOf(
        Read("albums") { car.getAlbums("p", "newest", 10) },
        Read("artists") { car.getArtists("p") },
        Read("starred songs") { car.starredSongs },
        Read("random songs") { car.getRandomSongs(10) },
        Read("starred albums") { car.getStarredAlbums("p") },
        Read("starred artists") { car.getStarredArtists("p") },
        Read("music folders") { car.getMusicFolders("p") },
        Read("folder index") { car.getIndexes("p", "1") },
        Read("directory") { car.getDirectories("p", "d1") },
        Read("playlists") { car.getPlaylists("p") },
        Read("newest episodes") { car.getNewestPodcastEpisodes(10) },
        Read("album tracks") { car.getAlbumTracks("al1") },
        Read("albums of an artist") { car.getArtistAlbum("p", "ar1") },
        Read("instant mix of an artist") { car.getInstantMix("ar1", 10) },
        Read("playlist songs") { car.getPlaylistSongs("pl1") },
        Read("made for you") { car.getMadeForYou("mix", 10) },
        Read("search") { car.search("q", "al", "ar") },
        Read("genres") { car.getGenres("p") },
        Read("songs of a genre") { car.getSongsByGenre("Rock", 10, false) },
        Read("shuffle of a genre") { car.getSongsByGenre("Rock", 10, true) },
    )

    private fun failed(code: Int, status: Int = 200) = json(
        status, """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"scripted"}}}""",
    )

    private fun json(status: Int, body: String) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build()

    @Test
    fun aListIsNeverEmptyForAnAnswerThatIsNotGood() {
        val answers: Map<String, () -> MockResponse> =
            listOf(0, 50, 70).associate { code -> "error $code inside a 200" to { failed(code) } } +
                listOf(404, 500, 501).associate { status -> "HTTP $status" to { json(status, "gateway text") } } +
                mapOf(
                    PORTAL to ::portal,
                    "an answer without the wrapper" to { json(200, "{}") },
                    NO_ANSWER to ::noAnswer,
                )
        val wrong = mutableListOf<String>()
        for ((label, response) in answers) {
            for (read in reads()) {
                // The starred albums never end for these: the marked test below.
                if (read.place == "starred albums" && label in UNREADABLE_OR_NONE) continue
                nextCase(response)
                val asked = mock.requestCount
                val result = end(read)
                assertTrue("${read.place}: $label reached the server", mock.requestCount > asked)
                if (result?.resultCode == LibraryResult.RESULT_SUCCESS) {
                    wrong += "${read.place} listed ${result.value?.size} rows for $label"
                }
            }
        }
        assertEquals("car lists that did not fail", emptyList<String>(), wrong)
    }

    @Test
    fun aRefusedSignInInsideA200IsToldAsSuch() {
        val wrong = mutableListOf<String>()
        for (code in listOf(40, 41, 42, 44)) {
            for (read in reads()) {
                nextCase { failed(code) }
                val result = end(read)
                if (result?.resultCode != SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED) {
                    wrong += "${read.place}, code $code: ${result?.resultCode ?: "an exception"}"
                }
            }
        }
        assertEquals("car lists that did not say that the sign-in was refused", emptyList<String>(), wrong)
    }

    @Test
    @KnownDeviation(
        "BS-000-504",
        "statuses under which the code of a refused sign-in does not decide expected:<\\[\\]> but was:<\\[401, 403, 404, 500\\]>",
    )
    fun aRefusedSignInIsToldUnderEveryOtherStatus() {
        val ignored = listOf(401, 403, 404, 500).filter { status ->
            val told = listOf("albums", "music folders", "genres").map { place ->
                nextCase { failed(40, status) }
                val result = end(reads().first { it.place == place })
                assertTrue("$place: HTTP $status is a failure", result?.resultCode != LibraryResult.RESULT_SUCCESS)
                result?.resultCode == SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED
            }
            told.any { !it }
        }
        assertEquals("statuses under which the code of a refused sign-in does not decide", emptyList<Int>(), ignored)
    }

    @Test
    @KnownDeviation(
        "BS-000-504",
        "car lists that never ended expected:<\\[\\]> but was:" +
            "<\\[starred albums for not an answer of the protocol, starred albums for no answer\\]>",
    )
    fun theStarredAlbumsEndWhenTheAnswerIsUnreadableOrMissing() {
        val starred = reads().first { it.place == "starred albums" }
        val endless = UNREADABLE_OR_NONE.filter { label ->
            nextCase(if (label == PORTAL) ::portal else ::noAnswer)
            val asked = mock.requestCount
            val future = starred.ask()
            // Nothing is left that could end the list: the request is over and what it posted has run.
            await("the request of the starred albums") { mock.requestCount > asked && clientIsIdle() && clientIsIdle() }
            val ended = future.isDone
            if (ended) assertTrue("$label is a failure", resultOf(future)?.resultCode != LibraryResult.RESULT_SUCCESS)
            !ended
        }.map { "starred albums for $it" }
        assertEquals("car lists that never ended", emptyList<String>(), endless)
    }

    private fun portal() = json(200, "<html>a portal</html>")

    private fun noAnswer() = MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()

    private fun nextCase(response: () -> MockResponse) {
        // No stored answer and no "server unreachable" from the case before: each answer is the server's.
        synchronized(RetrofitClient) { RetrofitClient.openCaches.values.forEach { it.evictAll() } }
        OfflineModeState().forgetServer()
        answer = response
    }

    /** The result of the list, or null when it ended in an exception (the car then shows a failure). */
    private fun end(read: Read): LibraryResult<ImmutableList<MediaItem>>? {
        val future = read.ask()
        await(read.place) { future.isDone }
        return resultOf(future)
    }

    private fun resultOf(future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>) = try {
        future.get()
    } catch (_: ExecutionException) {
        null
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out: $what" }
            Thread.sleep(5)
        }
    }

    /** No request of the car's client is running or waiting, and what they posted has run. */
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
        const val SERVER = "car-read-answers"
        const val PORTAL = "not an answer of the protocol"
        const val NO_ANSWER = "no answer"
        val UNREADABLE_OR_NONE = listOf(PORTAL, NO_ANSWER)
    }
}
