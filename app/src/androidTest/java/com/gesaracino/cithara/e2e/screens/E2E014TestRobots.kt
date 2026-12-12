package com.gesaracino.cithara.e2e.screens

import android.graphics.Point
import android.os.Build
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import android.widget.RatingBar
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.dialog.RatingDialog
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import com.gesaracino.cithara.util.DownloadUtil

/*
 * E2E-014: the robots and probes of the playlists, favourites and history suite that the shared
 * robots do not have. They live here, in a file of their own, so that the robots of E2E-004 and the
 * helpers of the other suites stay as they are; they use `Ui` and the helpers of RobotSupport.kt in
 * the same way.
 *
 * Handles (all ids are the app's own, found in its layouts):
 * - the playlist chooser (`dialog_playlist_chooser`) and the name dialog (`dialog_playlist_editor`);
 * - the playlist menu (`bottom_sheet_playlist_row_dialog`) and the Edit songs screen
 *   (`fragment_playlist_editor`: rows `item_horizontal_playlist_dialog_track`, drag handle and trash);
 * - the rating dialog (`dialog_rating`), the hearts (`button_favorite`, a ToggleButton) and the
 *   Like chip of the player;
 * - Home's Continue listening cards and the download row for missing starred items;
 * - airplane mode (to go offline), the downloads the app made and the scrobble lines of the log.
 *
 * No message here carries an address, a typed value or a credential.
 */

// ======================================================================================================
// Playlists
// ======================================================================================================

/** The "Add to a playlist" chooser (`PlaylistChooserDialog`). */
internal class E2E014PlaylistChooserRobot {
    private val list get() = Ui.id("playlist_dialog_recycler_view")
    private val create get() = Ui.id("playlist_chooser_dialog_create_button")
    private val publicSwitch get() = Ui.id("playlist_dialog_chooser_visibility_switch")

    fun waitForShown(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): E2E014PlaylistChooserRobot {
        Ui.await("the playlist chooser", create, timeoutMs)
        return this
    }

    fun isShown(): Boolean = Ui.isShown(create)

    /** Waits until the list has a row with this name (the list is fed by the server, it can take a moment). */
    fun waitForPlaylist(name: String): E2E014PlaylistChooserRobot {
        Ui.until("the playlist \"$name\" in the chooser", Ui.SCREEN_TIMEOUT_MS) {
            Ui.isShown(row(name)) || runCatching { Ui.scrollTo("the playlist in the chooser", list, row(name), Ui.GLANCE_TIMEOUT_MS) }.isSuccess
        }
        return this
    }

    fun isListed(name: String): Boolean = Ui.isShown(row(name))

    /** Taps the playlist with this name. */
    fun pick(name: String) {
        waitForPlaylist(name)
        Ui.tap("the playlist \"$name\" in the chooser", row(name))
    }

    /** Taps "Create" and returns the robot of the name dialog. */
    fun createNew(): PlaylistNameDialogRobot {
        Ui.tap("the Create button of the chooser", create)
        return PlaylistNameDialogRobot().waitForShown()
    }

    /** Turns the "Mark the playlist as public" switch on or off. */
    fun setPublic(on: Boolean): E2E014PlaylistChooserRobot {
        if (Ui.isChecked("the public switch", publicSwitch) != on) Ui.tap("the public switch", publicSwitch)
        return this
    }

    fun cancel() {
        Ui.tap("the Cancel button of the chooser", Ui.id("playlist_chooser_dialog_cancel_button"))
        Ui.awaitGone("the playlist chooser", create)
    }

    private fun row(name: String): BySelector = Ui.id("playlist_dialog_title_text_view", name)
}

/** The dialog with one name field: a new playlist's name, or the new name of one (Rename). */
internal class PlaylistNameDialogRobot {
    private val field get() = Ui.id("playlist_name_text_view")

    fun waitForShown(): PlaylistNameDialogRobot {
        Ui.await("the playlist name dialog", field)
        return this
    }

    fun isShown(): Boolean = Ui.isShown(field)

    /** The text of the field now (before Android 8 its accessibility text ends with the layout's hint: [Ui.withoutHint]). */
    fun name(): String = Ui.withoutHint(Ui.textOf("the playlist name field", field), R.string.playlist_editor_dialog_hint_name)

