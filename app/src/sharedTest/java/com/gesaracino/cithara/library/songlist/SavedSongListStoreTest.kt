package com.gesaracino.cithara.library.songlist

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
import com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity
import com.gesaracino.cithara.library.album.insertTestServer
import com.gesaracino.cithara.library.server.LibraryCacheCleaner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.subsonic.models.Child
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
 * [SavedSongListStore] and its DAO on a real in-memory [AppDatabase] (AOS-11): the last random pick
 * of Home's Discovery, saved per server and music folder: save and read back in order, an answer with
 * no songs, a value that cannot be read, a server and a folder apart from another, the purge and the
 * rule that an answer for a server that is no longer the active one is not saved. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class SavedSongListStoreTest {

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

    private val key = SavedSongListStore.discoveryKey("all")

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

    private fun store() = SavedSongListStore(
        dao = db.librarySavedSongListDao(),
        activeServerId = { activeServer },
        scope = scope,
        dispatchers = TestDispatchers,
        clock = { clock },
    )

    private fun songs(vararg ids: String) = ids.map { Child(id = it, title = "Song $it", artist = "Artist", track = 3, duration = 200) }

    private fun ids(list: SavedSongList?) = list?.songs?.map { it.id }

    /** Polls until [condition] holds, and fails the test (a timeout) when it does not within the device wait. */
    private suspend fun waitUntil(condition: suspend () -> Boolean) = withTimeout(DEVICE_WAIT_MILLIS) {
        while (!condition()) delay(10)
    }

    // ---- the key

    @Test
    fun theDiscoveryKeyHoldsTheFolderScope() {
        assertEquals("discovery|all", SavedSongListStore.discoveryKey("all"))
        assertEquals("discovery|F1", SavedSongListStore.discoveryKey("F1"))
    }

    // ---- save and read back

    @Test
    fun theSongsComeBackInOrderWithTheTimeTheyWereSaved() = runBlocking {
        val store = store()

        store.save("srv-a", key, songs("c", "a", "b"))
        val saved = store.read("srv-a", key)

        assertEquals(listOf("c", "a", "b"), ids(saved))
        assertEquals("Song c", saved!!.songs.first().title)
        assertEquals(3, saved.songs.first().track)
        assertEquals("the time it was saved", 5_000L, saved.savedAt)
        assertEquals(5_000L, db.librarySavedSongListDao().get("srv-a", key)!!.savedAt)
    }

    @Test
    fun nothingSavedReadsAsNull() = runBlocking {
        assertNull(store().read("srv-a", key))
        assertNull(db.librarySavedSongListDao().get("srv-a", key))
    }

    @Test
    fun aNewPickReplacesTheSavedOne() = runBlocking {
        val store = store()
        store.save("srv-a", key, songs("old1", "old2", "old3"))

        clock = 9_000L
        store.save("srv-a", key, songs("new1"))

        assertEquals(listOf("new1"), ids(store.read("srv-a", key)))
        assertEquals(9_000L, store.read("srv-a", key)!!.savedAt)
        assertEquals(1, db.countRows("library_saved_song_list"))
    }

    @Test
    fun anAnswerWithNoSongsIsSavedAsNothingNotAsNeverAnswered() = runBlocking {
        val store = store()

        store.save("srv-a", key, emptyList())

        val saved = store.read("srv-a", key)
        assertNotNull("answered with nothing, not never answered", saved)
        assertEquals(emptyList<Child>(), saved!!.songs)
        assertEquals("[]", db.librarySavedSongListDao().get("srv-a", key)!!.songsJson)
    }

    @Test
    fun noUrlIsSaved() = runBlocking {
        // A song has no URL field, and what a server may build with the session's credentials in it is never part of the model.
        store().save("srv-a", key, songs("a", "b"))

        val json = db.librarySavedSongListDao().get("srv-a", key)!!.songsJson
        assertFalse(json, json.contains("http", ignoreCase = true))
        assertFalse(json, json.contains("token", ignoreCase = true))
        assertFalse(json, json.contains("password", ignoreCase = true))
    }

    // ---- a value that cannot be read

    @Test
    fun anUnreadableValueReadsAsNothingSavedAndNeverThrows() = runBlocking {
        val dao = db.librarySavedSongListDao()
        val store = store()

        for (broken in listOf("{not json", "{}", "null", "", "\"text\"", "[1,2,3]")) {
            dao.save(LibrarySavedSongListEntity("srv-a", key, broken, 1L))
            assertNull("value `$broken`", store.read("srv-a", key))
        }
    }

    @Test
    fun aHoleInTheListIsSkipped() = runBlocking {
        db.librarySavedSongListDao().save(LibrarySavedSongListEntity("srv-a", key, "[{\"id\":\"s1\"},null,{\"id\":\"s2\"}]", 1L))

        assertEquals(listOf("s1", "s2"), ids(store().read("srv-a", key)))
    }

    // ---- isolation and purge

    @Test
    fun aServerAndAFolderKeepTheirOwnPick() = runBlocking {
        val store = store()
        val other = SavedSongListStore.discoveryKey("F1")

        store.save("srv-a", key, songs("a-all"))
        store.save("srv-b", key, songs("b-all"))
        store.save("srv-a", other, songs("a-f1"))

        assertEquals(listOf("a-all"), ids(store.read("srv-a", key)))
        assertEquals(listOf("b-all"), ids(store.read("srv-b", key)))
        assertEquals(listOf("a-f1"), ids(store.read("srv-a", other)))
        assertNull(store.read("srv-c", key))
        assertNull(store.read("srv-a", SavedSongListStore.discoveryKey("F2")))
    }

    @Test
    fun theServersPurgeDeletesItsPicksAndNoOthers() = runBlocking {
        val store = store()
        store.save("srv-a", key, songs("a1"))
        store.save("srv-a", SavedSongListStore.discoveryKey("F1"), songs("a2"))
        store.save("srv-b", key, songs("b1"))
        val maintenance = db.libraryMaintenanceDao()
        assertEquals("a saved pick counts as a cached library for the orphan sweep", listOf("srv-a", "srv-b"), maintenance.cachedServerIds().sorted())

        maintenance.purgeServer("srv-a")

        assertEquals(0, db.countRows("library_saved_song_list", "srv-a"))
        assertEquals(1, db.countRows("library_saved_song_list", "srv-b"))
        assertNotNull(store.read("srv-b", key))
        assertEquals(listOf("srv-b"), maintenance.cachedServerIds())
    }

    @Test
    fun theProductionPurgeOfAServerDeletesItsPicks() = runBlocking {
        db.insertTestServer("srv-a")
        store().save("srv-a", key, songs("a1"))
        val cleaner = LibraryCacheCleaner(
            coordinator = SyncCoordinator(scope),
            maintenanceDao = db.libraryMaintenanceDao(),
            serverDao = db.serverDao(),
            scope = scope,
        )

        cleaner.purge("srv-a")

        assertEquals(0, db.countRows("library_saved_song_list"))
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

        store.saveAsync("srv-a", key, songs("a1"))
        delay(200)

        assertEquals(0, db.countRows("library_saved_song_list"))

        activeServer = "srv-a"
        store.saveAsync("srv-a", key, songs("a1"))
        waitUntil { db.librarySavedSongListDao().get("srv-a", key) != null }
        assertEquals(listOf("a1"), ids(store.read("srv-a", key)))
    }

    @Test
    fun theSavesOfOneKeyLandInTheOrderTheyWereMade() = runBlocking {
        val store = store()

        repeat(40) { store.saveAsync("srv-a", key, songs("answer-$it")) }

        waitUntil { ids(store.read("srv-a", key)) == listOf("answer-39") }
        delay(100)
        assertEquals(listOf("answer-39"), ids(store.read("srv-a", key)))
    }

    @Test
    fun aSavedCopyIsDeliveredToTheCallbackAndNullWhenTheServerChangedMeanwhile() = runBlocking {
        val store = store()
        store.save("srv-a", key, songs("a1", "a2"))

        val saved = CompletableDeferred<SavedSongList?>()
        store.readAsync("srv-a", key) { saved.complete(it) }
        assertEquals(listOf("a1", "a2"), ids(withTimeout(DEVICE_WAIT_MILLIS) { saved.await() }))

        val another = CompletableDeferred<SavedSongList?>()
        activeServer = "srv-b"
        store.readAsync("srv-a", key) { another.complete(it) }
        assertNull("a copy of another server is never delivered", withTimeout(DEVICE_WAIT_MILLIS) { another.await() })
    }

    @Test
    fun aMissingCopyIsDeliveredAsNull() = runBlocking {
        val none = CompletableDeferred<SavedSongList?>()

        store().readAsync("srv-a", key) { none.complete(it) }

        assertNull(withTimeout(DEVICE_WAIT_MILLIS) { none.await() })
    }
}
