package com.gesaracino.cithara.ui.adapter

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.util.Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Settings > Home & lists > "Show album year" (F-001, F-002): the year of the artist page's own albums
 * and of its "Appears on" albums follows the setting, and is never shown for an album without one.
 */
@RunWith(AndroidJUnit4::class)
class AlbumCarouselAdapterYearTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    @After
    fun restoreSetting() {
        Preferences.setAlbumYearVisible(false)
    }

    private class Bound(val name: String, val second: String, val secondVisibility: Int)

    private fun bind(showArtist: Boolean, setting: Boolean, year: Int): Bound {
        Preferences.setAlbumYearVisible(setting)
        val adapter = AlbumCarouselAdapter(object : ClickCallback {}, showArtist)
        adapter.setItems(listOf(AlbumID3(id = "al-1", name = "Album", artist = "Artist", year = year)))
        val parent = FrameLayout(context)
        val holder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(holder, 0)
        return Bound(
            holder.item.albumNameLabel.text.toString(),
            holder.item.artistNameLabel.text.toString(),
            holder.item.artistNameLabel.visibility,
        )
    }

    // The artist's own albums: the year is the second line.

    @Test
    fun ownAlbums_settingOn_yearKnown_showsYear() {
        val b = bind(showArtist = false, setting = true, year = 1999)
        assertEquals("Album", b.name)
        assertEquals("1999", b.second)
        assertEquals(View.VISIBLE, b.secondVisibility)
    }

    @Test
    fun ownAlbums_settingOn_yearUnknown_hidesLine() {
        assertEquals(View.GONE, bind(showArtist = false, setting = true, year = 0).secondVisibility)
    }

    @Test
    fun ownAlbums_settingOff_yearKnown_hidesLine() {
        val b = bind(showArtist = false, setting = false, year = 1999)
        assertEquals("Album", b.name)
        assertEquals("", b.second)
        assertEquals(View.GONE, b.secondVisibility)
    }

    @Test
    fun ownAlbums_settingOff_yearUnknown_hidesLine() {
        assertEquals(View.GONE, bind(showArtist = false, setting = false, year = 0).secondVisibility)
    }

    // Appears on: the artist is the second line, the year goes after the name.

    @Test
    fun appearsOn_settingOn_yearKnown_showsYearInTitle() {
        val b = bind(showArtist = true, setting = true, year = 1999)
        assertEquals("Album (1999)", b.name)
        assertEquals("Artist", b.second)
        assertEquals(View.VISIBLE, b.secondVisibility)
    }

    @Test
    fun appearsOn_settingOn_yearUnknown_noZeroInTitle() {
        val b = bind(showArtist = true, setting = true, year = 0)
        assertEquals("Album", b.name)
        assertEquals("Artist", b.second)
        assertEquals(View.VISIBLE, b.secondVisibility)
    }

    @Test
    fun appearsOn_settingOff_yearKnown_noYearInTitle() {
        val b = bind(showArtist = true, setting = false, year = 1999)
        assertEquals("Album", b.name)
        assertEquals("Artist", b.second)
        assertEquals(View.VISIBLE, b.secondVisibility)
    }

    @Test
    fun appearsOn_settingOff_yearUnknown_noYearInTitle() {
        assertEquals("Album", bind(showArtist = true, setting = false, year = 0).name)
    }
}
