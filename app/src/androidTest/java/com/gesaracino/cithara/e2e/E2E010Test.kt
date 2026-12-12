package com.gesaracino.cithara.e2e

import android.content.SharedPreferences
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.diagnostics.ServerLog
import com.gesaracino.cithara.e2e.screens.AlbumRobot
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.LibraryRobot
import com.gesaracino.cithara.e2e.screens.PlayerRobot
import com.gesaracino.cithara.e2e.screens.SearchRobot
import com.gesaracino.cithara.e2e.screens.SettingsRobot
import com.gesaracino.cithara.e2e.screens.SignInRobot
import com.gesaracino.cithara.e2e.screens.SignInRobot.ServerAction
import com.gesaracino.cithara.e2e.screens.Ui
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.OpenFinding
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.servers.TokenSignIn
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.server.LastUsedServer
import com.gesaracino.cithara.util.Preferences
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.UUID
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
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

/**
 * E2E-010: the end-to-end suite for area SRV (servers and sign-in) of the feature inventory. The real
 * app, driven through UI Automator on the emulator, against the live test server of the run. One
 * test per feature that the inventory marks automatable, and the extra flows of the task:
 *
 * | Test | Feature | What it does |
 * |---|---|---|
 * | [showsTheServerListWithEachServersStatus] | FEAT-SRV-01 | cards, statuses, actions sheet "Test connection", pull to refresh |
 * | [addsAndDuplicatesAServerThroughTheForm] | FEAT-SRV-02 | the form's field errors, save, Duplicate |
 * | [editsAServer] | FEAT-SRV-03 | Edit, the server is checked again |
 * | [deletesAServer] | FEAT-SRV-04 | Delete with its confirmation (Cancel, then Delete) |
 * | [testsTheConnectionInTheForm] | FEAT-SRV-05 | online, wrong secret, unreachable; nothing is saved |
 * | [signsInByTappingTheServerAndSignsOut] | FEAT-SRV-06, -11 | sign in with the server's secret, then Sign out |
 * | [refusesAWrongSecret] | FEAT-SRV-06 | the sign-in fails with the reason, nobody is signed in |
 * | [signsInWithTheTokenMethod] | FEAT-SRV-10 | Legacy off: token and salt on the wire |
 * | [signsInWithLegacySignIn] | FEAT-SRV-10 | Legacy on: the password, no token and salt |
 * | [reusesASavedServerAfterSignOut] | FEAT-SRV-06, -11 | "Save and sign in", Sign out, the saved server signs in again |
 * | [switchesToAnotherSavedServerInOneSession] | FEAT-SRV-12 | two saved servers, content, playback and seek follow the new one |
 * | [lyricsFollowTheSwitchedServer] | FEAT-SRV-12 | the lyrics sheet shows the lyrics of the server switched to |
 * | [startsUpWithPingAndExtensions] | FEAT-SRV-14 | relaunch signed in: flag and extension list stored again |
 * | [recordsServerErrorsInTheServerLog] | FEAT-SRV-17 | switch, an error is recorded, Clear, turning off |
 * | [keepsCustomHeadersOfAServer] | FEAT-SRV-09 | the form's headers dialog, the count, the connection test |
 * | [asksBeforeSendingThePasswordOverHttpAndSendsItOnAgreement] | AUTH-005 | Nextcloud Music over HTTP, "Send password" |
 * | [doesNotSendThePasswordOverHttpOnCancel] | AUTH-005 | Nextcloud Music over HTTP, "Cancel" |
 * | [signsInOverHttpsWithoutQuestion] | AUTH-005 | over HTTPS through the proxy the password retry is silent |
 * | [showsWhichSecretTheServerExpectsForAWrongSecret] | AUTH-006 | a wrong secret in the form's test: the hint of LMS, Ampache, Nextcloud Music; none for Navidrome, Gonic |
 *
 * Not automated here: FEAT-SRV-08 (client certificate, needs the system KeyChain), -13 (the "Nearby
 * devices" permission is granted by [E2eRule]; its prompt is manual), -15, -16 (system file pickers) and -18 (system
 * share sheet): the manual sheets MAN-SRV.
 *
 * **State.** The tests start on a signed-out app, create only servers named `e2e-e010-<random>` and
 * delete them (with the sign-in, the library cache of the server and every preference they touched)
 * in [tearDown], also on failure. The saved servers the app had before the test are left alone.
 *
 * **The second server** of the switch tests is the same server through its HTTP proxy port
 * (`tools/api-compat/proxy`, the test port + 10): a second entry with its own server id and address,
 * so the library cache, the sign-in and the stream address are told apart. **Wrong secrets** are
 * paced ([WrongSecretPacer]): never two within 25 s, one test of the class sends two, two send one.
 *
 * Nothing here prints an address, a user name or a secret: an assertion about one of them says only
 * that it differs ([same]).
 *
 * Opt-in like every end-to-end class ([E2eRule]). Run it through `tools/api-compat/run-e2e.sh`.
 */
@RunWith(AndroidJUnit4::class)
class E2E010Test {
    @get:Rule
    val e2e = E2eRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val config get() = e2e.config

    private val tag = "e2e-e010-" + UUID.randomUUID().toString().take(6)
    private val scenarios = ArrayList<ActivityScenario<MainActivity>>()
    private var probe: PlaybackProbe? = null
    private lateinit var serversBefore: Set<String>
    private var preferencesBefore: Map<String, Any?> = emptyMap()

    @Before
    fun setUp() {
        serversBefore = rows().mapTo(HashSet()) { it.serverId }
        val preferences = App.getInstance().preferences
        val signedIn = Preferences.getServerId()
        check(signedIn == null) { "the app is signed in at the start of the test: run the end-to-end tests on a fresh install" }
        preferencesBefore = preferences.all.toMap()
        // Continuous play appends songs to a one-album queue (FU-45): off, as the provisioner does.
        Provisioner().applyOptions()
    }