    fun fill(name: String): PlaylistNameDialogRobot {
        Ui.type("the playlist name field", field, name)
        return this
    }

    fun save() = AlertButtons.positive("the Save button of the name dialog")

    fun cancel() = AlertButtons.negative("the Cancel button of the name dialog")

    fun waitForClosed(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS) {
        Ui.awaitGone("the playlist name dialog", field, timeoutMs)
    }
}

/** The playlist's menu (`PlaylistRowBottomSheetDialog`), opened from the ⋮ of a playlist page. */
internal class PlaylistMenuRobot {
    /** From a playlist's page: the toolbar's ⋮, and waits for the sheet. */
    fun openFromPage(): PlaylistMenuRobot {
        Ui.tap("the playlist's menu", Ui.id("action_more_options"))
        // Play is in every playlist menu; Rename is not in the menu of a read-only or another user's playlist (PLAYLIST-004).
        Ui.await("the playlist menu", Ui.id("play_row"))
        return this
    }

    fun isShown(): Boolean = Ui.isShown(Ui.id("edit_playlist_details_row"))

    fun rename(): PlaylistNameDialogRobot {
        tapRename()
        return PlaylistNameDialogRobot().waitForShown()
    }

    /** Taps "Rename" without waiting for the dialog (a case that expects none). */
    fun tapRename() = tap("edit_playlist_details_row", "Rename")

    /** Taps "Edit songs". */
    fun editSongs() = tap("edit_playlist_row", "Edit songs")

    /** Taps "Delete"; the confirmation is a system dialog (see [confirmDelete]). */
    fun delete() = tap("delete_row", "Delete")

    fun confirmDelete() = AlertButtons.positive("the Delete button of the question")

    fun play() = tap("play_row", "Play")

    fun addToQueue() = tap("add_to_queue_row", "Add to queue")

    fun playNext() = tap("play_next_row", "Play next")

    /** The state of the Keep synced switch of the open menu. */
    fun isKeptSynced(): Boolean = Ui.isChecked("the keep synced switch", Ui.id("keep_synced_switch"))

    fun toggleKeepSynced() = tap("keep_synced_row", "Keep synced")

    /** Taps a row of the sheet; the sheet is taller than its first stop on a small screen, so it is pulled up when the row is not shown. */
    private fun tap(id: String, what: String) {
        val selector = Ui.id(id)
        if (!Ui.appears(selector, Ui.GLANCE_TIMEOUT_MS)) {
            val x = Ui.device.displayWidth / 2
            Ui.device.swipe(x, (Ui.device.displayHeight * 0.6).toInt(), x, (Ui.device.displayHeight * 0.2).toInt(), 25)
            Ui.device.waitForIdle(500)
        }
        Ui.tap("$what in the playlist menu", selector)
    }
}

/** The Edit songs screen (`PlaylistEditorFragment`): rows with a trash and a drag handle, Save in the toolbar. */
internal class PlaylistEditorRobot {
    private val list get() = Ui.id("playlist_song_recycler_view")

    fun waitForShown(): PlaylistEditorRobot {
        Ui.await("the Edit songs screen", list)
        Ui.await("the rows of the Edit songs screen", Ui.id("playlist_dialog_song_title_text_view"))
        return this
    }

    fun isShown(): Boolean = Ui.isShown(list)

    /** True when the screen is (still) there after [timeoutMs], for a question that was answered with "keep editing". */
    fun staysShown(timeoutMs: Long = Ui.ACTION_TIMEOUT_MS): Boolean = Ui.appears(Ui.id("playlist_dialog_song_title_text_view"), timeoutMs)

    /** The titles of the rows on screen, top to bottom. */
    fun visibleTitles(): List<String> {
        val rows = Ui.device.findObjects(Ui.id("playlist_dialog_song_title_text_view"))
        return rows.mapNotNull { row -> runCatching { row.visibleBounds.centerY() to row.text }.getOrNull() }
            .sortedBy { it.first }.map { it.second }
    }

