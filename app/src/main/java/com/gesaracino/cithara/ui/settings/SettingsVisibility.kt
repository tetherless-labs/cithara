package com.gesaracino.cithara.ui.settings

import com.gesaracino.cithara.R

/** What the rows that show only in some cases depend on. Plain values, so the rules run without Android. */
data class SettingsVisibilityState(
    /** The value of "Select an equalizer to use": 0 off, 1 built-in, 2 external, 3 parametric. */
    val selectedEqualizer: Int,
    val serverLogEnabled: Boolean,
    val lanRemoteEnabled: Boolean,
    /** How many libraries the server has; null while that is not known (not answered yet, or never). */
    val musicFolderCount: Int?,
    /** A library is chosen, which keeps its row visible so the choice can be cleared. */
    val libraryFilterActive: Boolean,
)

/** Why a row is hidden now, and the row that controls it: the one a search result points at instead. */
data class HiddenRule(val reason: Int, val controllingKey: String?)

/**
 * The rows that show only in some cases, in one place: the Settings page hides them with
 * [isVisible] and the search says why a result is hidden with [hiddenRule], so they cannot disagree.
 */
object SettingsVisibility {
    private const val EQUALIZER_BUILTIN = 1
    private const val EQUALIZER_PARAMETRIC = 3

    const val SELECTED_EQUALIZER = "selected_equalizer"
    const val BUILTIN_EQUALIZER = "builtin_equalizer"
    const val SYSTEM_EQUALIZER = "system_equalizer"
    const val PARAMETRIC_EQ_IMPORT = "parametric_eq_import"
    const val SERVER_LOG_ENABLED = "server_log_enabled"
    const val SERVER_LOG_EXPORT = "server_log_export"
    const val SERVER_LOG_CLEAR = "server_log_clear"
    const val LAN_REMOTE_ENABLED = "lan_remote_enabled"
    const val LAN_PLAYBACK = "lan_playback"
    const val ACTIVE_MUSIC_FOLDER_ID = "active_music_folder_id"

    /** False only for a row these rules hide; every other key is visible. */
    @JvmStatic
    fun isVisible(key: String, state: SettingsVisibilityState): Boolean = when (key) {
        BUILTIN_EQUALIZER -> state.selectedEqualizer == EQUALIZER_BUILTIN
        PARAMETRIC_EQ_IMPORT -> state.selectedEqualizer == EQUALIZER_PARAMETRIC
        // Whether the device has an equalizer panel is a separate matter: the row then shows disabled.
        SYSTEM_EQUALIZER -> state.selectedEqualizer == SystemEqualizerRow.EXTERNAL
        SERVER_LOG_EXPORT, SERVER_LOG_CLEAR -> state.serverLogEnabled
        LAN_PLAYBACK -> state.lanRemoteEnabled
        // Shown while the count is unknown, or while a filter is in force: hiding it would remove
        // the only way to clear the filter.
        ACTIVE_MUSIC_FOLDER_ID -> state.musicFolderCount == null || state.musicFolderCount > 1 || state.libraryFilterActive
        else -> true
    }

    /** The string saying when [key] shows, or null when it is visible now. */
    @JvmStatic
    fun hiddenReason(key: String, state: SettingsVisibilityState): Int? = hiddenRule(key, state)?.reason

    /** [hiddenReason] with the row to scroll to instead (null: the page itself); null when [key] is visible. */
    @JvmStatic
    fun hiddenRule(key: String, state: SettingsVisibilityState): HiddenRule? {
        if (isVisible(key, state)) return null
        return when (key) {
            BUILTIN_EQUALIZER -> HiddenRule(R.string.settings_search_shown_eq_builtin, SELECTED_EQUALIZER)
            PARAMETRIC_EQ_IMPORT -> HiddenRule(R.string.settings_search_shown_eq_parametric, SELECTED_EQUALIZER)
            SYSTEM_EQUALIZER -> HiddenRule(R.string.settings_search_shown_eq_external, SELECTED_EQUALIZER)
            SERVER_LOG_EXPORT, SERVER_LOG_CLEAR -> HiddenRule(R.string.settings_search_shown_server_log, SERVER_LOG_ENABLED)
            LAN_PLAYBACK -> HiddenRule(R.string.settings_search_shown_remote_player, LAN_REMOTE_ENABLED)
            ACTIVE_MUSIC_FOLDER_ID -> HiddenRule(R.string.settings_search_shown_music_library, null)
            else -> null
        }
    }
}
