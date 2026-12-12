package com.gesaracino.cithara.e2e.screens

import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import com.gesaracino.cithara.R

/**
 * The sign-in screens: the server list (`fragment_login`), and the server form
 * (`fragment_login_server`, opened by the list's "Add server" button, or on its own by
 * `LoginActivity` with `SELECT_FRAGMENT = SERVERS_FRAGMENT`).
 *
 * Handles (ids; the form's texts come from the app's resources):
 * - list: `login_title`, `server_list_empty` (no server saved), `server_list_empty_add`,
 *   `new_login_button`, the rows' `server_name` (found by text), `server_more`;
 * - form: `server_form_title`, `server_form_close`, `server_public_url_field`, `server_user_field`,
 *   `server_password_field`, `server_name_field`, `server_test_button`, `server_test_result` with
 *   its `server_test_result_title` and `server_test_result_detail`, `server_advanced_header`,
 *   `serverPlaintextPassowrd` (the Legacy switch; the id is spelled like that in the layout),
 *   `server_save_sign_in_button`, `server_save_button`.
 *
 * The robot types what it is given and never says it: a message names a field, not its value.
 * It does not sign the app in by itself in a way a test relies on: the end-to-end tests provision a
 * server with `Provisioner`; this robot is for the tests of the sign-in screens themselves.
 */
internal class SignInRobot {
    /** What the form's "Test connection" ended with. */
    enum class TestOutcome {
        /** "Connected and signed in". */
        ONLINE,

        /** "Couldn't sign in": the server answered and refused the account (or the method). */
        SIGN_IN_FAILED,

        /** "Couldn't reach the server" or the local-network hint. */
        UNREACHABLE,
    }

    // ---- The server list

    /** Waits for the server list (the welcome of the first run, or the list of saved servers). */
    fun waitForServerList(): SignInRobot {
        Ui.await("the server list", Ui.id("login_title"))
        return this
    }

    /** True when the list has no server (it shows the welcome and its own "Add server" button). */
    fun isListEmpty(): Boolean = Ui.isShown(Ui.id("server_list_empty"))

    /** Taps "Add server" (the welcome's button when the list is empty, the floating one otherwise) and waits for the form. */
    fun tapAddServer(): SignInRobot {
        waitForServerList()
        val empty = Ui.appears(Ui.id("server_list_empty_add"))
        Ui.tap("the Add server button", Ui.id(if (empty) "server_list_empty_add" else "new_login_button"))
        return waitForForm()
    }

    /** Waits for the card of a saved server, found by the name the list shows. */
    fun waitForServer(name: String): SignInRobot {
        Ui.await("the server \"$name\" in the list", serverName(name))
        return this
    }

    /** Taps the card of a saved server, which signs in to it. */
    fun tapServer(name: String) {
        Ui.tap("the server \"$name\" in the list", serverName(name))
    }

    private fun serverName(name: String): BySelector = Ui.id("server_name", name)

    // ---- The server form

    /** Waits for the server form. */
    fun waitForForm(): SignInRobot {
        Ui.await("the server form", Ui.id("server_form_title"))
        Ui.await("the address field of the server form", Ui.id("server_public_url_field"))
        return this
    }

    /** True when the form is on screen. */
    fun isFormShown(): Boolean = Ui.isShown(Ui.id("server_form_title"))

    /**
     * Fills the main fields. [name] is the optional name of the server row; null leaves it empty.
     * The values are typed as they are and never put in a message.
     */
    fun fill(address: String, user: String, password: String, name: String? = null): SignInRobot {
        waitForForm()
        Ui.type("the address field", Ui.id("server_public_url_field"), address)
        Ui.type("the username field", Ui.id("server_user_field"), user)
        Ui.type("the password field", Ui.id("server_password_field"), password)
        if (name != null) Ui.type("the name field", scrollToField("server_name_field"), name)
        return this
    }