    /** Taps the trash of the row with this title. */
    fun remove(title: String) {
        val row = rowOf(title)
        val trash = nearest(Ui.device.findObjects(Ui.id("playlist_dialog_song_remove_button")), row.visibleBounds.centerY())
        trash.click()
        Ui.awaitGone("the row \"$title\"", Ui.id("playlist_dialog_song_title_text_view", title), Ui.ACTION_TIMEOUT_MS)
    }

    /**
     * Drags the row with this title by [rows] rows (positive: down) with its handle, as a user does: the
     * finger goes down on the handle and moves. The list moves under the finger as the row passes the
     * ones in between.
     */
    fun drag(title: String, rows: Int) {
        val row = rowOf(title)
        val centre = row.visibleBounds.centerY()
        val handle = nearest(Ui.device.findObjects(Ui.id("playlist_dialog_song_handle_button")), centre)
        // One row's height: the distance between this row and the next title on screen.
        val titles = Ui.device.findObjects(Ui.id("playlist_dialog_song_title_text_view")).mapNotNull { runCatching { it.visibleBounds.centerY() }.getOrNull() }.sorted()
        val step = titles.zipWithNext { a, b -> b - a }.minOrNull() ?: Ui.fail("the Edit songs screen shows one row only")
        val from = handle.visibleBounds
        // A little more than the rows asked for: the list swaps rows when the dragged one has passed the middle of the next.
        handle.drag(Point(from.centerX(), from.centerY() + (rows * step * 1.0 + step * 0.6).toInt()), DRAG_SPEED)
        Ui.device.waitForIdle(1_000)
    }

    /** Taps Save in the toolbar. */
    fun save() {
        Ui.tap("the Save action of the Edit songs screen", Ui.id("action_save_playlist"))
    }

    /** Taps the close icon of the toolbar (a question follows when there are edits). */
    fun close() {
        Ui.tap("the close icon of the Edit songs screen", By.desc(Ui.string(R.string.playlist_editor_dialog_negative_button)).pkg(Ui.packageName))
    }

    /** True when the "Discard changes?" question is on screen. */
    fun isDiscardQuestionShown(): Boolean = Ui.appears(By.text(Ui.string(R.string.playlist_editor_discard_title)), Ui.ACTION_TIMEOUT_MS)

    fun keepEditing() = AlertButtons.negative("Keep editing")

    fun discard() = AlertButtons.positive("Discard")

    fun waitForClosed(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS) {
        Ui.awaitGone("the Edit songs screen", list, timeoutMs)
    }

    private fun rowOf(title: String): UiObject2 =
        Ui.scrollTo("the row \"$title\"", list, Ui.id("playlist_dialog_song_title_text_view", title))

    private fun nearest(views: List<UiObject2>, y: Int): UiObject2 =
        views.filter { runCatching { it.visibleBounds }.isSuccess }.minByOrNull { kotlin.math.abs(it.visibleBounds.centerY() - y) }
            ?: Ui.fail("the row has no handle or trash on screen")

    private companion object {
        const val DRAG_SPEED = 300
    }
}

/** The song menu's entries that this suite uses (`bottom_sheet_song_dialog`). */
internal object SongMenu {
    fun addToPlaylist() = Ui.tap("Add to playlist in the song menu", Ui.id("add_to_playlist_text_view"))

    fun removeFromPlaylist() = Ui.tap("Remove from playlist in the song menu", Ui.id("remove_from_playlist_text_view"))

    fun hasRemoveFromPlaylist(): Boolean = Ui.isShown(Ui.id("remove_from_playlist_text_view"))

    fun rate(): RatingDialogRobot {
        Ui.tap("Rate in the song menu", Ui.id("rate_text_view"))
        return RatingDialogRobot().waitForShown()
    }

    /** The heart of the menu's header; its state is the favourite state of the item. */
    fun isLiked(): Boolean = Ui.isChecked("the heart of the menu", Ui.id("button_favorite"))

    fun toggleHeart() = Ui.tap("the heart of the menu", Ui.id("button_favorite"))

    fun close() = Ui.back()
}

/** The rating dialog (`RatingDialog`): five stars in a RatingBar, Save and Cancel. */
internal class RatingDialogRobot {
    private val bar get() = Ui.id("rating_bar")

