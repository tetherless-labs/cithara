package com.gesaracino.cithara.ui.queue

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The messages of Up next after a removal or a clear, in English and Italian. */
@RunWith(AndroidJUnit4::class)
class QueueUndoStringsTest {
    private val resources = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun englishMessages() {
        assertEquals("Removed “Song”", resources.getString(R.string.player_queue_removed_song, "Song"))
        assertEquals("Cleared 1 upcoming song", resources.getQuantityString(R.plurals.player_queue_cleared_upcoming, 1, 1))
        assertEquals("Cleared 4 upcoming songs", resources.getQuantityString(R.plurals.player_queue_cleared_upcoming, 4, 4))
        assertEquals("Clear", resources.getString(R.string.player_queue_clear_short))
        assertEquals("Undo", resources.getString(R.string.song_bottom_sheet_undo))
    }

    @Test
    @Config(qualifiers = "it")
    fun italianMessages() {
        assertEquals("“Song” rimosso", resources.getString(R.string.player_queue_removed_song, "Song"))
        assertEquals("Rimosso 1 brano successivo", resources.getQuantityString(R.plurals.player_queue_cleared_upcoming, 1, 1))
        assertEquals("Rimossi 4 brani successivi", resources.getQuantityString(R.plurals.player_queue_cleared_upcoming, 4, 4))
        assertEquals("Svuota", resources.getString(R.string.player_queue_clear_short))
        assertEquals("Annulla", resources.getString(R.string.song_bottom_sheet_undo))
    }
}
