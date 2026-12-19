package com.gesaracino.cithara.model

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.service.EpisodeStorage
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.FavoriteRegistry
import com.gesaracino.cithara.util.MappingUtil
import com.gesaracino.cithara.util.MusicUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mockStatic

/**
 * The car's session rows: a downloaded episode (a child whose id is the episode's stream id) keeps the podcast type
 * and its stream id, every other child stays a song.
 */
@RunWith(AndroidJUnit4::class)
class SessionMediaItemTypeTest {
    private fun streamOf(id: String?) = Uri.parse("https://music.example.test/rest/stream?id=$id")

    private fun <T> withServer(block: () -> T): T =
        mockStatic(MusicUtil::class.java).use { music ->
            mockStatic(FavoriteRegistry::class.java).use { favorites ->
                for (id in listOf("song-1", "pe-stream-1")) {
                    music.`when`<Uri> { MusicUtil.getStreamUri(id) }.thenReturn(streamOf(id))
                }
                music.`when`<Uri> { MusicUtil.getStreamUri(null as String?) }
                    .thenReturn(Uri.parse("https://music.example.test/rest/stream"))
                favorites.`when`<Boolean> { FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, "song-1", false) }.thenReturn(false)
                block()
            }
        }

    private fun child(id: String, type: String?) = Child(id).apply {
        title = "T"
        this.type = type
    }

    @Test
    fun aSongStaysAMusicItemStreamedByItsId() = withServer {
        for (type in listOf("music", null)) {
            val session = SessionMediaItem(child("song-1", type))
            assertEquals("music", session.type)
            assertNull(session.streamId)
            val item = session.getMediaItem()
            assertEquals("music", item.mediaMetadata.extras!!.getString("type"))
            assertEquals(streamOf("song-1"), item.requestMetadata.mediaUri)
        }
    }

    @Test
    fun anEpisodeDownloadIsAPodcastItemStreamedByItsStreamId() = withServer {
        for (type in listOf("podcast", "podcastepisode")) {
            val session = SessionMediaItem(child("pe-stream-1", type))
            assertEquals("podcast", session.type)
            assertEquals("pe-stream-1", session.streamId)
            val item = session.getMediaItem()
            assertEquals("pe-stream-1", item.mediaId)
            assertEquals("podcast", item.mediaMetadata.extras!!.getString("type"))
            assertEquals(streamOf("pe-stream-1"), item.requestMetadata.mediaUri)
            assertEquals(streamOf("pe-stream-1"), item.localConfiguration!!.uri)
        }
    }

    @Test
    fun theStoredCopyOfACarEpisodeIsLookedUpByItsStreamId() = withServer {
        val item = SessionMediaItem(child("pe-stream-1", "podcast")).getMediaItem()
        val extras = item.mediaMetadata.extras!!

        // The item carries no streamId extra: the extras id (the stream id) is the storage id.
        assertFalse(extras.containsKey("streamId"))
        assertEquals("pe-stream-1", MappingUtil.mapToStoredChild(item)!!.id)
        assertEquals(
            "pe-stream-1",
            EpisodeStorage.storageId(extras.getString("type"), extras.getString("streamId"), extras.getString("id"), item.mediaId),
        )
    }
}
