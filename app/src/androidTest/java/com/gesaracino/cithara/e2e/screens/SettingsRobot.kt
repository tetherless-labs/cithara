package com.gesaracino.cithara.e2e.screens

import androidx.annotation.StringRes
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import com.gesaracino.cithara.R

/**
 * Settings (`fragment_settings`): a toolbar over one page at a time. The main list is the first
 * page, each of its rows opens a page of its own on top of it, and back goes to the list first.
 *
 * Handles:
 * - the toolbar: `settings_toolbar` (its title is a text view without an id: [toolbarTitle]), the
 *   page area `settings_container`;
 * - the entrance: the toolbar action `action_settings` on the tabs that have the app bar (Home,
 *   Library, Downloads);
 * - the main list: the search row (its title is `R.string.settings_search_hint`), the account card
 *   (`account_username`, `account_server`, `account_status`, `account_sign_out`), the page rows by
 *   their titles (`android:id/title`, texts from the app's resources such as
 *   `R.string.settings_page_playback_title`);
 * - a page: rows by title (`android:id/title`); a switch row's `android:id/switch_widget`.
 *
 * Rows have no id (they are preferences); they are found by the title the app shows, from its own
 * string resources, so the robot follows the device language.
 */
internal class SettingsRobot {
    private val toolbar get() = Ui.id("settings_toolbar")
    private val container get() = Ui.id("settings_container")

    // ---- Opening and closing

    /** Taps the settings action of the app bar and waits for the main list. */
    fun open(): SettingsRobot {
        Ui.tap("the Settings action of the app bar", Ui.id("action_settings"))
        return waitForMainList()
    }

    /** Waits for Settings, on its main list (the title says Settings and the search row is there). */
    fun waitForMainList(): SettingsRobot {
        Ui.await("the Settings screen", toolbar)
        Ui.await("the Settings main list", rowTitle(R.string.settings_search_hint))
        return this
    }

    /** True when Settings is on screen. */
    fun isOpen(): Boolean = Ui.isShown(toolbar)

    /** True when Settings is on its main list (not inside a page). */
    fun isOnMainList(): Boolean = isOpen() && Ui.isShown(rowTitle(R.string.settings_search_hint))

    /** Goes back one level: from a page to the list, from the list out of Settings. */
    fun back(): SettingsRobot {
        Ui.back()
        return this
    }

    /** Goes back to the main list and out of Settings, to the screen that opened it. */
    fun close() {
        // From a page: back once to the list; from the list: back once more out of Settings.
        if (isOpen() && !isOnMainList()) {
            Ui.back()
            Ui.until("the Settings main list") { isOnMainList() }
        }
        if (isOpen()) Ui.back()
        Ui.awaitGone("Settings", toolbar)
    }

    // ---- Pages and rows

    /** The title the toolbar shows: "Settings" on the list, the page's title inside a page. */
    fun toolbarTitle(): String {
        val bar = Ui.await("the Settings toolbar", toolbar)
        return bar.findObject(By.clazz("android.widget.TextView"))?.text.orEmpty()
    }

    /** Opens the page whose row has this title (for example `R.string.settings_page_playback_title`) and waits for its toolbar title. */
    fun openPage(@StringRes title: Int): SettingsRobot {
        val text = Ui.string(title)
        scrollToRow(title)
        Ui.tap("the Settings row \"$text\"", rowTitle(title))
        Ui.until("the Settings page \"$text\"") { toolbarTitle() == text }
        return this
    }

    /** Scrolls the page to the row with this title. */
    fun scrollToRow(@StringRes title: Int): SettingsRobot {
        Ui.scrollTo("the Settings row \"${Ui.string(title)}\"", container, rowTitle(title))
        return this
    }

    /** True when a row with this title is on screen now. */
    fun isRowShown(@StringRes title: Int): Boolean = Ui.isShown(rowTitle(title))

