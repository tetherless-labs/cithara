package com.gesaracino.cithara.database.library.entity

import androidx.room.ColumnInfo

/**
 * ReplayGain values of a song. Embedded in [LibrarySongEntity] with the prefix `rg_`; mirrors
 * `ReplayGainInfo` without depending on it.
 */
data class LibraryReplayGain(   // embedded with prefix "rg_"; mirrors ReplayGainInfo without depending on it
    @ColumnInfo(name = "track_gain") val trackGain: Float?,
    @ColumnInfo(name = "album_gain") val albumGain: Float?,
    @ColumnInfo(name = "track_peak") val trackPeak: Float?,
    @ColumnInfo(name = "album_peak") val albumPeak: Float?,
    @ColumnInfo(name = "base_gain") val baseGain: Float?,
    @ColumnInfo(name = "fallback_gain") val fallbackGain: Float?,
)