    fun waitForShown(): RatingDialogRobot {
        Ui.await("the rating dialog", bar)
        return this
    }

    /**
     * Touches the bar where the [stars]th star is (0: at the far left, where no star is lit) and lets go. With a
     * step of one star the bar takes the touched star as its rating.
     */
    fun setStars(stars: Int): RatingDialogRobot = setStarsAt(stars, 0f)

    /**
     * [setStars] with the touch moved by [shift] stars (negative: to the left of the star's middle). The middle of a star
     * is where the bar's rounding of the touch position is at its edge, and on API 24 the middle of star n sets n + 1
     * (2026-11-26, three servers): [setStarsAfterLoad] looks at what the bar shows and moves the touch.
     */
    fun setStarsAt(stars: Int, shift: Float): RatingDialogRobot {
        require(stars in 0..5) { "a rating of 0 to 5 stars" }
        val bounds = Ui.await("the rating bar", bar).visibleBounds
        if (stars == 0) {
            // A tap at the first star's left edge reads as one star: drag from the middle of the bar past its left end, where it clamps to 0.
            Ui.device.swipe(bounds.centerX(), bounds.centerY(), bounds.left - 60, bounds.centerY(), 12)
        } else {
            // Kept inside the bar: a touch beside it is not the bar's.
            val x = (bounds.left + (bounds.width() * (stars - 0.5f + shift) / 5f).toInt()).coerceIn(bounds.left + 1, bounds.right - 2)
            Ui.device.click(x, bounds.centerY())
        }
        Ui.device.waitForIdle(500)
        return this
    }

    fun save() = AlertButtons.positive("the Save button of the rating dialog")

    fun cancel() = AlertButtons.negative("the Cancel button of the rating dialog")

    fun waitForClosed() {
        Ui.awaitGone("the rating dialog", bar)
    }
}

/** The stars the open rating dialog shows now (read from its bar), or null when no rating dialog is open. */
internal fun RatingDialogRobot.shownStars(scenario: ActivityScenario<*>): Int? {
    var value: Int? = null
    scenario.onActivity { activity ->
        val dialog = (activity as AppCompatActivity).supportFragmentManager.fragments
            .filterIsInstance<RatingDialog>().firstOrNull()?.dialog
        value = dialog?.findViewById<RatingBar>(R.id.rating_bar)?.rating?.toInt()
    }
    return value
}

/**
 * Waits until the dialog shows [initial] stars (the rating the app read from the server arrives after the dialog opened,
 * and replaces what was touched before), then sets [stars] and checks that the bar shows them.
 */
internal fun RatingDialogRobot.setStarsAfterLoad(scenario: ActivityScenario<*>, initial: Int, stars: Int): RatingDialogRobot {
    Ui.until("the dialog to show the stored rating", Ui.ACTION_TIMEOUT_MS) { shownStars(scenario) == initial }
    // The touch at the middle of the star first (it passes on API 37), then to the left and to the right of it.
    val shifts = if (stars == 0) listOf(0f, 0f, 0f) else listOf(0f, -0.3f, 0.3f, -0.45f, 0.45f, -0.7f, 0.7f)
    val shown = mutableListOf<Int?>()
    for (shift in shifts) {
        setStarsAt(stars, shift)
        val now = shownStars(scenario)
        shown += now
        if (now == stars) return this
    }
    Ui.fail("the rating dialog does not take $stars stars (it showed $shown for the touches ${shifts.take(shown.size)}; ${barGeometry(scenario)})")
}

/** The rating bar's own numbers, for a failure message: size, paddings, number of stars, step, maximum. */
private fun barGeometry(scenario: ActivityScenario<*>): String {
    var text = "no bar"
    scenario.onActivity { activity ->
        val bar = (activity as AppCompatActivity).supportFragmentManager.fragments
            .filterIsInstance<RatingDialog>().firstOrNull()?.dialog?.findViewById<RatingBar>(R.id.rating_bar)
        if (bar != null) text = "bar ${bar.width}x${bar.height}, padding ${bar.paddingLeft}/${bar.paddingRight}, stars ${bar.numStars}, step ${bar.stepSize}, max ${bar.max}"
    }
    return text
}

