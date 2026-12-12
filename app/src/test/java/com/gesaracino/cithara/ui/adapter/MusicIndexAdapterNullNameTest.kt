package com.gesaracino.cithara.ui.adapter

import android.content.Context
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.subsonic.models.Artist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock

/**
 * LIB-003 (F-17, SUB-RESP-002): an artist in the index that the server returns without `name` (or
 * with an empty one) has no letter for the scroll bubble and an empty title, never an exception.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class MusicIndexAdapterNullNameTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun adapterWith(vararg artists: Artist) = MusicIndexAdapter(mock<ClickCallback>()).also {
        it.setItems(artists.toList())
    }

    @Test
    fun anArtistWithoutNameHasNoBubbleLetterAndDoesNotThrow() {
        val adapter = adapterWith(Artist(id = "a1"), Artist(id = "a2", name = ""))

        assertNull(adapter.getTextToShowInBubble(0))
        assertNull(adapter.getTextToShowInBubble(1))
    }

    @Test
    fun anArtistWithNameKeepsItsCapitalLetter() {
        val adapter = adapterWith(Artist(id = "a1", name = "abba"))

        assertEquals("A", adapter.getTextToShowInBubble(0))
    }

    @Test
    fun anArtistWithoutNameIsBoundWithAnEmptyTitleAndDoesNotThrow() {
        val adapter = adapterWith(Artist(id = "a1"))
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)

        adapter.onBindViewHolder(holder, 0)

        assertEquals("", holder.item.musicIndexTitleTextView.text.toString())
    }
}
