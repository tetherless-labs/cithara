package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.model.LyricsCache
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** `lyrics_cache` is keyed by `(server_id, song_id)` and `queue` by `(server_id, track_order)` (v35). Fake data only. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class LyricsAndQueueServerKeysTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun queued(server: String, id: String, order: Int) =
        Queue(Child(id)).apply { serverId = server; trackOrder = order }

    // ---- lyrics

    @Test
    fun twoServersHoldLyricsForTheSameSongWithoutOverwritingEachOther() {
        val dao = db.lyricsDao()
        dao.insert(LyricsCache("A", "song", "Artist", "Title", "lyrics of A"))
        dao.insert(LyricsCache("B", "song", "Artist", "Title", "lyrics of B"))

        assertEquals("lyrics of A", dao.getOne("A", "song").lyrics)
        assertEquals("lyrics of B", dao.getOne("B", "song").lyrics)

        dao.insert(LyricsCache("A", "song", "Artist", "Title", "newer lyrics of A"))
        assertEquals("newer lyrics of A", dao.getOne("A", "song").lyrics)
        assertEquals("lyrics of B", dao.getOne("B", "song").lyrics)

        dao.delete("A", "song")
        assertNull(dao.getOne("A", "song"))
        assertNotNull(dao.getOne("B", "song"))
        assertNull("a server with no lyrics for the song reads nothing", dao.getOne("C", "song"))
    }

    // ---- queue

    @Test
    fun aQueueSavedOnServerAIsNotReturnedCountedOrReplacedWhileServerBIsActive() {
        val dao = db.queueDao()
        dao.replaceQueue("A", listOf(queued("A", "a1", 0), queued("A", "a2", 1)))

        assertEquals(emptyList<String>(), dao.getAllSimple("B").map { it.id })
        assertEquals(0, dao.count("B"))
        assertNull(dao.getLastPlayed("B"))

        // B saves its own queue at the same positions: A's rows stay.
        dao.replaceQueue("B", listOf(queued("B", "b1", 0)))
        assertEquals(listOf("a1", "a2"), dao.getAllSimple("A").map { it.id })
        assertEquals(listOf("b1"), dao.getAllSimple("B").map { it.id })
        assertEquals(2, dao.count("A"))
        assertEquals(1, dao.count("B"))

        // Replacing, deleting and updating on B touch nothing of A.
        dao.replaceQueue("B", listOf(queued("B", "b2", 0), queued("B", "b3", 1)))
        dao.delete("B", 0)
        dao.setLastPlay("B", "a1", 99L)
        dao.setResumePoint("B", "a2", 98L, 5L)
        assertEquals(listOf("a1", "a2"), dao.getAllSimple("A").map { it.id })
        assertEquals(listOf(0L, 0L), dao.getAllSimple("A").map { it.lastPlay })
        assertEquals(listOf("b3"), dao.getAllSimple("B").map { it.id })

        dao.setResumePoint("A", "a2", 50L, 7L)
        assertEquals("a2", dao.getLastPlayed("A").id)
        assertEquals(7L, dao.getLastPlayed("A").playingChanged)

        dao.deleteAll("B")
        assertEquals(0, dao.count("B"))
        assertEquals(2, dao.count("A"))
    }

    @Test
    fun theLiveQueueOfAServerListsOnlyItsRows() {
        val dao = db.queueDao()
        dao.replaceQueue("A", listOf(queued("A", "a1", 0)))
        dao.replaceQueue("B", listOf(queued("B", "b1", 0), queued("B", "b2", 1)))

        assertEquals(listOf("a1"), dao.getAll("A").getOrAwaitValue().map { it.id })
        assertEquals(listOf("b1", "b2"), dao.getAll("B").getOrAwaitValue().map { it.id })
        assertEquals(emptyList<String>(), dao.getAll("C").getOrAwaitValue().map { it.id })
    }
}