    /**
     * Checks that the three main fields hold what [fill] was given, without saying what they hold.
     * Fails naming the field that differs.
     */
    fun assertFilled(address: String, user: String, password: String): SignInRobot {
        check("address", "server_public_url_field", address)
        check("username", "server_user_field", user)
        check("password", "server_password_field", password)
        return this
    }

    private fun check(label: String, id: String, expected: String) {
        // The address may be shown as typed; the others are exactly what was typed. A password field
        // reports its text masked in some versions, so only its length is compared there.
        val hint = when (id) {
            "server_public_url_field" -> R.string.server_form_address
            "server_user_field" -> R.string.server_form_username
            else -> R.string.la_server_field_server_pass
        }
        val shown = Ui.withoutHint(Ui.textOf("the $label field", Ui.id(id)), hint)
        val same = if (id == "server_password_field") shown.length == expected.length else shown == expected
        if (!same) Ui.fail("the $label field does not hold what was typed")
    }

    /** Opens the "Advanced options" section when it is closed. */
    fun openAdvanced(): SignInRobot {
        // The form may be scrolled (after the name field was filled): on API 24 the views that scrolled out of sight are not in the
        // tree, so the address field is not waited for, the form's own scrolling container is.
        Ui.awaitAny("the server form", Ui.id("server_form_title"), Ui.id("server_public_url_field"), Ui.id("scrollable"))
        // Not on screen does not mean closed: the section may be open with its field below the visible part of the form (API 24 shows
        // only what is on screen), and a tap on the header would close it. [scrollToAdvanced] looks first, then opens, then scrolls.
        if (!Ui.isShown(Ui.id("serverPlaintextPassowrd"))) scrollToAdvanced("serverPlaintextPassowrd")
        return this
    }

    /** Sets the Legacy sign-in switch (password sent as it is, for Nextcloud Music) on or off. */
    fun setLegacySignIn(on: Boolean): SignInRobot {
        openAdvanced()
        val switch = Ui.id("serverPlaintextPassowrd")
        Ui.scrollTo("the Legacy sign-in switch", Ui.id("scrollable"), switch)
        if (Ui.isChecked("the Legacy sign-in switch", switch) != on) Ui.tap("the Legacy sign-in switch", switch)
        Ui.until("the Legacy sign-in switch to be ${if (on) "on" else "off"}") {
            Ui.isChecked("the Legacy sign-in switch", switch, Ui.GLANCE_TIMEOUT_MS) == on
        }
        return this
    }

    /**
     * Taps "Test connection" and waits for the answer, which is what the app tested with the typed
     * values only (nothing is saved, the app stays signed out).
     */
    fun testConnection(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): TestOutcome {
        Ui.tap("the Test connection button", scrollToField("server_test_button"))
        // The test button reads "Testing..." while it runs; the result box shows when it is done.
        Ui.await("the result of the connection test", Ui.id("server_test_result"), timeoutMs)
        val title = Ui.textOf("the title of the test result", Ui.id("server_test_result_title"))
        return when (title) {
            Ui.string(R.string.server_form_test_ok) -> TestOutcome.ONLINE
            Ui.string(R.string.server_form_test_signin_failed) -> TestOutcome.SIGN_IN_FAILED
            else -> TestOutcome.UNREACHABLE
        }
    }

    /** "Save and sign in": the server is saved and the app signs in to it. */
    fun saveAndSignIn() {
        Ui.tap("the Save and sign in button", Ui.id("server_save_sign_in_button"))
    }

    /** "Save without signing in": the server is saved to the list and the form closes. */
    fun saveWithoutSigningIn() {
        Ui.tap("the Save without signing in button", Ui.id("server_save_button"))
    }

    /** Closes the form with its close button (nothing is saved). */
    fun closeForm(): SignInRobot {
        Ui.tap("the close button of the server form", Ui.id("server_form_close"))
        Ui.awaitGone("the server form", Ui.id("server_form_title"))
        return this
    }

    // ---- E2E-010 additions: the cards, the actions sheet, the dialogs and the form's details.
    // Everything below only adds to the robot; no method above was changed.

