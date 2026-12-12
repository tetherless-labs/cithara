package com.gesaracino.cithara.ui.login

import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * AUTH-006: the text the server form's "Test connection" shows for a failed sign-in. The screen is the real
 * `LoginServerFragment` with the real client, and a mock server that replays the recorded answers: which secret
 * LMS, Ampache and Nextcloud Music expect, the generic text for Navidrome and Gonic, and the address hint for the
 * host's own page.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33]) // before Android 17 there is no "Nearby devices" question for a local address
@SpecRequirement("OS-AUTH-003", "SUB-REQ-007")
class LoginServerFragmentHintTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, password = "a test password", serverId = "hint-form")

    private lateinit var activity: FragmentActivity
    private lateinit var form: LoginServerFragment

    @Before
    fun startServerAndForm() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        activity = controller.setup().get()
        form = LoginServerFragment.newInstance()
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, form).commitNow()
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private fun replay(server: String, version: String, scenario: String) {
        mock.dispatcher = FixtureDispatcher().add(server, version, "ping", scenario)
    }

    private fun <T : View> view(id: Int): T = form.requireView().findViewById(id)

    private fun type(id: Int, text: String) = view<EditText>(id).setText(text)

    /** Fills the form with the mock server's address and test credentials, taps "Test connection" and waits for the result. */
    private fun test(legacy: Boolean = false): Pair<String, String> {
        view<android.widget.CompoundButton>(R.id.serverPlaintextPassowrd).isChecked = legacy
        type(R.id.server_public_url_field, subsonic.server().address)
        type(R.id.server_user_field, subsonic.user)
        type(R.id.server_password_field, subsonic.password)
        view<View>(R.id.server_test_button).performClick()

        val result = view<View>(R.id.server_test_result)
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (result.visibility != View.VISIBLE && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals("the test result did not appear", View.VISIBLE, result.visibility)
        return view<TextView>(R.id.server_test_result_title).text.toString() to
            view<TextView>(R.id.server_test_result_detail).text.toString()
    }

    private fun string(id: Int) = activity.getString(id)

    @Test
    fun lmsSaysItWantsItsApiKey() {
        replay("lms", "3.82.0", "quirk-account-password-token")

        val (title, detail) = test()

        assertEquals(string(R.string.server_form_test_signin_failed), title)
        assertEquals(string(R.string.signin_hint_lms), detail)
    }

    @Test
    fun ampacheSaysItWantsItsSubsonicPassword() {
        replay("ampache", "8.4.0", "quirk-token-account-password")

        val (title, detail) = test()

        assertEquals(string(R.string.server_form_test_signin_failed), title)
        assertEquals(string(R.string.signin_hint_ampache), detail)
    }

    @Test
    fun ampacheKeepsTheGenericTextWhenLegacySignInWasRefused() {
        // Plain password sign-in accepts the account password on Ampache: error 40 there is a wrong password
        replay("ampache", "8.4.0", "quirk-token-account-password")

        val (title, detail) = test(legacy = true)

        assertEquals(string(R.string.server_form_test_signin_failed), title)
        assertEquals(string(R.string.server_form_test_signin_failed_detail), detail)
    }

    @Test
    fun lmsKeepsItsHintInLegacySignIn() {
        replay("lms", "3.82.0", "quirk-account-password-legacy")
        assertEquals(string(R.string.signin_hint_lms), test(legacy = true).second)
    }

    @Test
    fun nextcloudMusicKeepsItsHintInLegacySignIn() {
        replay("nextcloud-music", "3.3.1", "quirk-account-password-legacy")
        assertEquals(string(R.string.signin_hint_nextcloud), test(legacy = true).second)
    }

    @Test
    fun nextcloudMusicSaysItWantsItsApiPassword() {
        replay("nextcloud-music", "3.3.1", "wrong-password")

        val (title, detail) = test()

        assertEquals(string(R.string.server_form_test_signin_failed), title)
        assertEquals(string(R.string.signin_hint_nextcloud), detail)
    }

    @Test
    fun navidromeKeepsTheGenericText() {
        replay("navidrome", "0.64.2", "wrong-password")
        assertEquals(string(R.string.server_form_test_signin_failed_detail), test().second)
    }

    @Test
    fun gonicKeepsTheGenericText() {
        replay("gonic", "0.23.0", "wrong-password")
        assertEquals(string(R.string.server_form_test_signin_failed_detail), test().second)
    }

    @Test
    fun theHostsPageSuggestsTheAddressForm() {
        replay("nextcloud-music", "3.3.1", "quirk-address-host-root")

        val (title, detail) = test()

        assertEquals(string(R.string.server_form_test_signin_failed), title)
        assertEquals(string(R.string.signin_hint_address), detail)
    }

    @Test
    fun aWebPageWith200AlsoSuggestsTheAddressForm() {
        mock.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/html").body("<!DOCTYPE html><html></html>").build())

        assertEquals(string(R.string.signin_hint_address), test().second)
    }

    @Test
    fun aServerErrorKeepsItsOwnTextWithNoAddressHint() {
        mock.enqueue(MockResponse.Builder().code(502).addHeader("Content-Type", "text/html").body("<html>Bad gateway</html>").build())

        val detail = test().second

        assertEquals("502", detail)
        assertNotEquals(string(R.string.signin_hint_address), detail)
    }
}