    @After
    fun tearDown() {
        // The screens first, then playback, then what the test saved, then the preferences.
        scenarios.forEach { runCatching { it.close() } }
        scenarios.clear()
        runCatching { probe?.close() }
        probe = null
        runCatching { removeServersOfTheTest() }
        runCatching { ServerLog.clear() }
        runCatching { restorePreferences() }
        runCatching { App.getSubsonicClientInstance(true) }
        val left = rows().mapTo(HashSet()) { it.serverId }
        check(left == serversBefore) { "the test left ${left.size} saved servers, the app had ${serversBefore.size}" }
    }

    // ---- FEAT-SRV-01

    @Test
    fun showsTheServerListWithEachServersStatus() {
        val okName = name("ok")
        val downName = name("down")
        val list = startApp()
        addServer(list, okName)
        addServer(list, downName, address = UNREACHABLE)

        val ok = list.waitForSettledStatus(okName)
        assertTrue("the reachable server does not say online: $ok", ok.startsWith(Ui.string(R.string.server_status_online)))
        assertEquals(
            "the unreachable server does not say so",
            Ui.string(R.string.server_status_unreachable),
            list.waitForSettledStatus(downName),
        )
        same("the account line of the card", "${config.user} · ${authorityOf(config.serverUrl)}", list.accountLineOf(okName))
        step("statuses")

        // The actions sheet's "Test connection" shows its result in the sheet's header.
        list.openActions(okName).tapAction(ServerAction.TEST)
        Ui.until("the sheet to say online") { list.sheetStatus().startsWith(Ui.string(R.string.server_status_online)) }
        list.closeActions()
        list.openActions(downName).tapAction(ServerAction.TEST)
        Ui.until("the sheet to say unreachable") { list.sheetStatus() == Ui.string(R.string.server_status_unreachable) }
        list.closeActions()
        step("sheet test")

        // Pull to refresh checks every server again and the answers stay the same.
        list.pullToRefresh()
        assertTrue("after the refresh the reachable server is not online", list.waitForSettledStatus(okName).startsWith(Ui.string(R.string.server_status_online)))
        assertEquals(Ui.string(R.string.server_status_unreachable), list.waitForSettledStatus(downName))
        step("refresh")
    }

    // ---- FEAT-SRV-02

    @Test
    fun addsAndDuplicatesAServerThroughTheForm() {
        val name = name("add")
        val list = startApp()
        val before = rows().size

        list.tapAddServer()
        // Nothing typed: the form refuses, shows the field errors and saves nothing.
        list.saveWithoutSigningIn()
        assertTrue("the empty form shows no field error", list.formShows(Ui.string(R.string.la_server_field_server_empty_error)))
        assertEquals("the empty form saved a server", before, rows().size)
        // An address that is not http or https is refused too.
        list.fill("ftp://not-a-web-address", config.user, config.secret)
        list.saveWithoutSigningIn()
        assertTrue("the invalid address shows no field error", list.formShows(Ui.string(R.string.la_server_field_server_url_error)))
        assertEquals("the form with a bad address saved a server", before, rows().size)
        step("refusals")

        // A valid form saves, with the name given.
        list.fill(config.serverUrl, config.user, config.secret, name)
        list.setLegacySignIn(config.lowSecurity)
        list.saveWithoutSigningIn()
        list.waitForServer(name)
        val saved = rowOf(name)
        assertEquals("one server must have been added", before + 1, rows().size)
        same("the saved address", config.serverUrl, saved.address)
        same("the saved user", config.user, saved.username)
        assertEquals("the saved Legacy flag", config.lowSecurity, saved.isLowSecurity)
        assertTrue("the server id is not a random uuid", runCatching { UUID.fromString(saved.serverId) }.isSuccess)
        step("saved")

        // Duplicate: the form opens filled from the server, named "Copy of ...", and saves a new row.
        val copyName = Ui.string(R.string.server_form_copy_of, name)
        list.openActions(name).tapAction(ServerAction.DUPLICATE)
        list.waitForForm()
        assertEquals("the copy is not named \"Copy of ...\"", copyName, list.nameFieldText())
        list.assertFilled(config.serverUrl, config.user, config.secret)
        list.saveWithoutSigningIn()
        list.waitForServer(copyName)
        val copy = rowOf(copyName)
        assertEquals("the copy was not added next to the original", before + 2, rows().size)
        assertTrue("the copy took the id of the original", copy.serverId != saved.serverId)
        same("the copy's address", saved.address, copy.address)
        step("duplicated")
    }

    // ---- FEAT-SRV-03

    @Test
    fun editsAServer() {
        val name = name("edit")
        val renamed = name("renamed")
        val proxy = proxyAddress(HTTP_PROXY_OFFSET)
        val list = startApp()
        addServer(list, name)
        val original = rowOf(name)
        assertTrue("the server is not online before the edit", list.waitForSettledStatus(name).startsWith(Ui.string(R.string.server_status_online)))

        list.openActions(name).tapAction(ServerAction.EDIT)
        list.waitForForm()
        list.assertFilled(config.serverUrl, config.user, config.secret)
        assertEquals("the edit form does not show the server's name", name, list.nameFieldText())
        // Another name and the proxy's address: the same server through another door.
        list.fill(proxy, config.user, config.secret, renamed)
        list.saveWithoutSigningIn()
        list.waitForServer(renamed).waitForServerGone(name)

        val edited = rowOf(renamed)
        assertEquals("the edit changed the server's id", original.serverId, edited.serverId)
        same("the edited address", proxy, edited.address)
        assertEquals("the edit added a row", 1, rows().count { it.serverId == original.serverId })
        // The check ran again with the new address and found the server.
        assertTrue("the edited server is not online", list.waitForSettledStatus(renamed).startsWith(Ui.string(R.string.server_status_online)))
        same("the account line after the edit", "${config.user} · ${authorityOf(proxy)}", list.accountLineOf(renamed))
        step("edited")
    }

