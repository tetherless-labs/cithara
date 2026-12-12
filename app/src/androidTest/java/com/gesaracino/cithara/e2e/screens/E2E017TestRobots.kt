package com.gesaracino.cithara.e2e.screens

import androidx.annotation.StringRes
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import com.gesaracino.cithara.R
import java.util.regex.Pattern

/*
 * E2E-017: the helpers of the settings suite that the shared robots do not have. They live here, in a file
 * of their own, so that the suite adds nothing to `e2e/screens` and `e2e/support` (another end-to-end suite is
 * written at the same time).
 *
 * - robot extensions of [SettingsRobot]: leaving Settings from a page, the options of a list setting, a seek
 *   bar setting, the account card's server line, the summary of "Scan library";
 * - [SettingsSearchRobot]: the search of the main list (the bar, the field, the results);
 * - [ListDialog]: the dialog of a list setting;
 * - [PlaylistChooserRobot]: the "Add to a playlist" dialog.
 *
 * Nothing here puts an address, a user name, a secret or a token in a message.
 */

// ---- Settings

private fun rowTitle(@StringRes title: Int): BySelector = By.res("android:id/title").text(Ui.string(title)).pkg(Ui.packageName)

/**
 * Leaves Settings from one of its pages: back to the main list, back out. [SettingsRobot.close] waits for the
 * list's search row, which is scrolled away when the page was reached by scrolling the list.
 */
internal fun SettingsRobot.leave() {
    if (!isOpen()) return
    if (!isOnMainList()) {
        Ui.back()
        Ui.until("the Settings main list", Ui.ACTION_TIMEOUT_MS) { toolbarTitle() == Ui.string(R.string.menu_settings_button) }
    }
    Ui.back()
    Ui.awaitGone("Settings", Ui.id("settings_toolbar"))
}

/** The server line of the account card ("name · host:port"). */
internal fun SettingsRobot.accountServerLine(): String = Ui.textOf("the account's server line", Ui.id("account_server"))

/** True when the row with this title is shown and, once its page was left and opened again, still there. */
internal fun SettingsRobot.hasRow(@StringRes title: Int): Boolean = Ui.isShown(rowTitle(title))

/**
 * The options of the list setting with this title, in the order the dialog shows them. Opens the dialog, reads
 * every option (the dialog scrolls when the list is long) and closes it again without a choice.
 */
internal fun SettingsRobot.optionsOf(@StringRes title: Int): List<String> {
    tapRow(title)
    val options = ListDialog.options()
    ListDialog.dismiss()
    return options
}

/** Picks the option [option] of the list setting with this title (the dialog scrolls to it) and waits for the dialog to close. */
internal fun SettingsRobot.pick(@StringRes title: Int, option: String): SettingsRobot {
    tapRow(title)
    ListDialog.pick(option)
    return this
}

/**
 * The summary view of the "Music library" row. The section above it has the same title ("Music library"), so the title does
 * not tell them apart: the row is the one whose title has a summary beside it. Null while the row is not on screen (the app
 * hides it when the server has one library).
 */
internal fun SettingsRobot.musicLibrarySummary(): UiObject2? =
    Ui.device.findObjects(By.res("android:id/summary").pkg(Ui.packageName))
        .firstOrNull { runCatching { it.parent?.findObject(rowTitle(R.string.settings_music_library)) != null }.getOrDefault(false) }

/** The options of the "Music library" list, in order (the dialog is closed again without a choice). */
internal fun SettingsRobot.musicLibraryOptions(): List<String> {
    (musicLibrarySummary() ?: Ui.fail("the Music library row is not on screen")).click()
    val options = ListDialog.options()
    ListDialog.dismiss()
    return options
}

/** Picks [option] in the "Music library" list. */
internal fun SettingsRobot.pickMusicLibrary(option: String): SettingsRobot {
    (musicLibrarySummary() ?: Ui.fail("the Music library row is not on screen")).click()
    ListDialog.pick(option)
    return this
}

/**
 * The summary line of the row with this title and no other row's: [SettingsRobot.summaryOf] climbs three levels, which
 * reaches the next row's summary for a row that has none.
 */
internal fun SettingsRobot.ownSummaryOf(@StringRes title: Int): String {
    scrollToRow(title)
    var level: UiObject2? = Ui.await("the Settings row \"${Ui.string(title)}\"", rowTitle(title))
    repeat(2) {
        level = level?.parent
        level?.findObject(By.res("android:id/summary"))?.let { return it.text.orEmpty() }
    }
    return ""
}

