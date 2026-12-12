package com.gesaracino.cithara.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** F-001, F-055: a malformed or wrongly typed stored value gives the default, never an exception. */
@RunWith(AndroidJUnit4::class)
class PreferencesMalformedValueTest {
    private val prefs get() = App.getInstance().preferences

    @Before
    fun clear() {
        prefs.edit().clear().commit()
    }

    // ---- ping timeout

    @Test
    fun thePingTimeoutIsClampedToOneToSixty() {
        fun stored(value: String) = prefs.edit().putString("network_ping_timeout_base", value).commit()
            .let { Preferences.getNetworkPingTimeout() }

        assertEquals(1, stored("0"))
        assertEquals(1, stored("1"))
        assertEquals(5, stored("5"))
        assertEquals(60, stored("60"))
        assertEquals(60, stored("61"))
        assertEquals(60, stored("1073741824"))
    }

    @Test
    fun anUnparsablePingTimeoutIsTwoSeconds() {
        assertEquals(2, Preferences.getNetworkPingTimeout())
        for (bad in listOf("", "abc", "1.5", "99999999999999999999")) {
            prefs.edit().putString("network_ping_timeout_base", bad).commit()
            assertEquals(bad, 2, Preferences.getNetworkPingTimeout())
        }
    }

    @Test
    fun onlyWholeSecondsFromOneToSixtyParse() {
        assertEquals(1, Preferences.parsePingTimeout("1"))
        assertEquals(60, Preferences.parsePingTimeout("60"))
        for (bad in listOf("0", "61", "1073741824", "-3", "", "x", null)) assertNull(bad, Preferences.parsePingTimeout(bad))
    }

    // ---- getters that parse a string

    @Test
    fun theStringBackedGettersReturnTheirDefaultForAMalformedValue() {
        for (key in listOf(
            "image_cache_size", "landscape_items_per_row", "streaming_cache_size", "rounded_corner_size",
            "streaming_cache_storage", "download_storage", "song_preload_buffer", "precache_tracks_count",
            "androidauto_first_tab", "androidauto_second_tab", "androidauto_third_tab", "androidauto_fourth_tab",
            "androidauto_starred_for_made_for_you",
        )) prefs.edit().putString(key, "not a number").commit()

        assertEquals(500, Preferences.getImageCacheSize())
        assertEquals(4, Preferences.getLandscapeItemsPerRow())
        assertEquals(256L, Preferences.getStreamingCacheSize())
        assertEquals(6, Preferences.getRoundedCornerSize())
        assertEquals(0, Preferences.getStreamingCacheStoragePreference())
        assertEquals(0, Preferences.getDownloadStoragePreference())
        assertEquals(60, Preferences.getSongPreloadBuffer())
        assertEquals(0, Preferences.getPrecacheTracksCount())
        assertEquals(0, Preferences.getAndroidAutoFirstTab())
        assertEquals(1, Preferences.getAndroidAutoSecondTab())
        assertEquals(2, Preferences.getAndroidAutoThirdTab())
        assertEquals(3, Preferences.getAndroidAutoFourthTab())
        assertEquals(0, Preferences.getAndroidAutoStarredForMadeForYou())
    }

    @Test
    fun aStringBackedGetterStillReadsAValidValue() {
        prefs.edit().putString("image_cache_size", "300").putString("streaming_cache_size", "1024")
            .putString("androidauto_first_tab", "7").commit()

        assertEquals(300, Preferences.getImageCacheSize())
        assertEquals(1024L, Preferences.getStreamingCacheSize())
        assertEquals(7, Preferences.getAndroidAutoFirstTab())
    }

    @Test
    fun aNonStringValueInAStringBackedKeyGivesTheDefault() {
        prefs.edit().putInt("download_storage", 2).putBoolean("image_cache_size", true).commit()

        assertEquals(0, Preferences.getDownloadStoragePreference())
        assertEquals(500, Preferences.getImageCacheSize())
    }

    // ---- getters that read an Int

    @Test
    fun theIntBackedGettersReturnTheirDefaultWhenAStringIsStored() {
        prefs.edit().putString("loudness_preamp", "x").putString("min_star_rating", "x")
            .putString("number_tracks_keep_in_queue", "x").commit()

        assertEquals(0f, Preferences.getLoudnessPreamp(), 0f)
        assertEquals(0, Preferences.getMinStarRatingAccepted())
        assertEquals(29, Preferences.getNumberOfTracksKeepInQueue())
    }

    @Test
    fun theIntBackedGettersStillReadAnInt() {
        prefs.edit().putInt("loudness_preamp", -4).putInt("min_star_rating", 3)
            .putInt("number_tracks_keep_in_queue", 11).commit()

        assertEquals(-4f, Preferences.getLoudnessPreamp(), 0f)
        assertEquals(3, Preferences.getMinStarRatingAccepted())
        assertEquals(10, Preferences.getNumberOfTracksKeepInQueue())
    }
}
