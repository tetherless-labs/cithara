package com.gesaracino.cithara.util

import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** OUX-3.02: the three sources of "this song plays with no server", and their absence, with fakes. */
class OfflinePlayabilityTest {
    private val server = "server-1"

    private var rowsCompleted = emptySet<String>()
    private var mediaCompleted = emptySet<String>()
    private var folderFiles = emptySet<String>()
    private var cached = emptySet<String>()
    private val rowQueries = ArrayList<List<String>>()

    private val playability = OfflinePlayability(
        completedRows = { _, ids -> rowQueries.add(ids); ids.filter { it in rowsCompleted }.toSet() },
        mediaDownloadCompleted = { _, id -> id in mediaCompleted },
        folderHolds = { it.id in folderFiles },
        cacheHolds = { _, id -> id in cached },
    )

    private fun song(id: String) = Child(id)

    @Test
    fun aSongWithNoSourceIsNotPlayableOffline() {
        assertFalse(playability.isPlayableOffline(server, "a", song("a")))
        assertFalse(playability.isStoredOnPhone(server, "a", song("a")))
    }

    @Test
    fun aCompletedDownloadIsPlayable() {
        rowsCompleted = setOf("a")
        mediaCompleted = setOf("a")

        assertTrue(playability.isPlayableOffline(server, "a"))
        assertTrue(playability.isStoredOnPhone(server, "a"))
    }

    @Test
    fun aRowWithoutMedia3sCompletedDownloadIsNotPlayable() {
        rowsCompleted = setOf("a")

        assertFalse(playability.isPlayableOffline(server, "a"))
    }

    @Test
    fun media3sCompletedDownloadWithoutARowIsNotPlayable() {
        mediaCompleted = setOf("a")

        assertFalse(playability.isPlayableOffline(server, "a"))
    }

    @Test
    fun aFolderFileIsPlayableWhenTheSongIsKnown() {
        folderFiles = setOf("a")

        assertTrue(playability.isPlayableOffline(server, "a", song("a")))
        assertTrue(playability.isStoredOnPhone(server, "a", song("a")))
        // The folder is looked up by the song's artist, title and album: without the song there is nothing to look up.
        assertFalse(playability.isPlayableOffline(server, "a"))
    }

    @Test
    fun aCompleteStreamingCacheEntryIsPlayableButNotStoredOnThePhone() {
        cached = setOf("a")

        assertTrue(playability.isPlayableOffline(server, "a"))
        assertFalse(playability.isStoredOnPhone(server, "a"))
    }

    @Test
    fun theBatchFormsAnswerPerSongWithOneRowQuery() {
        rowsCompleted = setOf("down")
        mediaCompleted = setOf("down")
        folderFiles = setOf("folder")
        cached = setOf("cache")
        val songs = listOf("down", "folder", "cache", "none").map(::song)

        assertEquals(setOf("down", "folder", "cache"), playability.playableOffline(server, songs))
        assertEquals(setOf("down", "folder"), playability.storedOnPhone(server, songs))
        assertEquals(2, rowQueries.size)
        assertEquals(listOf("down", "folder", "cache", "none"), rowQueries[0])
    }

    @Test
    fun anEmptyBatchAsksNothing() {
        assertTrue(playability.playableOffline(server, emptyList()).isEmpty())
        assertTrue(rowQueries.isEmpty())
    }
}