    // ---- FEAT-SRV-04

    @Test
    fun deletesAServer() {
        val name = name("delete")
        val list = startApp()
        val before = rows().size
        addServer(list, name)
        assertEquals(before + 1, rows().size)

        // Cancel keeps it.
        list.openActions(name).tapAction(ServerAction.DELETE)
        list.waitForDeleteDialog(name).answerDelete(name, confirm = false)
        list.waitForServer(name)
        assertEquals("Cancel deleted the row", before + 1, rows().size)

        // Delete removes it, says so, and a list with no server shows the welcome again.
        list.openActions(name).tapAction(ServerAction.DELETE)
        list.waitForDeleteDialog(name).answerDelete(name, confirm = true)
        assertEquals(Ui.string(R.string.la_server_toast_deleted), list.waitForSnackbar())
        list.waitForServerGone(name)
        Ui.until("the row to be deleted") { rows().none { it.serverName == name } }
        assertEquals("the delete removed more than the row", before, rows().size)
        if (before == 0) assertTrue("the welcome is not shown with no server left", Ui.appears(Ui.id("server_list_empty")))
        step("deleted")
    }

    // ---- FEAT-SRV-05

    @Test
    fun testsTheConnectionInTheForm() {
        val list = startApp()
        val before = rows().size
        list.tapAddServer()
        list.fill(config.serverUrl, config.user, config.secret)
        list.setLegacySignIn(config.lowSecurity)
        assertEquals("the connection test of the right secret", SignInRobot.TestOutcome.ONLINE, list.testConnection())
        step("online")

        // Typing again resets the result, and a wrong secret says so.
        WrongSecretPacer.beforeWrongAttempt()
        list.typePassword(wrongSecret())
        Ui.until("the result to be reset by typing") { !list.isTestResultShown() }
        assertEquals("the connection test of a wrong secret", SignInRobot.TestOutcome.SIGN_IN_FAILED, list.testConnection())
        WrongSecretPacer.afterWrongAttempt()
        step("wrong secret")

        // An address nobody answers on is unreachable, not "wrong credentials".
        list.typePassword(config.secret).typeAddress(UNREACHABLE)
        assertEquals("the connection test of an unreachable address", SignInRobot.TestOutcome.UNREACHABLE, list.testConnection())
        step("unreachable")

        // The test saves nothing and signs nobody in.
        list.closeForm()
        list.waitForServerList()
        assertEquals("the connection test saved a server", before, rows().size)
        assertNull("the connection test signed the app in", Preferences.getServerId())
    }

    // ---- AUTH-006

    /**
     * A wrong secret in the form's connection test says which secret the server expects: the API key for LMS, the
     * Subsonic Password for Ampache, the API password for Nextcloud Music; Navidrome and Gonic have no hint and keep
     * the generic text. One wrong attempt.
     */
    @Test
    fun showsWhichSecretTheServerExpectsForAWrongSecret() {
        val expected = when (config.server.name) {
            "lms" -> R.string.signin_hint_lms
            // Ampache's rule is about a token: plain password sign-in accepts the account password, so an error 40 in
            // Legacy mode is a wrong password and has no hint.
            "ampache" -> if (config.lowSecurity) R.string.server_form_test_signin_failed_detail else R.string.signin_hint_ampache
            "nextcloud" -> R.string.signin_hint_nextcloud
            else -> R.string.server_form_test_signin_failed_detail
        }
        // The expectations of the server and the hint agree: a server that takes the account password in a token has none
        // (Ampache in Legacy mode excepted).
        assertEquals(
            "the hint of ${config.server.name} against its expectations",
            config.server.tokenSignIn != TokenSignIn.WORKS && !(config.server.name == "ampache" && config.lowSecurity),
            expected != R.string.server_form_test_signin_failed_detail,
        )
        val list = startApp()
        list.tapAddServer()
        list.fill(config.serverUrl, config.user, wrongSecret())
        list.setLegacySignIn(config.lowSecurity)
        WrongSecretPacer.beforeWrongAttempt()
        val outcome = list.testConnection()
        WrongSecretPacer.afterWrongAttempt()
        val detail = list.testResultDetail()
        step("wrong secret detail \"$detail\"")
        assertEquals("the connection test of a wrong secret", SignInRobot.TestOutcome.SIGN_IN_FAILED, outcome)
        assertEquals("the detail of a wrong secret", Ui.string(expected), detail)

        list.closeForm()
        list.waitForServerList()
        assertNull("the connection test signed the app in", Preferences.getServerId())
    }

    // ---- FEAT-SRV-06, FEAT-SRV-11

    @Test
    fun signsInByTappingTheServerAndSignsOut() {
        val name = name("signin")
        val list = startApp()
        addServer(list, name)
        val row = rowOf(name)
        assertTrue("the server is not online in the list", list.waitForSettledStatus(name).startsWith(Ui.string(R.string.server_status_online)))

        list.tapServer(name)
        waitForHome()
        assertSignedInTo(row)
        assertTrue("the last used server was not recorded", LastUsedServer.inApp().get() == row.serverId)
        // The home screen and the Library tab show what the server holds.
        LibraryRobot().open().waitForAlbumRows()
        step("signed in")

        // Sign out: the sign-in screen with the saved server, and nothing of the session is left.
        HomeRobot().open()
        val settings = SettingsRobot().open()
        same("the account card's user", config.user, settings.accountUser())
        assertEquals(Ui.string(R.string.settings_account_online), settings.accountStatus())
        settings.signOut()
        val signedOut = SignInRobot().waitForServerList()
        assertNull("the server id survived Sign out", Preferences.getServerId())
        assertNull("the user survived Sign out", Preferences.getUser())
        assertNull("the address survived Sign out", Preferences.getServer())
        assertNull("the password survived Sign out", Preferences.getPassword())
        assertNull("the token survived Sign out", Preferences.getToken())
        assertNull("the salt survived Sign out", Preferences.getSalt())
        assertFalse("the bottom bar is still shown after Sign out", BottomBar.isShown())
        assertTrue("the saved server is not in the list after Sign out", signedOut.isServerListed(name))
        assertEquals("Sign out removed the saved server", 1, rows().count { it.serverId == row.serverId })
        assertTrue("the last used chip is gone after Sign out", signedOut.isLastUsed(name))
        step("signed out")
    }

