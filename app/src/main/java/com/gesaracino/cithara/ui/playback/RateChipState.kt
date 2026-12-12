package com.gesaracino.cithara.ui.playback

/**
 * What the Rate chip of the full player shows: "Rate" while the song has no stars, "★ 4" once it has.
 * The stars come from the server as 1..5; null, 0 or anything out of that range counts as "not rated".
 */
object RateChipState {
    /** The stars to show, or null when the song is not rated. */
    @JvmStatic
    fun stars(rating: Int?): Int? = rating?.takeIf { it in 1..5 }

    /** [rateLabel] ("Rate") for an unrated song, otherwise [ratedFormat] (a `%1$d` format) filled with the stars. */
    @JvmStatic
    fun label(rating: Int?, rateLabel: String, ratedFormat: String): String =
        stars(rating)?.let { ratedFormat.format(it) } ?: rateLabel
}
