package com.gesaracino.cithara.e2e.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.activity.MainActivity

/*
 * Robots and probes of E2E-016 (lyrics, radio, podcasts and shares). They live here, in a file of
 * their own, so that the robots of E2E-004 stay as they are; they use `Ui` and the other helpers of
 * RobotSupport.kt in the same way.
 *
 * Handles (all ids are the app's own, found in its layouts):
 * - Home's Podcast and Radio tabs (`fragment_home_tab_podcast`, `fragment_home_tab_radio`) and the
 *   dialogs and sheets they open (radio editor, podcast channel editor, channel and episode sheets);
 * - the lyrics sheet over the player (`bottom_sheet_player_lyrics`, `inner_fragment_player_lyrics`);
 * - the Shared section of Home, the share sheet and its update dialog, and the entries that create a
 *   share (the song and album sheets, the playlist's rename dialog);
 * - the system clipboard, the app's request lines in the device log (names only) and the app's
 *   snackbars.
 *
 * No message here carries an address, a typed value or a credential.
 */

/** The three tabs of Home (the tab bar is a TabLayout whose labels are the texts below). */
internal enum class HomeTab(@param:StringRes val title: Int) {
    MUSIC(R.string.home_section_music),
    PODCAST(R.string.home_section_podcast),
    RADIO(R.string.home_section_radio),
}

internal object HomeTabs {
    /** Taps the tab of Home with this title and waits for the screen it shows. */
    fun select(tab: HomeTab) {
        val label = By.pkg(Ui.packageName).text(Ui.string(tab.title))
        Ui.tap("the ${tab.name} tab of Home", label)
        when (tab) {
            HomeTab.MUSIC -> Ui.await("the Music tab", Ui.id("home_linear_layout_container"))
            HomeTab.PODCAST -> Ui.await("the Podcast tab", Ui.id("podcast_channels_pre_text_view"))
            HomeTab.RADIO -> Ui.await("the Radio tab", Ui.id("internet_radio_station_pre_text_view"))
        }
    }

    /** Taps the Home tab of the bottom bar and waits for Home's Music tab, whichever tab Home was on. */
    fun goHome() {
        BottomBar.select(Tab.HOME)
        Ui.awaitAny(
            "Home",
            Ui.id("home_linear_layout_container"),
            Ui.id("podcast_channels_pre_text_view"),
            Ui.id("internet_radio_station_pre_text_view"),
        )
    }
}

/** The system dialogs that a MaterialAlertDialog builds: the three buttons have the platform's ids. */
internal object AlertButtons {
    private fun button(id: String) = By.res("android:id/$id").pkg(Ui.packageName)

    fun positive(what: String) = Ui.tap(what, button("button1"))
    fun negative(what: String) = Ui.tap(what, button("button2"))
    fun neutral(what: String) = Ui.tap(what, button("button3"))
}

/** Pull to refresh, as a user does it: a slow drag down from the top of [container]. */
internal fun pullToRefresh(what: String, container: BySelector) {
    val bounds = Ui.await(what, container).visibleBounds
    Ui.device.swipe(bounds.centerX(), bounds.top + bounds.height() / 5, bounds.centerX(), bounds.top + bounds.height() * 3 / 5, 40)
    Ui.device.waitForIdle(1_000)
}

/** A message the app shows in a snackbar or a toast, by its text. */
internal object Feedback {
    fun awaitShown(@StringRes message: Int, timeoutMs: Long = Ui.ACTION_TIMEOUT_MS) {
        Ui.await("the message \"${Ui.string(message)}\"", By.text(Ui.string(message)), timeoutMs)
    }

    fun isShown(@StringRes message: Int, timeoutMs: Long = Ui.GLANCE_TIMEOUT_MS): Boolean =
        Ui.appears(By.text(Ui.string(message)), timeoutMs)
}

/** The system clipboard: planted with a sentinel before an action, read after it. */
internal object ClipboardProbe {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val manager get() = instrumentation.targetContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    /** Puts a text that the app would never copy, so a later read tells whether the app copied. */
    fun plant(sentinel: String) {
        instrumentation.runOnMainSync { manager.setPrimaryClip(ClipData.newPlainText("e2e", sentinel)) }
        lastClipAtMs = android.os.SystemClock.elapsedRealtime()
    }

    private var lastClipAtMs = 0L

    /**
     * Waits for the system's "copied" overlay to go. From Android 13 the system shows a preview of a copied text at the
     * lower left for about six seconds, over the bottom bar's Home tab, and a tap there opens the text editor over the app
     * (E2E016 on Navidrome, API 37, 2026-11-26: the case after the link copy found the editor in front and Home never
     * showed). A case that copies waits here before it ends, so that the next one starts without the overlay.
     */
    fun awaitOverlayGone(timeoutMs: Long = OVERLAY_WAIT_MS) {
        if (lastClipAtMs == 0L) return
        val overlay = By.pkg("com.android.systemui").res(java.util.regex.Pattern.compile(".*clipboard.*"))
        runCatching { if (Ui.device.hasObject(overlay)) Ui.device.wait(Until.gone(overlay), timeoutMs) }
        // The ids of the overlay differ between versions: whatever was found, it is not older than its own timeout.
        val remaining = lastClipAtMs + OVERLAY_TIMEOUT_MS - android.os.SystemClock.elapsedRealtime()
        if (remaining > 0) Thread.sleep(remaining)
        lastClipAtMs = 0L
    }

    private const val OVERLAY_WAIT_MS = 10_000L
    private const val OVERLAY_TIMEOUT_MS = 7_000L

    /** The text on the clipboard now, or null. */
    fun text(): String? {
        var value: String? = null
        instrumentation.runOnMainSync {
            value = runCatching { manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString() }.getOrNull()
        }
        return value
    }

