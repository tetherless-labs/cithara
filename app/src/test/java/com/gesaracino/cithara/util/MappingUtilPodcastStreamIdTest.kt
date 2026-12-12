package com.gesaracino.cithara.util

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.service.DownloaderManager
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.whenever

/**
 * SYNC-004 (F-14, SUB-POD-001): an episode item carries the `streamId` the episode is streamed by,
 * so the service can bookmark it by that id, while its media id stays the episode id.
 */
@RunWith(AndroidJUnit4::class)
class MappingUtilPodcastStreamIdTest {
    private fun <T> withServer(block: () -> T): T {
        val tracker = mock(DownloaderManager::class.java)
        whenever(tracker.isDownloaded("stream-1")).thenReturn(false)
        // App.getContext() answers null under the static mock: only the collaborators the mapping
        // reaches (preferences, download tracker, stream address) are stubbed.
        mockStatic(App::class.java).use {
            mockStatic(Preferences::class.java).use { prefs ->
                mockStatic(DownloadUtil::class.java).use { downloads ->
                    mockStatic(MusicUtil::class.java).use { music ->
                        prefs.`when`<String?> { Preferences.getDownloadDirectoryUri() }.thenReturn(null)
                        downloads.`when`<DownloaderManager> { DownloadUtil.getDownloadTracker(null) }.thenReturn(tracker)
                        music.`when`<Uri> { MusicUtil.getStreamUri("stream-1") }
                            .thenReturn(Uri.parse("https://music.example.test/rest/stream?id=stream-1"))
                        music.`when`<Uri> { MusicUtil.getStreamUri(null as String?) }
                            .thenReturn(Uri.parse("https://music.example.test/rest/stream"))
                        return block()
                    }
                }
            }
        }
    }

    @Test
    fun anEpisodeItemCarriesItsStreamIdAndKeepsTheEpisodeIdAsMediaId() {
        val item = withServer {
            MappingUtil.mapMediaItem(PodcastEpisode(id = "episode-1", streamId = "stream-1", title = "Episode"))
        }

        assertEquals("episode-1", item.mediaId)
        assertEquals("episode-1", item.mediaMetadata.extras!!.getString("id"))
        assertEquals("podcast", item.mediaMetadata.extras!!.getString("type"))
        assertEquals("stream-1", item.mediaMetadata.extras!!.getString("streamId"))
        assertEquals("stream-1", item.requestMetadata.extras!!.getString("streamId"))
    }

    @Test
    fun anEpisodeWithoutAStreamIdCarriesNone() {
        val item = withServer { MappingUtil.mapMediaItem(PodcastEpisode(id = "episode-2", title = "Episode")) }

        assertNull(item.mediaMetadata.extras!!.getString("streamId"))
    }
}