    @Test
    fun refusesAWrongSecret() {
        val name = name("wrong")
        val list = startApp()
        WrongSecretPacer.beforeWrongAttempt()
        addServer(list, name, secret = wrongSecret(), andSignIn = true)
        // The sign-in fails: the list comes back with the reason and a way to try again.
        list.waitForServer(name)
        val message = list.waitForSnackbar(Ui.SCREEN_TIMEOUT_MS)
        assertTrue("the failure message has no Retry action", list.snackbarOffers(Ui.string(R.string.action_feedback_retry)))
        val status = list.waitForSettledStatus(name)
        WrongSecretPacer.afterWrongAttempt()
        step("status \"$status\" message \"$message\"")
        assertFalse("a wrong secret signed the app in", BottomBar.isShown())
        assertNull("a wrong secret left a server id", Preferences.getServerId())
        assertNull("a wrong secret left a password", Preferences.getPassword())
        assertFalse("a wrong secret was recorded as the last used server", LastUsedServer.inApp().get() == rowOf(name).serverId)
        assertEquals(Ui.string(R.string.server_status_wrong_credentials), status)
    }

    // ---- FEAT-SRV-10

    @Test
    fun signsInWithTheTokenMethod() {
        if (config.server.tokenSignIn == TokenSignIn.REFUSED) {
            E2eRule.skip(
                E2eSkipCategory.NOT_APPLICABLE,
                "${config.server.displayName} refuses token sign-in (error 41); the AUTH-005 cases cover its password method",
            )
        }
        val name = name("token")
        val list = startApp()
        addServer(list, name, legacy = false)
        assertFalse("the saved row says Legacy", rowOf(name).isLowSecurity)
        list.tapServer(name)
        waitForHome()
        val keys = clientParameterNames()
        assertTrue("the client sends no token (t) and salt (s): $keys", "t" in keys && "s" in keys)
        assertFalse("the client sends the password (p) with the token method: $keys", "p" in keys)
        assertFalse("the preferences say Legacy", Preferences.isLowScurity())
        signOut()
        assertEquals(Ui.string(R.string.signin_method_token), list.waitForMethod(name))
        step("token")
    }

    @Test
    fun signsInWithLegacySignIn() {
        val name = name("legacy")
        val list = startApp()
        addServer(list, name, legacy = true)
        assertTrue("the saved row does not say Legacy", rowOf(name).isLowSecurity)
        val status = list.waitForSettledStatus(name)
        assertTrue("the server does not accept the password method in the list: $status", status.startsWith(Ui.string(R.string.server_status_online)))
        list.tapServer(name)
        waitForHome()
        val keys = clientParameterNames()
        assertTrue("the client sends no password (p) with Legacy sign-in: $keys", "p" in keys)
        assertFalse("the client sends a token or a salt with Legacy sign-in: $keys", "t" in keys || "s" in keys)
        assertTrue("the preferences do not say Legacy", Preferences.isLowScurity())
        LibraryRobot().open().waitForAlbumRows()
        signOut()
        assertEquals(Ui.string(R.string.signin_method_password), list.waitForMethod(name))
        step("legacy")
    }

    // ---- reuse a saved server

    @Test
    fun reusesASavedServerAfterSignOut() {
        val name = name("reuse")
        val list = startApp()
        // "Save and sign in" from the form: saved, signed in, last used.
        addServer(list, name, andSignIn = true)
        waitForHome()
        val row = rowOf(name)
        assertSignedInTo(row)
        signOut()
        assertTrue("the last used chip is not on the server just signed out of", list.isLastUsed(name))
        step("first sign-in")

        // The saved server signs in again with what it holds: nothing is typed.
        list.tapServer(name)
        waitForHome()
        assertSignedInTo(row)
        assertEquals("signing in again changed the server's id", row.serverId, rowOf(name).serverId)
        signOut()

        // Delete it: the last used mark goes with it.
        list.openActions(name).tapAction(ServerAction.DELETE)
        list.waitForDeleteDialog(name).answerDelete(name, confirm = true)
        list.waitForServerGone(name)
        Ui.until("the last used mark to be forgotten") { LastUsedServer.inApp().get() != row.serverId }
        step("reused and deleted")
    }

    // ---- FEAT-SRV-12

    @Test
    fun switchesToAnotherSavedServerInOneSession() {
        val nameA = name("a")
        val nameB = name("b")
        val addressB = proxyAddress(HTTP_PROXY_OFFSET)
        val list = startApp()
        addServer(list, nameA)
        addServer(list, nameB, address = addressB)
        val rowA = rowOf(nameA)
        val rowB = rowOf(nameB)

        // The first server: its content, its stream address, playback.
        list.tapServer(nameA)
        waitForHome()
        assertSignedInTo(rowA)
        playTrack(ALBUM_LYRICS, TRACK_LYRICS)
        assertStreamsFrom(rowA.address)
        Ui.until("the first server's albums to be cached") { albumsCached(rowA.serverId) > 0 }
        assertEquals("the second server has cached albums before it was used", 0, albumsCached(rowB.serverId))
        step("first server plays")
        stopPlayback()
        signOut()

        // The second server, in the same session of the app: its own content, and playback and seek follow it.
        list.tapServer(nameB)
        waitForHome()
        assertSignedInTo(rowB)
        same("the address after the switch", addressB, Preferences.getServer())
        LibraryRobot().open().waitForAlbumRows()
        Ui.until("the second server's albums to be cached") { albumsCached(rowB.serverId) > 0 }
        assertTrue("the first server's cache was dropped by the switch", albumsCached(rowA.serverId) > 0)
        playTrack(ALBUM_LYRICS, TRACK_LYRICS)
        assertStreamsFrom(addressB)
        val seek = probe!!.seek(SEEK_TO_MS)
        step("second server plays, seek landed at ${seek.positionAfterMs} ms")
        stopPlayback()
        signOut()
    }