    /** Waits until the clipboard no longer holds [sentinel] and returns what it holds. */
    fun awaitChangeFrom(sentinel: String, timeoutMs: Long = Ui.ACTION_TIMEOUT_MS): String {
        var seen: String? = null
        Ui.until("the app to copy a link to the clipboard", timeoutMs) {
            seen = text()
            seen != null && seen != sentinel
        }
        lastClipAtMs = android.os.SystemClock.elapsedRealtime()
        return seen!!
    }
}

/**
 * The app's own request lines in the device log. A debug build logs every request at headers level
 * (OkHttp, tag `OkHttp`, with the credentials of the query string masked); this reads the log inside
 * the shell of the instrumentation and counts the requests per operation. Only counts leave this
 * object: no line, address or query is returned or printed.
 */
internal object RequestLog {
    private val request = Regex("--> (?:GET|POST|PUT|DELETE|HEAD) \\S*/rest/([A-Za-z0-9]+)(?:\\.view)?(?:[? ]|$)")

    /**
     * Puts a marker line in the device log and returns the window that counts the requests sent after it. The log is
     * a ring buffer that other lines keep filling, so a count of the whole log before and after is not reliable.
     */
    fun mark(): Window {
        growLogBuffer()
        val marker = "e016-mark-${java.util.UUID.randomUUID()}"
        android.util.Log.i(MARKER_TAG, marker)
        return Window(marker)
    }

    private var logBufferGrown = false

    /**
     * The log buffer of an Android 7 image is 256 KB, and a debug build fills it in well under the 40 s of a case that waits for
     * the app to be quiet: the marker then wrapped out of the log ("the marker left the device log"). The buffers are made 4 MB
     * once per run (the shell may do it; it lasts until the device restarts, and API 30 and later keep what they have).
     */
    private fun growLogBuffer() {
        if (logBufferGrown || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return
        logBufferGrown = true
        Ui.device.executeShellCommand("logcat -G 4M")
    }

    class Window(private val marker: String) {
        /** Requests sent per operation name since the marker. */
        fun counts(): Map<String, Int> {
            val log = Ui.device.executeShellCommand("logcat -d -s okhttp.OkHttpClient:I $MARKER_TAG:I")
            val counts = HashMap<String, Int>()
            var seen = false
            for (line in log.lineSequence()) {
                if (!seen) {
                    seen = line.contains(marker)
                    continue
                }
                val name = request.find(line)?.groupValues?.get(1) ?: continue
                counts[name] = (counts[name] ?: 0) + 1
            }
            check(seen) { "the marker left the device log (the log buffer wrapped)" }
            return counts
        }

        fun count(operation: String): Int = counts()[operation] ?: 0
    }

    private const val MARKER_TAG = "E2e"
}

// ======================================================================================================
// Radio
// ======================================================================================================

/**
 * Home's Radio tab (`fragment_home_tab_radio`).
 *
 * Handles: `internet_radio_station_pre_text_view` (Add station), `home_radio_swipe_refresh`,
 * `internet_radio_station_title_row` (shown with at least one station), `internet_radio_station_recycler_view`
 * with a row's `internet_radio_station_title_text_view` (the name), `internet_radio_station_subtitle_text_view`
 * (the stream address), `internet_radio_station_cover_image_view` and `internet_radio_station_local_badge`;
 * `empty_radio_station_layout` when there is none.
 */
internal class RadioTabRobot {
    fun open(): RadioTabRobot {
        HomeTabs.select(HomeTab.RADIO)
        return this
    }

    fun refresh(): RadioTabRobot {
        pullToRefresh("the radio tab", Ui.id("home_radio_swipe_refresh"))
        return this
    }

    private fun name(text: String) = Ui.id("internet_radio_station_title_text_view", text)

    fun isStationShown(name: String): Boolean = Ui.isShown(name(name))

    /** Waits until a station with this name is listed (scrolling a long list). */
    fun waitForStation(name: String, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): RadioTabRobot {
        if (!Ui.appears(name(name), timeoutMs)) {
            Ui.scrollTo("the radio station", Ui.id("internet_radio_station_recycler_view"), name(name), timeoutMs)
        }
        return this
    }

    /** Waits until no station with this name is listed. */
    fun waitForStationGone(name: String, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): RadioTabRobot {
        Ui.awaitGone("the radio station", name(name), timeoutMs)
        return this
    }

    fun isEmptyShown(): Boolean = Ui.isShown(Ui.id("empty_radio_station_layout"))

    /** The stream address a station's row shows (an address of the aux radio, never a secret). */
    fun subtitleOf(name: String): String {
        val row = rowOf(name)
        return row.findObject(Ui.id("internet_radio_station_subtitle_text_view"))?.text.orEmpty()
    }

    /**
     * True when the row of this station says that a change of it is not on the server yet: its subtitle is the stream
     * address followed by a pending status (waiting to sync, couldn't save, needs attention, waiting for sign-in, or a
     * deletion waiting). A row that shows the server's station has the stream address alone.
     */
    fun isPending(name: String): Boolean = pendingStatusOf(name) != null

    /** True when the row of this station shows the card of a change that the server refused (title of `radio_refused_title`). */
    fun isRefusedCardShown(name: String): Boolean =
        rowOf(name).findObject(Ui.id("action_message_title", Ui.string(R.string.radio_refused_title))) != null

    /** True when the row of this station shows the card of a change that the server refused because the account may not write radio (title of `radio_not_allowed_title`). */
    fun isNotAllowedCardShown(name: String): Boolean =
        rowOf(name).findObject(Ui.id("action_message_title", Ui.string(R.string.radio_not_allowed_title))) != null

    /** True when the row's card carries the message of a refusal after sending (`radio_not_allowed_after_message`). */
    fun isNotAllowedAfterMessageShown(name: String): Boolean =
        rowOf(name).findObject(Ui.id("action_message_description", Ui.string(R.string.radio_not_allowed_after_message))) != null

    /** True when the row's card offers Discard (`radio_discard_change`) as its first button. */
    fun isDiscardOffered(name: String): Boolean =
        rowOf(name).findObject(Ui.id("action_message_primary"))?.text == Ui.string(R.string.radio_discard_change)

