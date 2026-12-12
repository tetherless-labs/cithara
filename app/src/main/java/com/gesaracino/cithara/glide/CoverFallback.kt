package com.gesaracino.cithara.glide

import com.gesaracino.cithara.util.Preferences

/**
 * Which other sizes of a cover may already be in Glide's disk cache (F-027).
 *
 * The cache key of a cover includes the requested size ([CoverArtCacheKey]), so after the user
 * changes a "Cover size" setting every cover cached at the old size is a miss. Offline, or with
 * Data saver on (cache-only loads), that left placeholders. When the primary request for a cover
 * cannot be served, the loaders try the same cover at these other sizes, from the cache only (they
 * never add network traffic), before showing the placeholder. Nothing stored, downloaded or keyed
 * changes, and a request that succeeds never reaches them.
 */
object CoverFallback {
    /**
     * The sizes the settings offer, `-1` being the original. A test keeps this equal to the
     * `pref_image_size_values` array of `arrays.xml`.
     */
    @JvmField
    val OFFERED_SIZES: List<Int> = listOf(-1, 500, 300)

    /**
     * The sizes to try after [primary] failed: the sizes now configured first (the most likely to
     * hold a cover that was cached before a change), then the offered ones, without repeats and
     * without [primary] itself.
     */
    @JvmStatic
    fun sizesFor(primary: Int, configured: Collection<Int>, offered: Collection<Int>): List<Int> =
        (configured + offered).distinct().filter { it != primary }

    /** [sizesFor] with the three configured sizes read from the settings. */
    @JvmStatic
    fun sizesFor(primary: Int): List<Int> = sizesFor(
        primary,
        listOf(Preferences.getListImageSize(), Preferences.getPageImageSize(), Preferences.getPlayerImageSize()),
        OFFERED_SIZES,
    )

    /** The request URL of [coverArtId] at each of [sizes], built by [urlFor] (same id, only the size differs). */
    @JvmStatic
    fun urlsFor(coverArtId: String, sizes: List<Int>, urlFor: (String, Int) -> String): List<String> =
        sizes.map { urlFor(coverArtId, it) }

    /** The URLs of [coverArtId] at the sizes to try after the one of the settings for [primary] failed. */
    @JvmStatic
    fun fallbackUrls(coverArtId: String, primary: Int): List<String> =
        urlsFor(coverArtId, sizesFor(primary), CustomGlideRequest::createUrl)
}