/**
 * The switch of the row with this title, with the row moved clear of the system navigation bar first: a row at the bottom
 * edge has its switch out of the hierarchy, and the shared robot then climbs to another row's switch (FU-70).
 */
private fun SettingsRobot.switchInSafeArea(@StringRes title: Int): UiObject2 {
    scrollToRow(title)
    Pages.bringToUpperHalf(Ui.id("settings_container"), rowTitle(title))
    return viewInRow(title, By.res("android:id/switch_widget"), "switch", depth = 2)
}

/** True when the switch of the row with this title is on ([SettingsRobot.isSwitchOn] for a row at the bottom edge). */
internal fun SettingsRobot.isOn(@StringRes title: Int): Boolean = switchInSafeArea(title).isChecked

/** Taps the switch of the row with this title ([SettingsRobot.toggleSwitch] for a row at the bottom edge). */
internal fun SettingsRobot.flip(@StringRes title: Int): SettingsRobot {
    switchInSafeArea(title).click()
    return this
}

/** The dialog of a list setting (`ListPreference`): the options are the rows of a single choice list. */
internal object ListDialog {
    private val list get() = By.res(Pattern.compile(".*:id/select_dialog_listview")).pkg(Ui.packageName)
    private val option get() = By.res("android:id/text1").pkg(Ui.packageName)

    fun isShown(): Boolean = Ui.isShown(list)

    /** The options in order, scrolling the dialog's list when it is longer than the dialog. */
    fun options(): List<String> {
        Ui.await("the options of the list setting", list)
        return Pages.collectTexts(list, option)
    }

    /** Taps the option with this text, scrolling to it when needed, and waits for the dialog to go. */
    fun pick(text: String) {
        Ui.await("the options of the list setting", list)
        Pages.scrollTo("the option \"$text\"", list, By.res("android:id/text1").text(text))
        Ui.tap("the option \"$text\"", By.res("android:id/text1").text(text))
        Ui.awaitGone("the options of the list setting", list)
    }

    /** Closes the dialog without a choice. */
    fun dismiss() {
        if (isShown()) {
            Ui.back()
            Ui.awaitGone("the options of the list setting", list)
        }
    }
}

/**
 * The value of the seek bar setting with this title (the number the row shows at its right), 0 to [max]. The row is
 * a `SeekBarPreference`: `seekbar` and `seekbar_value` are its views.
 */
internal fun SettingsRobot.seekBarValue(@StringRes title: Int): Int {
    scrollToRow(title)
    return viewInRow(title, Ui.id("seekbar_value"), "value").text.orEmpty().trim().toIntOrNull()
        ?: Ui.fail("the seek bar row shows no number")
}

/** A view of the row with this title: found from the title, going up until the row holds [view]. */
private fun viewInRow(@StringRes title: Int, view: BySelector, what: String, depth: Int = 4): UiObject2 {
    var level: UiObject2? = Ui.await("the Settings row \"${Ui.string(title)}\"", rowTitle(title))
    repeat(depth) {
        level = level?.parent
        level?.findObject(view)?.let { return it }
    }
    Ui.fail("the Settings row \"${Ui.string(title)}\" has no $what")
}

/**
 * Sets the seek bar setting with this title to [value] (0 to [max]) with a tap on the bar at that point, the way a
 * finger sets it, and waits until the row shows the value. Tries the neighbours of the point when the first tap lands on
 * another step (the bar has an inner padding).
 */
internal fun SettingsRobot.setSeekBar(@StringRes title: Int, value: Int, max: Int): SettingsRobot {
    require(value in 0..max) { "a step of the seek bar" }
    scrollToRow(title)
    for (nudge in intArrayOf(0, 1, -1, 2, -2)) {
        if (seekBarValue(title) == value) return this
        val bounds = viewInRow(title, Ui.id("seekbar"), "seek bar").visibleBounds
        val padding = (bounds.width() * SEEK_BAR_PADDING).toInt()
        val width = bounds.width() - 2 * padding
        val x = bounds.left + padding + (width.toFloat() * value / max).toInt() + nudge * width / (max * 4)
        Ui.device.click(x.coerceIn(bounds.left + 1, bounds.right - 1), bounds.centerY())
        Ui.device.waitForIdle(600)
        if (runCatching { seekBarValue(title) }.getOrNull() == value) return this
    }
    Ui.fail("the seek bar of ${Ui.string(title)} did not reach $value (it shows ${seekBarValue(title)})")
}

private const val SEEK_BAR_PADDING = 0.04f

