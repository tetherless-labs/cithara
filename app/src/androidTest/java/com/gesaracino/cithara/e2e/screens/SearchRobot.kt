package com.gesaracino.cithara.e2e.screens

/** The filter chips of the search results (`fragment_search`), by id. */
internal enum class SearchFilterChip(val id: String) {
    ALL("search_chip_all"),
    SONGS("search_chip_songs"),
    ALBUMS("search_chip_albums"),
    ARTISTS("search_chip_artists"),
    PLAYLISTS("search_chip_playlists"),
}

/**
 * The Search tab (`fragment_search`).
 *
 * Handles:
 * - the bar: `search_bar` (tap to refine a query), `search_view` (the input, with the Material
 *   edit field `open_search_view_edit_text`), the suggestion rows (`search_suggestion_title`);
 * - the chips: `search_chip_all`, `search_chip_songs`, `search_chip_albums`, `search_chip_artists`,
 *   `search_chip_playlists`;
 * - the results, found by text inside `search_result_nested_scroll_view`: a song's
 *   `search_result_song_title_text_view`, an album's `album_title_text_view`, an artist's
 *   `artist_name_text_view`, a playlist's `playlist_title_text_view`; `search_no_results_text`
 *   when nothing matches; `search_error_message` when the search failed.
 *
 * The query is typed in the field and submitted with the keyboard's action, as a user does; the
 * suggestions that show while typing are not what the robot waits for. Titles and names are the
 * dataset's, with their accents, scripts and reserved characters.
 */
internal class SearchRobot {
    private val field get() = Ui.id("open_search_view_edit_text")
    private val results get() = Ui.id("search_result_nested_scroll_view")

    /** Taps the Search tab and waits for the bar. */
    fun open(): SearchRobot {
        BottomBar.select(Tab.SEARCH)
        return waitForLoaded()
    }

    /** Waits for the Search screen (its bar or its input). */
    fun waitForLoaded(): SearchRobot {
        Ui.awaitAny("the Search tab", Ui.id("search_bar"), Ui.id("search_view"))
        return this
    }

    /** True when the Search screen is on screen. */
    fun isShown(): Boolean = Ui.isShown(Ui.id("search_bar")) || Ui.isShown(Ui.id("search_view"))

    /**
     * Types [query] and submits it. The input opens by itself when the tab opens; when it is closed
     * (after a search) a tap on the bar opens it. The query is not put in a message.
     */
    fun search(query: String): SearchRobot {
        waitForLoaded()
        if (!Ui.appears(field)) Ui.tap("the search bar", Ui.id("search_bar"))
        Ui.type("the search field", field, query)
        Ui.device.pressEnter()
        // The input closes and the results page shows: its chips are the sign.
        Ui.await("the results of the search", Ui.id("search_chips_scroll"))
        return this
    }

    /** Selects a filter chip. */
    fun selectFilter(chip: SearchFilterChip): SearchRobot {
        Ui.tap("the ${chip.name} filter", Ui.id(chip.id))
        Ui.until("the ${chip.name} filter to be selected") { Ui.isChecked("the ${chip.name} filter", Ui.id(chip.id), Ui.GLANCE_TIMEOUT_MS) }
        return this
    }

    // ---- Results

    /** Waits for a song row with this title (scrolls the results to it). */
    fun waitForTrack(title: String): SearchRobot {
        scrollToResult("the song \"$title\" in the results", Ui.id("search_result_song_title_text_view", title))
        return this
    }

    /** Waits for an album row with this title. */
    fun waitForAlbum(title: String): SearchRobot {
        scrollToResult("the album \"$title\" in the results", Ui.id("album_title_text_view", title))
        return this
    }

    /** Waits for an artist row with this name. */
    fun waitForArtist(name: String): SearchRobot {
        scrollToResult("the artist \"$name\" in the results", Ui.id("artist_name_text_view", name))
        return this
    }

    /**
     * Scrolls the results to [target]. The results page (its chips) shows before the server's answer is drawn, and a list that
     * is still empty "ends" at once for the scrolling, so a look that found nothing is made again after a pause until
     * [RESULTS_PATIENCE_MS] have passed (Navidrome, API 24, 2026-11-26: "not in the list (scrolled to both ends)" with the
     * search answered a moment later). When it never shows, the failure names what the screen showed.
     */
    private fun scrollToResult(what: String, target: androidx.test.uiautomator.BySelector) {
        val deadline = android.os.SystemClock.elapsedRealtime() + RESULTS_PATIENCE_MS
        while (true) {
            try {
                Ui.scrollTo(what, results, target)
                return
            } catch (e: AssertionError) {
                if (android.os.SystemClock.elapsedRealtime() > deadline) {
                    val shown = Ui.textsOf(androidx.test.uiautomator.By.pkg(Ui.packageName).text(java.util.regex.Pattern.compile(".+"))).take(10)
                    throw AssertionError("${e.message}; after ${RESULTS_PATIENCE_MS / 1000} s of looking the screen shows $shown", e)
                }
                android.os.SystemClock.sleep(1_500)
            }
        }
    }

    /** Waits for the "no results" message. */
    fun waitForNoResults(): SearchRobot {
        Ui.await("the no results message", Ui.id("search_no_results_text"))
        return this
    }

    /** True when the search ended in its error message (the server could not be asked). */
    fun hasError(): Boolean = Ui.isShown(Ui.id("search_error_message"))

    /** The titles of the song rows on screen now. */
    fun visibleTrackTitles(): List<String> = Ui.textsOf(Ui.id("search_result_song_title_text_view"))

    /** Taps a song row: the songs found are queued from this one. */
    fun playTrack(title: String): SearchRobot {
        waitForTrack(title)
        Ui.tap("the song \"$title\"", Ui.id("search_result_song_title_text_view", title))
        return this
    }

    /** Opens the album with this title from the results. */
    fun openAlbum(title: String): AlbumRobot {
        waitForAlbum(title)
        Ui.tap("the album \"$title\"", Ui.id("album_title_text_view", title))
        return AlbumRobot().waitForLoaded(title)
    }

    /** Opens the artist with this name from the results. */
    fun openArtist(name: String): ArtistRobot {
        waitForArtist(name)
        Ui.tap("the artist \"$name\"", Ui.id("artist_name_text_view", name))
        return ArtistRobot().waitForLoaded()
    }

    /** Opens the playlist with this name from the results. */
    fun openPlaylist(name: String): PlaylistRobot {
        Ui.scrollTo("the playlist \"$name\" in the results", results, Ui.id("playlist_title_text_view", name))
        Ui.tap("the playlist \"$name\"", Ui.id("playlist_title_text_view", name))
        return PlaylistRobot().waitForPage(name)
    }

    private companion object {
        const val RESULTS_PATIENCE_MS = 12_000L
    }
}
