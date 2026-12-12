package com.gesaracino.cithara.ui.settings

/** How the "System equalizer" row of Settings > Sound shows. */
enum class SystemEqualizerRowState {
    /** The equalizer choice is not "External": the row is not shown. */
    Hidden,

    /** "External" and the device has an audio-effect panel: the row opens it. */
    Enabled,

    /** "External" but no app on the device handles the panel: shown, greyed out, with the reason. */
    DisabledNoHandler,
}

object SystemEqualizerRow {
    /** The equalizer choice value that means "External" (the system equalizer). */
    const val EXTERNAL = 2

    @JvmStatic
    fun stateFor(selectedEqualizer: Int, hasHandler: Boolean): SystemEqualizerRowState = when {
        selectedEqualizer != EXTERNAL -> SystemEqualizerRowState.Hidden
        hasHandler -> SystemEqualizerRowState.Enabled
        else -> SystemEqualizerRowState.DisabledNoHandler
    }
}
