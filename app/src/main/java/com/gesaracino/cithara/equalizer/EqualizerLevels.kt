package com.gesaracino.cithara.equalizer

/**
 * Band levels come from stored preferences, and a settings backup may carry any whole number of
 * millibels, so a stored level can lie outside what the device's equalizer takes. The system equalizer
 * can throw on such a level, and the band sliders cannot show it.
 */
object EqualizerLevels {
    /** [level] held inside [range] (`[min, max]` as `Equalizer.getBandLevelRange` returns it); unchanged without a usable range. */
    @JvmStatic
    fun clamp(level: Short, range: ShortArray?): Short {
        if (range == null || range.size < 2 || range[0] > range[1]) return level
        return level.coerceIn(range[0], range[1])
    }
}