    /** An action of the actions sheet of a server card (`bottom_sheet_server_actions`). */
    enum class ServerAction(val id: String) {
        SIGN_IN("action_sign_in"),
        EDIT("action_edit"),
        TEST("action_test"),
        DUPLICATE("action_duplicate"),
        DELETE("action_delete"),
    }

    /** True when a card with this server name is on screen now. */
    fun isServerListed(name: String): Boolean = Ui.isShown(serverName(name))

    /** The names of the cards on screen. */
    fun listedServerNames(): List<String> = Ui.textsOf(Ui.id("server_name"))

    /** Waits until the card of this server is gone from the list. */
    fun waitForServerGone(name: String): SignInRobot {
        Ui.awaitGone("the server \"$name\" in the list", serverName(name))
        return this
    }

    /** The account line of the card (`user · host:port`). */
    fun accountLineOf(name: String): String = cardText(name, "server_account_line") ?: Ui.fail("the card of \"$name\" has no account line")

    /** The status line of the card ("Online · Navidrome 0.64.2", "Wrong username or password", ...). */
    fun statusOf(name: String): String = cardText(name, "server_status") ?: Ui.fail("the card of \"$name\" has no status line")

    /** Waits until the status line of the card is neither "Checking..." nor "Signing in..." and returns it. */
    fun waitForSettledStatus(name: String, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): String {
        val busy = listOf(Ui.string(R.string.server_status_checking), Ui.string(R.string.server_status_signing_in))
        Ui.until("the status of \"$name\" to settle", timeoutMs) { statusOf(name) !in busy }
        return statusOf(name)
    }

    /** "Signed in with a token" or "Signed in with your password" under an online card; null when the card shows none. */
    fun methodOf(name: String): String? = cardText(name, "server_method")?.takeIf { it.isNotEmpty() }

    /** Waits for the method line of the card and returns it. */
    fun waitForMethod(name: String, timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): String {
        var found: String? = null
        Ui.until("the sign-in method line of \"$name\"", timeoutMs) {
            found = methodOf(name)
            found != null
        }
        return found!!
    }

    /** True when the card carries the "LAST USED" chip. */
    fun isLastUsed(name: String): Boolean = cardText(name, "server_last_used") != null

    /** Opens the actions sheet of the card (its three-dot button) and waits for it. */
    fun openActions(name: String): SignInRobot {
        Ui.tap("the actions button of \"$name\"", Ui.id("server_more").desc(Ui.string(R.string.server_card_more_actions, name)))
        Ui.await("the actions sheet", Ui.id("action_sign_in"))
        return this
    }

    /** Taps an action of the sheet that is open. The sheet closes, except for [ServerAction.TEST], which keeps it open. */
    fun tapAction(action: ServerAction): SignInRobot {
        Ui.tap("the action ${action.name} of the sheet", Ui.id(action.id))
        return this
    }

    /** The status line in the header of the open actions sheet. */
    fun sheetStatus(): String = Ui.textOf("the status in the actions sheet", Ui.id("sheet_status"))

    /** Closes the actions sheet with the back key. */
    fun closeActions(): SignInRobot {
        Ui.back()
        Ui.awaitGone("the actions sheet", Ui.id("action_sign_in"))
        return this
    }

    /** Pulls the list down to check every server again (the caller waits for the statuses with [waitForSettledStatus]). */
    fun pullToRefresh(): SignInRobot {
        val bounds = Ui.await("the server list", Ui.id("swipe_refresh")).visibleBounds
        val x = bounds.centerX()
        Ui.device.swipe(x, bounds.top + bounds.height() / 4, x, bounds.top + bounds.height() * 3 / 4, PULL_STEPS)
        return this
    }

    /** True when the confirmation of "Delete <name>?" is on screen. */
    fun isDeleteDialogShown(name: String): Boolean = Ui.isShown(By.text(Ui.string(R.string.server_delete_title, name)))

