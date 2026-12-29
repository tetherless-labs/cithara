package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.profile.UnsupportedOperation
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The car's Podcasts and Radio nodes follow the rule of the phone: a server is left unasked only where its
 * documented API version says it has no such call; an answer, whatever it looks like, is never remembered
 * as "not supported". Without a usable podcast list the node offers the downloaded episodes; without a
 * station list it shows the saved stations. A row with no cover id has no artwork URI (no `getCoverArt`
 * request for "null"). Index root songs keep their bare id. Runs the real Subsonic client against a local
 * mock server with an in-memory profile store, so the assertions are on the request count of the server.
 *
 * The answers are inline JSON shaped like real ones: LMS has no internet radio and no podcasts (HTTP 200,
 * error 0 "Not implemented"); Gonic answers error 70 "view not found"; Nextcloud Music error 0 "Requested
 * action X is not supported"; Navidrome has no podcasts (HTTP 501).
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class CarCapabilityAndCoverTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private var now = 1_700_000_000_000L
    private val active = "srv-a"
    @Volatile
    private var server = active
    private lateinit var store: ServerProfileStore
    private lateinit var car: AutomotiveRepository
    private lateinit var database: AppDatabase
    private var databaseBefore: AppDatabase? = null

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        store = ServerProfileStore(FakeSharedPreferences())

        // The car reads the stations and the session items of the device: a real database, in memory.
        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        databaseBefore = appDatabase()
        appDatabase(database)
        car = AutomotiveRepository(
            OperationCapabilities(store, { server }, { now }, ServerOperations.MANAGED),
            RoomCarSavedLibrary(database = { database }, activeServer = { server }, folderIdFor = { null }),
        ) { false }
    }

    @After
    fun tearDown() {
        mock.shutdown()
        appDatabase(databaseBefore)
        database.close()
    }

    private fun appDatabase(): AppDatabase? =
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.get(null) as AppDatabase?

    private fun appDatabase(value: AppDatabase?) {
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, value)
    }

    // --- the mock server and the main looper ---

    private fun enqueueJson(body: String) {
        mock.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build())
    }

    private fun enqueueOk(extra: String = "") =
        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}""")

    private fun enqueueFailed(code: Int, message: String) =
        enqueueJson("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"$message"}}}""")

    private fun enqueueHttp(code: Int) {
        mock.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "text/plain").body("No such thing").build())
    }

    /** The answer of a call: lets the client's thread and the main looper run until the future is done. */
    private fun result(future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>): LibraryResult<ImmutableList<MediaItem>> {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!future.isDone) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out waiting for the answer" }
            Thread.sleep(10)
        }
        return future.get()
    }

    private fun items(future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>): List<MediaItem> {
        val result = result(future)
        assertEquals("a list, not an error", LibraryResult.RESULT_SUCCESS, result.resultCode)
        return result.value!!
    }

    private fun records() = store.get(active).let { it.unsupportedOperations.keys + it.supportedOperations.keys }

    private fun episodesJson(withCover: Boolean) =
        ""","newestPodcasts":{"episode":[{"id":"e1","streamId":"s1","title":"One","isDir":false${if (withCover) ""","coverArt":"pe-1"""" else ""}},""" +
            """{"id":"e2","streamId":"s2","title":"Two","isDir":false}]}"""

    private val stationsJson =
        ""","internetRadioStations":{"internetRadioStation":[{"id":"r1","name":"Alpha","streamUrl":"http://stream.example/a"}]}"""

    private fun downloadedEpisode(id: String) {
        val song = Child(id).apply { title = id; isDir = false; type = "podcast" }
        database.downloadDao().insert(Download(song, active).apply { downloadState = 1 })
    }

    private fun localStation(id: String, name: String) {
        database.internetRadioStationDao().insert(
            InternetRadioStationCache(
                id = id, name = name, streamUrl = "http://stream.example/$id",
                source = InternetRadioStationCache.SOURCE_LOCAL,
            )
        )
    }

    // --- the Podcasts node ---

    /** The answers that hold no podcast list: none of them says that the server has no podcasts. */
    private val answersWithoutAPodcastList = listOf<Pair<String, () -> Unit>>(
        "LMS" to { enqueueFailed(0, "Not implemented") },
        "Gonic" to { enqueueFailed(70, "view not found") },
        "Nextcloud Music" to { enqueueFailed(0, "Requested action getNewestPodcasts is not supported") },
        "Navidrome" to { enqueueHttp(501) },
        "no route" to { enqueueHttp(404) },
        "gone" to { enqueueHttp(410) },
        "a passing failure" to { enqueueFailed(0, "A passing failure") },
        "no container" to { enqueueOk("") },
        "a null list" to { enqueueOk(""","newestPodcasts":{"episode":null}""") },
    )

    @Test
    fun aPodcastAnswerWithoutAListIsTheFailureRowAndTheServerIsAskedEveryTime() {
        for ((server, enqueue) in answersWithoutAPodcastList) {
            val before = mock.requestCount
            repeat(2) { browse ->
                enqueue()
                val result = result(car.getNewestPodcastEpisodes(20))
                assertTrue("$server: nothing is downloaded, so this is not an empty node",
                    result.resultCode != LibraryResult.RESULT_SUCCESS)
                assertTrue("$server: the server answered, without a list", ResponseClassifier.isMissingPodcastList(result.sessionError))
                assertEquals("$server browse $browse", before + browse + 1, mock.requestCount)
            }
        }
        assertTrue(records().isEmpty())
    }

    @Test
    fun aRefusedSignInIsNotAMissingPodcastList() {
        enqueueFailed(40, "Wrong username or password.")

        val result = result(car.getNewestPodcastEpisodes(20))

        assertEquals(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, result.resultCode)
        assertFalse(ResponseClassifier.isMissingPodcastList(result.sessionError))
    }

    @Test
    fun aPodcastAnswerWithoutAListOffersTheDownloadedEpisodes() {
        downloadedEpisode("kept")
        for ((server, enqueue) in answersWithoutAPodcastList) {
            repeat(2) {
                enqueue()
                assertEquals(server, listOf("kept"), items(car.getNewestPodcastEpisodes(20)).map { it.mediaId })
            }
        }
        assertEquals(answersWithoutAPodcastList.size * 2, mock.requestCount)
        assertTrue(records().isEmpty())
    }

    @Test
    fun anEmptyPodcastListIsAnEmptyNodeEvenWithDownloads() {
        downloadedEpisode("kept")
        enqueueOk(""","newestPodcasts":{}""")

        assertEquals(emptyList<MediaItem>(), items(car.getNewestPodcastEpisodes(20)))
    }

    /** Gonic sends its empty list as `null` (its recorded answer): an empty node, as for any empty list. */
    @Test
    fun gonicsEmptyNewestListSentAsNullIsAnEmptyNodeEvenWithDownloads() {
        downloadedEpisode("kept")
        enqueueJson(FixtureLoader.load("gonic", "0.23.0", "getNewestPodcasts", "count-20").response.body.utf8())

        assertEquals(emptyList<MediaItem>(), items(car.getNewestPodcastEpisodes(20)))
    }

    @Test
    fun aPodcastNodeOfAnApiThatPredatesPodcastsOffersTheDownloadsWithoutARequest() {
        downloadedEpisode("kept")
        store.put(active, ServerProfile(apiVersion = "1.8.0"))

        repeat(2) { assertEquals(listOf("kept"), items(car.getNewestPodcastEpisodes(20)).map { it.mediaId }) }
        assertEquals(0, mock.requestCount)
    }

    @Test
    fun anOldNotSupportedRecordDoesNotKeepTheCarFromAsking() {
        store.put(active, ServerProfile(unsupportedOperations = mapOf("getNewestPodcasts" to UnsupportedOperation(now))))
        enqueueOk(episodesJson(withCover = true))

        assertEquals(2, items(car.getNewestPodcastEpisodes(20)).size)
        assertEquals(1, mock.requestCount)
        assertTrue(store.get(active).unsupportedOperations.isEmpty())
    }

    @Test
    fun aSupportedPodcastNodeIsAskedEveryTimeAndRecordsNothing() {
        repeat(3) { i ->
            enqueueOk(episodesJson(withCover = true))
            val list = items(car.getNewestPodcastEpisodes(20))
            assertEquals(listOf("e1", "e2"), list.map { it.mediaId })
            assertEquals(i + 1, mock.requestCount)
        }
        assertTrue(records().isEmpty())
    }

    @Test
    fun anEpisodeWithoutACoverHasNoArtworkAndOneWithACoverKeepsIt() {
        enqueueOk(episodesJson(withCover = true))
        val list = items(car.getNewestPodcastEpisodes(20))

        val withCover = list.single { it.mediaId == "e1" }.mediaMetadata.artworkUri
        assertNotNull(withCover)
        assertEquals("pe-1", withCover!!.lastPathSegment)
        assertNull("no cover id, no artwork URI (not .../null)", list.single { it.mediaId == "e2" }.mediaMetadata.artworkUri)
    }

    // --- the Radio node ---

    @Test
    fun aRadioAnswerThatLooksLikeNoRadioIsAskedAgainOnTheNextBrowseAndStoresNothing() {
        val shapes = listOf<Pair<String, () -> Unit>>(
            "LMS" to { enqueueFailed(0, "Not implemented") },
            "Ampache" to { enqueueFailed(0, "Error creating response.") },
            "Gonic" to { enqueueFailed(70, "view not found") },
            "Navidrome" to { enqueueHttp(501) },
        )
        for ((server, enqueue) in shapes) {
            val before = mock.requestCount
            repeat(2) { i ->
                enqueue()
                try { items(car.getInternetRadioStations()) } catch (_: Throwable) { /* nothing saved: the error goes on */ }
                assertEquals("$server browse $i", before + i + 1, mock.requestCount)
            }
        }
        assertTrue(store.get(active).unsupportedOperations.isEmpty())
        assertTrue(store.get(active).supportedOperations.isEmpty())
    }

    @Test
    fun aRadioNodeOfAnApiThatPredatesTheListIsNotAskedAndListsTheDeviceStations() {
        localStation("local_1", "Jazz FM")
        localStation("local_2", "Blues FM")
        store.put(active, ServerProfile(apiVersion = "1.8.0"))

        repeat(2) {
            assertEquals(listOf("Blues FM", "Jazz FM"), items(car.getInternetRadioStations()).map { it.mediaMetadata.title })
        }
        assertEquals(0, mock.requestCount)
    }

    @Test
    fun anOkRadioAnswerWithoutItsListShowsTheSavedStationsAndRecordsNothing() {
        localStation("local_1", "Mine")
        for (body in listOf("", ""","internetRadioStations":{"internetRadioStation":null}""")) {
            enqueueOk(body)
            assertEquals(body, listOf("Mine"), items(car.getInternetRadioStations()).map { it.mediaMetadata.title })
        }
        assertEquals(2, mock.requestCount)
        assertTrue(records().isEmpty())
    }

    @Test
    fun aListWithAStationWithoutAnIdIsNotUsedAndTheSavedStationsStandIn() {
        localStation("local_1", "Mine")
        // A row without an id made the list's thread throw, and the node never completed.
        for (id in listOf("", """"id":null,""", """"id":" ",""")) {
            enqueueOk(
                ""","internetRadioStations":{"internetRadioStation":[{"id":"r1","name":"Alpha","streamUrl":"http://stream.example/a"},""" +
                    """{$id"name":"Beta","streamUrl":"http://stream.example/b"}]}""",
            )
            assertEquals(id, listOf("Mine"), items(car.getInternetRadioStations()).map { it.mediaMetadata.title })
        }
        assertTrue(records().isEmpty())
    }

    @Test
    fun anOkRadioAnswerIsRememberedAsSupported() {
        enqueueOk(stationsJson)
        items(car.getInternetRadioStations())
        assertEquals(setOf("getInternetRadioStations"), store.get(active).supportedOperations.keys)
    }

    @Test
    fun aSupportedRadioNodeIsAskedEveryTimeAndListsServerAndDeviceStations() {
        localStation("local_1", "Zeta")
        repeat(3) { i ->
            enqueueOk(stationsJson)
            assertEquals(listOf("Alpha", "Zeta"), items(car.getInternetRadioStations()).map { it.mediaMetadata.title })
            assertEquals(i + 1, mock.requestCount)
        }
        assertTrue(store.get(active).unsupportedOperations.isEmpty())
    }

    @Test
    fun anEmptyStationListIsAnEmptyNodeNotAnError() {
        // Navidrome and Gonic leave the list key out of the container when there is no station.
        for (body in listOf(""","internetRadioStations":{}""", ""","internetRadioStations":{"internetRadioStation":[]}""")) {
            enqueueOk(body)
            assertEquals(body, emptyList<MediaItem>(), items(car.getInternetRadioStations()))
        }
        assertEquals(2, mock.requestCount)
        assertTrue(store.get(active).unsupportedOperations.isEmpty())
    }

    @Test
    fun anEmptyServerListStillShowsTheDeviceStationsAndTheNextCallAsksAgain() {
        localStation("local_1", "Mine")
        enqueueOk(""","internetRadioStations":{}""")
        assertEquals(listOf("Mine"), items(car.getInternetRadioStations()).map { it.mediaMetadata.title })
        enqueueOk(stationsJson)
        assertEquals(listOf("Alpha", "Mine"), items(car.getInternetRadioStations()).map { it.mediaMetadata.title })
        assertEquals(2, mock.requestCount)
    }

    // --- an answer that arrives after the library changed ---

    /** Asks for the stations and keeps the answer back until [change] has run. */
    private fun stationsAnsweredAfter(change: () -> Unit): List<MediaItem> {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                arrived.countDown()
                release.await(10, TimeUnit.SECONDS)
                return MockResponse.Builder().addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$stationsJson}}""").build()
            }
        }
        val future = car.getInternetRadioStations()
        assertTrue("the request reached the server", arrived.await(10, TimeUnit.SECONDS))
        change()
        release.countDown()
        return items(future)
    }

    @Test
    fun aHeldRadioAnswerReleasedAfterASwitchOfServerRecordsNothingForTheNewOne() {
        stationsAnsweredAfter { server = "srv-b" }

        assertTrue(store.get("srv-b").supportedOperations.isEmpty())
        assertEquals("the server that was asked is the one remembered",
            setOf("getInternetRadioStations"), store.get(active).supportedOperations.keys)
    }

    @Test
    fun aHeldRadioAnswerReleasedAfterTheServerEntryWasEditedRecordsNothing() {
        // An edit of the address or the user keeps the entry's id and purges its library.
        val changes = LibraryGraph.serverChangeCounter
        stationsAnsweredAfter {
            runBlocking {
                changes.beginPurge(active)
                changes.endPurge(active)
            }
        }

        assertTrue(records().isEmpty())
    }

    // --- cover ids ---

    @Test
    fun noCoverIdGivesNoArtworkUri() {
        assertNull(AutomotiveRepository.coverArtUriOrNull(null))
        assertNull(AutomotiveRepository.coverArtUriOrNull(""))
        assertEquals("al-1", AutomotiveRepository.coverArtUriOrNull("al-1")!!.lastPathSegment)
    }

    @Test
    fun folderAndIndexRowsWithoutACoverHaveNoArtworkAndIndexRootSongsKeepTheirBareId() {
        enqueueOk(
            ""","indexes":{"index":[{"name":"A","artist":[{"id":"ar-1","name":"Artist"}]}],""" +
                """"child":[{"id":"song-1","title":"Root song","isDir":false},{"id":"song-2","title":"With cover","isDir":false,"coverArt":"cv-2"}]}"""
        )
        val indexes = items(car.getIndexes("[folder]", "mf-1"))

        assertEquals(listOf("[folder]ar-1", "song-1", "song-2"), indexes.map { it.mediaId })
        assertNull(indexes.single { it.mediaId == "song-1" }.mediaMetadata.artworkUri)
        assertEquals("cv-2", indexes.single { it.mediaId == "song-2" }.mediaMetadata.artworkUri!!.lastPathSegment)

        enqueueOk(
            ""","directory":{"id":"d-1","name":"Dir","child":[{"id":"sub-1","title":"Sub","isDir":true},""" +
                """{"id":"song-3","title":"Song","isDir":false},{"id":"song-4","title":"Covered","isDir":false,"coverArt":"cv-4"}]}"""
        )
        val directory = items(car.getDirectories("[folder]", "d-1"))

        assertEquals(listOf("[folder]sub-1", "song-3", "song-4"), directory.map { it.mediaId })
        assertNull(directory[0].mediaMetadata.artworkUri)
        assertNull(directory[1].mediaMetadata.artworkUri)
        assertEquals("cv-4", directory[2].mediaMetadata.artworkUri!!.lastPathSegment)
        for (item in indexes + directory) {
            assertFalse(item.mediaId, item.mediaMetadata.artworkUri.toString().endsWith("/null"))
        }
    }
}
