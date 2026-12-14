package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.LibraryTestData.SERVER_A
import com.gesaracino.cithara.database.LibraryTestData.SERVER_B
import com.gesaracino.cithara.database.LibraryTestData.syncState
import com.gesaracino.cithara.database.library.dao.LibrarySyncStateDao
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [LibrarySyncStateDao] on an in-memory [AppDatabase]. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class LibrarySyncStateDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: LibrarySyncStateDao

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        dao = db.librarySyncStateDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun upsertThenGetReturnsTheRowAndASecondUpsertReplacesIt() = runTest {
        assertNull(dao.get(SERVER_A, "CATALOGUE", "all"))

        val first = syncState(
            SERVER_A, "CATALOGUE", "all",
            lastAttemptAt = 100, lastSuccessAt = 90, lastFullPassAt = 80,
            lastError = "TIMEOUT", generation = 4, changeToken = "scan-1",
        )
        dao.upsert(first)
        assertEquals(first, dao.get(SERVER_A, "CATALOGUE", "all"))

        val second = first.copy(lastAttemptAt = 200, lastSuccessAt = 200, lastError = null, generation = 5)
        dao.upsert(second)

        assertEquals(second, dao.get(SERVER_A, "CATALOGUE", "all"))
        assertEquals(1, db.countRows("library_sync_state"))
    }

    @Test
    fun nullableColumnsAndTheGenerationDefaultRoundTrip() = runTest {
        val sparse = syncState(SERVER_A, "CATALOGUE", "all")
        dao.upsert(sparse)

        val read = dao.get(SERVER_A, "CATALOGUE", "all")
        assertEquals(sparse, read)
        assertNull(read?.lastAttemptAt)
        assertNull(read?.lastSuccessAt)
        assertNull(read?.lastFullPassAt)
        assertNull(read?.lastError)
        assertNull(read?.changeToken)
        assertEquals(0L, read?.generation)
    }

    @Test
    fun observeEmitsTheInitialValueAndEveryChange() = runTest {
        val emissions = Channel<LibrarySyncStateEntity?>(Channel.UNLIMITED)
        val collector = launch(Dispatchers.Default) {
            dao.observe(SERVER_A, "CATALOGUE", "all").collect { emissions.send(it) }
        }
        try {
            // Initial value: no row yet.
            assertNull(emissions.receiveUntil { it == null })

            val first = syncState(SERVER_A, "CATALOGUE", "all", lastAttemptAt = 100, generation = 1)
            dao.upsert(first)
            assertEquals(first, emissions.receiveUntil { it == first })

            val second = first.copy(lastAttemptAt = 200, lastSuccessAt = 200, generation = 2)
            dao.upsert(second)
            assertEquals(second, emissions.receiveUntil { it == second })

            // A write to another key is not delivered as a new value for this key.
            dao.upsert(syncState(SERVER_A, "CATALOGUE", "other", lastAttemptAt = 300))
            dao.upsert(second.copy(lastError = "OFFLINE"))
            assertEquals("OFFLINE", emissions.receiveUntil { it?.lastError == "OFFLINE" }?.lastError)
        } finally {
            collector.cancelAndJoin()
        }
    }

    @Test
    fun newestSuccessAtIgnoresTheBookmarkReadRows() = runTest {
        assertNull(dao.newestSuccessAt(SERVER_A))
        dao.upsert(syncState(SERVER_A, "CATALOGUE", "all", lastSuccessAt = 50))
        dao.upsert(syncState(SERVER_A, "BOOKMARKS", "all", lastSuccessAt = 500))
        assertEquals(50L, dao.newestSuccessAt(SERVER_A))
        dao.upsert(syncState(SERVER_B, "BOOKMARKS", "all", lastSuccessAt = 700))
        assertNull(dao.newestSuccessAt(SERVER_B))
        dao.upsert(syncState(SERVER_A, "ALBUM_LIST", "all", lastSuccessAt = 60))
        assertEquals(60L, dao.newestSuccessAt(SERVER_A))
    }

    @Test
    fun observeReturnsTheCurrentRowOrNull() = runTest {
        assertNull(dao.observe(SERVER_A, "CATALOGUE", "all").first())

        val state = syncState(SERVER_A, "CATALOGUE", "all", lastSuccessAt = 5)
        dao.upsert(state)

        assertEquals(state, dao.observe(SERVER_A, "CATALOGUE", "all").first())
    }

    @Test
    fun keysAreIsolatedByServerResourceAndScope() = runTest {
        val base = syncState(SERVER_A, "CATALOGUE", "all", generation = 1)
        val otherServer = syncState(SERVER_B, "CATALOGUE", "all", generation = 2)
        val otherResource = syncState(SERVER_A, "ALBUM_DETAIL", "all", generation = 3)
        val otherScope = syncState(SERVER_A, "CATALOGUE", "folder-1", generation = 4)
        listOf(base, otherServer, otherResource, otherScope).forEach { dao.upsert(it) }

        assertEquals(4, db.countRows("library_sync_state"))
        assertEquals(base, dao.get(SERVER_A, "CATALOGUE", "all"))
        assertEquals(otherServer, dao.get(SERVER_B, "CATALOGUE", "all"))
        assertEquals(otherResource, dao.get(SERVER_A, "ALBUM_DETAIL", "all"))
        assertEquals(otherScope, dao.get(SERVER_A, "CATALOGUE", "folder-1"))
        assertEquals(otherServer, dao.observe(SERVER_B, "CATALOGUE", "all").first())

        assertNull(dao.get("srv-unknown", "CATALOGUE", "all"))
        assertNull(dao.get(SERVER_A, "UNKNOWN", "all"))
        assertNull(dao.get(SERVER_A, "CATALOGUE", "unknown"))

        // Updating one key leaves the other three untouched.
        dao.upsert(base.copy(generation = 10))
        assertEquals(10L, dao.get(SERVER_A, "CATALOGUE", "all")?.generation)
        assertEquals(2L, dao.get(SERVER_B, "CATALOGUE", "all")?.generation)
        assertEquals(3L, dao.get(SERVER_A, "ALBUM_DETAIL", "all")?.generation)
        assertEquals(4L, dao.get(SERVER_A, "CATALOGUE", "folder-1")?.generation)
    }
}
