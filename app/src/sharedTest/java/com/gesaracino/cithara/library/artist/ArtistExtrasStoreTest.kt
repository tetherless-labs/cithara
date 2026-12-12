package com.gesaracino.cithara.library.artist

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.DEVICE_WAIT_MILLIS
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.database.countRows
import com.gesaracino.cithara.library.album.insertTestServer
import com.gesaracino.cithara.library.server.LibraryCacheCleaner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.subsonic.models.ArtistInfo2
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ReplayGainInfo
import com.gesaracino.cithara.subsonic.models.SimilarArtistID3
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Date

/**
 * [ArtistExtrasStore] and its DAO on a real in-memory [AppDatabase] (AOS-2): the saved top songs and
 * info of the artist page, a part without the other, an answer with nothing, a value that cannot be
 * read, a server apart from another, the purge, the artist that is gone, the kill switch and the
 * rule that an answer for a server that is no longer the active one is not saved. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class ArtistExtrasStoreTest {

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope

    @Volatile
    private var activeServer: String? = "srv-a"
    private var clock = 5_000L

    /** Main is where the test thread runs it, so a callback can be awaited; the database work goes to a pool thread. */
    private object TestDispatchers : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Default
        override val io: CoroutineDispatcher = Dispatchers.Default
    }

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        scope.cancelAndJoinBlocking()
        db.close()
    }

    private fun store(enabled: Boolean = true) = ArtistExtrasStore(
        dao = db.libraryArtistExtrasDao(),
        activeServerId = { activeServer },
        enabled = enabled,
        scope = scope,
        dispatchers = TestDispatchers,
        clock = { clock },
    )

    private fun info(bio: String? = "A band from Oslo.") = ArtistInfo2().apply {
        biography = bio
        lastFmUrl = "https://last.fm.test/music/band"
        musicBrainzId = "mbid-1"
        similarArtists = listOf(
            SimilarArtistID3().apply { id = "sim-1"; name = "Alike One"; coverArtId = "cover-sim-1"; albumCount = 3 },
            SimilarArtistID3().apply { id = "sim-2"; name = "Alike Two"; coverArtId = null; albumCount = 0; starred = Date(1_700_000_000_000L) },
        )
    }

    private fun song(id: String) = Child(id).apply {
        title = "Song $id"
        artist = "Band"
        album = "Album"
        track = 3
        duration = 201
        created = Date(1_700_000_000_123L)
        starred = Date(1_700_000_001_000L)
        coverArtId = "cover-$id"
        replayGain = ReplayGainInfo(trackGain = -6.5f)
    }

    /** Polls until [condition] holds, and fails the test (a timeout) when it does not within the device wait. */
    private suspend fun waitUntil(condition: suspend () -> Boolean) = withTimeout(DEVICE_WAIT_MILLIS) {
        while (!condition()) delay(10)
    }

    // ---- save and read back

    @Test
    fun theInfoComesBackWithTheBiographyTheLastFmLinkAndTheSimilarArtists() = runBlocking {
        val store = store()

        store.saveInfo("srv-a", "ar1", info())
        val saved = store.readInfo("srv-a", "ar1")!!

        assertEquals("A band from Oslo.", saved.biography)
        assertEquals("https://last.fm.test/music/band", saved.lastFmUrl)
        assertEquals("mbid-1", saved.musicBrainzId)
        assertEquals(listOf("sim-1", "sim-2"), saved.similarArtists!!.map { it.id })
        assertEquals(listOf("Alike One", "Alike Two"), saved.similarArtists!!.map { it.name })
        assertEquals(listOf<String?>("cover-sim-1", null), saved.similarArtists!!.map { it.coverArtId })
        assertEquals(listOf(3, 0), saved.similarArtists!!.map { it.albumCount })
        assertEquals(listOf<Date?>(null, Date(1_700_000_000_000L)), saved.similarArtists!!.map { it.starred })
        assertEquals("the time it was saved", 5_000L, db.libraryArtistExtrasDao().get("srv-a", "ar1")!!.infoSavedAt)
    }

    @Test
    fun theImageUrlsOfTheInfoAreNeverSaved() = runBlocking {
        // A server may build these with the session's credentials in them; nothing shows them.
        val withImages = info().apply {
            smallImageUrl = "https://music.test.invalid/rest/getCoverArt?u=test-user&t=tok&s=salt&size=64"
            mediumImageUrl = "https://music.test.invalid/rest/getCoverArt?u=test-user&t=tok&s=salt&size=174"
            largeImageUrl = "https://music.test.invalid/rest/getCoverArt?u=test-user&t=tok&s=salt"
        }
        val store = store()

        store.saveInfo("srv-a", "ar1", withImages)

        val json = db.libraryArtistExtrasDao().get("srv-a", "ar1")!!.infoJson!!
        assertFalse(json, json.contains("music.test.invalid"))
        assertFalse(json, json.contains("tok"))
        assertFalse(json, json.contains("ImageUrl"))
        val saved = store.readInfo("srv-a", "ar1")!!
        assertNull(saved.smallImageUrl)
        assertNull(saved.mediumImageUrl)
        assertNull(saved.largeImageUrl)
        assertEquals("A band from Oslo.", saved.biography)
    }

    @Test
    fun theTopSongsComeBackInTheServersOrderWithTheirFields() = runBlocking {
        val store = store()

        store.saveTopSongs("srv-a", "ar1", listOf(song("s3"), song("s1"), song("s2")))
        val saved = store.readTopSongs("srv-a", "ar1")!!

        assertEquals(listOf("s3", "s1", "s2"), saved.map { it.id })
        assertEquals(song("s3"), saved[0])
        assertEquals(Date(1_700_000_000_123L), saved[0].created)
        assertEquals(-6.5f, saved[0].replayGain!!.trackGain)
        assertEquals(5_000L, db.libraryArtistExtrasDao().get("srv-a", "ar1")!!.topSongsSavedAt)
    }

    @Test
    fun aNewAnswerReplacesItsPart() = runBlocking {
        val store = store()
        store.saveInfo("srv-a", "ar1", info("Old"))
        store.saveTopSongs("srv-a", "ar1", listOf(song("s1")))

        clock = 9_000L
        store.saveInfo("srv-a", "ar1", info("New"))
        store.saveTopSongs("srv-a", "ar1", listOf(song("s2"), song("s3")))

        assertEquals("New", store.readInfo("srv-a", "ar1")!!.biography)
        assertEquals(listOf("s2", "s3"), store.readTopSongs("srv-a", "ar1")!!.map { it.id })
        assertEquals(1, db.countRows("library_artist_extras"))
    }

    // ---- one part without the other, and an answer with nothing

    @Test
    fun onePartCanBeSavedWithoutTheOther() = runBlocking {
        val store = store()

        assertNull(store.readInfo("srv-a", "ar1"))
        assertNull(store.readTopSongs("srv-a", "ar1"))

        store.saveInfo("srv-a", "ar1", info())
        assertNotNull(store.readInfo("srv-a", "ar1"))
        assertNull("the top songs were never answered", store.readTopSongs("srv-a", "ar1"))

        store.saveTopSongs("srv-a", "ar2", listOf(song("s1")))
        assertNotNull(store.readTopSongs("srv-a", "ar2"))
        assertNull("the info was never answered", store.readInfo("srv-a", "ar2"))

        // Saving the second part leaves the first.
        store.saveTopSongs("srv-a", "ar1", listOf(song("s1")))
        assertEquals("A band from Oslo.", store.readInfo("srv-a", "ar1")!!.biography)
    }

    @Test
    fun anAnswerWithNothingIsSavedAsNothingNotAsNeverAnswered() = runBlocking {
        val store = store()

        // What the repository posts when the server has no biography, no similar artists or does not have the operation.
        store.saveInfo("srv-a", "ar1", ArtistInfo2())
        store.saveTopSongs("srv-a", "ar1", emptyList())

        val savedInfo = store.readInfo("srv-a", "ar1")
        assertNotNull("answered with nothing, not never answered", savedInfo)
        assertNull(savedInfo!!.biography)
        assertEquals(emptyList<SimilarArtistID3>(), savedInfo.similarArtists)
        assertEquals(emptyList<Child>(), store.readTopSongs("srv-a", "ar1"))
    }

    // ---- a value that cannot be read

    @Test
    fun anUnreadableInfoReadsAsNothingSavedAndNeverThrows() = runBlocking {
        val dao = db.libraryArtistExtrasDao()
        val store = store()

        for (broken in listOf("{not json", "[1,2,3]", "null", "", "\"text\"")) {
            dao.saveInfo("srv-a", "ar1", broken, 1L)
            assertNull("info `$broken`", store.readInfo("srv-a", "ar1"))
        }
    }

    @Test
    fun anUnreadableTopSongsListReadsAsNothingSavedAndNeverThrows() = runBlocking {
        val dao = db.libraryArtistExtrasDao()
        val store = store()

        for (broken in listOf("[{not json", "{\"id\":\"s1\"}", "null", "", "\"text\"")) {
            dao.saveTopSongs("srv-a", "ar1", broken, 1L)
            assertNull("top songs `$broken`", store.readTopSongs("srv-a", "ar1"))
        }

        // A hole in a readable list is dropped, never handed to the page.
        dao.saveTopSongs("srv-a", "ar1", "[null,{\"id\":\"s1\"}]", 1L)
        assertEquals(listOf("s1"), store.readTopSongs("srv-a", "ar1")!!.map { it.id })
    }

    @Test
    fun anUnreadablePartDoesNotHideTheOtherOne() = runBlocking {
        val store = store()
        store.saveInfo("srv-a", "ar1", info())
        db.libraryArtistExtrasDao().saveTopSongs("srv-a", "ar1", "[{not json", 1L)

        assertNull(store.readTopSongs("srv-a", "ar1"))
        assertEquals("A band from Oslo.", store.readInfo("srv-a", "ar1")!!.biography)
    }

    // ---- isolation, purge, delete

    @Test
    fun aServerKeepsItsOwnExtrasForTheSameArtistId() = runBlocking {
        val store = store()

        store.saveInfo("srv-a", "ar1", info("From A"))
        store.saveTopSongs("srv-a", "ar1", listOf(song("a-song")))
        store.saveInfo("srv-b", "ar1", info("From B"))

        assertEquals("From A", store.readInfo("srv-a", "ar1")!!.biography)
        assertEquals("From B", store.readInfo("srv-b", "ar1")!!.biography)
        assertEquals(listOf("a-song"), store.readTopSongs("srv-a", "ar1")!!.map { it.id })
        assertNull("B has no top songs", store.readTopSongs("srv-b", "ar1"))
        assertNull(store.readInfo("srv-c", "ar1"))
    }

    @Test
    fun theServersPurgeDeletesItsExtrasAndNoOthers() = runBlocking {
        val store = store()
        store.saveInfo("srv-a", "ar1", info())
        store.saveTopSongs("srv-a", "ar2", listOf(song("s1")))
        store.saveInfo("srv-b", "ar1", info())
        val maintenance = db.libraryMaintenanceDao()
        assertEquals("the saved extras count as a cached library for the orphan sweep", listOf("srv-a", "srv-b"), maintenance.cachedServerIds().sorted())

        maintenance.purgeServer("srv-a")

        assertEquals(0, db.countRows("library_artist_extras", "srv-a"))
        assertEquals(1, db.countRows("library_artist_extras", "srv-b"))
        assertNotNull(store.readInfo("srv-b", "ar1"))
        assertEquals(listOf("srv-b"), maintenance.cachedServerIds())
    }

    @Test
    fun theProductionPurgeOfAServerDeletesItsExtras() = runBlocking {
        db.insertTestServer("srv-a")
        val store = store()
        store.saveInfo("srv-a", "ar1", info())
        store.saveTopSongs("srv-a", "ar1", listOf(song("s1")))
        val cleaner = LibraryCacheCleaner(
            coordinator = SyncCoordinator(scope),
            maintenanceDao = db.libraryMaintenanceDao(),
            serverDao = db.serverDao(),
            scope = scope,
        )

        cleaner.purge("srv-a")

        assertEquals(0, db.countRows("library_artist_extras"))
    }

    @Test
    fun anArtistTheServerSaysIsGoneTakesItsExtrasAndNoOtherArtists() = runBlocking {
        val store = store()
        store.saveInfo("srv-a", "ar1", info())
        store.saveTopSongs("srv-a", "ar1", listOf(song("s1")))
        store.saveInfo("srv-a", "ar2", info())
        store.saveInfo("srv-b", "ar1", info())

        db.libraryArtistDao().deleteArtistCascade("srv-a", "ar1", ArtistLibraryRepository.albumsListKey("ar1"))

        assertNull(store.readInfo("srv-a", "ar1"))
        assertNull(store.readTopSongs("srv-a", "ar1"))
        assertNotNull(store.readInfo("srv-a", "ar2"))
        assertNotNull("the other server's artist with the same id", store.readInfo("srv-b", "ar1"))
    }

    // ---- the kill switch

    @Test
    fun withTheKillSwitchOffNothingIsReadOrSaved() = runBlocking {
        store().saveInfo("srv-a", "ar1", info())
        store().saveTopSongs("srv-a", "ar1", listOf(song("s1")))
        val off = store(enabled = false)

        assertNull(off.serverIdForRequest())
        assertNull(off.readInfo("srv-a", "ar1"))
        assertNull(off.readTopSongs("srv-a", "ar1"))

        off.saveInfo("srv-a", "ar2", info())
        off.saveInfoAsync("srv-a", "ar3", info())
        off.saveTopSongsAsync("srv-a", "ar3", listOf(song("s1")))
        delay(100)
        assertEquals("only the first artist's row", 1, db.countRows("library_artist_extras"))
    }

    // ---- the server the answer is for

    @Test
    fun theServerOfARequestIsTheActiveOneOrNothing() {
        assertEquals("srv-a", store().serverIdForRequest())
        activeServer = null
        assertNull(store().serverIdForRequest())
    }

    @Test
    fun anAnswerForAServerThatIsNoLongerActiveIsNotSaved() = runBlocking {
        val store = store()
        activeServer = "srv-b" // the user switched server while the request was out

        store.saveInfoAsync("srv-a", "ar1", info())
        store.saveTopSongsAsync("srv-a", "ar1", listOf(song("s1")))
        delay(200)

        assertEquals(0, db.countRows("library_artist_extras"))

        activeServer = "srv-a"
        store.saveInfoAsync("srv-a", "ar1", info())
        waitUntil { db.libraryArtistExtrasDao().get("srv-a", "ar1")?.infoJson != null }
        assertEquals("A band from Oslo.", store.readInfo("srv-a", "ar1")!!.biography)
    }

    @Test
    fun theSavesOfOneArtistLandInTheOrderTheyWereMade() = runBlocking {
        val store = store()

        repeat(40) { store.saveInfoAsync("srv-a", "ar1", info("Answer $it")) }

        waitUntil { store.readInfo("srv-a", "ar1")?.biography == "Answer 39" }
        delay(100)
        assertEquals("Answer 39", store.readInfo("srv-a", "ar1")!!.biography)
    }

    @Test
    fun aSavedCopyIsDeliveredToTheCallbackAndNullWhenTheServerChangedMeanwhile() = runBlocking {
        val store = store()
        store.saveInfo("srv-a", "ar1", info())
        store.saveTopSongs("srv-a", "ar1", listOf(song("s1")))

        val info = CompletableDeferred<ArtistInfo2?>()
        val songs = CompletableDeferred<List<Child>?>()
        store.readInfoAsync("srv-a", "ar1") { info.complete(it) }
        store.readTopSongsAsync("srv-a", "ar1") { songs.complete(it) }
        assertEquals("A band from Oslo.", withTimeout(DEVICE_WAIT_MILLIS) { info.await() }!!.biography)
        assertEquals(listOf("s1"), withTimeout(DEVICE_WAIT_MILLIS) { songs.await() }!!.map { it.id })

        activeServer = "srv-b"
        val droppedInfo = CompletableDeferred<ArtistInfo2?>()
        val droppedSongs = CompletableDeferred<List<Child>?>()
        store.readInfoAsync("srv-a", "ar1") { droppedInfo.complete(it) }
        store.readTopSongsAsync("srv-a", "ar1") { droppedSongs.complete(it) }
        assertNull(withTimeout(DEVICE_WAIT_MILLIS) { droppedInfo.await() })
        assertNull(withTimeout(DEVICE_WAIT_MILLIS) { droppedSongs.await() })
    }
}