    /** Waits for the delete confirmation of the server. */
    fun waitForDeleteDialog(name: String): SignInRobot {
        Ui.await("the delete confirmation of \"$name\"", By.text(Ui.string(R.string.server_delete_title, name)))
        return this
    }

    /** Taps "Delete" (when [confirm]) or "Cancel" in the delete confirmation and waits for it to go. */
    fun answerDelete(name: String, confirm: Boolean): SignInRobot {
        val label = if (confirm) Ui.string(R.string.server_delete_confirm) else Ui.string(android.R.string.cancel)
        Ui.tap("the ${if (confirm) "Delete" else "Cancel"} button", By.res("android:id/button" + if (confirm) "1" else "2").text(label))
        Ui.awaitGone("the delete confirmation of \"$name\"", By.text(Ui.string(R.string.server_delete_title, name)))
        return this
    }

    /** True while the question "Send your password to this server?" is on screen. */
    fun isConsentShown(): Boolean = Ui.isShown(By.text(Ui.string(R.string.signin_password_consent_title)))

    /** Waits for the password question of a plain-HTTP sign-in (AUTH-005). */
    fun waitForConsent(timeoutMs: Long = Ui.SCREEN_TIMEOUT_MS): SignInRobot {
        Ui.await("the question about sending the password", By.text(Ui.string(R.string.signin_password_consent_title)), timeoutMs)
        return this
    }

    /** Answers the password question: "Send password" ([send]) or "Cancel", and waits for the dialog to go. */
    fun answerConsent(send: Boolean): SignInRobot {
        val label = Ui.string(if (send) R.string.signin_password_consent_continue else R.string.signin_password_consent_cancel)
        Ui.tap("the ${if (send) "Send password" else "Cancel"} button", By.res("android:id/button" + if (send) "1" else "2").text(label))
        Ui.awaitGone("the password question", By.text(Ui.string(R.string.signin_password_consent_title)))
        return this
    }

    /** The text of the message bar (a snackbar) that is on screen now; null when there is none. */
    fun snackbarText(): String? = Ui.device.findObject(Ui.id("snackbar_text"))?.text

    /** Waits for a message bar and returns its text. */
    fun waitForSnackbar(timeoutMs: Long = Ui.ACTION_TIMEOUT_MS): String {
        var text: String? = null
        Ui.until("a message bar", timeoutMs) {
            text = snackbarText()
            text != null
        }
        return text!!
    }

    /** True when a message bar offers this action label ("Retry"). */
    fun snackbarOffers(label: String): Boolean = Ui.isShown(Ui.id("snackbar_action", label))

    /** True when the form shows this text (a field error such as "Mandatory field"). */
    fun formShows(text: String): Boolean = Ui.appears(By.text(text), Ui.ACTION_TIMEOUT_MS)

    /** Replaces the text of the password field (the value is never put in a message). */
    fun typePassword(password: String): SignInRobot {
        // The form may be scrolled down (after "Test connection" or the Advanced options): on API 24 a field out of sight is not in the
        // tree, so it is scrolled to first (a field already on screen is not scrolled).
        Ui.type("the password field", scrollToField("server_password_field"), password)
        return this
    }

    /** Replaces the text of the address field. */
    fun typeAddress(address: String): SignInRobot {
        Ui.type("the address field", scrollToField("server_public_url_field"), address)
        return this
    }

    /** True when the connection test's result box is on screen. */
    fun isTestResultShown(): Boolean = Ui.isShown(Ui.id("server_test_result"))

    /** The detail line of the connection test's result (empty when it has none). */
    fun testResultDetail(): String = Ui.device.findObject(Ui.id("server_test_result_detail"))?.text.orEmpty()

    /** The text of the name field of the form. */
    fun nameFieldText(): String = Ui.withoutHint(Ui.textOf("the name field", scrollToField("server_name_field")), R.string.server_form_name)

    /** The note under "Custom HTTP headers" in the Advanced options ("None", "1 header · sent only to this server"). */
    fun headersNote(): String {
        scrollToAdvanced("server_headers_note")
        return Ui.textOf("the custom headers note", Ui.id("server_headers_note"))
    }

