package com.gesaracino.cithara.ui.settings

import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsVisibilityTest {
    private val off = SettingsVisibilityState(
        selectedEqualizer = 0, serverLogEnabled = false, lanRemoteEnabled = false,
        musicFolderCount = 1, libraryFilterActive = false,
    )

    @Test
    fun equalizerRowsFollowTheChosenEqualizer() {
        for (eq in 0..3) {
            val state = off.copy(selectedEqualizer = eq)
            assertEquals(eq == 1, SettingsVisibility.isVisible("builtin_equalizer", state))
            assertEquals(eq == 2, SettingsVisibility.isVisible("system_equalizer", state))
            assertEquals(eq == 3, SettingsVisibility.isVisible("parametric_eq_import", state))
        }
        assertEquals(R.string.settings_search_shown_eq_builtin, SettingsVisibility.hiddenReason("builtin_equalizer", off))
        assertEquals(R.string.settings_search_shown_eq_external, SettingsVisibility.hiddenReason("system_equalizer", off))
        assertEquals(R.string.settings_search_shown_eq_parametric, SettingsVisibility.hiddenReason("parametric_eq_import", off))
        assertEquals("selected_equalizer", SettingsVisibility.hiddenRule("parametric_eq_import", off)?.controllingKey)
        assertNull(SettingsVisibility.hiddenReason("parametric_eq_import", off.copy(selectedEqualizer = 3)))
    }

    @Test
    fun serverLogRowsFollowTheLogSwitch() {
        for (key in listOf("server_log_export", "server_log_clear")) {
            assertFalse(SettingsVisibility.isVisible(key, off))
            assertEquals(R.string.settings_search_shown_server_log, SettingsVisibility.hiddenReason(key, off))
            assertEquals("server_log_enabled", SettingsVisibility.hiddenRule(key, off)?.controllingKey)
            assertTrue(SettingsVisibility.isVisible(key, off.copy(serverLogEnabled = true)))
            assertNull(SettingsVisibility.hiddenReason(key, off.copy(serverLogEnabled = true)))
        }
    }

    @Test
    fun lanPlaybackFollowsTheRemotePlayerSwitch() {
        assertFalse(SettingsVisibility.isVisible("lan_playback", off))
        assertEquals(R.string.settings_search_shown_remote_player, SettingsVisibility.hiddenReason("lan_playback", off))
        assertEquals("lan_remote_enabled", SettingsVisibility.hiddenRule("lan_playback", off)?.controllingKey)
        assertTrue(SettingsVisibility.isVisible("lan_playback", off.copy(lanRemoteEnabled = true)))
    }

    @Test
    fun theLibraryShowsWithSeveralLibrariesAnActiveFilterOrAnUnknownCount() {
        val key = "active_music_folder_id"
        assertFalse(SettingsVisibility.isVisible(key, off))
        assertFalse(SettingsVisibility.isVisible(key, off.copy(musicFolderCount = 0)))
        assertEquals(R.string.settings_search_shown_music_library, SettingsVisibility.hiddenReason(key, off))
        // No other row to point at: the page itself opens.
        assertNull(SettingsVisibility.hiddenRule(key, off)?.controllingKey)
        assertTrue(SettingsVisibility.isVisible(key, off.copy(musicFolderCount = 2)))
        assertTrue(SettingsVisibility.isVisible(key, off.copy(libraryFilterActive = true)))
        assertTrue(SettingsVisibility.isVisible(key, off.copy(musicFolderCount = null)))
    }

    @Test
    fun anyOtherRowIsAlwaysVisible() {
        assertTrue(SettingsVisibility.isVisible("download_wifi_only", off))
        assertNull(SettingsVisibility.hiddenRule("download_wifi_only", off))
    }
}
