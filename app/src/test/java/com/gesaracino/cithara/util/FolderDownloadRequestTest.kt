package com.gesaracino.cithara.util

import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class FolderDownloadRequestTest {
    private fun song() = Child("song-1").apply {
        title = "Così"
        artist = "Artist"
        album = "Album"
        track = 3
        year = 1999
        suffix = "flac"
        duration = 215
        size = 31_000_000L
        created = Date(1_700_000_000_123L)
    }

    @Test
    fun aRequestComesBackFromItsTags() {
        val request = FolderDownloadRequest(song(), "pl-1", "Road trip")

        val back = FolderDownloadRequest.fromTags(request.tags())!!

        assertEquals("song-1", back.song.id)
        assertEquals("Così", back.song.title)
        assertEquals("Album", back.song.album)
        assertEquals(3, back.song.track)
        assertEquals("flac", back.song.suffix)
        assertEquals(31_000_000L, back.song.size)
        assertEquals(Date(1_700_000_000_123L), back.song.created)
        assertEquals("pl-1", back.playlistId)
        assertEquals("Road trip", back.playlistName)
    }

    @Test
    fun aRequestWithoutAPlaylistComesBackWithout() {
        val back = FolderDownloadRequest.fromTags(FolderDownloadRequest(song()).tags())!!

        assertNull(back.playlistId)
        assertNull(back.playlistName)
    }

    @Test
    fun theTagsNameTheSongSoThePendingOnesCanBeListed() {
        val tags = FolderDownloadRequest(song()).tags()

        assertTrue(tags.contains("folder-download-song:|song-1"))
    }

    @Test
    fun theServerIsCarriedInTheTagsSoTheWorkRecordsTheRowForIt() {
        val request = FolderDownloadRequest(song(), "pl-1", "Road trip", "srv-7")

        assertTrue(request.tags().contains("folder-download-song:srv-7|song-1"))
        assertEquals("srv-7", FolderDownloadRequest.fromTags(request.tags())!!.serverId)
    }

    @Test
    fun aWorkQueuedBeforeDownloadsHadAServerReadsBackWithoutOne() {
        val tags = FolderDownloadRequest(song()).tags()
            .map { if (it.startsWith(FolderDownloadRequest.PAYLOAD_PREFIX)) it.replace(",\"serverId\":\"\"", "") else it }
            .toSet()

        assertEquals("", FolderDownloadRequest.fromTags(tags)!!.serverId)
    }

    @Test
    fun aDownloadRowIsCarriedAsASong() {
        val row = Download(song(), "srv-1").apply { playlistId = "pl-9"; downloadUri = "content://tree/file" }

        val back = FolderDownloadRequest.fromTags(FolderDownloadRequest(row).tags())!!

        assertEquals("song-1", back.song.id)
        assertEquals("Così", back.song.title)
    }

    @Test
    fun aRequestStaysWellUnderTheTenKilobytesWorkManagerAllowsForData() {
        val long = "x".repeat(300)
        val big = song().apply { title = long; album = long; artist = long; path = long; genre = long }

        val size = FolderDownloadRequest(big, long, long).tags().sumOf { it.toByteArray().size }

        assertTrue("$size bytes", size < 10 * 1024)
    }

    @Test
    fun tagsWithoutAPayloadOrWithABrokenOneReadAsNothing() {
        assertNull(FolderDownloadRequest.fromTags(emptySet()))
        assertNull(FolderDownloadRequest.fromTags(setOf("folder-download-payload:{not json")))
        assertNull(FolderDownloadRequest.fromTags(setOf("folder-download-payload:{\"playlistId\":\"p\"}")))
    }
}