    /** True when the row's card offers "Keep on this device" (`radio_keep_on_device`) as its second button. */
    fun isKeepOffered(name: String): Boolean =
        rowOf(name).findObject(Ui.id("action_message_secondary"))?.text == Ui.string(R.string.radio_keep_on_device)

    /** The line over the list (`internet_radio_station_notice_text_view`), or null while it is not shown. */
    fun noticeText(): String? = Ui.device.findObject(Ui.id("internet_radio_station_notice_text_view"))?.text

    /** True when the notice over the saved stations is the calm one of a list that did not load (`radio_list_unavailable_saved_only`). */
    fun isCalmNoticeShown(): Boolean = noticeText() == Ui.string(R.string.radio_list_unavailable_saved_only)

    /** True when the tab says the update failed (`section_update_failed`), as the notice over the list or as the centred message. */
    fun isUpdateFailedShown(): Boolean {
        val text = Ui.string(R.string.section_update_failed)
        return noticeText() == text || Ui.device.findObject(Ui.id("internet_radio_station_message_text_view"))?.text == text
    }

    /** Taps "Keep on this device" on the card of this station's row. */
    fun keepOnDeviceFromCard(name: String) {
        retry("the Keep on this device button of the station's card") {
            val button = rowOf(name).findObject(Ui.id("action_message_secondary", Ui.string(R.string.radio_keep_on_device)))
                ?: Ui.fail("the card of the radio station has no Keep on this device button")
            button.click()
        }
    }

    /** True when the row of this station shows the "Local" badge (a station of the device). */
    fun hasLocalBadge(name: String): Boolean = rowOf(name).hasObject(Ui.id("internet_radio_station_local_badge"))

    /** True when the row of this station shows the card of a conflict (a saved edit that the server's change overtook). */
    fun isConflictCardShown(name: String): Boolean =
        rowOf(name).findObject(Ui.id("action_message_title", Ui.string(R.string.radio_pending_conflict))) != null

    /** The status a pending row's subtitle ends with (`radio_pending_failed`: "Couldn't save"), or null for no pending status. */
    fun pendingStatusOf(name: String): String? {
        val subtitle = subtitleOf(name)
        return PENDING_STATUSES.map { Ui.string(it) }.firstOrNull { subtitle.endsWith(it) }
    }

    /** Taps Discard ("Discard my edit" on a conflict card, "Discard" on the others) on the card of this station's row (the card of a refused or conflicting change). */
    fun discardFromCard(name: String) {
        retry("the Discard button of the station's card") {
            val button = rowOf(name).findObject(Ui.id("action_message_primary"))
                ?: Ui.fail("the row of the radio station has no card button")
            // "Discard my edit" on the conflict card, "Discard" on every other card.
            check(button.text == Ui.string(R.string.radio_conflict_discard) || button.text == Ui.string(R.string.radio_discard_change)) {
                "the card's first button is not Discard"
            }
            button.click()
        }
    }

    /** True when the row of this station shows the cover view. */
    fun showsCover(name: String): Boolean = rowOf(name).hasObject(Ui.id("internet_radio_station_cover_image_view"))

    fun tapStation(name: String) {
        waitForStation(name)
        Ui.tap("the radio station", name(name))
    }

    fun longPressStation(name: String) {
        waitForStation(name)
        retry("the radio station") { Ui.await("the radio station", name(name)).longClick() }
    }

    fun openAddDialog(): RadioEditorRobot {
        Ui.tap("the Add station button", Ui.id("internet_radio_station_pre_text_view"))
        return RadioEditorRobot().waitForShown()
    }

    /** The row's view group: the name's ancestor that holds the subtitle. */
    private fun rowOf(name: String): UiObject2 {
        var level: UiObject2? = Ui.await("the radio station", name(name))
        repeat(ROW_DEPTH) {
            level = level?.parent
            if (level?.hasObject(Ui.id("internet_radio_station_subtitle_text_view")) == true) return level!!
        }
        Ui.fail("the row of the radio station was not found")
    }

    private companion object {
        const val ROW_DEPTH = 3

        /** The statuses a pending row's subtitle can end with (`InternetRadioStationAdapter`). */
        val PENDING_STATUSES = listOf(
            R.string.radio_pending_waiting,
            R.string.radio_pending_failed,
            R.string.radio_pending_attention,
            R.string.radio_pending_delete,
            R.string.sign_in_needed_waiting,
            R.string.radio_pending_not_supported,
            R.string.radio_pending_not_allowed,
            R.string.radio_pending_server_problem,
        )
    }
}

/**
 * The radio station dialog (`dialog_radio_editor`), for a new station or an existing one.
 *
 * Handles: the fields `internet_radio_station_name_text_view`, `internet_radio_station_stream_url_text_view`,
 * `internet_radio_station_homepage_url_text_view`; the source toggle `radio_source_server` / `radio_source_local`
 * (new stations only); `search_directory_button`; the dialog's buttons (Save, Cancel and, when editing, Delete).
 */
internal class RadioEditorRobot {
    private val nameField get() = Ui.id("internet_radio_station_name_text_view")
    private val streamField get() = Ui.id("internet_radio_station_stream_url_text_view")
    private val homepageField get() = Ui.id("internet_radio_station_homepage_url_text_view")

    fun waitForShown(): RadioEditorRobot {
        Ui.await("the radio station dialog", nameField)
        return this
    }

    fun isShown(): Boolean = Ui.isShown(nameField)

    fun fill(name: String, stream: String, homepage: String?): RadioEditorRobot {
        Ui.type("the name field", nameField, name)
        Ui.type("the stream field", streamField, stream)
        if (homepage != null) Ui.type("the home page field", homepageField, homepage)
        return this
    }

    fun setName(name: String): RadioEditorRobot {
        Ui.type("the name field", nameField, name)
        return this
    }

    fun name(): String = valueOf("the name field", nameField, R.string.radio_editor_dialog_hint_name)
    fun stream(): String = valueOf("the stream field", streamField, R.string.radio_editor_dialog_hint_stream_url)
    fun homepage(): String = valueOf("the home page field", homepageField, R.string.radio_editor_dialog_hint_homepage_url)