/** The page of a playlist: the title shown and the Edit/⋮ entry points that the shared [PlaylistRobot] does not have. */
internal fun PlaylistRobot.pageTitle(): String = Ui.textOf("the playlist title", Ui.id("playlist_name_label"))

/**
 * Scrolls the page until the view for [selector] is in the upper part of the screen: a row near the bottom edge is under
 * the mini player and the bottom bar, and a tap there lands on a tab (FU-70).
 */
internal fun raiseIntoView(selector: BySelector) {
    repeat(4) {
        val bounds = Ui.device.findObject(selector)?.visibleBounds ?: return
        if (bounds.centerY() <= Ui.device.displayHeight * 0.6) return
        val x = Ui.device.displayWidth / 2
        Ui.device.swipe(x, (Ui.device.displayHeight * 0.65).toInt(), x, (Ui.device.displayHeight * 0.3).toInt(), 30)
        Ui.device.waitForIdle(500)
    }
}

/** Opens the artist with this name from the results of a search, out of the bottom edge. */
internal fun SearchRobot.openArtistSafely(name: String): ArtistRobot {
    // Only the artists are listed under their filter: the Albums section shows the same name as the artist label of an album card.
    selectFilter(SearchFilterChip.ARTISTS)
    waitForArtist(name)
    val row = Ui.id("artist_name_text_view", name)
    raiseIntoView(row)
    Ui.tap("the artist \"$name\"", row)
    try {
        return ArtistRobot().waitForLoaded()
    } catch (e: AssertionError) {
        val texts = Ui.device.findObjects(By.pkg(Ui.packageName)).mapNotNull { runCatching { it.text }.getOrNull() }.filter { it.isNotEmpty() }
        com.gesaracino.cithara.e2e.support.reportE2e("e014", "screen when the artist page did not show: $texts")
        throw e
    }
}

/** Taps the Undo of the message bar (the app's snackbar with Undo). */
internal fun tapUndo() {
    Ui.tap("Undo", By.text(Ui.string(R.string.song_bottom_sheet_undo)).pkg(Ui.packageName))
}

/** The message with this exact text (a snackbar or a toast of the app). */
internal fun awaitMessage(text: String, timeoutMs: Long = Ui.ACTION_TIMEOUT_MS) {
    try {
        Ui.await("the message \"$text\"", By.text(text), timeoutMs)
    } catch (e: AssertionError) {
        // What the screen shows instead (the texts of the app's own views: no address, no secret).
        val texts = Ui.device.findObjects(By.pkg(Ui.packageName)).mapNotNull { runCatching { it.text }.getOrNull() }.filter { it.isNotEmpty() }
        com.gesaracino.cithara.e2e.support.reportE2e("e014", "screen when the message \"$text\" did not show: ${texts.take(40)}")
        throw e
    }
}

// ======================================================================================================
// Favourites
// ======================================================================================================

/** The heart of the album and artist pages, which is the same view as the menu's (`button_favorite`). */
internal object PageHeart {
    fun isLiked(): Boolean = Ui.isChecked("the heart of the page", Ui.id("button_favorite"))

    fun toggle() = Ui.tap("the heart of the page", Ui.id("button_favorite"))
}

/** The Like chip of the expanded player (`player_chip_like`, checkable) and the Rate chip next to it. */
internal object LikeChip {
    fun isLiked(): Boolean = Ui.isChecked("the Like chip", Ui.id(PlayerChip.LIKE.id))

    fun toggle() = Ui.tap("the Like chip", Ui.id(PlayerChip.LIKE.id))

    /** The text of the Rate chip ("Rate", or "★ 4"). */
    fun rateText(): String = Ui.textOf("the Rate chip", Ui.id(PlayerChip.RATE.id))
}

/** Home's download row for the starred items that are not on the phone (`home_download_row`). */
internal object HomeDownloadRow {
    fun isShown(): Boolean = Ui.isShown(Ui.id("home_download_row"))

    fun text(): String = Ui.textOf("the download row", Ui.id("home_download_row_text"))

    fun tapDownload() = Ui.tap("the Download button of the row", Ui.id("home_download_row_button"))
}

// ======================================================================================================
// History
// ======================================================================================================

