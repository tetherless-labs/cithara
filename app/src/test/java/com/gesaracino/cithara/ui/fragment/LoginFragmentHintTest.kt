package com.gesaracino.cithara.ui.fragment

import android.os.Looper
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.SystemRepository
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.server.ServerListViewModel
import com.gesaracino.cithara.ui.server.ServerStatus
import com.gesaracino.cithara.ui.server.SignInHint
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * AUTH-006: the message after a failed sign-in from the server list (a tap on a card). The screen is the real
 * `LoginFragment` with the real client and a mock server replaying recorded answers. The host here is a plain
 * activity, so the message is the toast the app falls back to; the text is the same one the snackbar gets.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@SpecRequirement("OS-AUTH-003", "SUB-REQ-007")
class LoginFragmentHintTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, password = "a test password", serverId = "hint-list")

    private lateinit var activity: FragmentActivity
    private lateinit var fragment: LoginFragment
    private lateinit var listViewModel: ServerListViewModel

    @Before
    fun startServerAndScreen() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        activity = controller.setup().get()
        fragment = LoginFragment()
        fragment.systemRepositoryFactory = Supplier { SystemRepository({ true }, { }) }
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
        listViewModel = ViewModelProvider(fragment)[ServerListViewModel::class.java]
        awaitSavedServerList()
    }

    // The screen forgets the status of a server that is not in the saved list (ServerListViewModel.ensureChecked, run in
    // the same main-thread step that stores the list in the fragment's `servers`) when the list first arrives from the
    // database, which is asynchronous. The mock server is not saved, so a status reported before that is dropped: let
    // the first list arrive before signing in. The fragment keeps no public sign of it, so its field is read.
    private fun awaitSavedServerList() {
        val field = LoginFragment::class.java.getDeclaredField("servers").apply { isAccessible = true }
        val initial = java.util.Collections.emptyList<Any>()
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (field.get(fragment) === initial && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        if (field.get(fragment) === initial) throw AssertionError("the saved server list did not arrive")
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private fun replay(server: String, version: String, scenario: String) {
        mock.dispatcher = FixtureDispatcher().add(server, version, "ping", scenario)
    }

    /** Taps the card of the mock server and waits for the message of the failed sign-in. */
    private fun signInAndWaitForMessage(legacy: Boolean = false): String {
        fragment.onSignIn(subsonic.server(lowSecurity = legacy))
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (ShadowToast.getTextOfLatestToast() == null && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        return ShadowToast.getTextOfLatestToast() ?: throw AssertionError("no message after the failed sign-in")
    }

    // The message and the status are not ordered: the status reaches the LiveData through the main looper, and may
    // come after the message. Wait for it as for the message (idle the looper, poll, bounded), and fail clearly.
    private fun status(): ServerStatus {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            val status = listViewModel.statuses.value?.get(subsonic.server().serverId)
            if (status != null && status !is ServerStatus.Checking) return status
            Thread.sleep(20)
        }
        throw AssertionError("no status of the server was reported after the failed sign-in")
    }

    @Test
    fun lmsSaysItWantsItsApiKey() {
        replay("lms", "3.82.0", "quirk-account-password-token")

        assertEquals(activity.getString(R.string.signin_hint_lms), signInAndWaitForMessage())
        assertEquals(ServerStatus.WrongCredentials(SignInHint.LMS_API_KEY), status())
    }

    @Test
    fun ampacheSaysItWantsItsSubsonicPasswordForAToken() {
        replay("ampache", "8.4.0", "quirk-token-account-password")

        assertEquals(activity.getString(R.string.signin_hint_ampache), signInAndWaitForMessage())
        assertEquals(ServerStatus.WrongCredentials(SignInHint.AMPACHE_SUBSONIC_PASSWORD), status())
    }

    @Test
    fun ampacheSaysWrongUsernameOrPasswordWhenLegacySignInWasRefused() {
        replay("ampache", "8.4.0", "quirk-token-account-password")

        // OUX-2.08: the status's own text, not the exception's ("40 - Wrong username or password.")
        assertEquals(activity.getString(R.string.server_status_wrong_credentials), signInAndWaitForMessage(legacy = true))
        assertEquals(ServerStatus.WrongCredentials(), status())
    }

    @Test
    fun navidromeSaysWrongUsernameOrPassword() {
        replay("navidrome", "0.64.2", "wrong-password")

        // OUX-2.08: the status's own text, not the exception's ("40 - Wrong username or password")
        assertEquals(activity.getString(R.string.server_status_wrong_credentials), signInAndWaitForMessage())
        assertEquals(ServerStatus.WrongCredentials(), status())
    }

    @Test
    fun theHostsPageSuggestsTheAddressForm() {
        replay("nextcloud-music", "3.3.1", "quirk-address-host-root")

        assertEquals(activity.getString(R.string.signin_hint_address), signInAndWaitForMessage())
        assertEquals(ServerStatus.Failed("404", SignInHint.ADDRESS_INCOMPLETE), status())
    }
}