    /** What the user typed in a field (on API 24 the accessibility text has the field's hint at its end: [Ui.withoutHint]). */
    private fun valueOf(what: String, field: BySelector, @StringRes hint: Int): String = Ui.withoutHint(Ui.textOf(what, field), hint)

    /** True when the Delete button is there (the dialog edits a station). */
    fun hasDelete(): Boolean = Ui.isShown(By.res("android:id/button3").pkg(Ui.packageName))

    fun save() = AlertButtons.positive("the Save button")
    fun delete() = AlertButtons.neutral("the Delete button")
    fun cancel() = AlertButtons.negative("the Cancel button")

    fun waitForClosed(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS) {
        Ui.awaitGone("the radio station dialog", nameField, timeoutMs)
    }

    /** Taps "Search directory" and waits for the popup of the directory search. */
    fun openDirectorySearch(): RadioDirectoryRobot {
        Ui.tap("the Search directory button", Ui.id("search_directory_button"))
        return RadioDirectoryRobot().waitForShown()
    }
}

/** The radio-browser.info search popup of the radio dialog (`popup_radio_search`). */
internal class RadioDirectoryRobot {
    fun waitForShown(): RadioDirectoryRobot {
        Ui.await("the directory search", Ui.id("popup_search_button"))
        return this
    }

    fun search(query: String): RadioDirectoryRobot {
        Ui.type("the directory search field", Ui.id("popup_search_name"), query)
        Ui.tap("the directory search button", Ui.id("popup_search_button"))
        return this
    }

    /** Waits for results or for the "no stations" message; returns the number of result rows on screen (0 for none). */
    fun awaitResults(timeoutMs: Long = DIRECTORY_TIMEOUT_MS): Int {
        val which = Ui.awaitAny(
            "the directory results",
            Ui.id("station_name_text_view"),
            Ui.id("popup_empty_results"),
            timeoutMs = timeoutMs,
        )
        return if (which == 0) Ui.device.findObjects(Ui.id("station_name_text_view")).size else 0
    }

    /** Taps "Use" on the first result's row: the editor takes its name, stream address and home page. */
    fun pickFirstResult() {
        Ui.tap("the first directory result", Ui.id("add_station_button"))
    }

    private companion object {
        const val DIRECTORY_TIMEOUT_MS = 30_000L
    }
}

// ======================================================================================================
// Podcasts
// ======================================================================================================

/**
 * Home's Podcast tab (`fragment_home_tab_podcast`).
 *
 * Handles: `podcast_channels_pre_text_view` (Add channel), `home_podcast_swipe_refresh`,
 * `podcast_channels_text_view_clickable` (See all), the channels `podcast_channel_title_text_view`
 * (found by text; several channels can share a title), `podcast_channel_more_button`, the newest
 * episodes `newest_podcasts_recycler_view` with a row's `podcast_title_label`, `newest_podcasts_notice`,
 * `empty_podcast_layout`.
 */
internal class PodcastTabRobot {
    fun open(): PodcastTabRobot {
        HomeTabs.select(HomeTab.PODCAST)
        return this
    }

    fun refresh(): PodcastTabRobot {
        pullToRefresh("the podcast tab", Ui.id("home_podcast_swipe_refresh"))
        return this
    }

    /** "No podcasts yet". The same layout, with Retry, says that no list came: that is not the empty list. */
    fun isEmptyShown(): Boolean =
        Ui.isShown(Ui.id("empty_podcast_layout")) && Ui.device.findObject(Ui.id("empty_podcast_retry")) == null

    fun openAddDialog(): PodcastEditorRobot {
        Ui.tap("the Add channel button", Ui.id("podcast_channels_pre_text_view"))
        return PodcastEditorRobot().waitForShown()
    }

    /** The channel rows with this title that are on the tab now, in screen order. */
    fun channelRows(title: String): List<UiObject2> = Ui.device.findObjects(Ui.id("podcast_channel_title_text_view", title))

    fun waitForChannel(title: String, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): PodcastTabRobot {
        if (!Ui.appears(Ui.id("podcast_channel_title_text_view", title), timeoutMs)) {
            Ui.scrollTo("the podcast channel", Ui.id("home_podcast_sector"), Ui.id("podcast_channel_title_text_view", title), timeoutMs)
        }
        return this
    }

    fun isChannelShown(title: String): Boolean = Ui.isShown(Ui.id("podcast_channel_title_text_view", title))

    /** Taps the channel row at [index] among the rows with this title. */
    fun openChannel(title: String, index: Int = 0): PodcastChannelPageRobot {
        waitForChannel(title)
        val rows = channelRows(title).size
        retry("the channel") { rowInSafeArea(title, index).click() }
        try {
            return PodcastChannelPageRobot().waitForLoaded(title)
        } catch (e: AssertionError) {
            val front = runCatching { Ui.device.currentPackageName }.getOrNull()
            Ui.fail("the channel page did not open after a tap on row $index of $rows (in front: $front)")
        }
    }

    /** Long-presses the channel row at [index]: its sheet opens. */
    fun longPressChannel(title: String, index: Int = 0): ChannelSheetRobot {
        waitForChannel(title)
        retry("the channel") { rowInSafeArea(title, index).longClick() }
        return ChannelSheetRobot().waitForShown()
    }

    /**
     * The row at [index] among the rows with this title, scrolled up until it is in the upper part of the screen: a row
     * half under the system navigation bar takes a tap that lands on the bar (and leaves the app).
     */
    private fun rowInSafeArea(title: String, index: Int): UiObject2 {
        repeat(MAX_SAFE_SWIPES) {
            val row = channelRows(title)[index]
            if (row.visibleBounds.centerY() < Ui.device.displayHeight * SAFE_FRACTION) return row
            val x = Ui.device.displayWidth / 2
            val height = Ui.device.displayHeight
            Ui.device.swipe(x, (height * 0.65).toInt(), x, (height * 0.30).toInt(), 30)
            Ui.device.waitForIdle(500)
        }
        return channelRows(title)[index]
    }