/** The cards of Home's Continue listening section. */
internal object ContinueListening {
    private fun card(title: String): BySelector = Ui.id("continue_listening_title_label", title)

    fun isShown(title: String): Boolean = Ui.isShown(card(title))

    fun waitForCard(title: String, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS) {
        Ui.scrollTo("the Continue listening card \"$title\"", Ui.id("fragment_home_nested_scroll_view"), card(title), timeoutMs)
    }

    fun tapCard(title: String) {
        Ui.tap("the Continue listening card \"$title\"", card(title))
    }
}

/** The button in the mini player that loads the queue saved on the server (`player_header_bookmark_media_button`). */
internal object ResumeButton {
    private val button get() = Ui.id("player_header_bookmark_media_button")

    /** Waits up to [timeoutMs] for the button (it shows for a few seconds after the app starts). */
    fun appears(timeoutMs: Long): Boolean = Ui.appears(button, timeoutMs)

    /**
     * Taps the button as soon as it is on screen, in one step: it is there for five seconds only, and a check followed
     * by a tap (two lookups) can lose it in between. Returns false when it never showed within [timeoutMs].
     */
    fun tapWhenShown(timeoutMs: Long, scenario: ActivityScenario<*>? = null): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var seenByTheView = false
        while (SystemClock.elapsedRealtime() < deadline) {
            val clicked = runCatching { Ui.device.findObject(button)?.also { it.click() } != null }.getOrDefault(false)
            if (clicked) return true
            // With the [scenario]: the app's own view says whether the button is on screen, which costs a few milliseconds
            // where a UI Automator lookup of a loaded API 24 emulator can take seconds, of the five the button is there. When the
            // view shows it and UI Automator still found nothing, the view's own click (the listener a tap reaches) is used.
            if (scenario != null && shownByTheView(scenario)) {
                if (!seenByTheView) {
                    seenByTheView = true
                    com.gesaracino.cithara.e2e.support.reportE2e("e014", "the resume button is on screen (read from its view)")
                }
                if (clickedByTheView(scenario)) {
                    com.gesaracino.cithara.e2e.support.reportE2e("e014", "the resume button was clicked through its view: UI Automator did not find it in time")
                    return true
                }
            }
            Thread.sleep(100)
        }
        if (scenario != null) {
            com.gesaracino.cithara.e2e.support.reportE2e(
                "e014",
                "the resume button never showed in $timeoutMs ms (seen by its view: $seenByTheView; last state of the view: $lastViewState)",
            )
        }
        return false
    }

    /** What the last look at the button's view found (visibility, shown, part on the display), for the failure line. */
    private var lastViewState = "not looked at"

    /** True when the button's view is visible and has a part on the display (the player sheet is not hidden). */
    private fun shownByTheView(scenario: ActivityScenario<*>): Boolean {
        var shown = false
        runCatching {
            scenario.onActivity { activity ->
                val view = activity.findViewById<android.view.View>(R.id.player_header_bookmark_media_button)
                val rect = android.graphics.Rect()
                shown = view != null && view.isShown && view.getGlobalVisibleRect(rect) && rect.height() > 0 && rect.width() > 0
                lastViewState = if (view == null) {
                    "no view"
                } else {
                    val visibility = when (view.visibility) {
                        android.view.View.VISIBLE -> "VISIBLE"
                        android.view.View.INVISIBLE -> "INVISIBLE"
                        else -> "GONE"
                    }
                    "visibility=$visibility, shown=${view.isShown}, part on the display=${rect.width()}x${rect.height()}"
                }
            }
        }
        return shown
    }

    private fun clickedByTheView(scenario: ActivityScenario<*>): Boolean {
        var clicked = false
        runCatching {
            scenario.onActivity { activity ->
                clicked = activity.findViewById<android.view.View>(R.id.player_header_bookmark_media_button)?.performClick() == true
            }
        }
        return clicked
    }

    fun tap() = Ui.tap("the resume saved queue button", button)
}

/**
 * The scrobble requests the app made since a marker, from the device log (a debug build logs every request,
 * the credentials masked). Only counts leave this object: no line, address or query is returned or printed.
 */