// ---- The search of the main list

/**
 * The search of Settings' main list: a bar (the row titled "Search settings") that opens the search field in the toolbar,
 * and the results in place of the list. A result is the title of a setting with the page and section it lives in.
 *
 * Handles: the field `search_src_text` (AppCompat's SearchView), the status line `settings_search_status`, a result's
 * `settings_search_result_title` and `settings_search_result_breadcrumb`.
 */
internal class SettingsSearchRobot {
    private val field get() = By.res(Pattern.compile(".*:id/search_src_text")).pkg(Ui.packageName)

    /** Taps the search bar of the main list and waits for the search field. */
    fun open(): SettingsSearchRobot {
        Ui.tap("the search bar of Settings", rowTitle(R.string.settings_search_hint))
        Ui.await("the search field of Settings", field)
        return this
    }

    fun isOpen(): Boolean = Ui.isShown(field)

    /** Types [query] in the field. */
    fun type(query: String): SettingsSearchRobot {
        Ui.type("the search field of Settings", field, query)
        return this
    }

    /** The line under the field: the number of results, the hint or the "no match" message. */
    fun status(): String = Ui.device.findObject(Ui.id("settings_search_status"))?.text.orEmpty()

    /** Waits until the status line says exactly [text]. */
    fun waitForStatus(text: String): SettingsSearchRobot {
        Ui.until("the search status \"$text\"", Ui.ACTION_TIMEOUT_MS) { status() == text }
        return this
    }

    /** The titles of the results on screen. */
    fun resultTitles(): List<String> = Ui.textsOf(Ui.id("settings_search_result_title"))

    /** The "Page > Section" line of the result with this title. */
    fun breadcrumbOf(title: String): String {
        val row = resultRow(title)
        return row.findObject(Ui.id("settings_search_result_breadcrumb"))?.text.orEmpty()
    }

    fun waitForResult(title: String): SettingsSearchRobot {
        Ui.await("the search result \"$title\"", Ui.id("settings_search_result_title", title), Ui.ACTION_TIMEOUT_MS)
        return this
    }

    /** Taps the result with this title: the search closes and the page of the setting opens. */
    fun openResult(title: String) {
        Ui.tap("the search result \"$title\"", Ui.id("settings_search_result_title", title))
    }

    private fun resultRow(title: String): UiObject2 {
        var level: UiObject2? = Ui.await("the search result \"$title\"", Ui.id("settings_search_result_title", title), Ui.ACTION_TIMEOUT_MS)
        repeat(3) {
            level = level?.parent
            val row = level
            if (row != null && row.findObject(Ui.id("settings_search_result_breadcrumb")) != null) return row
        }
        Ui.fail("the search result \"$title\" has no page line")
    }
}

// ---- The player

/**
 * The `format` and `maxBitRate` the current item of the player streams with, read from the item's address: only those two
 * values leave this function, never the address (it carries the account's token). Null for a value the address lacks, or
 * for both when the controller's copy of the item has no address.
 */
internal fun com.gesaracino.cithara.e2e.support.PlaybackProbe.currentTranscoding(): Pair<String?, String?> {
    var result: Pair<String?, String?> = null to null
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val uri = future.get().currentMediaItem?.localConfiguration?.uri
        result = uri?.getQueryParameter("format") to uri?.getQueryParameter("maxBitRate")
    }
    return result
}

// ---- The playlist chooser

/** The "Add to a playlist" dialog (`dialog_playlist_chooser`): a row per playlist, found by its name. */
internal object PlaylistChooserRobot {
    private val list get() = Ui.id("playlist_dialog_recycler_view")

    fun waitForShown() {
        Ui.await("the playlist chooser", list)
    }

    /** Scrolls to the playlist with this name and taps it. The dialog closes. */
    fun choose(name: String) {
        waitForShown()
        val row = Ui.id("playlist_dialog_title_text_view", name)
        Pages.scrollTo("the playlist \"$name\" in the chooser", list, row)
        // A tap right after a swipe can be taken by the fling as the touch that stops it: let the list settle, and tap again
        // once if the dialog is still there a few seconds later (a playlist is added by one tap, so the second tap finds no dialog).
        Pages.waitForStill(row)
        Ui.tap("the playlist \"$name\"", row)
        if (androidx.test.uiautomator.Until.gone(list).let { Ui.device.wait(it, 4_000L) } != true) {
            if (Ui.isShown(row)) Ui.tap("the playlist \"$name\"", row)
        }
        Ui.awaitGone("the playlist chooser", list)
    }
}