    /**
     * The first server shows its lyrics (the control); after Sign out and a sign-in to the second
     * server, in the same session of the app, the lyrics sheet must be about the track that plays.
     * Seen on Navidrome (2026-11-25): the control passes, then the sheet's header is empty and it says
     * "No lyrics available", also when the second sign-in is to the same server again: FU-62 (expected
     * failure until it is fixed; `MainActivity.resetViewModel` clears the store the player sheet keeps its view model from).
     */
    @OpenFinding("FU-62")
    @Test
    fun lyricsFollowTheSwitchedServer() {
        config.assumeExtension("songLyrics")
        val nameA = name("a")
        val nameB = name("b")
        val list = startApp()
        addServer(list, nameA)
        addServer(list, nameB, address = proxyAddress(HTTP_PROXY_OFFSET))

        // The first server shows the lyrics: the control, so a missing line after the switch is the switch's.
        list.tapServer(nameA)
        waitForHome()
        playTrack(ALBUM_LYRICS, TRACK_LYRICS)
        val first = PlayerRobot().expand().openLyrics()
        Ui.until("the lyrics sheet to name the playing track", Ui.SCREEN_TIMEOUT_MS) { first.lyricsSheetTitle() == TRACK_LYRICS }
        first.waitForLyricsContaining(LYRICS_LINE, LYRICS_TIMEOUT_MS)
        step("lyrics shown by the first server")
        first.closeLyrics()
        signOut()

        // The second server, in the same session: its lyrics.
        list.tapServer(nameB)
        waitForHome()
        same("the address after the switch", proxyAddress(HTTP_PROXY_OFFSET), Preferences.getServer())
        playTrack(ALBUM_LYRICS, TRACK_LYRICS)
        val player = PlayerRobot().expand().openLyrics()
        // The sheet must be about the track that plays (its header), before its lyrics are looked for.
        Ui.until("the lyrics sheet to name the playing track", Ui.SCREEN_TIMEOUT_MS) { player.lyricsSheetTitle() == TRACK_LYRICS }
        player.waitForLyricsContaining(LYRICS_LINE, LYRICS_TIMEOUT_MS)
        step("lyrics shown by the second server")
        player.closeLyrics()
        signOut()
    }

    // ---- FEAT-SRV-14

    @Test
    fun startsUpWithPingAndExtensions() {
        val name = name("startup")
        val list = startApp()
        addServer(list, name)
        list.tapServer(name)
        waitForHome()
        val row = rowOf(name)

        // The signed-in server's profile is filled from its own answers (ping, getOpenSubsonicExtensions).
        val profiles = ServerProfileStore()
        Ui.until("the server profile to be filled", 40_000L) { profiles.get(row.serverId).isRefreshed }
        assertHandshake(row)
        step("handshake stored ${profiles.get(row.serverId).extensions.size} extensions")

        // The app starts again signed in: no sign-in screen, the stored answers are still there.
        closeLastScreen()
        launch()
        BottomBar.waitForShown()
        HomeRobot().waitForLoaded()
        assertSignedInTo(row)
        assertHandshake(row)
        step("restarted signed in")
        signOut()
    }

    // ---- FEAT-SRV-17

    @Test
    fun recordsServerErrorsInTheServerLog() {
        val name = name("log")
        val list = startApp()
        addServer(list, name)
        list.tapServer(name)
        waitForHome()

        HomeRobot().open()
        val settings = SettingsRobot().open()
        settings.openPage(R.string.settings_page_about_title)
        // Off by default: the switch is off and Export and Clear are not offered.
        assertFalse("the server log is on by default", settings.isSwitchOn(R.string.settings_server_log_title))
        assertFalse("Export is offered while the log is off", settings.isRowShown(R.string.settings_server_log_export_title))
        settings.toggleSwitch(R.string.settings_server_log_title)
        Ui.until("the switch to be on") { Preferences.isServerLogEnabled() }
        settings.scrollToRow(R.string.settings_server_log_export_title)
        assertEquals(Ui.string(R.string.settings_server_log_export_empty), settings.summaryOf(R.string.settings_server_log_export_title))
        assertFalse("Export is enabled with nothing recorded", settings.isRowEnabled(R.string.settings_server_log_export_title))
        step("switched on")

        // The server answers an error to a request the app sends: it is recorded.
        causeServerError()
        Ui.until("the error to be recorded", 30_000L) {
            settings.summaryOf(R.string.settings_server_log_export_title).startsWith("1 ")
        }
        assertTrue("Export stays disabled with an entry", settings.isRowEnabled(R.string.settings_server_log_export_title))
        step("recorded")

        // Clear empties it; recording goes on.
        settings.tapRow(R.string.settings_server_log_clear_title)
        assertEquals(Ui.string(R.string.settings_server_log_cleared), SignInRobot().waitForSnackbar())
        Ui.until("the log to be empty") {
            settings.summaryOf(R.string.settings_server_log_export_title) == Ui.string(R.string.settings_server_log_export_empty)
        }
        assertTrue("Clear turned the recording off", Preferences.isServerLogEnabled())
        causeServerError()
        Ui.until("the second error to be recorded", 30_000L) {
            settings.summaryOf(R.string.settings_server_log_export_title).startsWith("1 ")
        }

        // Turning it off with entries asks first; Cancel keeps it, Turn off deletes the log.
        askToStopRecording(settings)
        settings.answerStopRecording(turnOff = false)
        assertTrue("Cancel turned the recording off", Preferences.isServerLogEnabled())
        askToStopRecording(settings)
        settings.answerStopRecording(turnOff = true)
        Ui.until("the recording to be off") { !Preferences.isServerLogEnabled() }
        Ui.until("Export to be hidden again") { !settings.isRowShown(R.string.settings_server_log_export_title) }
        step("turned off")
        settings.backToMainList()
        settings.signOut()
        SignInRobot().waitForServerList()
    }