internal object ScrobbleLog {
    private val request = Regex("--> (?:GET|POST) \\S*/rest/scrobble(?:\\.view)?[? ](\\S*)")

    class Window(private val marker: String) {
        /** The scrobble requests since the marker: how many were "now playing" (submission=false) and how many plays. */
        fun counts(): Pair<Int, Int> {
            val log = Ui.device.executeShellCommand("logcat -d -s okhttp.OkHttpClient:I $TAG:I")
            var nowPlaying = 0
            var plays = 0
            var seen = false
            for (line in log.lineSequence()) {
                if (!seen) {
                    seen = line.contains(marker)
                    continue
                }
                val match = request.find(line) ?: continue
                if (match.groupValues[1].contains("submission=false")) nowPlaying++ else plays++
            }
            check(seen) { "the marker left the device log (the log buffer wrapped)" }
            return nowPlaying to plays
        }
    }

    fun mark(): Window {
        val marker = "e014-mark-${java.util.UUID.randomUUID()}"
        android.util.Log.i(TAG, marker)
        return Window(marker)
    }

    private const val TAG = "E2e"
}

// ======================================================================================================
// The device
// ======================================================================================================

/**
 * Airplane mode, to take the phone offline (and back). From API 30 `cmd connectivity airplane-mode` does it
 * through the shell; before, Wi-Fi and mobile data are switched through `svc`. [restore] is for the end of a
 * case: it puts the network back whatever the case did.
 */
internal object E2E014Airplane {
    private fun shell(command: String): String = Ui.device.executeShellCommand(command)

    /** Network off. **Only on an emulator**: any other device skips the case before anything is switched (P4-J-05, as [Airplane.enable]). */
    fun enable() {
        Airplane.requireEmulator()
        if (Build.VERSION.SDK_INT >= 30) shell("cmd connectivity airplane-mode enable") else offlineWithSvc()
    }

    fun disable() {
        if (Build.VERSION.SDK_INT >= 30) shell("cmd connectivity airplane-mode disable") else onlineWithSvc()
    }

    /** Always puts the network back (both ways, so that nothing is left off). */
    fun restore() {
        // One switch only: toggling Wi-Fi and data on top of airplane mode made the emulator's network flap for a while.
        runCatching { if (Build.VERSION.SDK_INT >= 30) shell("cmd connectivity airplane-mode disable") else onlineWithSvc() }
    }

    private fun offlineWithSvc() {
        shell("svc wifi disable")
        shell("svc data disable")
    }

    private fun onlineWithSvc() {
        shell("svc wifi enable")
        shell("svc data enable")
    }

    /** Waits until the app itself reports being offline ([OfflineNotice]) or online again. */
    fun awaitAppOffline(offline: Boolean, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (OfflineNotice.isOffline() != offline) {
            if (SystemClock.elapsedRealtime() > deadline) {
                Ui.fail("timed out after $timeoutMs ms waiting for the app to be ${if (offline) "offline" else "online"}")
            }
            Thread.sleep(250)
        }
    }
}

/** What the app has downloaded: read from the downloads of the media library (the app's own download manager). */
@OptIn(UnstableApi::class)
internal object DownloadedSongs {
    /**
     * True when the download of this song id has completed. Media3's index holds the server-scoped request id of the active
     * server, not the bare song id.
     */
    fun isComplete(id: String): Boolean = runCatching {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val serverId = com.gesaracino.cithara.library.server.ActiveServer.current() ?: ""
        val requestId = com.gesaracino.cithara.util.DownloadIds.requestId(serverId, id)
        DownloadUtil.getDownloadManager(context).downloadIndex.getDownload(requestId)?.state == Download.STATE_COMPLETED
    }.getOrDefault(false)

    /**
     * Deletes every download of the app (the app's own deletion, as StateReset does when the download table has rows; the
     * downloads of the starred sync are in the download manager's index only, and StateReset leaves them). Blocks.
     */
    fun deleteAll() {
        com.gesaracino.cithara.util.DownloadDeletion.deleteAll(InstrumentationRegistry.getInstrumentation().targetContext)
    }

    /** The ids among [ids] whose download has completed. */
    fun completeAmong(ids: Collection<String>): Set<String> = ids.filter { isComplete(it) }.toSet()
}