    private companion object {
        const val SAFE_FRACTION = 0.7
        const val MAX_SAFE_SWIPES = 6
    }

    /** Taps "See all" and waits for the channel catalogue. */
    fun openCatalogue(): PodcastCatalogueRobot {
        Ui.scrollTo("See all", Ui.id("home_podcast_sector"), Ui.id("podcast_channels_text_view_clickable"))
        Ui.tap("See all", Ui.id("podcast_channels_text_view_clickable"))
        return PodcastCatalogueRobot().waitForShown()
    }

    /** The episode rows in the newest list now on screen, by title. */
    fun newestEpisodeTitles(): List<String> = Ui.textsOf(Ui.id("podcast_title_label"))

    fun waitForNewestEpisode(title: String, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): PodcastTabRobot {
        Ui.scrollTo("the newest episode", Ui.id("home_podcast_sector"), Ui.id("podcast_title_label", title), timeoutMs)
        return this
    }

    fun tapNewestEpisode(title: String) {
        waitForNewestEpisode(title)
        Ui.tap("the newest episode", Ui.id("podcast_title_label", title))
    }
}

/** The channel editor dialog (`dialog_podcast_channel_editor`): one field, the feed address. */
internal class PodcastEditorRobot {
    fun waitForShown(): PodcastEditorRobot {
        Ui.await("the podcast channel dialog", Ui.id("podcast_channel_rss_url_name_text_view"))
        return this
    }

    fun fill(feed: String): PodcastEditorRobot {
        Ui.type("the feed field", Ui.id("podcast_channel_rss_url_name_text_view"), feed)
        return this
    }

    fun save() = AlertButtons.positive("the Save button")
    fun cancel() = AlertButtons.negative("the Cancel button")

    fun waitForClosed() {
        Ui.awaitGone("the podcast channel dialog", Ui.id("podcast_channel_rss_url_name_text_view"))
    }
}

/** The sheet of a channel (`bottom_sheet_podcast_channel_dialog`): its title and Delete. */
internal class ChannelSheetRobot {
    fun waitForShown(): ChannelSheetRobot {
        Ui.await("the channel sheet", Ui.id("delete_text_view"))
        return this
    }

    fun delete() = Ui.tap("Delete in the channel sheet", Ui.id("delete_text_view"))
}

/** The sheet of an episode (`bottom_sheet_podcast_episode_dialog`). */
internal class EpisodeSheetRobot {
    fun waitForShown(): EpisodeSheetRobot {
        // Only Delete is visible on the episode sheet (the other rows are hidden in the layout).
        Ui.await("the episode sheet", Ui.id("delete_text_view"))
        return this
    }

    fun delete() = Ui.tap("Delete in the episode sheet", Ui.id("delete_text_view"))

    /** Taps "Download" (offered for a completed episode that is not on the phone). */
    fun download() = Ui.tap("Download in the episode sheet", Ui.id("download_text_view"))

    /** True when the sheet offers "Remove" (the episode is on the phone). */
    fun offersRemove(): Boolean = Ui.isShown(Ui.id("remove_text_view"))
}

/** The channel catalogue ("See all", `fragment_podcast_channel_catalogue`). */
internal class PodcastCatalogueRobot {
    fun waitForShown(): PodcastCatalogueRobot {
        Ui.await("the channel catalogue", Ui.id("podcast_channel_catalogue_recycler_view"))
        return this
    }

    fun isChannelShown(title: String): Boolean = Ui.isShown(Ui.id("podcast_channel_title_label", title))

    fun waitForChannel(title: String): PodcastCatalogueRobot {
        Ui.scrollTo("the channel", Ui.id("podcast_channel_catalogue_recycler_view"), Ui.id("podcast_channel_title_label", title))
        return this
    }

    /** The count line ("n channels"), when the catalogue shows one. */
    fun countText(): String = Ui.textOf("the channel count", Ui.id("podcast_channel_catalogue_count_text_view"))

    fun back() = Ui.back()
}

/**
 * A channel's page (`fragment_podcast_channel_page`): the description, the filter, the episodes.
 *
 * Handles: the toolbar title (the channel's title), `podcast_channel_description_text_view`,
 * `podcast_episodes_filter_image_view` and its popup (Downloaded, All), `podcast_episodes_recycler_view`
 * with a row's `podcast_title_label`, `podcast_play_button` (enabled for a completed episode),
 * `podcast_more_button` (completed episodes), `podcast_download_request_button` (the others).
 */
internal class PodcastChannelPageRobot {
    fun waitForLoaded(title: String): PodcastChannelPageRobot {
        // The toolbar's title (a text view without an id) is the channel's title; the filter icon says the page is up.
        Ui.await("the channel page", Ui.id("podcast_episodes_filter_image_view"))
        Ui.await("the title of the channel page", By.pkg(Ui.packageName).text(title))
        return this
    }

    fun episodeTitles(): List<String> = Ui.textsOf(Ui.id("podcast_title_label"))

    fun isEpisodeShown(title: String): Boolean = Ui.isShown(Ui.id("podcast_title_label", title))

    /** True when the episode shows within a few seconds (the page loads its list from the server). */
    fun waitForEpisodeShown(title: String, timeoutMs: Long = EPISODE_GLANCE_MS): Boolean =
        Ui.appears(Ui.id("podcast_title_label", title), timeoutMs)

    fun waitForEpisode(title: String, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): PodcastChannelPageRobot {
        Ui.scrollTo("the episode \"$title\" on the channel page", Ui.id("podcast_episodes_recycler_view"), Ui.id("podcast_title_label", title), timeoutMs)
        return this
    }

    fun waitForNoEpisode(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS) {
        Ui.until("the channel page to list no episode", timeoutMs) { episodeTitles().isEmpty() }
    }