    // ---- FEAT-SRV-09

    @Test
    fun keepsCustomHeadersOfAServer() {
        val name = name("headers")
        val list = startApp()
        list.tapAddServer()
        list.fill(config.serverUrl, config.user, config.secret, name)
        list.setLegacySignIn(config.lowSecurity)

        // A line that is not "Name: Value" is refused with its line number; the dialog stays open.
        list.enterHeaders("this is not a header")
        assertTrue("the headers dialog closed on an invalid line", list.isHeadersDialogShown())
        assertNotNull("the headers dialog gave no reason", list.headersDialogError())
        assertTrue("the reason does not name line 1", list.headersDialogError()!!.contains("1"))
        list.cancelHeadersDialog()
        assertEquals("the refused headers were kept", Ui.string(R.string.server_form_headers_note, Ui.string(R.string.server_form_headers_none)), list.headersNote())

        // Valid headers are kept, counted, and sent with the connection test, which still succeeds.
        list.enterHeaders("X-E2E-E010: header-check")
        Ui.until("the headers dialog to close") { !list.isHeadersDialogShown() }
        assertTrue("the note does not count the header: ${list.headersNote()}", list.headersNote().startsWith("1 "))
        assertEquals("the connection test with a header", SignInRobot.TestOutcome.ONLINE, list.testConnection())
        list.saveWithoutSigningIn()
        list.waitForServer(name)
        assertEquals("the header was not saved", "X-E2E-E010: header-check", rowOf(name).customHeaders)
        step("saved")

        // The saved server shows the header again in Edit, and signs in with it.
        list.openActions(name).tapAction(ServerAction.EDIT)
        list.waitForForm()
        assertTrue("Edit does not show the saved header", list.headersNote().startsWith("1 "))
        list.closeForm()
        list.waitForServerList()
        list.tapServer(name)
        waitForHome()
        assertEquals("the preferences of the signed-in server lack the header", "X-E2E-E010: header-check", Preferences.getCustomHeaders())
        signOut()
    }

    // ---- AUTH-005

    @Test
    fun asksBeforeSendingThePasswordOverHttpAndSendsItOnAgreement() {
        assumeTokenRefusedOverHttp()
        val name = name("consent-yes")
        val list = startApp()
        addServer(list, name, legacy = false, andSignIn = true)

        // Before any password is sent the user is asked, and the client still holds the token method.
        list.waitForConsent()
        val keys = clientParameterNames()
        assertFalse("the password (p) is in the requests while the question is open: $keys", "p" in keys)
        assertFalse("Home opened before the question was answered", BottomBar.isShown())
        list.answerConsent(send = true)
        waitForHome()
        val row = rowOf(name)
        assertSignedInTo(row)
        assertTrue("the password method was not remembered for the server", row.isLowSecurity)
        val after = clientParameterNames()
        assertTrue("the client does not send the password (p) after the user agreed: $after", "p" in after)
        assertFalse("the client sends a token or salt after the user agreed: $after", "t" in after || "s" in after)
        signOut()
        assertEquals(Ui.string(R.string.signin_method_password), list.waitForMethod(name))
        step("sent")
    }

    @Test
    fun doesNotSendThePasswordOverHttpOnCancel() {
        assumeTokenRefusedOverHttp()
        val name = name("consent-no")
        val list = startApp()
        addServer(list, name, legacy = false, andSignIn = true)
        list.waitForConsent()
        list.answerConsent(send = false)

        // Back on the list: the sign-in ended as a failed one, with the reason, and nothing was saved for the server.
        list.waitForServer(name)
        assertEquals(Ui.string(R.string.signin_token_refused), list.waitForSettledStatus(name))
        assertFalse("Cancel signed the app in", BottomBar.isShown())
        assertNull("Cancel left a server id", Preferences.getServerId())
        assertNull("Cancel left a password", Preferences.getPassword())
        assertFalse("Cancel saved the password method", rowOf(name).isLowSecurity)
        assertFalse("the question came back by itself", list.isConsentShown())
        step("cancelled")
    }

    @Test
    fun signsInOverHttpsWithoutQuestion() {
        if (!testCaInstalled()) {
            E2eRule.skip(
                E2eSkipCategory.NEEDS_CONFIGURATION,
                "the test CA (tools/api-compat/proxy/README.md, \"Install the test CA on Android\") is not installed on the device as a user certificate",
            )
        }
        val name = name("https")
        val https = proxyAddress(HTTPS_PROXY_OFFSET, https = true)
        val list = startApp()
        addServer(list, name, address = https, legacy = false, andSignIn = true)
        // Over HTTPS a server that refuses tokens gets the password at once: no question comes before Home.
        val shown = Ui.awaitAny(
            "Home or the password question",
            Ui.id("bottom_navigation"),
            By.text(Ui.string(R.string.signin_password_consent_title)),
        )
        assertEquals("the password question was shown over HTTPS", 0, shown)
        waitForHome()
        val row = rowOf(name)
        assertSignedInTo(row)
        val refused = config.server.tokenSignIn == TokenSignIn.REFUSED
        assertEquals("the saved method after the HTTPS sign-in", refused, row.isLowSecurity)
        val keys = clientParameterNames()
        assertEquals("the client sends the password (p) over HTTPS: $keys", refused, "p" in keys)
        signOut()
        assertEquals(
            Ui.string(if (refused) R.string.signin_method_password else R.string.signin_method_token),
            list.waitForMethod(name),
        )
        step("https ${if (refused) "silent password retry" else "token"}")
    }

    // ---- helpers

    private fun name(label: String) = "$tag-$label"

