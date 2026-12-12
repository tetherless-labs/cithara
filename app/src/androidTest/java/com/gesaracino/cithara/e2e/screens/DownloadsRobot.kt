package com.gesaracino.cithara.e2e.screens

/**
 * The Downloads tab (`fragment_download`).
 *
 * Handles: `loading_progress_bar`, `empty_download_layout` (nothing downloaded),
 * `download_downloaded_sector` (the list's section, with `downloaded_text_view_refreshable`),
 * `downloaded_recycler_view` with a row's `downloaded_item_title_text_view` and
 * `downloaded_item_subtitle_text_view` (found by text), `shuffle_downloaded_text_view_clickable`,
 * `downloaded_refresh_image_view`, `downloaded_go_back_image_view`, `downloaded_group_by_image_view`.
 *
 * The tab groups downloads (by artist, album or folder, `downloaded_group_by_image_view`), so a row
 * is a song, or a group that opens when tapped ([openGroup]); a test reads titles at the level it is
 * on. A downloaded song's own row is `downloaded_item_title_text_view` with the song's title.
 */
internal class DownloadsRobot {
    /** Taps the Downloads tab and waits for it to settle on its list or on its empty message. */
    fun open(): DownloadsRobot {
        BottomBar.select(Tab.DOWNLOADS)
        return waitForLoaded()
    }

    /** Waits for the tab to show the downloads or its empty state. */
    fun waitForLoaded(): DownloadsRobot {
        Ui.awaitAny("the Downloads tab", Ui.id("empty_download_layout"), Ui.id("download_downloaded_sector"))
        return this
    }

    /** True when the Downloads tab is on screen. */
    fun isShown(): Boolean = Ui.isShown(Ui.id("empty_download_layout")) || Ui.isShown(Ui.id("download_downloaded_sector"))

    /** True when the tab shows its message for no downloads. */
    fun isEmpty(): Boolean = Ui.isShown(Ui.id("empty_download_layout"))

    /** Waits for the empty message (nothing is downloaded, or the last download was deleted). */
    fun waitForEmpty(): DownloadsRobot {
        Ui.await("the empty Downloads tab", Ui.id("empty_download_layout"))
        return this
    }

    /** Waits for a row with this title (a song, or a group) and scrolls to it. */
    fun waitForItem(title: String): DownloadsRobot {
        Ui.scrollTo("the download \"$title\"", Ui.id("downloaded_recycler_view"), Ui.id("downloaded_item_title_text_view", title))
        return this
    }

    /** The titles of the rows on screen now, in order. */
    fun visibleTitles(): List<String> = Ui.textsOf(Ui.id("downloaded_item_title_text_view"))

    /** Taps a song's row: the downloaded songs are queued from it. */
    fun playItem(title: String): DownloadsRobot {
        waitForItem(title)
        Ui.tap("the download \"$title\"", Ui.id("downloaded_item_title_text_view", title))
        return this
    }

    /** Opens a group (an artist, an album, a folder) by its title. */
    fun openGroup(title: String): DownloadsRobot {
        waitForItem(title)
        Ui.tap("the group \"$title\"", Ui.id("downloaded_item_title_text_view", title))
        return this
    }

    /** Goes up one level of the grouping (the arrow of the section's bar). */
    fun goBack(): DownloadsRobot {
        Ui.tap("the back arrow of the downloads", Ui.id("downloaded_go_back_image_view"))
        return this
    }

    /** Taps the refresh button of the section's bar. */
    fun refresh(): DownloadsRobot {
        Ui.tap("the refresh button of the downloads", Ui.id("downloaded_refresh_image_view"))
        return this
    }

    /** Taps "Shuffle all". */
    fun shuffleAll(): DownloadsRobot {
        Ui.tap("the shuffle button of the downloads", Ui.id("shuffle_downloaded_text_view_clickable"))
        return this
    }
}
