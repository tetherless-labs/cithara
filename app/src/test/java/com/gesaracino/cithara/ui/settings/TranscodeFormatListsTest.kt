package com.gesaracino.cithara.ui.settings

import android.content.Context
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.preference.ListPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.media.TranscodeFormats
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/**
 * MEDIA-006: the three format lists of the Settings (Wi-Fi, mobile data, downloads) show only the formats the server
 * produces, in the order of `arrays.xml`, and never rewrite the stored value. The lists are the real ones, inflated from
 * `global_preferences.xml` as `SettingsPagesTest` does; the filter is `TranscodeFormatLists`, which
 * `SettingsContainerFragment` runs on its screen with the offered set of the active server.
 */
@RunWith(AndroidJUnit4::class)
class TranscodeFormatListsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val keys = listOf("audio_transcode_format_wifi", "audio_transcode_format_mobile", "audio_transcode_format_download")

    private fun host(page: String?): PreferenceFragmentCompat {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val fragment = SettingsPagesTest.PageHost()
        if (page != null) {
            fragment.arguments = Bundle().apply { putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, page) }
        }
        activity.supportFragmentManager.beginTransaction().add(fragment, null).commitNow()
        return fragment
    }

    private fun offered(type: String?) = TranscodeFormats.offered(ServerProfile(type = type))

    private fun ListPreference.values(): List<String> = entryValues.map { it.toString() }

    private fun ListPreference.titles(): List<String> = entries.map { it.toString() }

    @Test
    fun theThreeKeysAreTheOnesOfTheSettings() {
        assertEquals(keys, TranscodeFormatLists.keys())
    }

    @Test
    fun filterKeepsTheOfferedPositionsInOrder() {
        val titles: Array<CharSequence> = arrayOf("Direct play", "Opus", "AAC", "Mp3", "Flac")
        val values: Array<CharSequence> = arrayOf("raw", "opus", "aac", "mp3", "flac")

        val (entries, entryValues) = TranscodeFormatLists.filter(titles, values, setOf("raw", "mp3", "opus"))

        assertEquals(listOf("Direct play", "Opus", "Mp3"), entries.map { it.toString() })
        assertEquals(listOf("raw", "opus", "mp3"), entryValues.map { it.toString() })
        // Nothing offered is nothing listed; everything offered is the list as it is.
        assertEquals(emptyList<CharSequence>(), TranscodeFormatLists.filter(titles, values, emptySet()).first)
        assertEquals(values.map { it.toString() }, TranscodeFormatLists.filter(titles, values, TranscodeFormats.ALL.toSet()).second.map { it.toString() })
    }

    @Test
    fun eachServerTypeSeesItsFormatsInEveryList() {
        val expected = mapOf(
            "navidrome" to listOf("raw", "opus", "aac", "mp3"),
            "gonic" to listOf("raw", "opus", "mp3"),
            "lms" to listOf("raw", "opus", "mp3"),
            "ampache" to listOf("raw", "mp3"),
            "nextcloud music" to listOf("raw", "opus", "aac", "mp3"),
            "airsonic-advanced" to listOf("raw", "opus", "aac", "mp3", "flac"),
        )
        for ((type, formats) in expected) {
            val streaming = host("page_streaming").preferenceScreen
            val downloads = host("page_downloads").preferenceScreen
            TranscodeFormatLists.apply(streaming, offered(type))
            TranscodeFormatLists.apply(downloads, offered(type))
            for (key in listOf("audio_transcode_format_wifi", "audio_transcode_format_mobile")) {
                assertEquals("$key on $type", formats, streaming.findPreference<ListPreference>(key)!!.values())
            }
            assertEquals("download list on $type", formats, downloads.findPreference<ListPreference>("audio_transcode_format_download")!!.values())
        }
    }

    @Test
    fun theEntriesAreTheTitlesOfTheirValues() {
        val screen = host(null).preferenceScreen
        TranscodeFormatLists.apply(screen, offered("gonic"))

        assertEquals(listOf("Original", "Opus", "Mp3"), screen.findPreference<ListPreference>("audio_transcode_format_wifi")!!.titles())
        assertEquals(listOf("Original", "Opus", "Mp3"), screen.findPreference<ListPreference>("audio_transcode_format_mobile")!!.titles())
        // All three lists call the unchanged file "Original".
        assertEquals(listOf("Original", "Opus", "Mp3"), screen.findPreference<ListPreference>("audio_transcode_format_download")!!.titles())
    }

    @Test
    fun theMainListHoldsTheThreeListsToo() {
        val screen = host(null).preferenceScreen
        TranscodeFormatLists.apply(screen, offered("lms"))

        for (key in keys) {
            assertEquals(key, listOf("raw", "opus", "mp3"), screen.findPreference<ListPreference>(key)!!.values())
        }
    }

    @Test
    fun aStoredValueTheServerDoesNotProduceIsNotRewrittenAndTheSummaryShowsTheOriginalFile() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putString("audio_transcode_format_wifi", "flac").putString("audio_transcode_format_download", "aac").commit()
        val streaming = host("page_streaming").preferenceScreen
        val downloads = host("page_downloads").preferenceScreen

        TranscodeFormatLists.apply(streaming, offered("lms"))
        TranscodeFormatLists.apply(downloads, offered("gonic"))

        val wifi = streaming.findPreference<ListPreference>("audio_transcode_format_wifi")!!
        assertEquals("Original", wifi.summary.toString())
        assertEquals("the preference still holds the stored value", "flac", wifi.value)
        assertEquals("the dialog marks no entry", -1, wifi.findIndexOfValue(wifi.value))
        assertEquals("flac", prefs.getString("audio_transcode_format_wifi", null))

        val download = downloads.findPreference<ListPreference>("audio_transcode_format_download")!!
        assertEquals("Original", download.summary.toString())
        assertEquals("aac", download.value)
        assertEquals("aac", prefs.getString("audio_transcode_format_download", null))
    }

    @Test
    fun aStoredValueTheServerProducesShowsItsOwnEntry() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putString("audio_transcode_format_wifi", "opus").putString("audio_transcode_format_mobile", "mp3").commit()
        val streaming = host("page_streaming").preferenceScreen

        TranscodeFormatLists.apply(streaming, offered("lms"))

        val wifi = streaming.findPreference<ListPreference>("audio_transcode_format_wifi")!!
        assertEquals("Opus", wifi.summary.toString())
        assertEquals(1, wifi.findIndexOfValue(wifi.value))
        assertEquals("Mp3", streaming.findPreference<ListPreference>("audio_transcode_format_mobile")!!.summary.toString())
    }

    @Test
    fun anUnknownServerKeepsEveryEntryAndTheUsualSummary() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putString("audio_transcode_format_wifi", "flac").commit()
        val streaming = host("page_streaming").preferenceScreen

        TranscodeFormatLists.apply(streaming, offered(null))

        val wifi = streaming.findPreference<ListPreference>("audio_transcode_format_wifi")!!
        assertEquals(listOf("raw", "opus", "aac", "mp3", "flac"), wifi.values())
        assertEquals("Flac", wifi.summary.toString())
    }

    @Test
    fun theListsAreRebuiltForAnotherServerNotNarrowedFurther() {
        val screen = host("page_streaming").preferenceScreen

        TranscodeFormatLists.apply(screen, offered("ampache"))
        assertEquals(listOf("raw", "mp3"), screen.findPreference<ListPreference>("audio_transcode_format_wifi")!!.values())

        TranscodeFormatLists.apply(screen, offered("navidrome"))
        assertEquals(listOf("raw", "opus", "aac", "mp3"), screen.findPreference<ListPreference>("audio_transcode_format_wifi")!!.values())

        TranscodeFormatLists.apply(screen, offered(null))
        assertEquals(listOf("raw", "opus", "aac", "mp3", "flac"), screen.findPreference<ListPreference>("audio_transcode_format_wifi")!!.values())
    }

    @Test
    fun anOfferedSetThatHoldsAFormatNoListHasChangesNothingElse() {
        val screen = host("page_streaming").preferenceScreen

        TranscodeFormatLists.apply(screen, setOf("raw", "mp3", "wav"))

        assertEquals(listOf("raw", "mp3"), screen.findPreference<ListPreference>("audio_transcode_format_wifi")!!.values())
    }

    /** F-033: the bitrate ceiling is not used with "Original", and the row says so. */
    @Test
    fun theBitrateRowsAreOffWhileTheFormatIsOriginal() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putString("audio_transcode_format_wifi", "raw").putString("audio_transcode_format_mobile", "mp3")
            .putString("max_bitrate_mobile", "128").commit()
        val streaming = host("page_streaming").preferenceScreen

        TranscodeFormatLists.apply(streaming, offered("navidrome"))

        val wifi = streaming.findPreference<ListPreference>("max_bitrate_wifi")!!
        assertEquals(false, wifi.isEnabled)
        assertEquals("Not used with Original", wifi.summary.toString())
        val mobile = streaming.findPreference<ListPreference>("max_bitrate_mobile")!!
        assertEquals(true, mobile.isEnabled)
        assertEquals("128", mobile.value)
    }

    @Test
    fun theBitrateRowComesBackWhenTheFormatChanges() {
        val streaming = host("page_streaming").preferenceScreen
        TranscodeFormatLists.apply(streaming, offered("navidrome"))
        val wifiFormat = streaming.findPreference<ListPreference>("audio_transcode_format_wifi")!!
        val wifiBitrate = streaming.findPreference<ListPreference>("max_bitrate_wifi")!!
        assertEquals(false, wifiBitrate.isEnabled)

        wifiFormat.callChangeListener("mp3")
        assertEquals(true, wifiBitrate.isEnabled)
        assertTrue(wifiBitrate.summary.toString() != "Not used with Original")

        wifiFormat.callChangeListener("raw")
        assertEquals(false, wifiBitrate.isEnabled)
    }

    @Test
    fun aStoredFormatTheServerDoesNotProduceCountsAsOriginal() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString("audio_transcode_format_wifi", "flac").commit()
        val streaming = host("page_streaming").preferenceScreen

        TranscodeFormatLists.apply(streaming, offered("lms"))

        assertEquals(false, streaming.findPreference<ListPreference>("max_bitrate_wifi")!!.isEnabled)
    }

    @Test
    fun theDownloadBitrateFollowsTheDownloadFormat() {
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString("audio_transcode_format_download", "opus").commit()
        val downloads = host("page_downloads").preferenceScreen

        TranscodeFormatLists.apply(downloads, offered("navidrome"))

        val bitrate = downloads.findPreference<ListPreference>("max_bitrate_download")!!
        assertTrue(bitrate.summary.toString() != "Not used with Original")
        downloads.findPreference<ListPreference>("audio_transcode_format_download")!!.callChangeListener("raw")
        assertEquals("Not used with Original", bitrate.summary.toString())
    }

    @Test
    fun aScreenWithoutTheListsIsLeftAlone() {
        val screen = host("page_about").preferenceScreen
        assertTrue(keys.none { screen.findPreference<ListPreference>(it) != null })

        TranscodeFormatLists.apply(screen, offered("lms"))
        TranscodeFormatLists.apply(null, offered("lms"))

        assertNotNull(screen)
    }
}
