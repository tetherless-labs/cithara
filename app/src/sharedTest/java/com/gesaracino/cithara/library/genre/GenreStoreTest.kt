package com.gesaracino.cithara.library.genre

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
import com.gesaracino.cithara.database.library.entity.LibraryGenreEntity
import com.gesaracino.cithara.library.album.insertTestServer
import com.gesaracino.cithara.library.server.LibraryCacheCleaner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.subsonic.models.Genre
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [GenreStore] and `LibraryGenreDao` on a real in-memory [AppDatabase] (AOS-6): a valid answer replaces
 * the server's saved genres as a whole, in the server's order; a server apart from another; the genres
 * follow the active server; the purge; an answer for a server that is no longer the active one is not
 * saved. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class GenreStoreTest {

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope

    private val activeServer = MutableStateFlow<String?>("srv-a")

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

    private fun store() = GenreStore(
        dao = db.libraryGenreDao(),
        activeServer = activeServer,
        dispatchers = TestDispatchers,
    )

    private fun genre(name: String?, songs: Int = 0, albums: Int = 0) = Genre(genre = name, songCount = songs, albumCount = albums)

    private fun names(rows: List<LibraryGenreEntity>) = rows.map { it.value }

    private suspend fun waitUntil(condition: suspend () -> Boolean) = withTimeout(DEVICE_WAIT_MILLIS) {
        while (!condition()) delay(10)
    }

    // ---- replace all

    @Test
    fun theSavedGenresComeBackInTheServersOrderWithTheirCounts() = runBlocking {
        store().replaceAll("srv-a", listOf(genre("Rock", 120, 12), genre("Blues", 30, 3), genre("Jazz", 0, 0)))

        val rows = db.libraryGenreDao().getAll("srv-a")
        assertEquals(listOf("Rock", "Blues", "Jazz"), names(rows))
        assertEquals(listOf(120, 30, 0), rows.map { it.songCount })
        assertEquals(listOf(12, 3, 0), rows.map { it.albumCount })
        assertEquals(listOf(0, 1, 2), rows.map { it.position })
    }

    @Test
    fun aNewAnswerReplacesTheOldOneAsAWholeSoAGenreTheServerDroppedGoes() = runBlocking {
        val store = store()
        store.replaceAll("srv-a", listOf(genre("Rock", 1), genre("Blues", 1), genre("Jazz", 1)))

        store.replaceAll("srv-a", listOf(genre("Jazz", 5), genre("Folk", 2)))

        val rows = db.libraryGenreDao().getAll("srv-a")
        assertEquals(listOf("Jazz", "Folk"), names(rows))
        assertEquals(listOf(5, 2), rows.map { it.songCount })
        assertEquals(2, db.countRows("library_genre"))
    }

    @Test
    fun anAnswerWithNoGenresEmptiesTheServersGenres() = runBlocking {
        val store = store()
        store.replaceAll("srv-a", listOf(genre("Rock")))
        store.replaceAll("srv-b", listOf(genre("Folk")))

        store.replaceAll("srv-a", emptyList())

        assertEquals(0, db.countRows("library_genre", "srv-a"))
        assertEquals("the other server keeps its own", 1, db.countRows("library_genre", "srv-b"))
    }

    @Test
    fun aGenreWithNoNameIsSkippedAndANameThatComesTwiceIsSavedOnce() = runBlocking {
        store().replaceAll("srv-a", listOf(genre("Rock", 1), genre(null), genre("  "), genre("", 4), genre("Rock", 9), genre("rock", 3), genre("Jazz")))

        val rows = db.libraryGenreDao().getAll("srv-a")
        // The name is kept as the server sent it: "rock" is another genre than "Rock".
        assertEquals(listOf("Rock", "rock", "Jazz"), names(rows))
        assertEquals(listOf(1, 3, 0), rows.map { it.songCount })
        assertEquals(listOf(0, 1, 2), rows.map { it.position })
    }

    @Test
    fun aServerKeepsItsOwnGenresForTheSameName() = runBlocking {
        val store = store()

        store.replaceAll("srv-a", listOf(genre("Rock", 10)))
        store.replaceAll("srv-b", listOf(genre("Rock", 99), genre("Folk", 1)))

        assertEquals(listOf(10), db.libraryGenreDao().getAll("srv-a").map { it.songCount })
        assertEquals(listOf("Rock", "Folk"), names(db.libraryGenreDao().getAll("srv-b")))
        assertEquals(emptyList<LibraryGenreEntity>(), db.libraryGenreDao().getAll("srv-c"))
    }

    // ---- reading

    @Test
    fun theSavedGenresFollowTheActiveServerAndEmitAgainWhenTheyChange() = runBlocking {
        val store = store()
        store.replaceAll("srv-a", listOf(genre("Rock"), genre("Blues")))
        store.replaceAll("srv-b", listOf(genre("Folk")))

        assertEquals(listOf("Rock", "Blues"), withTimeout(DEVICE_WAIT_MILLIS) { store.observeSaved().first() }.map { it.genre })

        activeServer.value = "srv-b"
        assertEquals(listOf("Folk"), withTimeout(DEVICE_WAIT_MILLIS) { store.observeSaved().first() }.map { it.genre })

        // A write for the server that is not active does not reach what is read.
        store.replaceAll("srv-a", listOf(genre("Pop")))
        assertEquals(listOf("Folk"), withTimeout(DEVICE_WAIT_MILLIS) { store.observeSaved().first() }.map { it.genre })

        // A write for the active server does.
        store.replaceAll("srv-b", listOf(genre("Folk"), genre("Soul")))
        val seen = withTimeout(DEVICE_WAIT_MILLIS) { store.observeSaved().first { it.size == 2 } }
        assertEquals(listOf("Folk", "Soul"), seen.map { it.genre })
    }

    @Test
    fun theReadGenresCarryTheNameAndTheCounts() = runBlocking {
        val store = store()
        store.replaceAll("srv-a", listOf(genre("Rock", 120, 12)))

        val read = withTimeout(DEVICE_WAIT_MILLIS) { store.observeSaved().first() }.single()

        assertEquals("Rock", read.genre)
        assertEquals(120, read.songCount)
        assertEquals(12, read.albumCount)
    }

    @Test
    fun withNoActiveServerThereAreNoGenres() = runBlocking {
        val store = store()
        store.replaceAll("srv-a", listOf(genre("Rock")))
        activeServer.value = null

        assertEquals(emptyList<Genre>(), withTimeout(DEVICE_WAIT_MILLIS) { store.observeSaved().first() })
    }

    @Test
    fun aServerWithNothingSavedReadsAsAnEmptyList() = runBlocking {
        assertEquals(emptyList<Genre>(), withTimeout(DEVICE_WAIT_MILLIS) { store().observeSaved().first() })
    }

    // ---- purge

    @Test
    fun theServersPurgeDeletesItsGenresAndNoOthers() = runBlocking {
        val store = store()
        store.replaceAll("srv-a", listOf(genre("Rock"), genre("Blues")))
        store.replaceAll("srv-b", listOf(genre("Rock")))
        val maintenance = db.libraryMaintenanceDao()
        assertEquals("the saved genres count as a cached library for the orphan sweep", listOf("srv-a", "srv-b"), maintenance.cachedServerIds().sorted())

        maintenance.purgeServer("srv-a")

        assertEquals(0, db.countRows("library_genre", "srv-a"))
        assertEquals(1, db.countRows("library_genre", "srv-b"))
        assertEquals(listOf("srv-b"), maintenance.cachedServerIds())
    }

    @Test
    fun theProductionPurgeOfAServerDeletesItsGenres() = runBlocking {
        db.insertTestServer("srv-a")
        store().replaceAll("srv-a", listOf(genre("Rock")))
        val cleaner = LibraryCacheCleaner(
            coordinator = SyncCoordinator(scope),
            maintenanceDao = db.libraryMaintenanceDao(),
            serverDao = db.serverDao(),
            scope = scope,
        )

        cleaner.purge("srv-a")

        assertEquals(0, db.countRows("library_genre"))
    }

}