    /** Taps the row with this title. */
    fun tapRow(@StringRes title: Int): SettingsRobot {
        scrollToRow(title)
        Ui.tap("the Settings row \"${Ui.string(title)}\"", rowTitle(title))
        return this
    }

    /** True when the switch of the row with this title is on. Fails when the row has no switch. */
    fun isSwitchOn(@StringRes title: Int): Boolean {
        scrollToRow(title)
        return switchOf(title).isChecked
    }

    /** Taps the switch of the row with this title. */
    fun toggleSwitch(@StringRes title: Int): SettingsRobot {
        scrollToRow(title)
        switchOf(title).click()
        return this
    }

    // ---- E2E-010 additions: a row's summary and state, and the "Stop recording?" question.

    /** The summary line under the row with this title (empty when it has none). */
    fun summaryOf(@StringRes title: Int): String {
        scrollToRow(title)
        var level: UiObject2? = Ui.await("the Settings row \"${Ui.string(title)}\"", rowTitle(title))
        repeat(SWITCH_SEARCH_DEPTH) {
            level = level?.parent
            level?.findObject(By.res("android:id/summary"))?.let { return it.text.orEmpty() }
        }
        return ""
    }

    /** True when the row with this title is enabled (a disabled preference greys its views, the title included). */
    fun isRowEnabled(@StringRes title: Int): Boolean {
        scrollToRow(title)
        return Ui.await("the Settings row \"${Ui.string(title)}\"", rowTitle(title)).isEnabled
    }

    /**
     * Goes back from a page to the main list and scrolls the list to its top. The list comes back at
     * the scroll position the page was opened from (the page rows are far down), so the search row
     * and the account card, with Sign out, are off screen until it is scrolled up.
     */
    fun backToMainList(): SettingsRobot {
        Ui.back()
        scrollToRow(R.string.settings_search_hint)
        return waitForMainList()
    }

    /** Waits for the "Stop recording?" question of the server log switch. */
    fun waitForStopRecordingQuestion(): SettingsRobot {
        Ui.await("the question \"Stop recording?\"", By.text(Ui.string(R.string.settings_server_log_stop_title)))
        return this
    }

    /** Answers "Stop recording?": "Turn off" ([turnOff]) or "Cancel"; waits for the question to go. */
    fun answerStopRecording(turnOff: Boolean): SettingsRobot {
        val label = Ui.string(if (turnOff) R.string.settings_server_log_stop_confirm else R.string.settings_server_log_stop_cancel)
        Ui.tap("the ${if (turnOff) "Turn off" else "Cancel"} button", By.res("android:id/button" + if (turnOff) "1" else "2").text(label))
        Ui.awaitGone("the question \"Stop recording?\"", By.text(Ui.string(R.string.settings_server_log_stop_title)))
        return this
    }

    private fun rowTitle(@StringRes title: Int): BySelector = By.res("android:id/title").text(Ui.string(title)).pkg(Ui.packageName)

    /** The switch of a row: found from the row's title, going up until the row holds a switch. */
    private fun switchOf(@StringRes title: Int): UiObject2 {
        var level: UiObject2? =Ui.await("the Settings row \"${Ui.string(title)}\"", rowTitle(title))
        repeat(SWITCH_SEARCH_DEPTH) {
            level = level?.parent
            level?.findObject(By.res("android:id/switch_widget"))?.let { return it }
        }
        Ui.fail("the Settings row \"${Ui.string(title)}\" has no switch")
    }

    // ---- The account card

    /** The user name on the account card. */
    fun accountUser(): String = Ui.textOf("the account card", Ui.id("account_username"))

    /** What the account card says about the connection ("Online", "Offline mode"). */
    fun accountStatus(): String = Ui.textOf("the account status", Ui.id("account_status"))

    /** Taps "Sign out" on the account card. */
    fun signOut() {
        Ui.tap("the Sign out button", Ui.id("account_sign_out"))
    }

    private companion object {
        const val SWITCH_SEARCH_DEPTH = 3
    }
}