    /**
     * Brings a view of the Advanced options into view, opening the section when it is closed. The form
     * may be scrolled (the address field is off screen), so [openAdvanced], which waits for the top of
     * the form, is not used: a view of the open section is looked for first, and the header is tapped
     * only when the section turned out to be closed.
     */
    private fun scrollToAdvanced(id: String) {
        val open = runCatching { Ui.scrollTo("the field $id", Ui.id("scrollable"), Ui.id(id), ADVANCED_LOOK_MS) }.isSuccess
        if (!open) {
            Ui.tap("the Advanced options header", scrollToField("server_advanced_header"))
            Ui.scrollTo("the field $id", Ui.id("scrollable"), Ui.id(id))
        }
    }

    /**
     * Opens the custom headers dialog, types [text] (one `Name: Value` per line) and taps OK. When the
     * text is refused the dialog stays open: [headersDialogError] reads the reason, and
     * [cancelHeadersDialog] closes it.
     */
    fun enterHeaders(text: String): SignInRobot {
        // A tap on the button can be lost while the form still settles after the scroll (Navidrome, API 37, 2026-11-26: the
        // dialog never opened and the input was waited for 10 s): when the dialog is not there within HEADERS_DIALOG_WAIT_MS
        // the button is brought into view and tapped again, up to HEADERS_DIALOG_TAPS times.
        for (attempt in 1..HEADERS_DIALOG_TAPS) {
            scrollToAdvanced("server_headers_button")
            Ui.tap("the custom headers button", Ui.id("server_headers_button"))
            if (Ui.appears(Ui.id("option_input"), HEADERS_DIALOG_WAIT_MS)) break
        }
        Ui.type("the custom headers input", Ui.id("option_input"), text)
        Ui.tap("the OK button of the headers dialog", By.res("android:id/button1").text(Ui.string(android.R.string.ok)))
        return this
    }

    /** True while the custom headers dialog is open. */
    fun isHeadersDialogShown(): Boolean = Ui.isShown(Ui.id("option_input"))

    /** The error the headers dialog shows for a refused line ("Invalid header on line 1. Use Name: Value"). */
    fun headersDialogError(): String? = Ui.device.findObject(By.pkg(Ui.packageName).textStartsWith("Invalid header"))?.text

    /** Closes the custom headers dialog with Cancel. */
    fun cancelHeadersDialog(): SignInRobot {
        Ui.tap("the Cancel button of the headers dialog", By.res("android:id/button2").text(Ui.string(android.R.string.cancel)))
        Ui.awaitGone("the headers dialog", Ui.id("option_input"))
        return this
    }

    private fun card(name: String): BySelector =
        By.res(Ui.packageName, "server_card").hasDescendant(serverName(name))

    /**
     * The text of the child with this id inside the card of [name], or null when the card has no such
     * child on screen (a view that is gone is not in the tree). The card is looked up again when it
     * redraws under the call.
     */
    private fun cardText(name: String, id: String): String? {
        repeat(CARD_ATTEMPTS) {
            try {
                val card = Ui.await("the server \"$name\" in the list", card(name))
                return card.findObject(Ui.id(id))?.text.orEmpty()
                    .let { text -> if (card.hasObject(Ui.id(id))) text else null }
            } catch (_: StaleObjectException) {
                // The list redrew between the lookup and the read: look up again.
            }
        }
        Ui.fail("the card of \"$name\" kept changing under the robot")
    }

    private companion object {
        const val PULL_STEPS = 30
        const val CARD_ATTEMPTS = 3
        const val ADVANCED_LOOK_MS = 6_000L
        const val HEADERS_DIALOG_WAIT_MS = 4_000L
        const val HEADERS_DIALOG_TAPS = 3
    }

    /** Brings the form's field into view and returns its selector. */
    private fun scrollToField(id: String): BySelector {
        Ui.scrollTo("the field $id", Ui.id("scrollable"), Ui.id(id))
        return Ui.id(id)
    }
}