    /** Chooses the filter "Downloaded" or "All" from the popup of the filter icon. */
    fun chooseFilter(all: Boolean): PodcastChannelPageRobot {
        Ui.tap("the filter of the channel page", Ui.id("podcast_episodes_filter_image_view"))
        val item = Ui.string(if (all) R.string.menu_filter_all else R.string.menu_filter_download)
        Ui.tap("the filter \"$item\"", By.text(item).pkg(Ui.packageName))
        return this
    }

    fun tapEpisode(title: String) {
        waitForEpisode(title)
        Ui.tap("the episode", Ui.id("podcast_title_label", title))
    }

    fun longPressEpisode(title: String): EpisodeSheetRobot {
        waitForEpisode(title)
        retry("the episode") { Ui.await("the episode", Ui.id("podcast_title_label", title)).longClick() }
        return EpisodeSheetRobot().waitForShown()
    }

    /** Opens the episode's menu (the row's more button) and waits for the sheet. */
    fun openMenu(title: String): EpisodeSheetRobot {
        waitForEpisode(title)
        rowOf(title).findObject(Ui.id("podcast_more_button"))?.click() ?: Ui.fail("the episode has no more button")
        return EpisodeSheetRobot().waitForShown()
    }

    /** True when the episode's row is dimmed as "Not available offline" (its content description says so). */
    fun isUnavailableOffline(title: String): Boolean {
        waitForEpisode(title)
        return rowOf(title).contentDescription?.contains(Ui.string(R.string.song_unavailable_offline)) == true
    }

    /** True when the episode's row offers the request-download button (the episode is not completed). */
    fun hasDownloadRequest(title: String): Boolean = rowOf(title).hasObject(Ui.id("podcast_download_request_button"))

    fun requestDownload(title: String) {
        waitForEpisode(title, REQUEST_LOOKUP_MS)
        val button = rowOf(title).findObject(Ui.id("podcast_download_request_button"))
            ?: Ui.fail("the episode has no request-download button")
        button.click()
    }

    /** True when the episode's play button is enabled (the episode is completed). */
    fun isPlayEnabled(title: String): Boolean = rowOf(title).findObject(Ui.id("podcast_play_button"))?.isEnabled == true

    private fun rowOf(title: String): UiObject2 {
        var level: UiObject2? = Ui.await("the episode", Ui.id("podcast_title_label", title))
        repeat(ROW_DEPTH) {
            level = level?.parent
            if (level?.hasObject(Ui.id("podcast_play_button")) == true) return level!!
        }
        Ui.fail("the row of the episode was not found")
    }

    fun back() = Ui.back()

    private companion object {
        const val ROW_DEPTH = 3
        const val EPISODE_GLANCE_MS = 8_000L
        const val REQUEST_LOOKUP_MS = 4_000L
    }
}

// ======================================================================================================
// Lyrics
// ======================================================================================================

/**
 * The lyrics sheet over the player (`bottom_sheet_player_lyrics`, hosting `inner_fragment_player_lyrics`).
 *
 * Handles: `player_lyrics_title`, `player_lyrics_artist`, the lyrics `now_playing_song_lyrics_text_view`
 * (lines separated by a blank line), the empty state `title_empty_description_label`, the buttons
 * `sync_lyrics_tap_button` (follow) and `download_lyrics_button`.
 *
 * What UI Automator cannot see is read in the app's process through [scenario]: the highlighted line
 * is a colour span on the text, and a tap on a line has to land on that line's own characters.
 */
internal class LyricsSheetRobot(private val scenario: ActivityScenario<MainActivity>) {
    private val textView get() = Ui.id("now_playing_song_lyrics_text_view")

    fun waitForShown(): LyricsSheetRobot {
        Ui.await("the lyrics sheet", Ui.id("player_lyrics_title"))
        return this
    }

    fun songTitle(): String = Ui.textOf("the title of the lyrics sheet", Ui.id("player_lyrics_title"))

    /**
     * Waits for the lyrics text to show; true when it did within [timeoutMs]. The sheet starts on its "no lyrics" state
     * and swaps to the text when the lyrics arrive, so the empty state is not an answer until the wait has passed.
     */
    fun awaitLyrics(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): Boolean = Ui.appears(textView, timeoutMs)

    fun isEmptyStateShown(): Boolean = Ui.isShown(By.text(Ui.string(R.string.description_empty_title)).pkg(Ui.packageName))

    /** The lines the sheet shows, in order (the text split at its blank lines). */
    fun lines(): List<String> =
        Ui.textOf("the lyrics", textView).split("\n").map { it.trim() }.filter { it.isNotEmpty() }

    fun waitForLines(expected: List<String>, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS) {
        try {
            Ui.until("the lyrics lines to show", timeoutMs) { lines() == expected }
        } catch (e: AssertionError) {
            val shown = runCatching { lines().size }.getOrNull()
            Ui.fail("${e.message}: the sheet shows ${shown ?: "no"} line(s) where ${expected.size} are expected, empty state ${isEmptyStateShown()}, song \"${runCatching { songTitle() }.getOrNull()}\"")
        }
    }

    /** The index of the highlighted line, or -1 when no line stands out (plain lyrics, or before the first line). */
    fun highlightedLine(): Int = onTextView { tv ->
        val text = tv.text as? Spanned ?: return@onTextView -1
        val spans = text.getSpans(0, text.length, ClickableSpan::class.java).sortedBy { text.getSpanStart(it) }
        if (spans.size < MIN_LINES_TO_TELL) return@onTextView -1
        val colors = spans.map { span -> TextPaint().also { span.updateDrawState(it) }.color }
        val counts = colors.groupingBy { it }.eachCount()
        if (counts.size != 2) -1 else colors.indexOfFirst { counts[it] == 1 }
    }

    /** How many lines carry a tap target (a synced variant gives each line one; plain lyrics none). */
    fun tappableLines(): Int = onTextView { tv ->
        val text = tv.text as? Spanned ?: return@onTextView 0
        text.getSpans(0, text.length, ClickableSpan::class.java).size
    }

