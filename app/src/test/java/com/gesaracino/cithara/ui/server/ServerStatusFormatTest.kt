package com.gesaracino.cithara.ui.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The line a status gives: a refused method is not a wrong password. */
@RunWith(AndroidJUnit4::class)
class ServerStatusFormatTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun text(status: ServerStatus) = ServerStatusFormat.text(context, status)

    @Test
    fun wrongCredentialsStillSaysWrongUsernameOrPassword() {
        assertEquals(context.getString(R.string.server_status_wrong_credentials), text(ServerStatus.WrongCredentials()))
    }

    @Test
    fun aServerWithNoPasswordSaysThePasswordIsNeeded() {
        assertEquals(context.getString(R.string.server_status_password_needed), text(ServerStatus.PasswordNeeded))
        assertEquals("Password needed", text(ServerStatus.PasswordNeeded))
    }

    @Test
    fun aRefusedMethodSaysTheServerDoesNotSupportTokenSignIn() {
        val line = text(ServerStatus.MethodRefused)
        assertEquals(context.getString(R.string.signin_token_refused), line)
        assertEquals(false, line == context.getString(R.string.server_status_wrong_credentials))
    }

    @Test
    fun anAuthConflictShowsTheServersMessageOrTheGenericLine() {
        assertEquals("Invalid API key", text(ServerStatus.AuthConflict("Invalid API key")))
        assertEquals(context.getString(R.string.server_status_failed), text(ServerStatus.AuthConflict(null)))
        assertEquals(context.getString(R.string.server_status_failed), text(ServerStatus.AuthConflict(" ")))
    }

    @Test
    fun aHintNeverChangesTheShortLineOfTheCard() {
        // The card line stays as short as without a hint: the hint is for the places that have room for it.
        for (hint in SignInHint.entries) {
            assertEquals(text(ServerStatus.WrongCredentials()), text(ServerStatus.WrongCredentials(hint)))
            assertEquals(text(ServerStatus.Failed("404")), text(ServerStatus.Failed("404", hint)))
            assertEquals(text(ServerStatus.Failed(null)), text(ServerStatus.Failed(null, hint)))
        }
    }

    // ---- OUX-2.08: each connection failure has its own text and hint

    private val connectionStatuses = mapOf(
        ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.HOST_NOT_FOUND) to
            (R.string.server_status_host_not_found to R.string.server_status_hint_host_not_found),
        ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.REFUSED) to
            (R.string.server_status_refused to R.string.server_status_hint_refused),
        ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.TIMEOUT) to
            (R.string.server_status_timeout to R.string.server_status_hint_timeout),
        ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.OTHER) to
            (R.string.server_status_unreachable to R.string.server_form_test_unreachable_detail),
        ServerStatus.CertificateRefused to (R.string.server_status_certificate to R.string.server_status_hint_certificate),
        ServerStatus.DeviceOffline to (R.string.server_status_device_offline to R.string.server_status_hint_device_offline),
    )

    @Test
    fun everyConnectionFailureHasATextAndAHint() {
        for ((status, ids) in connectionStatuses) {
            assertEquals("$status text", context.getString(ids.first), text(status))
            assertEquals("$status hint", context.getString(ids.second), ServerStatusFormat.connectionHint(context, status))
        }
    }

    @Test
    fun theConnectionFailuresReadDifferently() {
        assertEquals(connectionStatuses.size, connectionStatuses.keys.map { text(it) }.toSet().size)
        assertEquals(connectionStatuses.size, connectionStatuses.keys.map { ServerStatusFormat.connectionHint(context, it) }.toSet().size)
    }

    @Test
    fun theMessageAfterASignInIsBuiltFromTheStatusNeverFromAnException() {
        val offline = ServerStatusFormat.message(context, ServerStatus.DeviceOffline)
        assertEquals("You're offline. Connect to a network and try again.", offline)
        assertEquals(
            ServerStatusFormat.hintText(context, SignInHint.LMS_API_KEY),
            ServerStatusFormat.message(context, ServerStatus.WrongCredentials(SignInHint.LMS_API_KEY)),
        )
        assertEquals(text(ServerStatus.WrongCredentials()), ServerStatusFormat.message(context, ServerStatus.WrongCredentials()))
    }

    @Test
    fun theOtherStatusesHaveNoConnectionHint() {
        assertEquals(null, ServerStatusFormat.connectionHint(context, ServerStatus.WrongCredentials()))
        assertEquals(null, ServerStatusFormat.connectionHint(context, ServerStatus.Online(null)))
    }

    @Test
    fun everyHintHasItsOwnText() {
        val expected = mapOf(
            SignInHint.LMS_API_KEY to R.string.signin_hint_lms,
            SignInHint.AMPACHE_SUBSONIC_PASSWORD to R.string.signin_hint_ampache,
            SignInHint.NEXTCLOUD_API_PASSWORD to R.string.signin_hint_nextcloud,
            SignInHint.ADDRESS_INCOMPLETE to R.string.signin_hint_address,
        )
        assertEquals(SignInHint.entries.toSet(), expected.keys)
        for ((hint, id) in expected) assertEquals(hint.name, context.getString(id), ServerStatusFormat.hintText(context, hint))
        assertEquals(SignInHint.entries.size, SignInHint.entries.map { ServerStatusFormat.hintText(context, it) }.toSet().size)
    }
}
