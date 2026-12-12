package com.gesaracino.cithara.e2e.screens

import androidx.test.uiautomator.BySelector

/**
 * The Library tab (`fragment_library`) and the catalogues it opens (albums, artists, genres,
 * playlists). Home and the artist page are in `HomeAndArtistRobots.kt`; the album page is
 * [AlbumRobot]; the playlist catalogue and playlist page are [PlaylistRobot].
 *
 * Handles:
 * - the page: `library_linear_layout_container` (inside `fragment_library_nested_scroll_view`);
 * - the sections' "see all" chevrons: `album_catalogue_text_view_clickable`,
 *   `artist_catalogue_text_view_clickable`, `genre_catalogue_text_view_clickable`,
 *   `playlist_catalogue_text_view_clickable`;
 * - the rows of the tab: an album card's `album_name_label`, an artist card's `artist_name_label`
 *   (in `album_recycler_view` and `artist_recycler_view`), found by text;
 * - the catalogues: `album_catalogue_recycler_view` (rows' `album_name_label`),
 *   `artist_catalogue_recycler_view` (rows' `artist_name_label`), `album_catalogue_count_text_view`.
 *
 * **Rows are in random order** on the Library tab and have no id: a row is looked for by its text on
 * every call, never by position. A title that is not among the tab's rows is looked for in the
 * catalogue, which lists every album or artist the app has.
 */
internal class LibraryRobot {
    /** Taps the Library tab and waits for it to show. */
    fun open(): LibraryRobot {
        BottomBar.select(Tab.LIBRARY)
        return waitForLoaded()
    }

    /** Waits for the Library page. */
    fun waitForLoaded(): LibraryRobot {
        Ui.await("the Library tab", Ui.id("library_linear_layout_container"))
        return this
    }

    /** True when the Library tab is on screen. */
    fun isShown(): Boolean = Ui.isShown(Ui.id("library_linear_layout_container"))

    /** Waits for the tab to show at least one album card (the library is synced and not empty). */
    fun waitForAlbumRows(): LibraryRobot {
        try {
            Ui.await("an album on the Library tab", Ui.id("album_name_label"))
        } catch (e: AssertionError) {
            // What the tab shows says whether the Albums section is empty, below the fold (API 24 shows only what is on screen) or absent.
            val shown = Ui.textsOf(androidx.test.uiautomator.By.pkg(Ui.packageName).text(java.util.regex.Pattern.compile(".+"))).take(SHOWN_ON_FAILURE)
            Ui.fail("${e.message.orEmpty().substringBefore(" (app in front")}; the screen shows $shown")
        }
        return this
    }

    // ---- The catalogues

    /** Opens "Albums, see all" and waits for the catalogue. */
    fun openAlbumCatalogue(): LibraryRobot {
        openSeeAll("album_catalogue_text_view_clickable", "album_catalogue_recycler_view", "the album catalogue")
        return this
    }

    /** Opens "Artists, see all" and waits for the catalogue. */
    fun openArtistCatalogue(): LibraryRobot {
        openSeeAll("artist_catalogue_text_view_clickable", "artist_catalogue_recycler_view", "the artist catalogue")
        return this
    }

    /** Opens "Genres, see all" and waits for the catalogue. */
    fun openGenreCatalogue(): LibraryRobot {
        openSeeAll("genre_catalogue_text_view_clickable", null, "the genre catalogue")
        return this
    }

    /** Opens "Playlists, see all" and returns the playlist robot, on the catalogue. */
    fun openPlaylistCatalogue(): PlaylistRobot {
        openSeeAll("playlist_catalogue_text_view_clickable", null, "the playlist catalogue")
        return PlaylistRobot().waitForCatalogue()
    }

    private fun openSeeAll(chevron: String, list: String?, what: String) {
        waitForLoaded()
        // A section shows when its data has loaded (the playlist section only when there is a playlist): look until it is there.
        Ui.until("the see all button of $what", Ui.SCREEN_TIMEOUT_MS) {
            runCatching { Ui.scrollTo("the see all button of $what", Ui.id("fragment_library_nested_scroll_view"), Ui.id(chevron), SECTION_SCROLL_MS) }.isSuccess
        }
        Ui.tap("the see all button of $what", Ui.id(chevron))
        if (list != null) Ui.await(what, Ui.id(list))
    }

    // ---- Albums and artists

    /**
     * Opens the album with this title (a dataset title) and returns the album robot, on its page.
     * Uses the album's card on the Library tab when it is on screen, and the album catalogue
     * otherwise (the tab holds only some albums, in random order). Starts on the Library tab.
     */
    fun openAlbum(title: String): AlbumRobot {
        waitForLoaded()
        val card = Ui.id("album_name_label", title)
        if (!Ui.appears(card)) {
            openAlbumCatalogue()
            Ui.scrollTo("the album \"$title\" in the catalogue", Ui.id("album_catalogue_recycler_view"), card)
        }
        Ui.tap("the album \"$title\"", card)
        return AlbumRobot().waitForLoaded(title)
    }

    /**
     * Opens the artist with this name (a dataset name) and returns the artist robot, on its page,
     * the same way as [openAlbum].
     */
    fun openArtist(name: String): ArtistRobot {
        waitForLoaded()
        // An album card on the tab carries an artist_name_label too (its artist): the artist's card is the one inside the artist list.
        val card: BySelector = Ui.id("artist_name_label", name)
        val onTab = Ui.appears(Ui.id("artist_recycler_view")) && runCatching {
            Ui.until("the artist \"$name\" on the tab", Ui.GLANCE_TIMEOUT_MS) { artistCardOnTab(card) != null }
        }.isSuccess
        if (onTab) {
            Ui.tap("the artist \"$name\"", Ui.id("artist_recycler_view"), card)
        } else {
            openArtistCatalogue()
            Ui.scrollTo("the artist \"$name\" in the catalogue", Ui.id("artist_catalogue_recycler_view"), card)
            Ui.tap("the artist \"$name\"", card)
        }
        return ArtistRobot().waitForLoaded()
    }

    private fun artistCardOnTab(card: BySelector) = Ui.device.findObject(Ui.id("artist_recycler_view"))?.findObject(card)

    private companion object {
        const val SECTION_SCROLL_MS = 8_000L
        const val SHOWN_ON_FAILURE = 14
    }

    /** Goes back one screen (from a catalogue to the tab). */
    fun back(): LibraryRobot {
        Ui.back()
        return waitForLoaded()
    }
}
