package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.library.album.SavedSongReader
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The saved copy behind a link to a song ([SavedSongReader]): the active server's library row first,
 * its completed download second; a download that is not complete and another server's rows are ignored.
 * Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class SavedSongReaderTest {
    private lateinit var db: AppDatabase
    private var active: String? = "s1"

    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
    }

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun reader() = SavedSongReader(
        db.librarySongDao(),
        db.downloadDao(),
        { active },
        kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined),
        dispatchers,
    )

    private fun download(server: String, id: String, title: String, state: Int = 1) =
        Download(Child(id).apply { this.title = title }, server).apply { downloadState = state }

    @Test
    fun theLibraryRowIsReadFirst() = runBlocking {
        db.librarySongDao().upsertSongs(listOf(LibraryTestData.song("s1", "x", "alb", title = "From library")))
        db.downloadDao().insert(download("s1", "x", "From download"))

        assertEquals("From library", reader().read("x")?.title)
    }

    @Test
    fun aCompletedDownloadIsReadWhenThereIsNoLibraryRow() = runBlocking {
        db.downloadDao().insert(download("s1", "x", "From download"))

        assertEquals("From download", reader().read("x")?.title)
    }

    @Test
    fun aDownloadThatIsNotCompleteIsIgnored() = runBlocking {
        db.downloadDao().insert(download("s1", "x", "Partial", state = 0))

        assertNull(reader().read("x"))
    }

    @Test
    fun aCompletedPodcastDownloadIsNotASong() = runBlocking {
        for ((index, type) in listOf("podcast", "podcastepisode").withIndex()) {
            val id = "ep$index"
            db.downloadDao().insert(
                Download(Child(id).apply { title = "Episode"; this.type = type }, "s1").apply { downloadState = 1 },
            )
            assertNull(type, reader().read(id))
        }
        db.downloadDao().insert(
            Download(Child("m").apply { title = "Song"; this.type = "music" }, "s1").apply { downloadState = 1 },
        )
        assertEquals("Song", reader().read("m")?.title)
    }

    @Test
    fun rowsOfAnotherServerAreIgnored() = runBlocking {
        db.librarySongDao().upsertSongs(listOf(LibraryTestData.song("s2", "x", "alb", title = "Other library")))
        db.downloadDao().insert(download("s2", "x", "Other download"))

        assertNull(reader().read("x"))
    }

    @Test
    fun withoutAnActiveServerOrAnyRowNothingIsRead() = runBlocking {
        db.librarySongDao().upsertSongs(listOf(LibraryTestData.song("s1", "x", "alb")))
        active = null

        assertNull(reader().read("x"))
        active = "s1"
        assertNull(reader().read("unknown"))
    }
}