    /** Taps the line at [index] on the screen, where its first characters are. */
    fun tapLine(index: Int) {
        val point = onTextView { tv ->
            val text = tv.text as Spanned
            val spans = text.getSpans(0, text.length, ClickableSpan::class.java).sortedBy { text.getSpanStart(it) }
            val layout = tv.layout ?: error("the lyrics have no layout yet")
            val line = layout.getLineForOffset(text.getSpanStart(spans[index]))
            val location = IntArray(2)
            tv.getLocationOnScreen(location)
            val x = location[0] + tv.totalPaddingLeft + layout.getLineLeft(line).toInt() + TAP_INSET_PX
            val y = location[1] + tv.totalPaddingTop + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2
            x to y
        }
        Ui.device.click(point.first, point.second)
    }

    fun tapFollowButton() {
        Ui.tap("the follow button", Ui.id("sync_lyrics_tap_button"))
    }

    fun close() {
        Ui.back()
        Ui.awaitGone("the lyrics sheet", Ui.id("player_lyrics_title"))
    }

    private fun <T> onTextView(block: (TextView) -> T): T {
        var result: Result<T>? = null
        scenario.onActivity { activity ->
            val sheet = activity.supportFragmentManager.findFragmentByTag("PlayerLyricsSheet")
            val view = sheet?.view?.findViewById<TextView>(R.id.now_playing_song_lyrics_text_view)
            result = runCatching { block(view ?: error("the lyrics text view is not on screen")) }
        }
        return result!!.getOrThrow()
    }

    private companion object {
        const val MIN_LINES_TO_TELL = 3
        const val TAP_INSET_PX = 24
    }
}

// ======================================================================================================
// Shares
// ======================================================================================================

/**
 * The Shared section of Home's Music tab and the sheet and dialog of a share.
 *
 * Handles: `shares_title_text_view`, `shares_recycler_view` (a horizontal paged grid), `shares_notice`;
 * a card's `share_title_text_view` (the description) and `share_subtitle_text_view` (the expiry text),
 * `share_button`; the sheet's `copy_link_text_view`, `update_share_preferences_text_view`,
 * `delete_share_text_view`; the update dialog's `share_description_text_view` and
 * `share_expiration_text_view` (it opens a date picker).
 */
internal class SharesRobot {
    private val scroll get() = Ui.id("fragment_home_nested_scroll_view")

    /** Scrolls Home to the Shared section's title. */
    fun scrollToSection(): SharesRobot {
        Ui.scrollTo("the Shared section", scroll, Ui.id("shares_title_text_view"))
        return this
    }

    fun isSectionShown(): Boolean = Ui.isShown(Ui.id("shares_title_text_view"))

    private fun card(description: String) = Ui.id("share_title_text_view", description)

    /** Scrolls the section to the card with this description, paging through the list sideways. */
    fun waitForShare(description: String, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): SharesRobot {
        scrollToSection()
        if (Ui.appears(card(description), timeoutMs.coerceAtMost(Ui.ACTION_TIMEOUT_MS))) return this
        for (direction in listOf(true, false)) {
            repeat(MAX_PAGES) {
                if (Ui.isShown(card(description))) return this
                swipeList(direction)
            }
        }
        if (!Ui.isShown(card(description))) Ui.fail("the share is not in the Shared section")
        return this
    }

    fun isShareShown(description: String): Boolean = Ui.isShown(card(description))

    /** The expiry text of the card with this description. */
    fun subtitleOf(description: String): String {
        waitForShare(description)
        repeat(SUBTITLE_ATTEMPTS) {
            // The list pages and settles under the robot: look the card up again each time.
            runCatching {
                var level: UiObject2? = Ui.await("the share card", card(description))
                repeat(ROW_DEPTH) {
                    level = level?.parent
                    level?.findObject(Ui.id("share_subtitle_text_view"))?.let { return it.text.orEmpty() }
                }
            }
            Ui.device.waitForIdle(1_000)
        }
        Ui.fail("the subtitle of the share card was not found")
    }

    /** Taps the card: the app opens the share's link. */
    fun tapShare(description: String) {
        waitForShare(description)
        Ui.tap("the share card", card(description))
    }

    /**
     * Long-presses the card: its sheet opens. The section's adapter is rebuilt (`notifyDataSetChanged`) each time Home's
     * `getShares` answer arrives, and on a loaded host a second answer can land during the press: the card is detached,
     * the press is cancelled and no sheet opens (E2E016 on Ampache, API 24, 2026-11-26: nothing for 20 s). So the press
     * is made again, up to [SHEET_ATTEMPTS] times, each after the card stopped moving and each judged by the sheet
     * showing within [SHEET_WAIT_MS]; a sheet that is already open is not pressed over.
     */
    fun openSheet(description: String): ShareSheetRobot {
        val sheet = Ui.id("delete_share_text_view")
        for (attempt in 1..SHEET_ATTEMPTS) {
            waitForShare(description)
            Pages.waitForStill(card(description))
            retry("the share card") { Ui.await("the share card", card(description)).longClick() }
            if (Ui.appears(sheet, SHEET_WAIT_MS)) return ShareSheetRobot().waitForShown()
        }
        Ui.fail("the share sheet did not open after $SHEET_ATTEMPTS long presses of the card")
    }

    private fun swipeList(forward: Boolean) {
        val bounds = Ui.await("the Shared list", Ui.id("shares_recycler_view")).visibleBounds
        val y = bounds.centerY()
        val from = if (forward) bounds.right - bounds.width() / 8 else bounds.left + bounds.width() / 8
        val to = if (forward) bounds.left + bounds.width() / 8 else bounds.right - bounds.width() / 8
        Ui.device.swipe(from, y, to, y, 30)
        Ui.device.waitForIdle(500)
    }

    private companion object {
        const val MAX_PAGES = 6
        const val ROW_DEPTH = 4
        const val SUBTITLE_ATTEMPTS = 4
        const val SHEET_ATTEMPTS = 4
        const val SHEET_WAIT_MS = 5_000L
    }
}

/** The sheet of a share (`bottom_sheet_share_dialog`). */
internal class ShareSheetRobot {
    fun waitForShown(): ShareSheetRobot {
        Ui.await("the share sheet", Ui.id("delete_share_text_view"))
        return this
    }

