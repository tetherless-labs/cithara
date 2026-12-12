package com.gesaracino.cithara.model

import android.content.Context
import androidx.annotation.StringRes
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.Constants

/**
 * The name of a Home section in the language the app shows now.
 *
 * The saved layout also holds a title for each section, but that is the text of the language that
 * was active when the layout was saved, so it goes stale after a language change. The title is
 * therefore looked up from the section id each time it is drawn; the stored one is only the
 * fallback for an id this version does not know.
 */
object HomeSectorTitles {
    private val TITLES = mapOf(
        Constants.HOME_SECTOR_DISCOVERY to R.string.home_title_discovery,
        Constants.HOME_SECTOR_CONTINUE_LISTENING to R.string.home_title_continue_listening,
        Constants.HOME_SECTOR_MADE_FOR_YOU to R.string.home_title_made_for_you,
        Constants.HOME_SECTOR_BEST_OF to R.string.home_title_best_of,
        Constants.HOME_SECTOR_TOP_SONGS to R.string.home_title_top_songs,
        Constants.HOME_SECTOR_STARRED_TRACKS to R.string.home_title_starred_tracks,
        Constants.HOME_SECTOR_STARRED_ALBUMS to R.string.home_title_starred_albums,
        Constants.HOME_SECTOR_STARRED_ARTISTS to R.string.home_title_starred_artists,
        Constants.HOME_SECTOR_NEW_RELEASES to R.string.home_title_new_releases,
        Constants.HOME_SECTOR_FLASHBACK to R.string.home_title_flashback,
        Constants.HOME_SECTOR_MOST_PLAYED to R.string.home_title_most_played,
        Constants.HOME_SECTOR_LAST_PLAYED to R.string.home_title_last_played,
        Constants.HOME_SECTOR_RECENTLY_ADDED to R.string.home_title_recently_added,
        Constants.HOME_SECTOR_PINNED_PLAYLISTS to R.string.home_title_pinned_playlists,
        Constants.HOME_SECTOR_SHARED to R.string.home_title_shares,
    )

    /** The string resource naming the section [id], or null for an id this version does not know. */
    @JvmStatic
    @StringRes
    fun titleRes(id: String?): Int? = TITLES[id]

    /** The title of [sector] from resources, or its stored title when its id is unknown. */
    @JvmStatic
    fun title(context: Context, sector: HomeSector): String {
        val res = titleRes(sector.id) ?: return sector.sectorTitle
        return context.getString(res)
    }
}
