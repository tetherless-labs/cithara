package com.gesaracino.cithara.ui.vocabulary

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** One name per action in English and Italian, and counts that follow the number. */
@RunWith(AndroidJUnit4::class)
class ActionVocabularyTest {
    private val resources = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun englishSourceKeepsOldNamesOut() {
        val file = listOf("app/src/main/res/values/strings.xml", "src/main/res/values/strings.xml")
            .map { File(it) }.first { it.exists() }
        val values = Regex("<string[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
            .findAll(file.readText()).map { it.groupValues[1] }.toList()
        listOf("Add to faves", "Play shuffle", "Download all", "Remove all").forEach { old ->
            assertFalse("\"$old\" is back in values/strings.xml", values.any { it.contains(old) })
        }
    }

    @Test
    fun englishActions() {
        assertEquals("Shuffle", resources.getString(R.string.menu_play_shuffle_button))
        assertEquals("Download", resources.getString(R.string.menu_download_all_button))
        assertEquals("Remove download", resources.getString(R.string.song_bottom_sheet_remove))
        assertEquals("Pin to Home", resources.getString(R.string.menu_pin_button))
        assertEquals("Unpin from Home", resources.getString(R.string.menu_unpin_button))
        assertEquals("Edit songs", resources.getString(R.string.menu_edit_playlist_button))
        assertEquals("Rename", resources.getString(R.string.menu_edit_playlist_details_button))
    }

    @Test
    @Config(qualifiers = "it")
    fun italianActions() {
        assertEquals("Riproduzione casuale", resources.getString(R.string.menu_play_shuffle_button))
        assertEquals("Scarica", resources.getString(R.string.menu_download_all_button))
        assertEquals("Rimuovi download", resources.getString(R.string.song_bottom_sheet_remove))
        assertEquals("Fissa nella Home", resources.getString(R.string.menu_pin_button))
        assertEquals("Togli dalla Home", resources.getString(R.string.menu_unpin_button))
        assertEquals("Modifica brani", resources.getString(R.string.menu_edit_playlist_button))
        assertEquals("Rinomina", resources.getString(R.string.menu_edit_playlist_details_button))
    }

    @Test
    fun englishPlurals() {
        assertEquals("1 song · 6:22", resources.getQuantityString(R.plurals.playlist_counted_tracks_plural, 1, 1, "6:22"))
        assertEquals("5 songs · 6:22", resources.getQuantityString(R.plurals.playlist_counted_tracks_plural, 5, 5, "6:22"))
        assertEquals("1 song", resources.getQuantityString(R.plurals.album_page_song_count, 1, 1))
        assertEquals("1 minute", resources.getQuantityString(R.plurals.album_page_minute_count, 1, 1))
    }

    @Test
    @Config(qualifiers = "it")
    fun italianPlurals() {
        assertEquals("1 brano · 6:22", resources.getQuantityString(R.plurals.playlist_counted_tracks_plural, 1, 1, "6:22"))
        assertEquals("5 brani · 6:22", resources.getQuantityString(R.plurals.playlist_counted_tracks_plural, 5, 5, "6:22"))
        assertEquals("1 minuto", resources.getQuantityString(R.plurals.album_page_minute_count, 1, 1))
    }

    @Test
    fun permissionsTexts() {
        assertEquals("Used for the playback controls and the progress of your downloads.", resources.getString(R.string.la_perms_notifications_info))
        assertEquals("Needed to reach a server or other devices on your local network.", resources.getString(R.string.la_perms_access_local_network_description))
    }
}
