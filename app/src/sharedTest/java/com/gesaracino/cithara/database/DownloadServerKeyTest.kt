package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** `download` is keyed by `(server_id, id)` (v35): downloads are per server. Fake data only. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class DownloadServerKeyTest {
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

    private fun row(server: String, id: String, state: Int = 1, title: String = "Song $id on $server") =
        Download(Child(id).apply { this.title = title; album = "Album"; albumId = "alb"; track = 1 }, server)
            .apply { downloadState = state }

    @Test
    fun theSameSongDownloadedOnTwoServersIsTwoRows() {
        val dao = db.downloadDao()
        dao.insert(row("A", "song"))
        dao.insert(row("B", "song"))

        assertEquals("Song song on A", dao.getOne("A", "song").title)
        assertEquals("Song song on B", dao.getOne("B", "song").title)
        assertEquals(2, dao.allServersSync.size)

        // Writing one server's row again replaces only that one.
        dao.insert(row("A", "song", title = "newer on A"))
        assertEquals("newer on A", dao.getOne("A", "song").title)
        assertEquals("Song song on B", dao.getOne("B", "song").title)
        assertEquals(2, dao.allServersSync.size)
    }

    @Test
    fun readsSeeOnlyTheNamedServer() {
        val dao = db.downloadDao()
        dao.insert(row("A", "a1"))
        dao.insert(row("A", "a2", state = 0))
        dao.insert(row("B", "b1"))
        dao.insert(row("B", "a1"))

        assertEquals(setOf("a1"), dao.getAllSync("A").map { it.id }.toSet())
        assertEquals(setOf("b1", "a1"), dao.getAllSync("B").map { it.id }.toSet())
        assertEquals(1, dao.countDownloaded("A"))
        assertEquals(2, dao.countDownloaded("B"))
        assertEquals(0, dao.countDownloaded("C"))
        assertNull(dao.getOne("A", "b1"))
        assertNull(dao.getOne("C", "a1"))
        // Any state, by id: the failed row of A is there, B's rows are not.
        assertEquals(setOf("a1", "a2"), dao.getByIds("A", listOf("a1", "a2", "b1")).map { it.id }.toSet())
        assertEquals(listOf("a1"), dao.getByIds("B", listOf("a1", "a2")).map { it.id })
        // The cleanup of failed rows looks across servers.
        assertEquals(listOf("A" to "a2"), dao.failedSync.map { it.serverId to it.id })
    }

    @Test
    fun theLiveListFollowsOnlyItsServer() {
        val dao = db.downloadDao()
        dao.insert(row("A", "a1"))
        dao.insert(row("B", "b1"))

        assertEquals(listOf("a1"), dao.getAll("A").getOrAwaitValue().map { it.id })
        assertEquals(listOf("b1"), dao.getAll("B").getOrAwaitValue().map { it.id })
        assertEquals(emptyList<Download>(), dao.getAll("C").getOrAwaitValue())
    }

    @Test
    fun anUpdateOnOneServerLeavesTheOtherAlone() {
        val dao = db.downloadDao()
        dao.insert(row("A", "song", state = 0))
        dao.insert(row("B", "song", state = 0))

        dao.update("A", "song")

        assertEquals(1, dao.getOne("A", "song").downloadState)
        assertEquals(0, dao.getOne("B", "song").downloadState)
    }

    @Test
    fun deletesOnOneServerLeaveTheOtherAlone() {
        val dao = db.downloadDao()
        for (server in listOf("A", "B")) {
            dao.insert(row(server, "s1"))
            dao.insert(row(server, "s2"))
            dao.insert(row(server, "s3", state = 0))
        }

        dao.delete("A", "s1")
        assertNull(dao.getOne("A", "s1"))
        assertNotNull(dao.getOne("B", "s1"))

        dao.deleteByIds("A", listOf("s2"))
        assertNull(dao.getOne("A", "s2"))
        assertNotNull(dao.getOne("B", "s2"))

        // A failed delete only removes a failed row, and only on its server.
        dao.deleteFailed("A", "s1")
        dao.deleteFailed("B", "s2")
        assertNotNull("B's s2 is complete, not failed", dao.getOne("B", "s2"))
        dao.deleteFailed("A", "s3")
        assertNull(dao.getOne("A", "s3"))
        assertNotNull(dao.getOne("B", "s3"))
    }

    @Test
    fun theAlbumArtistFillIsPerServer() {
        val dao = db.downloadDao()
        dao.insert(row("A", "a1"))
        dao.insert(row("B", "b1"))

        assertEquals(listOf("alb"), dao.getAlbumIdsWithoutAlbumArtist("A"))
        assertEquals(1, dao.setAlbumArtist("A", "alb", "Album", "Artist"))

        assertEquals("Artist", dao.getOne("A", "a1").albumArtist)
        assertNull(dao.getOne("B", "b1").albumArtist)
        assertEquals(emptyList<String>(), dao.getAlbumIdsWithoutAlbumArtist("A"))
        assertEquals(listOf("alb"), dao.getAlbumIdsWithoutAlbumArtist("B"))
        assertEquals(0, dao.countUnfilledUnderAnotherTitle("B", "alb", "Album"))
        assertEquals(1, dao.countUnfilledUnderAnotherTitle("B", "alb", "Other title"))
    }

    @Test
    fun theDeviceWideDeleteRemovesEveryServersRows() {
        val dao = db.downloadDao()
        dao.insert(row("A", "s1"))
        dao.insert(row("B", "s1"))
        dao.insert(row("", "old"))

        dao.deleteAll()

        assertEquals(0, dao.allServersSync.size)
        assertEquals(0, dao.failedSync.size)
    }
}