    fun title(): String = Ui.textOf("the title of the share sheet", Ui.id("share_title_text_view"))

    fun copyLink() = Ui.tap("Copy link", Ui.id("copy_link_text_view"))

    fun delete() = Ui.tap("Delete share", Ui.id("delete_share_text_view"))

    fun update(): ShareUpdateRobot {
        Ui.tap("Update share", Ui.id("update_share_preferences_text_view"))
        return ShareUpdateRobot().waitForShown()
    }
}

/** The update dialog of a share (`dialog_share_update`): a description and an expiry date from a date picker. */
internal class ShareUpdateRobot {
    fun waitForShown(): ShareUpdateRobot {
        Ui.await("the share update dialog", Ui.id("share_description_text_view"))
        return this
    }

    fun setDescription(description: String): ShareUpdateRobot {
        Ui.type("the description field", Ui.id("share_description_text_view"), description)
        return this
    }

    /**
     * Opens the date picker and chooses a day of the shown month later than today (the picker offers
     * today and later), or of the next month when the month is nearly over; then confirms.
     */
    fun pickLaterDate(): ShareUpdateRobot {
        Ui.tap("the expiration field", Ui.id("share_expiration_text_view"))
        val confirm = Ui.id("confirm_button")
        Ui.await("the date picker", confirm)
        val today = java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_MONTH)
        val lastDay = java.util.Calendar.getInstance().getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
        if (today + LATER_DAYS > lastDay) {
            Ui.tap("the next month", By.res(Ui.packageName, "month_navigation_next"))
            Ui.device.waitForIdle(500)
            Ui.tap("a day of next month", By.pkg(Ui.packageName).text(FIXED_DAY).clickable(true))
        } else {
            Ui.tap("a day of this month", By.pkg(Ui.packageName).text((today + LATER_DAYS).toString()).clickable(true))
        }
        Ui.tap("the date picker's OK", confirm)
        Ui.awaitGone("the date picker", confirm)
        return this
    }

    fun save() = AlertButtons.positive("the Save button")
    fun cancel() = AlertButtons.negative("the Cancel button")

    fun waitForClosed() {
        Ui.awaitGone("the share update dialog", Ui.id("share_description_text_view"))
    }

    private companion object {
        const val LATER_DAYS = 3
        const val FIXED_DAY = "15"
    }
}

/** The entries that create a share, and the check that they are there. */
internal object ShareEntries {
    /** Opens the song menu (the track's three dots) of the track row with this title on a song list. */
    fun openSongMenu(title: String): SongMenuRobot {
        Ui.scrollTo("the track", Ui.id("song_recycler_view"), Ui.id("search_result_song_title_text_view", title))
        var level: UiObject2? = Ui.await("the track", Ui.id("search_result_song_title_text_view", title))
        repeat(ROW_DEPTH) {
            level = level?.parent
            val more = level?.findObject(Ui.id("search_result_song_more_button"))
            if (more != null) {
                more.click()
                return SongMenuRobot().waitForShown()
            }
        }
        Ui.fail("the track's menu button was not found")
    }

    /** Opens the item menu of the album page (the toolbar's three dots). */
    fun openAlbumMenu(): AlbumMenuRobot {
        Ui.tap("the album's menu", Ui.id("action_more_options"))
        return AlbumMenuRobot().waitForShown()
    }

    /** From a playlist's page: its menu, Rename, the dialog; returns the dialog's robot. */
    fun openPlaylistDetails(): PlaylistDetailsRobot {
        Ui.tap("the playlist's menu", Ui.id("action_more_options"))
        Ui.tap("Rename in the playlist menu", Ui.id("edit_playlist_details_row"))
        return PlaylistDetailsRobot().waitForShown()
    }

    private const val ROW_DEPTH = 3
}

/** The song menu (`bottom_sheet_song_dialog`), for its Share row. */
internal class SongMenuRobot {
    fun waitForShown(): SongMenuRobot {
        Ui.await("the song menu", Ui.id("play_next_text_view"))
        return this
    }

    /** True when the Share row is on the menu (it is there only while sharing is on). */
    fun hasShare(): Boolean = Ui.isShown(Ui.id("share_text_view"))

    fun share() = Ui.tap("Share in the song menu", Ui.id("share_text_view"))
    fun close() = Ui.back()
}

/** The album menu (`bottom_sheet_album_dialog`), for its Share row. */
internal class AlbumMenuRobot {
    fun waitForShown(): AlbumMenuRobot {
        Ui.await("the album menu", Ui.id("play_next_text_view"))
        return this
    }

    fun hasShare(): Boolean = Ui.isShown(Ui.id("share_text_view"))
    fun share() = Ui.tap("Share in the album menu", Ui.id("share_text_view"))
    fun close() = Ui.back()
}

/** The playlist's rename dialog (`dialog_playlist_editor`) with its share icon. */
internal class PlaylistDetailsRobot {
    fun waitForShown(): PlaylistDetailsRobot {
        Ui.await("the playlist dialog", Ui.id("playlist_name_text_view"))
        return this
    }

    fun hasShare(): Boolean = Ui.isShown(Ui.id("playlist_share_button"))
    fun share() = Ui.tap("the share icon of the playlist dialog", Ui.id("playlist_share_button"))
    fun cancel() = AlertButtons.negative("the Cancel button")
}

/** Runs [block] again when the view it uses went stale. */
internal fun <T> retry(what: String, block: () -> T): T {
    var last: Throwable? = null
    repeat(3) {
        try {
            return block()
        } catch (e: androidx.test.uiautomator.StaleObjectException) {
            last = e
        } catch (e: IndexOutOfBoundsException) {
            last = e
            Ui.device.waitForIdle(500)
        }
    }
    Ui.fail("$what kept changing under the robot (${last?.javaClass?.simpleName})")
}
