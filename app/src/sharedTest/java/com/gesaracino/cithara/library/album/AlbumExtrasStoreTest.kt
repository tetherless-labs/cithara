package com.gesaracino.cithara.library.album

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
import com.gesaracino.cithara.database.library.entity.LibraryAlbumExtrasEntity
import com.gesaracino.cithara.library.server.LibraryCacheCleaner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumInfo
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

/**
 * [AlbumExtrasStore] and its DAO on a real in-memory [AppDatabase] (AOS-3): the saved notes of the
 * album page, an answer with nothing, a value that cannot be read, a server apart from another, the
 * purge, the album that is gone (error 70), the kill switch and the rule that an answer for a
 * server that is no longer the active one is not saved. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AlbumExtrasStoreTest {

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

    private fun store(enabled: Boolean = true) = AlbumExtrasStore(
        dao = db.libraryAlbumExtrasDao(),
        activeServerId = { activeServer },
        enabled = enabled,
        scope = scope,
        dispatchers = TestDispatchers,
        clock = { clock },
    )

    private fun info(notes: String? = "A debut album.") = AlbumInfo().apply {
        this.notes = notes
        lastFmUrl = "https://last.fm.test/music/band/album"
        musicBrainzId = "mbid-1"
    }

    /** Polls until [condition] holds, and fails the test (a timeout) when it does not within the device wait. */
    private suspend fun waitUntil(condition: suspend () -> Boolean) = withTimeout(DEVICE_WAIT_MILLIS) {
        while (!condition()) delay(10)
    }

    // ---- save and read back

    @Test
    fun theNotesComeBackWithTheLastFmLinkAndTheTimeTheyWereSaved() = runBlocking {
        val store = store()

        store.saveInfo("srv-a", "al1", info())
        val saved = store.readInfo("srv-a", "al1")!!

        assertEquals("A debut album.", saved.notes)
        assertEquals("https://last.fm.test/music/band/album", saved.lastFmUrl)
        assertEquals("mbid-1", saved.musicBrainzId)
        assertEquals("the time it was saved", 5_000L, db.libraryAlbumExtrasDao().get("srv-a", "al1")!!.infoSavedAt)
    }

    @Test
    fun nothingSavedReadsAsNull() = runBlocking {
        assertNull(store().readInfo("srv-a", "al1"))
        assertNull(db.libraryAlbumExtrasDao().get("srv-a", "al1"))
    }

    @Test
    fun theImageUrlsAreNeverSaved() = runBlocking {
        // A server may build these with the session's credentials in them; nothing shows them.
        val withImages = info().apply {
            smallImageUrl = "https://music.test.invalid/rest/getCoverArt?u=test-user&t=tok&s=salt&size=64"
            mediumImageUrl = "https://music.test.invalid/rest/getCoverArt?u=test-user&t=tok&s=salt&size=174"
            largeImageUrl = "https://music.test.invalid/rest/getCoverArt?u=test-user&t=tok&s=salt"
        }
        val store = store()

        store.saveInfo("srv-a", "al1", withImages)

        val json = db.libraryAlbumExtrasDao().get("srv-a", "al1")!!.infoJson!!
        assertFalse(json, json.contains("music.test.invalid"))
        assertFalse(json, json.contains("tok"))
        assertFalse(json, json.contains("ImageUrl"))
        val saved = store.readInfo("srv-a", "al1")!!
        assertNull(saved.smallImageUrl)
        assertNull(saved.mediumImageUrl)
        assertNull(saved.largeImageUrl)
        assertEquals("A debut album.", saved.notes)
    }

    @Test
    fun aNewAnswerReplacesTheSavedOne() = runBlocking {
        val store = store()
        store.saveInfo("srv-a", "al1", info("Old"))

        clock = 9_000L
        store.saveInfo("srv-a", "al1", info("New"))

        assertEquals("New", store.readInfo("srv-a", "al1")!!.notes)
        assertEquals(9_000L, db.libraryAlbumExtrasDao().get("srv-a", "al1")!!.infoSavedAt)
        assertEquals(1, db.countRows("library_album_extras"))
    }

    @Test
    fun anAnswerWithNothingIsSavedAsNothingNotAsNeverAnswered() = runBlocking {
        val store = store()

        // What the repository posts when the server has no notes or does not have the operation.
        store.saveInfo("srv-a", "al1", AlbumInfo())

        val saved = store.readInfo("srv-a", "al1")
        assertNotNull("answered with nothing, not never answered", saved)
        assertNull(saved!!.notes)
        assertNull(saved.lastFmUrl)
    }

    // ---- a value that cannot be read

    @Test
    fun anUnreadableInfoReadsAsNothingSavedAndNeverThrows() = runBlocking {
        val dao = db.libraryAlbumExtrasDao()
        val store = store()

        for (broken in listOf("{not json", "[1,2,3]", "null", "", "\"text\"")) {
            dao.save(LibraryAlbumExtrasEntity("srv-a", "al1", broken, 1L))
            assertNull("info `$broken`", store.readInfo("srv-a", "al1"))
        }
    }

    @Test
    fun aRowWithNoInfoReadsAsNothingSaved() = runBlocking {
        db.libraryAlbumExtrasDao().save(LibraryAlbumExtrasEntity("srv-a", "al1"))

        assertNull(store().readInfo("srv-a", "al1"))
    }

    // ---- isolation, purge, delete

    @Test
    fun aServerKeepsItsOwnNotesForTheSameAlbumId() = runBlocking {
        val store = store()

        store.saveInfo("srv-a", "al1", info("From A"))
        store.saveInfo("srv-b", "al1", info("From B"))
        store.saveInfo("srv-a", "al2", info("Other album of A"))

        assertEquals("From A", store.readInfo("srv-a", "al1")!!.notes)
        assertEquals("From B", store.readInfo("srv-b", "al1")!!.notes)
        assertEquals("Other album of A", store.readInfo("srv-a", "al2")!!.notes)
        assertNull(store.readInfo("srv-c", "al1"))
    }

    @Test
    fun theServersPurgeDeletesItsNotesAndNoOthers() = runBlocking {
        val store = store()
        store.saveInfo("srv-a", "al1", info())
        store.saveInfo("srv-a", "al2", info())
        store.saveInfo("srv-b", "al1", info())
        val maintenance = db.libraryMaintenanceDao()
        assertEquals("the saved notes count as a cached library for the orphan sweep", listOf("srv-a", "srv-b"), maintenance.cachedServerIds().sorted())

        maintenance.purgeServer("srv-a")

        assertEquals(0, db.countRows("library_album_extras", "srv-a"))
        assertEquals(1, db.countRows("library_album_extras", "srv-b"))
        assertNotNull(store.readInfo("srv-b", "al1"))
        assertEquals(listOf("srv-b"), maintenance.cachedServerIds())
    }

    @Test
    fun theProductionPurgeOfAServerDeletesItsNotes() = runBlocking {
        db.insertTestServer("srv-a")
        val store = store()
        store.saveInfo("srv-a", "al1", info())
        val cleaner = LibraryCacheCleaner(
            coordinator = SyncCoordinator(scope),
            maintenanceDao = db.libraryMaintenanceDao(),
            serverDao = db.serverDao(),
            scope = scope,
        )

        cleaner.purge("srv-a")

        assertEquals(0, db.countRows("library_album_extras"))
    }

    @Test
    fun anAlbumTheServerSaysIsGoneTakesItsNotesAndNoOtherAlbums() = runBlocking {
        val albums = db.libraryAlbumDao()
        for (server in listOf("srv-a", "srv-b")) {
            albums.upsertAlbums(listOf(AlbumID3(id = "al1", name = "One").toEntity(server, 1L), AlbumID3(id = "al2", name = "Two").toEntity(server, 1L)))
        }
        val store = store()
        store.saveInfo("srv-a", "al1", info())
        store.saveInfo("srv-a", "al2", info())
        store.saveInfo("srv-b", "al1", info())

        // The repository's reaction to Subsonic error 70.
        albums.deleteAlbumCascade("srv-a", "al1")

        assertNull(store.readInfo("srv-a", "al1"))
        assertNotNull(store.readInfo("srv-a", "al2"))
        assertNotNull("the other server's album with the same id", store.readInfo("srv-b", "al1"))
        assertNull("the album itself is gone too", albums.getAlbum("srv-a", "al1"))
    }

    @Test
    fun anAlbumGoneWithNothingSavedIsFine() = runBlocking {
        db.libraryAlbumDao().deleteAlbumCascade("srv-a", "never-saved")

        assertEquals(0, db.countRows("library_album_extras"))
    }

    // ---- the kill switch

    @Test
    fun withTheKillSwitchOffNothingIsReadOrSaved() = runBlocking {
        store().saveInfo("srv-a", "al1", info())
        val off = store(enabled = false)

        assertNull(off.serverIdForRequest())
        assertNull(off.readInfo("srv-a", "al1"))

        off.saveInfo("srv-a", "al2", info())
        off.saveInfoAsync("srv-a", "al3", info())
        delay(100)
        assertEquals("only the first album's row", 1, db.countRows("library_album_extras"))
    }

    @Test
    fun withTheKillSwitchOffAnAsyncReadDeliversNothing() = runBlocking {
        store().saveInfo("srv-a", "al1", info())
        val delivered = CompletableDeferred<AlbumInfo?>()

        store(enabled = false).readInfoAsync("srv-a", "al1") { delivered.complete(it) }

        assertNull(withTimeout(DEVICE_WAIT_MILLIS) { delivered.await() })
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

        store.saveInfoAsync("srv-a", "al1", info())
        delay(200)

        assertEquals(0, db.countRows("library_album_extras"))

        activeServer = "srv-a"
        store.saveInfoAsync("srv-a", "al1", info())
        waitUntil { db.libraryAlbumExtrasDao().get("srv-a", "al1")?.infoJson != null }
        assertEquals("A debut album.", store.readInfo("srv-a", "al1")!!.notes)
    }

    @Test
    fun theSavesOfOneAlbumLandInTheOrderTheyWereMade() = runBlocking {
        val store = store()

        repeat(40) { store.saveInfoAsync("srv-a", "al1", info("Answer $it")) }

        waitUntil { store.readInfo("srv-a", "al1")?.notes == "Answer 39" }
        delay(100)
        assertEquals("Answer 39", store.readInfo("srv-a", "al1")!!.notes)
    }

    @Test
    fun aSavedCopyIsDeliveredToTheCallbackAndNullWhenTheServerChangedMeanwhile() = runBlocking {
        val store = store()
        store.saveInfo("srv-a", "al1", info())

        val info = CompletableDeferred<AlbumInfo?>()
        store.readInfoAsync("srv-a", "al1") { info.complete(it) }
        assertEquals("A debut album.", withTimeout(DEVICE_WAIT_MILLIS) { info.await() }!!.notes)

        activeServer = "srv-b"
        val dropped = CompletableDeferred<AlbumInfo?>()
        store.readInfoAsync("srv-a", "al1") { dropped.complete(it) }
        assertNull(withTimeout(DEVICE_WAIT_MILLIS) { dropped.await() })
    }

    @Test
    fun aSavedCopyOfNothingIsDeliveredAsNull() = runBlocking {
        val delivered = CompletableDeferred<AlbumInfo?>()

        store().readInfoAsync("srv-a", "al1") { delivered.complete(it) }

        assertNull(withTimeout(DEVICE_WAIT_MILLIS) { delivered.await() })
    }
}
