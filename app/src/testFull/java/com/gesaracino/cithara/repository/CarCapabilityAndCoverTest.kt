package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.session.LibraryResult
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.profile.Capabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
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
import java.util.concurrent.TimeUnit

/**
 * EXT-005 (APP-CAP-001, SUB-MEDIA-003; F-09, F-16, F-24). The car's Podcasts and Radio nodes follow
 * the rule of the phone: after a server answered "not supported" to getNewestPodcasts or
 * getInternetRadioStations the node is not asked again and is empty (radio: the stations stored on the
 * device stay), never an error screen; a server that supports them is asked every time. A row with no
 * cover id has no artwork URI (no `getCoverArt` request for "null"). Index root songs keep their bare
 * id (LIB-002). Runs the real Subsonic client against a local mock server over a real [Capabilities]
 * with an in-memory profile store, so the assertions are on the request count of the server.
 *
 * The answers are inline JSON shaped like the evidence notes (not in the repository): LMS has no
 * internet radio and no podcasts (HTTP 200, error 0 "Not implemented"); Gonic answers error 70 "view
 * not found"; Nextcloud Music error 0 "Requested action X is not supported"; Navidrome has no podcasts
 * (HTTP 501).
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class CarCapabilityAndCoverTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private var now = 1_700_000_000_000L
    private val active = "srv-a"
    private lateinit var store: ServerProfileStore
    private lateinit var capabilities: Capabilities
    private lateinit var car: AutomotiveRepository
    private lateinit var database: AppDatabase
    private var databaseBefore: AppDatabase? = null

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        store = ServerProfileStore(FakeSharedPreferences())
        capabilities = Capabilities(store, { active }, { now })

        // The car reads the stations and the session items of the device: a real database, in memory.
        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        databaseBefore = appDatabase()
        appDatabase(database)
        car = AutomotiveRepository(capabilities, OperationCapabilities(store, { active }, { now }, RadioCapabilities.OPERATIONS))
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

    private fun enqueueHttp501() {
        mock.enqueue(MockResponse.Builder().code(501).addHeader("Content-Type", "text/plain").body("Not Implemented").build())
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

    /** Checks that the server saw [expected] requests in all, after giving a request that should not be sent time to arrive. */
    private fun assertRequests(expected: Int) {
        repeat(5) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals(expected, mock.requestCount)
    }

    private fun recorded(operation: String) = !capabilities.shouldCall(operation)

    private fun episodesJson(withCover: Boolean) =
        ""","newestPodcasts":{"episode":[{"id":"e1","streamId":"s1","title":"One","isDir":false${if (withCover) ""","coverArt":"pe-1"""" else ""}},""" +
            """{"id":"e2","streamId":"s2","title":"Two","isDir":false}]}"""

    private val stationsJson =
        ""","internetRadioStations":{"internetRadioStation":[{"id":"r1","name":"Alpha","streamUrl":"http://stream.example/a"}]}"""

    private fun localStation(id: String, name: String) {
        database.internetRadioStationDao().insert(
            InternetRadioStationCache(
                id = id, name = name, streamUrl = "http://stream.example/$id",
                source = InternetRadioStationCache.SOURCE_LOCAL,
            )
        )
    }

    // --- the Podcasts node ---

    @Test
    fun anUnsupportedPodcastNodeIsAskedOnceAndThenEmptyWithoutARequest() {
        val shapes = listOf<Pair<String, () -> Unit>>(
            "LMS" to { enqueueFailed(0, "Not implemented") },
            "Gonic" to { enqueueFailed(70, "view not found") },
            "Nextcloud Music" to { enqueueFailed(0, "Requested action getNewestPodcasts is not supported") },
            "Navidrome" to { enqueueHttp501() },
        )
        for ((server, enqueue) in shapes) {
            capabilities.forget("getNewestPodcasts")
            val before = mock.requestCount
            enqueue()

            // The call that learns it gives an empty node, as the next ones do: never an error screen.
            assertEquals(server, emptyList<MediaItem>(), items(car.getNewestPodcastEpisodes(20)))
            assertTrue(server, recorded("getNewestPodcasts"))
            assertEquals(server, before + 1, mock.requestCount)

            repeat(3) { assertEquals(server, emptyList<MediaItem>(), items(car.getNewestPodcastEpisodes(20))) }
            assertRequests(before + 1)
        }
    }

    @Test
    fun theCarSkipsWhatThePhoneRecordedAsUnsupportedAndTheRecordExpires() {
        // The phone's PodcastRepository records under the same name: one record per server.
        capabilities.record("getNewestPodcasts", ApiOutcome.NotSupported)

        assertEquals(emptyList<MediaItem>(), items(car.getNewestPodcastEpisodes(20)))
        assertRequests(0)

        // After 7 days the server is asked again.
        now += TimeUnit.DAYS.toMillis(7) + 1
        enqueueOk(episodesJson(withCover = true))
        assertEquals(2, items(car.getNewestPodcastEpisodes(20)).size)
        assertEquals(1, mock.requestCount)
    }

    @Test
    fun aSupportedPodcastNodeIsAskedEveryTimeAndRecordsNothing() {
        repeat(3) { i ->
            enqueueOk(episodesJson(withCover = true))
            val list = items(car.getNewestPodcastEpisodes(20))
            assertEquals(listOf("e1", "e2"), list.map { it.mediaId })
            assertEquals(i + 1, mock.requestCount)
        }
        assertTrue(store.get(active).unsupportedOperations.isEmpty())
    }

    @Test
    fun aServerErrorThatIsNotNotSupportedStaysAnErrorAndIsNotRecorded() {
        enqueueFailed(0, "A passing failure")
        val result = result(car.getNewestPodcastEpisodes(20))

        assertTrue("still an error: only 'not supported' changes the node", result.resultCode != LibraryResult.RESULT_SUCCESS)
        assertFalse(recorded("getNewestPodcasts"))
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
            "Navidrome" to { enqueueHttp501() },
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
        assertRequests(0)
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
    fun anEmptyStationListIsAnEmptyNodeNotAnErrorAndRecordsNothing() {
        // Navidrome and Gonic leave the list key out when there is no station (F-24).
        for (body in listOf("", ""","internetRadioStations":{}""", ""","internetRadioStations":{"internetRadioStation":[]}""")) {
            enqueueOk(body)
            assertEquals(body, emptyList<MediaItem>(), items(car.getInternetRadioStations()))
        }
        assertEquals(3, mock.requestCount)
        assertTrue(store.get(active).unsupportedOperations.isEmpty())
    }

    @Test
    fun anEmptyServerListStillShowsTheDeviceStationsAndTheNextCallAsksAgain() {
        localStation("local_1", "Mine")
        enqueueOk("")
        assertEquals(listOf("Mine"), items(car.getInternetRadioStations()).map { it.mediaMetadata.title })
        enqueueOk(stationsJson)
        assertEquals(listOf("Alpha", "Mine"), items(car.getInternetRadioStations()).map { it.mediaMetadata.title })
        assertEquals(2, mock.requestCount)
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
