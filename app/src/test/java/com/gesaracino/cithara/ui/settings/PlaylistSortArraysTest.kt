package com.gesaracino.cithara.ui.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The "Playlist sorting" setting must offer every order the Playlists screen can set, in every
 * language, otherwise the stored value is not in the list and the setting reads "Not set".
 */
@RunWith(AndroidJUnit4::class)
class PlaylistSortArraysTest {
    private val expected = listOf(
        Constants.PLAYLIST_ORDER_BY_NAME,
        Constants.PLAYLIST_ORDER_BY_RANDOM,
        Constants.PLAYLIST_ORDER_BY_DATE,
        Constants.PLAYLIST_ORDER_BY_SONGS,
        Constants.PLAYLIST_ORDER_BY_PINNED,
        Constants.PLAYLIST_ORDER_BY_LAST_PLAYED,
        Constants.PLAYLIST_ORDER_BY_LAST_UPDATED,
        Constants.PLAYLIST_ORDER_BY_BOTH,
    )

    private fun check() {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        val titles = res.getStringArray(R.array.playlist_sort_option_titles)
        val values = res.getStringArray(R.array.playlist_sort_option_values)
        assertEquals(values.size, titles.size)
        assertEquals(expected, values.toList())
        assertTrue(titles.all { it.isNotBlank() })
    }

    @Test fun defaultLocale() = check()

    @Test @Config(qualifiers = "en") fun english() = check()

    @Test @Config(qualifiers = "it") fun italian() = check()

    @Test @Config(qualifiers = "b+es+419") fun spanishLatinAmerica() = check()

    @Test @Config(qualifiers = "ca") fun catalan() = check()

    @Test @Config(qualifiers = "es-rES") fun spanishSpain() = check()

    @Test @Config(qualifiers = "de") fun german() = check()
}
