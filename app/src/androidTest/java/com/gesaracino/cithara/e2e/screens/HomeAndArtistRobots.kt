package com.gesaracino.cithara.e2e.screens

import androidx.annotation.StringRes
import androidx.test.uiautomator.By
import com.gesaracino.cithara.R

/**
 * A section of Home's Music tab (`fragment_home_tab_music`), by its title, with the id of its "see
 * all" chevron when it has one.
 */
internal enum class HomeSection(@param:StringRes val title: Int, val seeAllId: String?) {
    DISCOVERY(R.string.home_title_discovery, "discovery_text_view_clickable"),
    CONTINUE_LISTENING(R.string.home_title_continue_listening, null),
    MADE_FOR_YOU(R.string.home_title_made_for_you, null),
    TOP_SONGS(R.string.home_title_top_songs, null),
    STARRED_TRACKS(R.string.home_title_starred_tracks, "starred_tracks_text_view_clickable"),
    STARRED_ALBUMS(R.string.home_title_starred_albums, "starred_albums_text_view_clickable"),
    STARRED_ARTISTS(R.string.home_title_starred_artists, "starred_artists_text_view_clickable"),
    NEW_RELEASES(R.string.home_title_new_releases, null),
    FLASHBACK(R.string.home_title_flashback, null),
    MOST_PLAYED(R.string.home_title_most_played, "most_played_albums_text_view_clickable"),
    LAST_PLAYED(R.string.home_title_last_played, null),
}

/**
 * Home (`fragment_home`, its Music tab).
 *
 * Handles: the page `home_linear_layout_container` inside `fragment_home_nested_scroll_view`; a
 * section by its title text (the title texts of [HomeSection]); the "see all" chevrons by id; an
 * album card's `album_name_label`, found by text.
 *
 * **Never tap a card of the Discovery carousel**: it moves by itself, so a tap lands on a different
 * card than the one that was looked up. This robot has no way to do it; the carousel is only
 * opened as a whole through [openSeeAll] with [HomeSection.DISCOVERY]. Sections other than
 * Discovery hold still, and their cards are found by text.
 *
 * Which sections exist depends on the server and on what was played: a test that needs one waits
 * for it with [waitForSection] or asks [isSectionShown].
 */
internal class HomeRobot {
    /** Taps the Home tab and waits for it to show. */
    fun open(): HomeRobot {
        BottomBar.select(Tab.HOME)
        return waitForLoaded()
    }

    /** Waits for Home's Music tab. */
    fun waitForLoaded(): HomeRobot {
        Ui.await("Home", Ui.id("home_linear_layout_container"))
        return this
    }

    /** True when Home is on screen. */
    fun isShown(): Boolean = Ui.isShown(Ui.id("home_linear_layout_container"))

    /** True when the section's title is on screen now (the page is not scrolled by this call). */
    fun isSectionShown(section: HomeSection): Boolean = Ui.isShown(By.text(Ui.string(section.title)))

    /** Scrolls Home until the section's title is on screen; fails when Home has no such section. */
    fun waitForSection(section: HomeSection): HomeRobot {
        Ui.scrollTo("the Home section ${section.name}", Ui.id("fragment_home_nested_scroll_view"), By.text(Ui.string(section.title)))
        return this
    }

    /** Taps the section's "see all" chevron. Fails for a section that has none. */
    fun openSeeAll(section: HomeSection) {
        val chevron = section.seeAllId ?: Ui.fail("the Home section ${section.name} has no see all button")
        waitForSection(section)
        Ui.scrollTo("the see all button of ${section.name}", Ui.id("fragment_home_nested_scroll_view"), Ui.id(chevron))
        Ui.tap("the see all button of ${section.name}", Ui.id(chevron))
    }

    /**
     * Opens the album with this title from one of Home's album sections (most played, new releases,
     * starred albums...), looking for its card by text. Not for the Discovery carousel.
     */
    fun openAlbum(title: String): AlbumRobot {
        val card = Ui.id("album_name_label", title)
        Ui.scrollTo("the album \"$title\" on Home", Ui.id("fragment_home_nested_scroll_view"), card)
        Ui.tap("the album \"$title\"", card)
        return AlbumRobot().waitForLoaded(title)
    }
}

/**
 * The artist page (`fragment_artist_page`).
 *
 * Handles: `artist_page_play_button`, `artist_page_shuffle_button`, `artist_page_mix_button`,
 * `button_favorite`; the page `fragment_artist_page_nested_scroll_view`; the albums
 * `all_albums_recycler_view` (a card's `album_name_label`, found by text); the top songs
 * `most_streamed_song_recycler_view`; `artist_albums_notice`. The artist's name is in
 * a collapsing toolbar title without an id, so the page is recognised by its Play button.
 */
internal class ArtistRobot {
    /** Waits for an artist page. */
    fun waitForLoaded(): ArtistRobot {
        Ui.await("the artist page", Ui.id("artist_page_play_button"))
        return this
    }

    /** True when an artist page is on screen. */
    fun isShown(): Boolean = Ui.isShown(Ui.id("artist_page_play_button"))

    /** Taps "Play": the artist's songs are queued. */
    fun play(): ArtistRobot {
        Ui.tap("the Play button of the artist page", Ui.id("artist_page_play_button"))
        return this
    }

    /** Taps "Shuffle". */
    fun shuffle(): ArtistRobot {
        Ui.tap("the Shuffle button of the artist page", Ui.id("artist_page_shuffle_button"))
        return this
    }

    /** Taps "Mix" (an instant mix from the artist). */
    fun mix(): ArtistRobot {
        Ui.tap("the Mix button of the artist page", Ui.id("artist_page_mix_button"))
        return this
    }

    /** Scrolls the page until the card of the album with this title is on screen. */
    fun waitForAlbum(title: String): ArtistRobot {
        Ui.scrollTo("the album \"$title\" on the artist page", Ui.id("fragment_artist_page_nested_scroll_view"), Ui.id("album_name_label", title))
        return this
    }

    /** Opens the album with this title from the artist's albums. */
    fun openAlbum(title: String): AlbumRobot {
        waitForAlbum(title)
        Ui.tap("the album \"$title\"", Ui.id("album_name_label", title))
        return AlbumRobot().waitForLoaded(title)
    }

    /** Goes back one screen. */
    fun back() {
        Ui.back()
    }
}
