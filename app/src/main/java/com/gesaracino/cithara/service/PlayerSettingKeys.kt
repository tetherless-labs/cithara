package com.gesaracino.cithara.service

/**
 * Which stored settings the playback service must react to while it runs (REM-023, F-024, F-041, F-042).
 * The keys are the ones of global_preferences.xml, kept as text here because the constants in `Preferences`
 * are private; a test compares them with the XML.
 */
object PlayerSettingKeys {
    /** The two extra buttons of the notification, the lock screen and the car. */
    private val PLAYER_BUTTONS = setOf("custom_command_first_button", "custom_command_second_button")

    /** What the gain applied to the current song depends on. */
    private val GAIN = setOf("replay_gain_mode", "replay_gain_prevent_clipping", "loudness_preamp")

    /** A change of this key needs the notification layout rebuilt now, not at the next song or state change. */
    fun rebuildsPlayerButtons(key: String?): Boolean = key in PLAYER_BUTTONS

    /** A change of this key needs the gain of the current song worked out again now. */
    fun changesGain(key: String?): Boolean = key in GAIN
}
