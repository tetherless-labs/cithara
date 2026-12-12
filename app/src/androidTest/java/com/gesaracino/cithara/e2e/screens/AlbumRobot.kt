package com.gesaracino.cithara.e2e.screens

import androidx.test.uiautomator.By
import java.util.regex.Pattern

/**
 * The album page (`fragment_album_page`).
 *
 * Handles:
 * - header: `album_name_label`, `album_artist_label`, `album_release_year_label`;
 * - buttons: `album_page_play_button`, `album_page_shuffle_button`, `button_favorite`;
 * - tracks: `song_recycler_view`, a row's `search_result_song_title_text_view` (the row layout
 *   `item_horizontal_track` is shared by every song list), found by text; the row has no id.
 *
 * The page shows its title as soon as the album's record is there and its tracks a moment later:
 * [waitForLoaded] waits for both. Track titles are the dataset's; a multi-disc album shows its disc
 * headings between the rows, which this robot ignores.
 */
internal class AlbumRobot {
    /**
     * Waits for the page of the album with this title: the title, the Play button and at least one
     * track. With [title] null, for whichever album is open.
     */
    fun waitForLoaded(title: String? = null): AlbumRobot {
        val label = if (title == null) Ui.id("album_name_label") else Ui.id("album_name_label", title)
        val what = "the album page${title?.let { " of \"$it\"" }.orEmpty()}"
        try {
            Ui.await(what, label)
        } catch (e: AssertionError) {
            // What the screen shows says whether another page opened, the page is scrolled, or the app is on another screen.
            val shown = Ui.textsOf(By.pkg(Ui.packageName).text(Pattern.compile(".+"))).take(SHOWN_ON_FAILURE)
            Ui.fail("${e.message.orEmpty().substringBefore(" (app in front")}; the screen shows $shown")
        }
        Ui.await("the Play button of the album page", Ui.id("album_page_play_button"))
        Ui.await("the tracks of the album", Ui.id("search_result_song_title_text_view"))
        return this
    }

    /** True when an album page is on screen. */
    fun isShown(): Boolean = Ui.isShown(Ui.id("album_page_play_button"))

    /** The album's title as the page shows it. */
    fun title(): String = Ui.textOf("the album title", Ui.id("album_name_label"))

    /** The album artist line. */
    fun artist(): String = Ui.textOf("the album artist", Ui.id("album_artist_label"))

    /** The titles of the track rows on screen, in order (the whole list for a short album). */
    fun visibleTrackTitles(): List<String> = Ui.textsOf(Ui.id("search_result_song_title_text_view"))

    /** Waits for a track row with this title and returns once it is on screen (scrolls to it). */
    fun waitForTrack(title: String): AlbumRobot {
        Ui.scrollTo("the track \"$title\"", Ui.id("song_recycler_view"), Ui.id("search_result_song_title_text_view", title))
        return this
    }

    /** Taps "Play": the whole album is queued from its first track. */
    fun play(): AlbumRobot {
        Ui.tap("the Play button of the album page", Ui.id("album_page_play_button"))
        return this
    }

    /** Taps "Shuffle". */
    fun shuffle(): AlbumRobot {
        Ui.tap("the Shuffle button of the album page", Ui.id("album_page_shuffle_button"))
        return this
    }

    /** Taps a track's row: the album is queued and playback starts from that track. */
    fun playTrack(title: String): AlbumRobot {
        waitForTrack(title)
        Ui.tap("the track \"$title\"", Ui.id("search_result_song_title_text_view", title))
        return this
    }

    /** Taps the heart of the album page (it toggles the album's favourite state). */
    fun toggleFavorite(): AlbumRobot {
        Ui.tap("the favourite button of the album page", Ui.id("button_favorite"))
        return this
    }

    /** Taps the album artist line, which opens the artist page. */
    fun openArtist(): ArtistRobot {
        Ui.tap("the artist line of the album page", Ui.id("album_artist_label"))
        return ArtistRobot().waitForLoaded()
    }

    /** Goes back one screen. */
    fun back() {
        Ui.back()
    }

    private companion object {
        const val SHOWN_ON_FAILURE = 12
    }
}
