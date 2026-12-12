package com.gesaracino.cithara.e2e.screens

import com.gesaracino.cithara.R

/**
 * The playlists: the catalogue (`fragment_playlist_catalogue`) and a playlist's page
 * (`fragment_playlist_page`). The catalogue is reached from the Library tab
 * ([LibraryRobot.openPlaylistCatalogue]), from Home's "see all" or from a search; the robot starts
 * where the catalogue is already open.
 *
 * Handles:
 * - catalogue: `playlist_catalogue_controls` (always there), `playlist_catalogue_count_text_view`
 *   (shown once the list is loaded), `playlist_catalogue_recycler_view` with a row's
 *   `playlist_title_text_view` (found by text), `playlist_catalogue_empty_layout` (no playlist);
 * - page: `playlist_name_label`, `playlist_song_count_label`, `playlist_page_play_button`,
 *   `playlist_page_shuffle_button`, `song_recycler_view` with a track's
 *   `search_result_song_title_text_view` (found by text), `playlist_tracks_message_text_view` (the
 *   line that replaces the songs: no songs, offline, not updated) and `playlist_tracks_notice_text_view`.
 *
 * Playlist names are the dataset's (`pl-*`), with their reserved characters. Which playlists a
 * server has depends on the server (smart playlists are Navidrome's): a test passes the name it
 * expects.
 */
internal class PlaylistRobot {
    // ---- The catalogue

    /** Waits for the playlist catalogue (its bar of controls; the list may still be loading). */
    fun waitForCatalogue(): PlaylistRobot {
        Ui.await("the playlist catalogue", Ui.id("playlist_catalogue_controls"))
        return this
    }

    /** True when the playlist catalogue is on screen. */
    fun isCatalogueShown(): Boolean = Ui.isShown(Ui.id("playlist_catalogue_controls"))

    /** Waits until the catalogue has loaded: it shows its count, or its message for an empty list. */
    fun waitForLoaded(): PlaylistRobot {
        waitForCatalogue()
        Ui.awaitAny("the playlists to load", Ui.id("playlist_catalogue_count_text_view"), Ui.id("playlist_catalogue_empty_layout"))
        return this
    }

    /** True when the catalogue shows its empty-list message. */
    fun isCatalogueEmpty(): Boolean = Ui.isShown(Ui.id("playlist_catalogue_empty_layout"))

    /** Scrolls the catalogue until the playlist with this name is on screen. */
    fun waitForPlaylist(name: String): PlaylistRobot {
        Ui.scrollTo("the playlist \"$name\"", Ui.id("playlist_catalogue_recycler_view"), Ui.id("playlist_title_text_view", name))
        return this
    }

    /** True when a row with this name is on screen now. */
    fun isPlaylistShown(name: String): Boolean = Ui.isShown(Ui.id("playlist_title_text_view", name))

    /** Opens the playlist with this name and waits for its page. */
    fun openPlaylist(name: String): PlaylistRobot {
        waitForPlaylist(name)
        Ui.tap("the playlist \"$name\"", Ui.id("playlist_title_text_view", name))
        return waitForPage(name)
    }

    // ---- A playlist's page

    /** Waits for the page of the playlist with this name. */
    fun waitForPage(name: String): PlaylistRobot {
        Ui.await("the page of the playlist \"$name\"", Ui.id("playlist_name_label", name))
        Ui.await("the Play button of the playlist page", Ui.id("playlist_page_play_button"))
        return this
    }

    /** True when the playlist page shows its empty-playlist line ("No songs in this playlist"). */
    fun isPageEmpty(): Boolean =
        Ui.isShown(Ui.id("playlist_tracks_message_text_view", Ui.string(R.string.playlist_page_empty)))

    /** Waits for the first track row of the page. */
    fun waitForTracks(): PlaylistRobot {
        Ui.await("the tracks of the playlist", Ui.id("search_result_song_title_text_view"))
        return this
    }

    /** The titles of the track rows on screen now, in order. */
    fun visibleTrackTitles(): List<String> = Ui.textsOf(Ui.id("search_result_song_title_text_view"))

    /** Taps "Play" on the page. */
    fun play(): PlaylistRobot {
        Ui.tap("the Play button of the playlist page", Ui.id("playlist_page_play_button"))
        return this
    }

    /** Taps "Shuffle" on the page. */
    fun shuffle(): PlaylistRobot {
        Ui.tap("the Shuffle button of the playlist page", Ui.id("playlist_page_shuffle_button"))
        return this
    }

    /** Taps a track row: the playlist is queued from that track. */
    fun playTrack(title: String): PlaylistRobot {
        Ui.scrollTo("the track \"$title\"", Ui.id("song_recycler_view"), Ui.id("search_result_song_title_text_view", title))
        Ui.tap("the track \"$title\"", Ui.id("search_result_song_title_text_view", title))
        return this
    }

    /** Goes back one screen. */
    fun back() {
        Ui.back()
    }
}
