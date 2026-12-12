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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The query behind the Downloads screen's "Waiting" group (OUX-2.10): the rows of one server that
 * are queued, not downloaded. Per server and per state, and it follows the rows. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class DownloadWaitingRowsTest {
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

    private fun row(server: String, id: String, state: Int, track: Int = 1) = Download(
        Child(id).apply {
            title = "Song $id"
            album = "Album"
            albumId = "alb"
            this.track = track
        },
        server,
    ).apply { downloadState = state }

    @Test
    fun onlyTheQueuedRowsOfThatServerAreListed() {
        val dao = db.downloadDao()
        dao.insert(row("A", "w2", state = 0, track = 2))
        dao.insert(row("A", "w1", state = 0, track = 1))
        dao.insert(row("A", "done", state = 1))
        dao.insert(row("B", "other", state = 0))

        assertEquals(listOf("w1", "w2"), dao.observeWaiting("A").getOrAwaitValue().map { it.id })
        assertEquals(listOf("other"), dao.observeWaiting("B").getOrAwaitValue().map { it.id })
        assertEquals(emptyList<String>(), dao.observeWaiting("C").getOrAwaitValue().map { it.id })
    }

    @Test
    fun aRowThatCompletesLeavesTheList() {
        val dao = db.downloadDao()
        dao.insert(row("A", "w1", state = 0))
        assertEquals(listOf("w1"), dao.observeWaiting("A").getOrAwaitValue().map { it.id })

        dao.update("A", "w1") // download_state = 1

        assertEquals(emptyList<String>(), dao.observeWaiting("A").getOrAwaitValue().map { it.id })
        assertEquals(listOf("w1"), dao.getAll("A").getOrAwaitValue().map { it.id })
    }
}
