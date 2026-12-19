package com.gesaracino.cithara.service

import android.content.Context
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock

@RunWith(AndroidJUnit4::class)
class AddMediaItemsArtistTest {

    private fun artistOf(type: String, uri: String, artist: String? = null): CharSequence? {
        val extras = Bundle().apply {
            putString("type", type)
            putString("uri", uri)
        }
        val metadata = MediaMetadata.Builder().setExtras(extras).apply { artist?.let { setArtist(it) } }.build()
        val item = MediaItem.Builder().setMediaId("1").setMediaMetadata(metadata).build()
        val callback = BaseSessionCallback(mock<Context>(), mock<BaseMediaService>())
        val result = callback.onAddMediaItems(mock<MediaSession>(), mock<MediaSession.ControllerInfo>(), listOf(item)).get()
        return result.single().mediaMetadata.artist
    }

    @Test
    fun songWithoutArtist_hasEmptyArtist() {
        assertEquals("", artistOf(Constants.MEDIA_TYPE_MUSIC, "http://test.invalid/rest/stream?id=1&x=a").toString())
    }

    @Test
    fun songWithoutArtist_otherUriExtra_hasEmptyArtist() {
        assertEquals("", artistOf(Constants.MEDIA_TYPE_MUSIC, "http://test.invalid/rest/stream?id=2&y=b").toString())
    }

    @Test
    fun radioWithoutArtist_keepsStationAddress() {
        val url = "http://radio.test.invalid/stream.mp3"
        assertEquals(url, artistOf(Constants.MEDIA_TYPE_RADIO, url).toString())
    }

    @Test
    fun itemWithArtist_isUnchanged() {
        assertEquals("Someone", artistOf(Constants.MEDIA_TYPE_MUSIC, "http://test.invalid/rest/stream?id=1&x=a", "Someone").toString())
    }
}
