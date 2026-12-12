package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.LibraryTestData.SERVER_A
import com.gesaracino.cithara.database.LibraryTestData.SERVER_B
import com.gesaracino.cithara.database.LibraryTestData.song
import com.gesaracino.cithara.database.library.dao.LibrarySongDao
import com.gesaracino.cithara.database.library.entity.LibraryReplayGain
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [LibrarySongDao] on an in-memory [AppDatabase]. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class LibrarySongDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: LibrarySongDao

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        dao = db.librarySongDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun observeAlbumTracksOrdersByDiscThenTrackThenTitle() = runTest {
        dao.upsertSongs(
            listOf(
                song(SERVER_A, "s-d2t1", albumId = "a1", discNumber = 2, track = 1, title = "Alpha"),
                song(SERVER_A, "s-d1t2-b", albumId = "a1", discNumber = 1, track = 2, title = "Beta"),
                song(SERVER_A, "s-d1t1", albumId = "a1", discNumber = 1, track = 1, title = "Zulu"),
                // Same disc and track as s-d1t2-b: the title breaks the tie.
                song(SERVER_A, "s-d1t2-a", albumId = "a1", discNumber = 1, track = 2, title = "Alpha"),
                song(SERVER_A, "s-d1t3", albumId = "a1", discNumber = 1, track = 3, title = "Mike"),
            )
        )

        val tracks = dao.observeAlbumTracks(SERVER_A, "a1").first().map { it.song }

        assertEquals(listOf("s-d1t1", "s-d1t2-a", "s-d1t2-b", "s-d1t3", "s-d2t1"), tracks.map { it.id })
    }

    @Test
    fun replaceAlbumTracksRemovesMissingTracksAndKeepsOtherAlbums() = runTest {
        dao.upsertSongs(
            listOf(
                song(SERVER_A, "s1", albumId = "a1", track = 1),
                song(SERVER_A, "s2", albumId = "a1", track = 2, title = "Old Title"),
                song(SERVER_A, "s3", albumId = "a1", track = 3),
                song(SERVER_A, "s4", albumId = "a2", track = 1),
            )
        )

        dao.replaceAlbumTracks(
            SERVER_A,
            "a1",
            listOf(
                song(SERVER_A, "s2", albumId = "a1", track = 2, title = "New Title"),
                song(SERVER_A, "s5", albumId = "a1", track = 3),
            ),
        )

        val a1 = dao.observeAlbumTracks(SERVER_A, "a1").first().map { it.song }
        assertEquals(listOf("s2", "s5"), a1.map { it.id })
        assertEquals("New Title", a1[0].title)
        // The other album of the same server is untouched.
        assertEquals(listOf("s4"), dao.observeAlbumTracks(SERVER_A, "a2").first().map { it.song.id })
        assertEquals(3, db.countRows("library_song", SERVER_A))
    }

    @Test
    fun replaceAlbumTracksWithAnEmptyListClearsTheAlbum() = runTest {
        dao.upsertSongs(listOf(song(SERVER_A, "s1", albumId = "a1"), song(SERVER_A, "s2", albumId = "a2")))

        dao.replaceAlbumTracks(SERVER_A, "a1", emptyList())

        assertEquals(emptyList<Any>(), dao.observeAlbumTracks(SERVER_A, "a1").first())
        assertEquals(listOf("s2"), dao.observeAlbumTracks(SERVER_A, "a2").first().map { it.song.id })
    }

    @Test
    fun songsAreIsolatedBetweenServers() = runTest {
        dao.upsertSongs(
            listOf(
                song(SERVER_A, "s1", albumId = "a1", title = "A Song"),
                song(SERVER_B, "s1", albumId = "a1", title = "B Song"),
                song(SERVER_B, "s2", albumId = "a1", track = 2),
            )
        )

        val a = dao.observeAlbumTracks(SERVER_A, "a1").first().map { it.song }
        assertEquals(listOf("s1"), a.map { it.id })
        assertEquals("A Song", a[0].title)
        assertEquals(listOf("B Song", "Song s2"), dao.observeAlbumTracks(SERVER_B, "a1").first().map { it.song.title })
        assertEquals(emptyList<Any>(), dao.observeAlbumTracks("srv-unknown", "a1").first())

        // Replacing on server A does not touch server B.
        dao.replaceAlbumTracks(SERVER_A, "a1", emptyList())
        assertEquals(emptyList<Any>(), dao.observeAlbumTracks(SERVER_A, "a1").first())
        assertEquals(2, dao.observeAlbumTracks(SERVER_B, "a1").first().size)

        // deleteSongsOfAlbum is scoped by server too.
        dao.deleteSongsOfAlbum(SERVER_B, "a1")
        assertEquals(emptyList<Any>(), dao.observeAlbumTracks(SERVER_B, "a1").first())
    }

    @Test
    fun upsertSongsUpdatesTheRowOfTheSamePrimaryKey() = runTest {
        dao.upsertSongs(listOf(song(SERVER_A, "s1", albumId = "a1", title = "Before", updatedAt = 1_000)))
        dao.upsertSongs(listOf(song(SERVER_A, "s1", albumId = "a1", title = "After", updatedAt = 2_000)))

        val tracks = dao.observeAlbumTracks(SERVER_A, "a1").first().map { it.song }
        assertEquals(1, tracks.size)
        assertEquals("After", tracks[0].title)
        assertEquals(2_000L, tracks[0].updatedAt)
    }

    @Test
    fun replayGainRoundTripsIncludingNull() = runTest {
        val fullGain = LibraryReplayGain(
            trackGain = -6.5f,
            albumGain = -7.25f,
            trackPeak = 0.98f,
            albumPeak = 0.99f,
            baseGain = 1.5f,
            fallbackGain = -2.0f,
        )
        val partialGain = LibraryReplayGain(
            trackGain = -3.0f,
            albumGain = null,
            trackPeak = null,
            albumPeak = null,
            baseGain = null,
            fallbackGain = null,
        )
        dao.upsertSongs(
            listOf(
                song(SERVER_A, "full", albumId = "a1", track = 1, replayGain = fullGain),
                song(SERVER_A, "partial", albumId = "a1", track = 2, replayGain = partialGain),
                song(SERVER_A, "none", albumId = "a1", track = 3, replayGain = null),
            )
        )

        val byId = dao.observeAlbumTracks(SERVER_A, "a1").first().map { it.song }.associateBy { it.id }

        assertEquals(fullGain, byId.getValue("full").replayGain)
        assertEquals(partialGain, byId.getValue("partial").replayGain)
        assertNotNull(byId.getValue("partial").replayGain)
        assertNull(byId.getValue("none").replayGain)
    }

    @Test
    fun tracksAndStarredSongsCarryTheEffectiveRatingOfTheirServerOnly() = runTest {
        dao.upsertSongs(listOf(
            song(SERVER_A, "s1", albumId = "a1", track = 1).copy(starred = 5L),
            song(SERVER_A, "s2", albumId = "a1", track = 2).copy(starred = 4L),
            song(SERVER_A, "s3", albumId = "a1", track = 3),
        ))
        val ratings = db.userItemStateDao()
        ratings.confirm(SERVER_A, "SONG", "s1", 3, now = 1)
        ratings.setPending(SERVER_A, "SONG", "s1", 5) // queued: shown
        ratings.confirm(SERVER_A, "SONG", "s2", 2, now = 1)
        ratings.confirm(SERVER_B, "SONG", "s3", 4, now = 1) // another server: not shown
        ratings.confirm(SERVER_A, "ALBUM", "s3", 4, now = 1) // another type: not shown

        assertEquals(listOf("s1" to 5, "s2" to 2, "s3" to null), dao.observeAlbumTracks(SERVER_A, "a1").first().map { it.song.id to it.rating })
        assertEquals(listOf("s1" to 5, "s2" to 2), dao.observeStarred(SERVER_A).first().map { it.song.id to it.rating })
    }

    @Test
    fun songFieldsRoundTrip() = runTest {
        val original = song(
            SERVER_A,
            "s1",
            albumId = "a1",
            replayGain = LibraryReplayGain(-1f, -2f, 0.5f, 0.6f, 0f, 3f),
        ).copy(
            parentId = "parent-1",
            isDir = true,
            isVideo = true,
            averageRating = 4.5,
            playCount = 12L,
            created = 1_700_000_000_000L,
            starred = 1_700_000_001_000L,
            bookmarkPosition = 30_000L,
            originalWidth = 1920,
            originalHeight = 1080,
            albumArtist = "Album Artist",
            bitDepth = 24,
            transcodedContentType = "audio/ogg",
            transcodedSuffix = "ogg",
        )
        dao.upsertSongs(listOf(original))

        assertEquals(original, dao.observeAlbumTracks(SERVER_A, "a1").first().single().song)
    }

    @Test
    fun clearStarredSetStarredAndObserveStarredWorkPerServer() = runTest {
        dao.upsertSongs(
            listOf(
                song(SERVER_A, "old", albumId = "a1", starred = 1_000L),
                song(SERVER_A, "new", albumId = "a2", starred = 9_000L),
                song(SERVER_A, "noAlbum", albumId = null, starred = 5_000L),
                song(SERVER_A, "plain", albumId = "a1"),
                song(SERVER_B, "other", albumId = "a1", starred = 7_000L),
            )
        )

        // Starred songs of any album (or none), newest star first; no unstarred rows, no other server.
        assertEquals(listOf("new", "noAlbum", "old"), dao.observeStarred(SERVER_A).first().map { it.song.id })
        assertEquals(listOf("other"), dao.observeStarred(SERVER_B).first().map { it.song.id })

        dao.setStarred(SERVER_A, "plain", 12_000L)
        dao.setStarred(SERVER_A, "old", null)
        dao.setStarred(SERVER_A, "missing", 3_000L)
        assertEquals(listOf("plain", "new", "noAlbum"), dao.observeStarred(SERVER_A).first().map { it.song.id })
        assertEquals(4, db.countRows("library_song", SERVER_A))

        dao.clearStarred(SERVER_A)
        assertEquals(emptyList<String>(), dao.observeStarred(SERVER_A).first().map { it.song.id })
        assertEquals(4, db.countRows("library_song", SERVER_A))
        assertEquals(listOf("other"), dao.observeStarred(SERVER_B).first().map { it.song.id })
        // The album track list is untouched by the star state.
        assertEquals(listOf("old", "plain"), dao.observeAlbumTracks(SERVER_A, "a1").first().map { it.song.id }.sorted())
    }
}
