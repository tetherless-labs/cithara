package com.gesaracino.cithara.service

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EpisodeStorageTest {
    // --- the id the copy is stored under ---

    @Test
    fun anEpisodeQueuedFromTheChannelPageIsStoredUnderItsStreamId() {
        assertEquals("stream-1", EpisodeStorage.storageId("podcast", "stream-1", "episode-1", "episode-1"))
        assertEquals("stream-1", EpisodeStorage.storageId("podcastepisode", "stream-1", "episode-1", "episode-1"))
    }

    @Test
    fun anEpisodeWithoutAStreamIdFallsBackToItsExtrasIdThenItsMediaId() {
        assertEquals("episode-1", EpisodeStorage.storageId("podcast", null, "episode-1", "m"))
        assertEquals("episode-1", EpisodeStorage.storageId("podcast", "  ", "episode-1", "m"))
        assertEquals("m", EpisodeStorage.storageId("podcast", "", null, "m"))
    }

    @Test
    fun anEpisodeQueuedFromTheDownloadsScreenAlreadyCarriesTheStreamIdAsId() {
        assertEquals("stream-1", EpisodeStorage.storageId("podcast", null, "stream-1", "stream-1"))
    }

    @Test
    fun aSongIsStoredUnderItsExtrasIdOrMediaIdWhateverStreamIdSays() {
        assertEquals("song-1", EpisodeStorage.storageId("music", "stream-1", "song-1", "m"))
        assertEquals("song-1", EpisodeStorage.storageId(null, null, "song-1", "m"))
        assertEquals("m", EpisodeStorage.storageId("music", null, null, "m"))
    }

    // --- the decision ---

    private fun decide(
        radio: Boolean = false,
        oldUri: String? = "http://s/stream?id=e",
        server: Boolean = true,
        withPlayable: Boolean = true,
        stored: String? = null,
        playable: Boolean = false,
    ) = EpisodeStorage.decide(
        radio, oldUri, oldUri?.substringBefore(':'), server, withPlayable, { stored }, { playable },
    )

    @Test
    fun anAppStorageEpisodeQueuedWithItsDownloadAddressIsPlayableWithNoProposal() {
        val d = decide(oldUri = "http://s/download?id=e", stored = "http://s/download?id=e", playable = true)
        assertTrue(d.playable)
        assertNull(d.newUri)
    }

    @Test
    fun anEpisodeDownloadedAfterItWasQueuedGetsAProposalAndIsPlayable() {
        val d = decide(stored = "http://s/download?id=e")
        assertTrue(d.playable)
        assertEquals("http://s/download?id=e", d.newUri)
    }

    @Test
    fun aFolderEpisodeIsPlayable() {
        val d = decide(stored = "content://folder/e.mp3")
        assertTrue(d.playable)
        assertEquals("content://folder/e.mp3", d.newUri)
        assertTrue(decide(oldUri = "content://folder/e.mp3").playable)
    }

    @Test
    fun anEpisodeWithNoCopyIsNotPlayableOffline() {
        val d = decide()
        assertFalse(d.playable)
        assertNull(d.newUri)
    }

    @Test
    fun aCompleteStreamingCacheMakesAnItemPlayableWithNoProposal() {
        val d = decide(playable = true)
        assertTrue(d.playable)
        assertNull(d.newUri)
    }

    @Test
    fun radioIsNeverPlayableAndNeverRemapped() {
        val d = decide(radio = true, stored = "http://s/download?id=e", playable = true)
        assertFalse(d.playable)
        assertNull(d.newUri)
    }

    @Test
    fun noServerMeansNotPlayable() {
        assertFalse(decide(server = false, stored = "http://x", playable = true).playable)
    }

    @Test
    fun aSongWithAStoredCopyUnderAnotherAddressBehavesAsBefore() {
        val d = decide(oldUri = "http://s/stream?id=song", stored = "http://s/download?id=song")
        assertTrue(d.playable)
        assertEquals("http://s/download?id=song", d.newUri)
        assertFalse(decide(oldUri = "http://s/stream?id=song", withPlayable = false, playable = true).playable)
    }

    // --- the proposal keeps the episode's identity ---

    @Test
    fun readdressingKeepsTheMediaIdAndMovesTheUriExtraToACopy() {
        val extras = Bundle().apply {
            putString("id", "episode-1")
            putString("streamId", "stream-1")
            putString("type", "podcast")
            putString("uri", "http://s/stream?id=stream-1")
        }
        val old = MediaItem.Builder()
            .setMediaId("episode-1")
            .setMediaMetadata(MediaMetadata.Builder().setTitle("T").setExtras(extras).build())
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse("http://s/stream?id=stream-1")).setExtras(extras).build())
            .setUri(Uri.parse("http://s/stream?id=stream-1"))
            .build()

        val new = EpisodeStorage.readdress(old, Uri.parse("http://s/download?id=stream-1"))

        assertEquals("episode-1", new.mediaId)
        assertEquals("http://s/download?id=stream-1", new.requestMetadata.mediaUri.toString())
        assertEquals("http://s/download?id=stream-1", new.localConfiguration!!.uri.toString())
        assertEquals("http://s/download?id=stream-1", new.mediaMetadata.extras!!.getString("uri"))
        assertEquals("http://s/download?id=stream-1", new.requestMetadata.extras!!.getString("uri"))
        // The old item's bundle is not mutated: the new item carries copies.
        assertEquals("http://s/stream?id=stream-1", extras.getString("uri"))
        assertEquals("http://s/stream?id=stream-1", old.mediaMetadata.extras!!.getString("uri"))
        assertNotSame(extras, new.mediaMetadata.extras)
        assertNotSame(extras, new.requestMetadata.extras)
        assertEquals("stream-1", new.mediaMetadata.extras!!.getString("streamId"))
        assertEquals("episode-1", new.mediaMetadata.extras!!.getString("id"))
        assertEquals("T", new.mediaMetadata.title.toString())
    }
}