    private fun rows(): List<Server> = AppDatabase.getInstance().serverDao().allSync

    private fun rowOf(name: String): Server =
        rows().firstOrNull { it.serverName == name } ?: throw AssertionError("the server \"$name\" is not saved")

    /** Compares two values that may be an address, a user or a secret without printing either. */
    private fun same(what: String, expected: Any?, actual: Any?) {
        if (expected != actual) throw AssertionError("$what differs from what was expected")
    }

    private fun authorityOf(address: String): String = address.toHttpUrl().let { "${it.host}:${it.port}" }

    private fun wrongSecret() = config.secret + "-wrong"

    private fun launch(): ActivityScenario<MainActivity> =
        ActivityScenario.launch(MainActivity::class.java).also { scenarios += it }

    /** Starts the app signed out and waits for the server list. */
    private fun startApp(): SignInRobot {
        launch()
        return SignInRobot().waitForServerList()
    }

    /**
     * Adds a server through the form with what the run's account gives (address, user and secret of
     * the secrets file, the Legacy switch as the server needs it).
     * Saves the server, and signs in to it when [andSignIn].
     */
    private fun addServer(
        list: SignInRobot,
        name: String,
        address: String = config.serverUrl,
        user: String = config.user,
        secret: String = config.secret,
        legacy: Boolean = config.lowSecurity,
        andSignIn: Boolean = false,
    ) {
        list.tapAddServer()
        list.fill(address, user, secret, name)
        list.setLegacySignIn(legacy)
        if (andSignIn) list.saveAndSignIn() else list.saveWithoutSigningIn()
        // "Save and sign in" leaves the list for Home (or the question, or a failure): only the plain save is waited for here.
        if (!andSignIn) list.waitForServer(name)
    }

    /** Waits for Home after a sign-in; fails when the password question comes first (the cases that expect it wait for it themselves). */
    private fun waitForHome() {
        val shown = Ui.awaitAny(
            "Home or the password question",
            Ui.id("bottom_navigation"),
            By.text(Ui.string(R.string.signin_password_consent_title)),
        )
        if (shown != 0) Ui.fail("the password question came when the sign-in was expected to succeed")
        HomeRobot().waitForLoaded()
    }

    private fun assertSignedInTo(row: Server) {
        same("the server id of the sign-in", row.serverId, Preferences.getServerId())
        same("the user of the sign-in", row.username, Preferences.getUser())
        same("the server address of the sign-in", row.address, Preferences.getServer())
    }

    /** Sign out through Settings and wait for the server list. */
    private fun signOut() {
        val player = PlayerRobot()
        if (player.isExpanded()) player.collapse()
        stopPlayback()
        val settings = SettingsRobot()
        if (settings.isOpen()) {
            settings.waitForMainList()
        } else {
            HomeRobot().open()
            settings.open()
        }
        settings.signOut()
        SignInRobot().waitForServerList()
    }

    /** Takes the last started screen down (the app stays alive, as when the user leaves it). */
    private fun closeLastScreen() {
        scenarios.removeAt(scenarios.lastIndex).close()
    }

    /** The names of the parameters the signed-in client puts on every request (never their values). */
    private fun clientParameterNames(): Set<String> = App.getSubsonicClientInstance(false).params.keys.toSet()

    private fun storedExtensions(): Set<String> {
        val json = Preferences.getOpenSubsonicExtensions() ?: return emptySet()
        return Regex("\"name\"\\s*:\\s*\"([^\"]+)\"").findAll(json).map { it.groupValues[1] }.toSet()
    }

    /**
     * What the start-up handshake stored for [row]: the profile (flag, type, the extensions the app
     * reads) and the two preferences kept for one release, all agreeing with the server's declaration.
     */
    private fun assertHandshake(row: Server) {
        val profile = ServerProfileStore().get(row.serverId)
        assertEquals("the profile's OpenSubsonic flag", config.server.openSubsonic, profile.openSubsonic)
        assertNotNull("the server did not say what software it is (type)", profile.type)
        assertEquals("the legacy OpenSubsonic flag", config.server.openSubsonic, Preferences.isOpenSubsonic())
        val legacy = storedExtensions()
        for (extension in listOf("songLyrics", "transcodeOffset")) {
            val declared = config.server.declaresExtension(extension)
            assertEquals("the profile disagrees with the server's declaration of $extension", declared, extension in profile.extensions)
            assertEquals("the stored extension list disagrees with the server's declaration of $extension", declared, extension in legacy)
        }
    }

    /**
     * Taps the server log switch and waits for the "Stop recording?" question. A tap that landed while
     * the page was still redrawing (seen once on Gonic) is tapped again, once, when the switch is
     * still on and no question came.
     */
    private fun askToStopRecording(settings: SettingsRobot) {
        val question = By.text(Ui.string(R.string.settings_server_log_stop_title))
        settings.toggleSwitch(R.string.settings_server_log_title)
        if (!Ui.appears(question, Ui.ACTION_TIMEOUT_MS) && Preferences.isServerLogEnabled()) {
            settings.toggleSwitch(R.string.settings_server_log_title)
        }
        settings.waitForStopRecordingQuestion()
    }

    /** Sends the server a request it answers with an error, through the app's own client (the server log records it). */
    private fun causeServerError() {
        App.getSubsonicClientInstance(false).browsingClient.getAlbum("$tag-no-such-album").execute()
    }

    private fun albumsCached(serverId: String): Int =
        AppDatabase.getInstance().openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM library_album WHERE server_id = ?", arrayOf(serverId))
            .use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** Plays [track] of [album] from the album page and waits until the player shows it playing. */
    private fun playTrack(album: String, track: String) {
        // Through Search, which asks the server: the Library tab shows a random few albums, and a library
        // just synced after a sign-in may not hold the one wanted yet.
        val search = SearchRobot().open().search(album)
        search.waitForAlbum(album)
        val page: AlbumRobot = search.openAlbum(album)
        page.playTrack(track)
        PlayerRobot().waitForMiniPlayer().waitForTitle(track).waitForPlaying()
        val connected = PlaybackProbe(instrumentation).also {
            probe = it
            it.connect()
        }
        connected.waitForPlaying()
        connected.assertAdvancing()
    }

