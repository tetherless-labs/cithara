package com.gesaracino.cithara.service

import android.content.Context
import androidx.media3.common.MediaMetadata
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** COR-26 (OUX-3.04): the offline notice the media notification shows in place of the artist. */
@RunWith(RobolectricTestRunner::class)
class PlaybackNoticeTest {

    @Test
    fun noNoticeByDefault_andTheDefaultTextIsKept() {
        val notice = PlaybackNotice()
        assertNull(notice.kind)
        assertEquals("Artist", notice.contentText("Artist"))
        assertNull(notice.contentText(null))
    }

    @Test
    fun stop_endsOnPlayRequested() {
        val notice = PlaybackNotice()
        notice.showStop("Playback stopped")
        assertEquals(PlaybackNotice.Kind.STOP, notice.kind)
        assertEquals("Playback stopped", notice.contentText("Artist"))
        assertTrue(notice.onPlayRequested())
        assertNull(notice.kind)
        assertEquals("Artist", notice.contentText("Artist"))
        assertFalse(notice.onPlayRequested())
    }

    @Test
    fun stop_endsOnAnItemTransition() {
        val notice = PlaybackNotice()
        notice.showStop("Playback stopped")
        assertTrue(notice.onItemTransition())
        assertEquals("Artist", notice.contentText("Artist"))
    }

    @Test
    fun clear_withdrawsTheNoticeOnce() {
        val notice = PlaybackNotice()
        notice.showStop("Playback stopped")
        assertTrue(notice.clear())
        assertFalse(notice.clear())
        assertEquals("Artist", notice.contentText("Artist"))
    }

    @Test
    fun theProvider_showsTheNoticeInTheContentText_andTheArtistOtherwise() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val notice = PlaybackNotice()
        val provider = PlaybackNoticeNotificationProvider(context, notice)
        val metadata = MediaMetadata.Builder().setTitle("Song").setArtist("Artist").build()

        assertEquals("Artist", provider.getNotificationContentText(metadata).toString())
        notice.showStop("Playback stopped: the next songs aren't available offline.")
        assertEquals(
            "Playback stopped: the next songs aren't available offline.",
            provider.getNotificationContentText(metadata).toString(),
        )
        notice.onPlayRequested()
        assertEquals("Artist", provider.getNotificationContentText(metadata).toString())
    }
}
