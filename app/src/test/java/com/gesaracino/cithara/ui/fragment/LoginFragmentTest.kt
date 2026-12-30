package com.gesaracino.cithara.ui.fragment

import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.SystemRepository
import com.gesaracino.cithara.subsonic.auth.SignInNegotiator
import com.gesaracino.cithara.testutil.subsonic.Fixture
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.login.LoginActivity
import com.gesaracino.cithara.ui.server.ServerListViewModel
import com.gesaracino.cithara.ui.server.ServerStatus
import com.gesaracino.cithara.ui.server.SignedInSession
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.viewmodel.LoginViewModel
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * AUTH-005: a plain-HTTP server that refuses the token method (Nextcloud Music, error 41) is not sent
 * the password until the user agrees. The screen is the real `LoginFragment` with the real client and
 * a mock server that replays the Nextcloud Music fixtures; the mock server has no TLS, so its address
 * is plain HTTP for `SignInNegotiator.isSecure` too. The password is a test value and no message holds
 * it or a request line.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33]) // before Android 17 there is no "Nearby devices" question for a local address
@SpecRequirement("OS-AUTH-004", "APP-SEC-002")
class LoginFragmentTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, password = PASSWORD, serverId = SERVER_ID)

    private val tokenRefused: Fixture = FixtureLoader.load("nextcloud-music", "3.3.1", "ping", "token-refused")
    private val passwordOk: Fixture = FixtureLoader.load("nextcloud-music", "3.3.1", "ping", "password-ok")

    /** The saved servers that a sign-in asked to be marked as using the password method. */
    private val remembered = CopyOnWriteArrayList<String>()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    @Volatile private var failing = false

    private var controller: ActivityController<FragmentActivity>? = null
    private lateinit var activity: FragmentActivity
    private lateinit var fragment: LoginFragment
    private lateinit var listViewModel: ServerListViewModel

    @Before
    fun startServerAndScreen() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        val dispatcher = FixtureDispatcher(listOf(tokenRefused, passwordOk))
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                if (failing) return MockResponse.Builder().code(503).build()
                val chosen = if (request.requestUrl?.queryParameter("t") != null) tokenRefused else passwordOk
                dispatcher.select("ping", chosen.metadata.scenario)
                return dispatcher.dispatch(request)
            }
        }

        val built = Robolectric.buildActivity(FragmentActivity::class.java).also { controller = it }
        built.get().setTheme(R.style.AppTheme)
        activity = built.setup().get()
        fragment = LoginFragment()
        // The same repository as the app's, told which server rows were saved instead of writing the database.
        fragment.systemRepositoryFactory = Supplier {
            SystemRepository({ SignInNegotiator.isSecure(it) }, { remembered += it })
        }
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
        // Taken now: a fragment that was removed has no ViewModels to ask for.
        listViewModel = ViewModelProvider(fragment)[ServerListViewModel::class.java]
    }

    /**
     * Closes the screen, then stops the server, also after a set-up or a test that failed half-way. A screen left open
     * goes on following the saved servers, and a list posted to the main looper can then reach it in a later test. Each
     * step runs although an earlier one failed.
     */
    @After
    fun closeScreenAndStopServer() {
        val failures = listOf<() -> Unit>(
            // Pauses, stops and destroys, as far as the activity got.
            { controller?.close() },
            // A hand-over to the app that is still due ends here as in the tests and leaves the rest to be run.
            { do idleMain() while (!shadowOf(Looper.getMainLooper()).isIdle) },
            { controller?.let { assertEquals("the screen is left open", Lifecycle.State.DESTROYED, it.get().lifecycle.currentState) } },
            { mock.shutdown() },
        ).mapNotNull { step -> runCatching(step).exceptionOrNull() }
        failures.firstOrNull()?.let { first ->
            failures.drop(1).forEach(first::addSuppressed)
            throw first
        }
    }

    private fun server(lowSecurity: Boolean = false): Server = subsonic.server(lowSecurity)

    /** True once a successful sign-in handed over to the app (`MainActivity.goFromLogin`), see [idleMain]. */
    private var handedOverToTheApp = false

    /**
     * Runs what is posted to the main looper. A successful sign-in ends in `MainActivity.goFromLogin`,
     * and the host of these tests is a plain activity, so that last call fails its cast: that is the
     * hand-over, noted in [handedOverToTheApp], and everything before it has been done.
     */
    private fun idleMain() {
        try {
            shadowOf(Looper.getMainLooper()).idle()
        } catch (e: ClassCastException) {
            if (e.message?.contains("MainActivity") != true) throw e
            handedOverToTheApp = true
        }
    }

    /** Runs the main looper until [condition] holds: the answers of the client reach the screen through it. */
    private fun await(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < end) {
            idleMain()
            if (condition()) return
            Thread.sleep(20)
        }
        throw AssertionError("timed out waiting for: $what")
    }

    /** The question on screen, once the token refusal has reached the screen. */
    private fun awaitConsentDialog(): AlertDialog {
        await("the consent dialog") { ShadowDialog.getLatestDialog() != null }
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        return dialog
    }

    private fun pings() = requests.filter { it.requestUrl!!.encodedPath.contains("ping") }

    private fun assertNoPasswordSent() {
        requests.forEach { assertNull("a request carried the password", it.requestUrl!!.queryParameter("p")) }
    }

    private fun signingIn() = listViewModel.signingIn.value

    private fun status(server: Server) = listViewModel.statuses.value?.get(server.serverId)

    @Test
    fun theDialogAsksBeforeThePasswordAndOnlyTheTokenRequestWasSent() {
        val server = server()
        fragment.onSignIn(server)

        val dialog = awaitConsentDialog()

        assertEquals(activity.getString(R.string.signin_password_consent_title),
            dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)!!.text.toString())
        assertEquals(activity.getString(R.string.signin_password_consent_body),
            dialog.findViewById<TextView>(android.R.id.message)!!.text.toString())
        assertEquals(activity.getString(R.string.signin_password_consent_continue),
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        assertEquals(activity.getString(R.string.signin_password_consent_cancel),
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).text.toString())
        assertEquals("one token ping and nothing else", 1, mock.requestCount)
        RequestAssertions.of(requests.single()).matchesFixture(tokenRefused).tokenCredentials(subsonic.user, PASSWORD)
        assertNoPasswordSent()
        assertFalse(Preferences.isLowScurity())
        assertTrue(remembered.isEmpty())
        // The sign-in is still in progress: the taps on the cards are ignored until the answer.
        assertEquals(SERVER_ID, signingIn())
    }

    @Test
    fun continueSignsInWithThePasswordOnceAndSavesTheMethod() {
        val server = server()
        fragment.onSignIn(server)
        val dialog = awaitConsentDialog()
        assertNoPasswordSent()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        await("the password ping and the sign-in") { requests.size >= 2 && signingIn() == null }

        // After a sign-in the app goes on with its own requests (the playlists), which are not pings.
        val pings = pings()
        assertEquals("the token ping, then one with the password", 2, pings.size)
        RequestAssertions.of(pings[0]).matchesFixture(tokenRefused).tokenCredentials(subsonic.user, PASSWORD)
        RequestAssertions.of(pings[1]).matchesFixture(passwordOk).passwordCredentials(subsonic.user)
        val p = pings[1].requestUrl!!.queryParameter("p")
        assertNotNull(p)
        assertTrue("the password goes encoded", p!!.startsWith("enc:"))
        // low_security: the preferences, and the server row through the existing write path.
        assertTrue(Preferences.isLowScurity())
        assertEquals(listOf(SERVER_ID), remembered.toList())
        // What is stored is what the user typed, never the wire form.
        assertEquals(PASSWORD, Preferences.getPassword())
        assertNull(Preferences.getToken())
        assertTrue("the sign-in did not end signed in", handedOverToTheApp)
    }

    @Test
    fun cancelSendsNothingMoreAndLeavesTheSavedServerAlone() {
        val server = server()
        fragment.onSignIn(server)
        val dialog = awaitConsentDialog()

        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        await("the sign-in to end") { signingIn() == null }
        Thread.sleep(200) // a request, if one were sent, would be recorded by now
        idleMain()

        assertEquals("nothing more than the token ping", 1, mock.requestCount)
        assertNoPasswordSent()
        assertTrue("no server row is marked as Legacy", remembered.isEmpty())
        assertFalse(Preferences.isLowScurity())
        // The sign-in state is cleared as after a failed sign-in.
        assertNull(Preferences.getServerId())
        assertNull(Preferences.getPassword())
        assertNull(Preferences.getToken())
        assertEquals(ServerStatus.MethodRefused, status(server))
        assertFalse(dialog.isShowing)
    }

    @Test
    fun leavingTheDialogWithBackIsACancel() {
        val server = server()
        fragment.onSignIn(server)
        val dialog = awaitConsentDialog()

        dialog.cancel()
        await("the sign-in to end") { signingIn() == null }

        assertEquals(1, mock.requestCount)
        assertNoPasswordSent()
        assertTrue(remembered.isEmpty())
        assertFalse(Preferences.isLowScurity())
        assertEquals(ServerStatus.MethodRefused, status(server))
    }

    @Test
    fun theScreenGoingAwayWithTheQuestionOpenIsACancel() {
        val server = server()
        fragment.onSignIn(server)
        val dialog = awaitConsentDialog()

        activity.supportFragmentManager.beginTransaction().remove(fragment).commitNow()

        // The dialog tells its dismiss listener through the main looper.
        idleMain()

        assertFalse(dialog.isShowing)
        assertEquals(1, mock.requestCount)
        assertNoPasswordSent()
        assertTrue(remembered.isEmpty())
        assertNull(Preferences.getServerId())
        assertNull(signingIn())
    }

    @Test
    fun aSavedLegacyServerSignsInWithoutAskingAgain() {
        val server = server(lowSecurity = true)
        fragment.onSignIn(server)
        await("the sign-in") { requests.isNotEmpty() && signingIn() == null }

        val pings = pings()
        assertEquals("one sign-in ping, with the password", 1, pings.size)
        RequestAssertions.of(pings.single()).matchesFixture(passwordOk).passwordCredentials(subsonic.user)
        assertNull("no question for a method already agreed to", ShadowDialog.getLatestDialog())
        assertTrue("the sign-in did not end signed in", handedOverToTheApp)
        assertTrue("nothing changed, nothing is saved again", remembered.isEmpty())
    }

    // BKP-1: a server restored from a backup has no password. Tapping it asks for the password (the server
    // form, on the password) and sends nothing, instead of signing in with an empty one.
    @Test
    fun aServerWithNoPasswordOpensTheFormOnThePasswordAndSignsInToNothing() {
        val restored = server().copy(password = "")

        fragment.onSignIn(restored)
        idleMain()
        Thread.sleep(100)
        idleMain()

        assertEquals("nothing was sent", 0, mock.requestCount)
        assertNull("no sign-in in progress", signingIn())
        assertNull("the preferences were not written", Preferences.getServerId())
        val intent = shadowOf(activity).nextStartedActivity
        assertNotNull("the form did not open", intent)
        assertEquals(LoginActivity.SERVERS_FRAGMENT, intent.getIntExtra(LoginActivity.EXTRA_SELECT_FRAGMENT, -1))
        assertEquals(LoginActivity.SERVER_MODE_EDIT, intent.getStringExtra(LoginActivity.EXTRA_SERVER_MODE))
        assertEquals(SERVER_ID, intent.getStringExtra(LoginActivity.EXTRA_SERVER_ID))
        assertTrue(intent.getBooleanExtra(LoginActivity.EXTRA_FOR_RESULT, false))
        assertTrue(intent.getBooleanExtra(LoginActivity.EXTRA_FOCUS_PASSWORD, false))
    }

    @Test
    fun aServerWithAPasswordDoesNotOpenTheForm() {
        fragment.onSignIn(server(lowSecurity = true))
        await("the sign-in") { requests.isNotEmpty() && signingIn() == null }

        assertNull(shadowOf(activity).nextStartedActivity)
    }

    // F-004: the form's answer carries the id and the choice, never the Server or its password.
    @Test
    fun theServerFormAnswersWithTheIdOnly() {
        val answer = LoginActivity.serverResult(SERVER_ID, true)

        assertEquals(SERVER_ID, answer.getStringExtra(LoginActivity.RESULT_SERVER_ID))
        assertTrue(answer.getBooleanExtra(LoginActivity.RESULT_SIGN_IN, false))
        assertEquals(
            "only the id and the sign-in choice",
            setOf(LoginActivity.RESULT_SERVER_ID, LoginActivity.RESULT_SIGN_IN),
            answer.extras!!.keySet()
        )
        assertFalse("no password anywhere in the answer", answer.extras.toString().contains(PASSWORD))
    }

    // The form, opened from the app in use, added an entry to sign in to: the main screen hands its id to the list.
    @Test
    fun anEntryTheListIsAskedToSignInToIsSignedInOnce() {
        val asked = CopyOnWriteArrayList<String>()
        fragment.serverLookup = java.util.function.BiConsumer { id, onFound ->
            asked += id
            onFound.accept(server(lowSecurity = true))
        }
        val login = ViewModelProvider(activity)[LoginViewModel::class.java]

        login.requestSignIn(SERVER_ID)
        await("the sign-in") { requests.isNotEmpty() && signingIn() == null }

        assertEquals(listOf(SERVER_ID), asked.toList())
        assertEquals(1, pings().size)
        assertNull("asked once", login.signInRequest.value)
    }

    @Test
    fun saveAndSignInLooksTheSavedServerUpByIdAndSignsIn() {
        val asked = CopyOnWriteArrayList<String>()
        fragment.serverLookup = java.util.function.BiConsumer { id, onFound ->
            asked += id
            onFound.accept(server(lowSecurity = true))
        }

        fragment.onServerFormResult(
            androidx.activity.result.ActivityResult(
                android.app.Activity.RESULT_OK, LoginActivity.serverResult(SERVER_ID, true)
            )
        )
        await("the sign-in") { requests.isNotEmpty() && signingIn() == null }

        assertEquals(listOf(SERVER_ID), asked.toList())
    }

    @Test
    fun savedWithoutSignInOrNotFoundSignsInToNothing() {
        val asked = CopyOnWriteArrayList<String>()
        fragment.serverLookup = java.util.function.BiConsumer { id, onFound ->
            asked += id
            onFound.accept(null)
        }

        fragment.onServerFormResult(
            androidx.activity.result.ActivityResult(
                android.app.Activity.RESULT_OK, LoginActivity.serverResult(SERVER_ID, false)
            )
        )
        fragment.onServerFormResult(
            androidx.activity.result.ActivityResult(
                android.app.Activity.RESULT_OK, LoginActivity.serverResult(SERVER_ID, true)
            )
        )
        idleMain()

        assertEquals("only the sign-in answer is looked up", listOf(SERVER_ID), asked.toList())
        assertEquals("nothing was sent", 0, mock.requestCount)
        assertNull(signingIn())
    }

    // The session can end while a sign-in runs: an edit of the entry that changes the account or library leaves it.

    @Test
    fun anAcceptanceThatArrivesAfterTheSessionEndedDoesNotOpenTheApp() {
        fragment.onSignIn(server(lowSecurity = true))
        SignedInSession.end(activity)

        await("the answer") { signingIn() == null }

        assertFalse("handed over to the app", handedOverToTheApp)
        assertNull(Preferences.getServerId())
    }

    @Test
    fun aFailureThatArrivesAfterTheSessionEndedLeavesTheNextSessionAlone() {
        failing = true
        fragment.onSignIn(server(lowSecurity = true))
        SignedInSession.end(activity)
        Preferences.setServerId(SERVER_ID) // the next sign-in, of the edited entry

        await("the answer") { signingIn() == null }

        assertEquals(SERVER_ID, Preferences.getServerId())
    }

    @Test
    fun aRefusalThatArrivesAfterTheSessionEndedAsksNothing() {
        fragment.onSignIn(server())
        SignedInSession.end(activity)

        await("the answer") { signingIn() == null }

        assertNull(ShadowDialog.getLatestDialog())
        assertEquals("only the token ping", 1, mock.requestCount)
    }

    private companion object {
        const val PASSWORD = "pä ss&#1"
        const val SERVER_ID = "rule-server"
    }
}