    private fun stopPlayback() {
        probe?.close()
        probe = null
    }

    /** Fails unless the current item streams from the server at [address] (host and port only are compared). */
    private fun assertStreamsFrom(address: String) {
        val streamsFrom = probe!!.currentItemAuthority()
            ?: com.gesaracino.cithara.util.MusicUtil.getStreamUri(probe!!.snapshot().mediaId ?: "none").authority
        same("the server the track streams from", authorityOf(address), streamsFrom)
    }

    private fun assumeTokenRefusedOverHttp() {
        if (config.server.tokenSignIn != TokenSignIn.REFUSED) {
            E2eRule.skip(
                E2eSkipCategory.NOT_APPLICABLE,
                "${config.server.displayName} accepts the token sign-in, so it never asks for the password",
            )
        }
        if (!config.serverUrl.startsWith("http://")) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the run's server address is not plain HTTP")
        }
    }

    /**
     * The address of the same server through the proxy: its port plus [offset] (HTTP 4611 to 4615,
     * HTTPS 4621 to 4625, `tools/api-compat/proxy`), the path kept. The case is skipped (needs
     * configuration) when the run's server is not on the shared environment's ports.
     */
    private fun proxyAddress(offset: Int, https: Boolean = false): String {
        val url = config.serverUrl.toHttpUrl()
        if (url.port !in SERVER_PORTS) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the server's port is not one of the shared environment's (4601 to 4605): no proxy port to derive")
        }
        return url.newBuilder().scheme(if (https) "https" else "http").port(url.port + offset).build().toString().trimEnd('/')
    }

    /** True when the device trusts the test CA as a user certificate (the HTTPS cases need it). */
    private fun testCaInstalled(): Boolean = runCatching {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        store.aliases().asSequence().any { alias ->
            alias.startsWith("user:") &&
                (store.getCertificate(alias) as? X509Certificate)?.subjectX500Principal?.name?.contains(TEST_CA_NAME) == true
        }
    }.getOrDefault(false)

    private fun step(text: String) = reportE2e("e010", "${config.server.name} $text (sdk ${android.os.Build.VERSION.SDK_INT})")

    // ---- cleanup

    /** Deletes the servers the test saved, with the sign-in, library cache and preferences that belong to them. */
    private fun removeServersOfTheTest() {
        val dao = AppDatabase.getInstance().serverDao()
        for (row in dao.allSync.filter { it.serverId !in serversBefore }) {
            runBlocking { LibraryGraph.cacheCleaner.purge(row.serverId) }
            ServerRepository.DeleteThreadSafe(dao, row).run()
            LastUsedServer.inApp().forget(row.serverId)
        }
        clearTablesOtherThanServer()
    }

    /** Empties every table but `server` (the queue, play history and playlists a session leaves), the way the state reset does. */
    private fun clearTablesOtherThanServer() {
        val room = AppDatabase.getInstance()
        val database = room.openHelper.writableDatabase
        val tables = database.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' " +
                "AND name NOT IN ('android_metadata', 'room_master_table', 'server')",
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        database.beginTransaction()
        try {
            database.execSQL("PRAGMA defer_foreign_keys = ON")
            for (table in tables) database.execSQL("DELETE FROM `$table`")
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        room.invalidationTracker.refreshVersionsAsync()
    }

    /** Puts the preferences back as the test found them (the sign-in, the server log switch, the flags a sign-in stores). */
    private fun restorePreferences() {
        val preferences = App.getInstance().preferences
        val editor = preferences.edit().clear()
        for ((key, value) in preferencesBefore) {
            @Suppress("UNCHECKED_CAST")
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value as Set<String>)
                else -> Unit
            }
        }
        editor.commit()
    }

    /**
     * Spaces the requests a wrong secret makes: a server throttles repeated failures (Navidrome
     * locks valid requests after five in 20 s, LMS after five), and other agents use the same
     * account. A test waits here until 25 s have passed since the last wrong attempt of the class.
     */
    private object WrongSecretPacer {
        private const val SPACING_MS = 25_000L
        private var lastEnd = 0L

        @Synchronized
        fun beforeWrongAttempt() {
            val wait = lastEnd + SPACING_MS - System.currentTimeMillis()
            if (wait > 0) Thread.sleep(wait)
        }

        @Synchronized
        fun afterWrongAttempt() {
            lastEnd = System.currentTimeMillis()
        }
    }

    private companion object {
        /** An address nobody listens on (the emulator's name for the host, a port the environment does not use). */
        const val UNREACHABLE = "http://10.0.2.2:4699"

        /** The shared environment's server ports: Navidrome, Gonic, LMS, Ampache, Nextcloud Music. */
        val SERVER_PORTS = 4601..4605

        /** The HTTP proxy of a server listens on its port + 10, the HTTPS one on its port + 20. */
        const val HTTP_PROXY_OFFSET = 10
        const val HTTPS_PROXY_OFFSET = 20

        const val TEST_CA_NAME = "Cithara API test CA"

        /** `al-lyrics` of the dataset and its first track, which has embedded lyrics (`ly-embedded`). */
        const val ALBUM_LYRICS = "Words Without Music"
        const val TRACK_LYRICS = "Embedded Verse"
        const val LYRICS_LINE = "The kettle sings"

        /**
         * How long the lyrics may take to show once the sheet names the track. 20 s was not always enough
         * on Gonic, Ampache and Nextcloud Music in the first full runs (the same case passed alone).
         */
        const val LYRICS_TIMEOUT_MS = 45_000L

        /** The track is 22 s long: a seek to 5 s leaves room for the six seconds the probe watches. */
        const val SEEK_TO_MS = 5_000L
    }
}
