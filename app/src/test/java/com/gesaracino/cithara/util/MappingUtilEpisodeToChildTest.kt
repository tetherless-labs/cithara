package com.gesaracino.cithara.util

import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Date

/** REQ-009: an episode downloads as a song of its stream id, found again in the folder by title, artist and album. */
class MappingUtilEpisodeToChildTest {
    @Test
    fun theChildIsTheEpisodeUnderItsStreamId() {
        val created = Date(1_700_000_000_000)
        val episode = PodcastEpisode(
            id = "episode-1", parentId = "parent-9", title = "Episode One", album = "Channel", artist = "Host",
            coverArtId = "cover-1", duration = 1800, size = 12_345L, suffix = "mp3", contentType = "audio/mpeg",
            year = 2024, created = created, streamId = "stream-1", channelId = "channel-7", status = "completed",
        )

        val child = MappingUtil.episodeToChild(episode)!!

        assertEquals("stream-1", child.id)
        assertEquals("Episode One", child.title)
        assertEquals("Host", child.artist)
        assertEquals("Channel", child.album)
        assertEquals("cover-1", child.coverArtId)
        assertEquals(1800, child.duration)
        assertEquals(12_345L, child.size)
        assertEquals("mp3", child.suffix)
        assertEquals("audio/mpeg", child.contentType)
        assertEquals(2024, child.year)
        assertEquals(created, child.created)
        assertEquals("channel-7", child.parentId)
        assertEquals(Constants.MEDIA_TYPE_PODCAST, child.type)
        assertFalse(child.isDir)
        assertNull(child.albumId)
    }

    @Test
    fun theParentIsUsedWhenThereIsNoChannelId() {
        val child = MappingUtil.episodeToChild(PodcastEpisode(parentId = "parent-9", streamId = "s"))!!
        assertEquals("parent-9", child.parentId)
    }

    @Test
    fun noStreamIdIsNoDownload() {
        assertNull(MappingUtil.episodeToChild(PodcastEpisode(id = "e", streamId = null)))
        assertNull(MappingUtil.episodeToChild(PodcastEpisode(id = "e", streamId = "")))
        assertNull(MappingUtil.episodeToChild(PodcastEpisode(id = "e", streamId = "  ")))
        assertNull(MappingUtil.episodeToChild(null))
    }
}
