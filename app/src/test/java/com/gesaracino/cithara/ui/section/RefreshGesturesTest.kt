package com.gesaracino.cithara.ui.section

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import org.xmlpull.v1.XmlPullParser
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentHomeTabMusicBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The section titles of Home and Library only name their section: no refresh symbol next to them
 * and nothing to tap or long press. Refreshing is the pull down of the tab. Runs on the JVM with Robolectric.
 */
@RunWith(AndroidJUnit4::class)
class RefreshGesturesTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)
    private val inflater = LayoutInflater.from(context)

    // The Library layout holds a <fragment> (the toolbar), which only an activity can inflate, so
    // its XML is read instead.
    @Test
    fun libraryHasNoRefreshSymbolAndNoRefreshableHeader() {
        val parser = context.resources.getLayout(R.layout.fragment_library)
        val android = "http://schemas.android.com/apk/res/android"
        var titles = 0
        var seeAllButtons = 0

        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue

            assertNotEquals(R.drawable.ic_refresh, parser.getAttributeResourceValue(android, "src", 0))
            val id = parser.getAttributeResourceValue(android, "id", 0)
            if (id != 0) assertFalse(context.resources.getResourceEntryName(id).contains("refreshable"))
            if (id == R.id.album_title || id == R.id.artist_title || id == R.id.genre_title || id == R.id.playlist_title) titles++
            if (parser.name == "ImageButton") seeAllButtons++
        }

        assertEquals(4, titles)
        assertEquals(4, seeAllButtons)
    }

    @Test
    fun homeTitlesAreNotClickable() {
        val bind = FragmentHomeTabMusicBinding.inflate(inflater)

        val titles = listOf(
            bind.discoveryTitleTextView, bind.similarTracksTitleTextView, bind.bestOfArtistTitleTextView,
            bind.starredTracksTitleTextView, bind.starredAlbumsTitleTextView,
            bind.starredArtistsTitleTextView, bind.mostPlayedAlbumsTitleTextView,
            bind.recentlyPlayedAlbumsTitleTextView, bind.recentlyAddedAlbumsTitleTextView, bind.sharesTitleTextView
        )
        titles.forEach {
            assertFalse(it.isClickable)
            assertFalse(it.isLongClickable)
        }
    }
}
