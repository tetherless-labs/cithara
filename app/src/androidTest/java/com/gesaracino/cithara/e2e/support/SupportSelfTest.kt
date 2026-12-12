package com.gesaracino.cithara.e2e.support

import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.model.RecentSearch
import com.gesaracino.cithara.service.MediaManager
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.Preferences
import java.util.regex.Pattern
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import retrofit2.Call

/**
 * The self-test of the end-to-end support (E2E-002), part 1: the opt-in, the skip ledger and
 * `@OpenFinding`. It needs no server and no network, so it runs in every connected run, and it
 * checks [E2eRule] with injected arguments and a ledger of its own.
 */
@RunWith(AndroidJUnit4::class)
class E2eRuleSelfTest {
    private val ledger = E2eLedger(echo = false)
    private var granted = 0

    private fun rule(vararg arguments: Pair<String, String>) = E2eRule(
        arguments = { Bundle().apply { arguments.forEach { (key, value) -> putString(key, value) } } },
        ledger = ledger,
        grant = { granted++ },
    )

    private fun description(method: String, vararg annotations: Annotation): Description =
        Description.createTestDescription("com.gesaracino.cithara.e2e.support.FakeE2eTest", method, *annotations)

    private fun run(rule: E2eRule, description: Description, body: () -> Unit) {
        rule.apply(
            object : Statement() {
                override fun evaluate() = body()
            },
            description,
        ).evaluate()
    }

    private val optedIn = arrayOf(
        E2eArguments.SERVER to "navidrome",
        E2eArguments.SERVER_URL to "http://localhost:4601",
        E2eArguments.USER to "self-test-user",
        E2eArguments.SECRET to "self-test-secret-value",
    )

    @Test
    fun withoutTheOptInTheCaseIsSkippedWithAReasonAndNothingRuns() {
        var ran = false
        val skip = runCatching { run(rule(), description("noOptIn")) { ran = true } }.exceptionOrNull()

        assertTrue("an opted-out case must be skipped (an assumption failure), was $skip", skip is E2eSkip)
        assertFalse("the body ran without the opt-in", ran)
        assertEquals("no permission is granted for a skipped case", 0, granted)
        val row = ledger.rows.single()
        assertEquals(E2eSkipCategory.NEEDS_CONFIGURATION, row.category)
        assertTrue("the reason names the argument to pass: ${row.reason}", row.reason.contains("serverIt"))
        assertTrue("the message JUnit shows carries the reason: ${skip?.message}", skip?.message?.contains("opt-in") == true)
        assertEquals("FakeE2eTest.noOptIn", row.test)
        assertEquals("none", row.server)
    }

    @Test
    fun anOptedInRunWithMissingArgumentsIsSkippedAndNamesThemButNotTheirValues() {
        val skip = runCatching {
            run(rule(E2eArguments.SERVER to "gonic", E2eArguments.USER to "someone"), description("missing")) { fail("ran") }
        }.exceptionOrNull()

        assertTrue(skip is E2eSkip)
        val row = ledger.rows.single()
        assertEquals(E2eSkipCategory.NEEDS_CONFIGURATION, row.category)
        assertEquals("gonic", row.server)
        assertTrue(row.reason.contains(E2eArguments.SERVER_URL) && row.reason.contains(E2eArguments.SECRET))
        assertFalse("the reason must not name the argument that was given", row.reason.contains(E2eArguments.USER))
        assertFalse("the value of an argument is in the reason", row.reason.contains("someone"))
    }

    @Test
    fun anOptedInRunExposesTheConfigGrantsThePermissionsAndWritesNothingToTheLedger() {
        val rule = rule(*optedIn)
        var seen: E2eConfig? = null
        run(rule, description("optedIn")) { seen = rule.config }

        val config = seen!!
        assertEquals("navidrome", config.server.name)
        assertEquals("http://10.0.2.2:4601", config.serverUrl)
        assertFalse("Navidrome signs in with token and salt", config.lowSecurity)
        assertEquals(1, granted)
        assertTrue(ledger.rows.isEmpty())
        assertEquals("the config prints no value", "E2eConfig(redacted)", config.toString())
    }

    @Test
    fun theHostMachineBecomesTheEmulatorsAddressAndPortAndPathStay() {
        val nextcloud = E2eArguments.requireConfig(
            Bundle().apply {
                putString(E2eArguments.SERVER, "nextcloud")
                putString(E2eArguments.SERVER_URL, "http://localhost:4605/index.php/apps/music/subsonic")
                putString(E2eArguments.USER, "self-test-user")
                putString(E2eArguments.SECRET, "self-test-secret-value")
            },
        )
        val url = nextcloud.serverUrl.toHttpUrl()
        assertEquals(E2eArguments.EMULATOR_HOST, url.host)
        assertEquals(4605, url.port)
        assertEquals("/index.php/apps/music/subsonic", url.encodedPath)
        assertTrue("Nextcloud Music refuses token sign-in, so Legacy is the default", nextcloud.lowSecurity)
        assertEquals("http://10.0.2.2:4601", E2eArguments.deviceAddress("http://127.0.0.1:4601"))
        assertEquals("a LAN address is left alone", "http://192.168.1.20:4601", E2eArguments.deviceAddress("http://192.168.1.20:4601"))
    }

    @Test
    fun theAuthArgumentOverridesTheServersDefault() {
        fun config(server: String, auth: String?) = E2eArguments.requireConfig(
            Bundle().apply {
                putString(E2eArguments.SERVER, server)
                putString(E2eArguments.SERVER_URL, "http://localhost:4601")
                putString(E2eArguments.USER, "self-test-user")
                putString(E2eArguments.SECRET, "self-test-secret-value")
                if (auth != null) putString(E2eArguments.AUTH, auth)
            },
        )
        assertTrue(config("ampache", "legacy").lowSecurity)
        assertFalse(config("nextcloud", "token").lowSecurity)
        assertFalse(config("lms", null).lowSecurity)
        assertTrue(runCatching { config("lms", "digest") }.exceptionOrNull() is IllegalArgumentException)
        assertTrue("a server name that is not one of the five fails, it does not skip", runCatching { config("airsonic", null) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun aSkipThroughTheLedgerIsRecordedWithItsCategoryAndReason() {
        val rule = rule(E2eArguments.SERVER to "gonic", E2eArguments.SERVER_URL to "http://localhost:4602", E2eArguments.USER to "someone", E2eArguments.SECRET to "self-test-secret-value")
        val skip = runCatching {
            run(rule, description("unsupported")) { rule.config.assumeOperationSupported("getShares") }
        }.exceptionOrNull()

        assertTrue(skip is E2eSkip)
        val row = ledger.rows.single()
        assertEquals(E2eSkipCategory.UNSUPPORTED, row.category)
        assertEquals("gonic", row.server)
        assertTrue(row.reason.contains("getShares"))
    }

    @Test
    fun aPlainAssumptionFailureFailsTheCase() {
        val failure = runCatching { run(rule(*optedIn), description("plainAssume")) { Assume.assumeTrue(false) } }.exceptionOrNull()

        assertTrue("a skip without a reason must fail, was $failure", failure is AssertionError)
        assertTrue(failure?.message?.contains("without a recorded reason") == true)
        assertTrue(ledger.rows.isEmpty())
    }

    @Test
    fun aSkipWithoutAReasonFails() {
        val failure = runCatching { E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "  ") }.exceptionOrNull()

        assertTrue(failure is AssertionError)
        assertTrue(failure?.message?.contains("needs a reason") == true)
    }

    @Test
    fun aFailureOfAnOpenFindingCaseIsExpectedAndRecordedWithoutItsMessage() {
        // The message stands for a value from the server, which must not reach the ledger.
        run(rule(*optedIn), description("failing", OpenFinding("F-07"))) { throw AssertionError("answer carried self-test-secret-value") }

        val row = ledger.rows.single()
        assertEquals(E2eSkipCategory.OPEN_FINDING, row.category)
        assertEquals("expected failure (F-07)", row.reason)
        assertFalse(row.line().contains("self-test-secret-value"))
    }

    @Test
    fun aPassOfAnOpenFindingCaseIsReportedAsFixedAndDoesNotFailTheRun() {
        run(rule(*optedIn), description("passing", OpenFinding("F-23"))) { }

        val row = ledger.rows.single()
        assertEquals(E2eSkipCategory.OPEN_FINDING, row.category)
        assertEquals("${E2eLedger.FINDING_FIXED} (F-23)", row.reason)
    }

    @Test
    fun aFailureWithoutAFindingFailsTheCase() {
        val failure = runCatching { run(rule(*optedIn), description("plainFailure")) { throw AssertionError("boom") } }.exceptionOrNull()

        assertEquals("boom", failure?.message)
        assertTrue(ledger.rows.isEmpty())
    }

    @Test
    fun anOpenFindingWithoutAFindingIdFailsInsteadOfHidingTheFailure() {
        val failure = runCatching { run(rule(*optedIn), description("typo", OpenFinding("F7"))) { throw AssertionError("boom") } }.exceptionOrNull()

        assertTrue("a typo in the finding id must fail the case, was $failure", failure is AssertionError)
        assertTrue(failure?.message?.contains("F-07") == true)
    }

    @Test
    fun theLedgerLineHasTheJvmColumnsAndHidesTheSecretsOfTheRun() {
        // Building the config registers its user and secret with the scrubber.
        E2eArguments.requireConfig(
            Bundle().apply {
                putString(E2eArguments.SERVER, "lms")
                putString(E2eArguments.SERVER_URL, "http://localhost:4603")
                putString(E2eArguments.USER, "self-test-user")
                putString(E2eArguments.SECRET, "self-test-secret-value")
            },
        )
        ledger.record("FakeE2eTest.row", "lms", E2eSkipCategory.NOT_APPLICABLE, "reason\twith\ttabs and self-test-secret-value")

        val columns = ledger.rows.single().line().split("\t")
        assertEquals(listOf("FakeE2eTest.row", "lms", "not applicable"), columns.take(3))
        assertEquals("reason with tabs and <redacted>", columns[3])
        assertEquals("test\tserver\tcategory\treason", E2eLedger.HEADER)
    }
}

/**
 * The self-test of the end-to-end support (E2E-002), part 2, **live**: provisions the server of the
 * run, signs in, checks that the app skips the sign-in screen, dirties the app (a played queue, a
 * streaming cache, a saved queue, a recent search, a setting), resets the state, checks what was
 * cleared and what stayed, and removes the server again.
 *
 * Opt-in like every end-to-end test (see [E2eRule] and `E2eArguments`); run it once per server
 * with that server's arguments, on a fresh install, with `ANDROID_SERIAL` set:
 *
 * ```
 * ANDROID_SERIAL=<serial> ./gradlew connectedFullDebugAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.class=com.gesaracino.cithara.e2e.support.SupportSelfTest \
 *   -Pandroid.testInstrumentationRunnerArguments.serverIt=<server> (and e2eServerUrl, e2eUser, e2eSecret, e2eAuth)
 * ```
 *
 * No message carries an address, a media item, a user name or a secret.
 */
@RunWith(AndroidJUnit4::class)
class SupportSelfTest {
    @get:Rule
    val e2e = E2eRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val provisioner = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var probe: PlaybackProbe? = null

    @After
    fun tearDown() {
        // Playback first, then the screen, then the sign-in, so nothing reads a client that is gone.
        // The probe releases its controller on the main thread, so its close() does not throw; if it
        // ever does, the screen and the sign-in are still cleaned up and the failure is reported.
        try {
            probe?.close()
        } finally {
            runCatching { scenario?.close() }
            runCatching { provisioner.restore() }
        }
    }

    /** The saved queue rows of every server: the reset clears the server preference too. */
    private fun savedQueueRows(): Int =
        AppDatabase.getInstance().openHelper.readableDatabase.query("SELECT COUNT(*) FROM queue").use { it.moveToFirst(); it.getInt(0) }

    @Test
    fun provisionsSignsInResetsTheStateAndRemovesTheServer() {
        val config = e2e.config
        val device = UiDevice.getInstance(instrumentation)
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        val database = AppDatabase.getInstance()

        // 1. Provision: the row and the sign-in preferences, with this server's address, port and sign-in mode.
        val row = provisioner.signIn(config)
        assertTrue("the preferences do not hold the provisioned server", Preferences.getServerId() == row.serverId)
        assertTrue("the stored address is not the config's", Preferences.getServer() == config.serverUrl && row.address == config.serverUrl)
        assertEquals("the server's port is not in the address", config.server.port, config.serverUrl.toHttpUrl().port)
        assertEquals("the sign-in mode of the run was not stored", config.lowSecurity, Preferences.isLowScurity())
        assertTrue("the password of the run was not stored", Preferences.getPassword() == config.secret)
        assertFalse("continuous play is on although the provisioner turns it off by default (FU-45)", Preferences.isContinuousPlayEnabled())
        assertNotNull("the server row is not in the database", database.serverDao().getById(row.serverId))

        // 2. The app skips the sign-in screen.
        scenario = ActivityScenario.launch(MainActivity::class.java)
        assertMainScreenWithoutLogin(device)

        // 3. Dirty the app: play a track (live queue, streaming cache, saved queue), a recent search, a setting.
        val songs = firstAlbumSongs()
        val player = PlaybackProbe(instrumentation).also { probe = it }
        player.connect()
        MediaManager.startQueue(player.future, songs, 0)
        val playing = player.waitFor("the first track to play", START_TIMEOUT_MS) { it.state == Player.STATE_READY && it.isPlaying }
        assertEquals("with continuous play off the queue is the album", songs.size, playing.itemCount)
        player.waitFor("2 s of playback", ADVANCE_TIMEOUT_MS) { it.isPlaying && it.positionMs >= 2_000 }
        waitUntil("the queue to be saved") { savedQueueRows() > 0 }
        val cache = DownloadUtil.getStreamingCacheForPreload(instrumentation.targetContext)
        val cachedBefore = waitUntilOrNot { cache.keys.isNotEmpty() }
        database.recentSearchDao().insert(RecentSearch("self-test search", System.currentTimeMillis()))
        App.getInstance().preferences.edit().putString(DIRTY_KEY, "1").commit()
        App.getInstance().preferences.edit().putBoolean(CONTINUOUS_PLAY_KEY, true).commit()
        assertTrue(Preferences.isContinuousPlayEnabled())

        // 4. Close the screen, then reset.
        scenario?.close()
        scenario = null
        val result = StateReset(provisioner).reset()
        reportE2e("support_self_test", "server=${config.server.name} sdk=${android.os.Build.VERSION.SDK_INT} streamingCacheFilledBefore=$cachedBefore result=$result")

        // 5. What was cleared.
        assertTrue("the playback service was not stopped by the reset", result.playbackStopped)
        val after = player.snapshot()
        assertEquals("the live queue is not empty after the reset: ${after.describe()}", 0, after.itemCount)
        assertFalse("still playing after the reset: ${after.describe()}", after.isPlaying)
        assertEquals("the saved queue is not empty", 0, savedQueueRows())
        assertTrue("the recent search is still there", database.recentSearchDao().getRecent().isEmpty())
        assertTrue("the streaming cache is not empty", cache.keys.isEmpty())
        assertNull("the setting the test dirtied is still there", App.getInstance().preferences.all[DIRTY_KEY])
        assertFalse("continuous play is not back to the provisioner's option", Preferences.isContinuousPlayEnabled())
        assertTrue("the reset removed no row although the test made some: $result", result.rowsDeleted >= 2)
        assertTrue("the reset removed no preference key: $result", result.preferenceKeysRemoved >= 1)

        // 6. What stayed: the server row, the sign-in, and a session that still works.
        assertNotNull("the server row is gone", database.serverDao().getById(row.serverId))
        assertTrue("the sign-in is gone", Preferences.getServerId() == row.serverId && Preferences.getPassword() == config.secret)
        assertEquals("the sign-in mode is gone", config.lowSecurity, Preferences.isLowScurity())
        scenario = ActivityScenario.launch(MainActivity::class.java)
        assertMainScreenWithoutLogin(device)
        assertTrue("the server does not answer after the reset", firstAlbumSongs().isNotEmpty())
        scenario?.close()
        scenario = null

        // 7. Remove the server: the row and the sign-in go, as logging out and deleting do.
        provisioner.restore()
        assertNull("the server row is still there after restore", database.serverDao().getById(row.serverId))
        assertNull("the server id is still stored after restore", Preferences.getServerId())
        assertNull("the password is still stored after restore", Preferences.getPassword())
        assertNull("the server address is still stored after restore", Preferences.getServer())
        assertNull(provisioner.server)
    }

    private fun assertMainScreenWithoutLogin(device: UiDevice) {
        assertTrue(
            "MainActivity did not reach the main screen (bottom navigation not shown) within $SCREEN_TIMEOUT_MS ms",
            device.wait(Until.hasObject(By.res(Pattern.compile("[^:]+:id/bottom_navigation"))), SCREEN_TIMEOUT_MS),
        )
        assertFalse("the sign-in screen is shown although the app is signed in", device.hasObject(By.res(Pattern.compile("[^:]+:id/login_title"))))
    }

    /** The tracks of the first album of `getAlbumList2` (alphabetical), as `Child` rows the player takes. */
    private fun firstAlbumSongs(): List<Child> {
        val client = App.getSubsonicClientInstance(false)
        val albums = answer(client.albumSongListClient.getAlbumList2("alphabeticalByName", 1, 0, null, null), "getAlbumList2")
            .subsonicResponse.albumList2?.albums.orEmpty()
        val albumId = albums.firstOrNull()?.id ?: throw AssertionError("the server has no album")
        val songs = answer(client.browsingClient.getAlbum(albumId), "getAlbum").subsonicResponse.album?.songs.orEmpty()
        assertTrue("the first album has no tracks", songs.isNotEmpty())
        return songs
    }

    /** Runs [call] and returns its body, failing with the operation name and the HTTP or Subsonic status (no address, no query). */
    private fun answer(call: Call<ApiResponse>, operation: String): ApiResponse {
        val response = call.execute()
        val body = response.body() ?: throw AssertionError("$operation answered HTTP ${response.code()} without a body")
        val status = body.subsonicResponse.status
        assertEquals("$operation answered status $status, error code ${body.subsonicResponse.error?.code}", ResponseStatus.OK, status)
        return body
    }

    private fun waitUntil(what: String, timeoutMs: Long = CONDITION_TIMEOUT_MS, condition: () -> Boolean) {
        assertTrue("timed out after $timeoutMs ms waiting for $what", waitUntilOrNot(timeoutMs, condition))
    }

    private fun waitUntilOrNot(timeoutMs: Long = CONDITION_TIMEOUT_MS, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > deadline) return false
            Thread.sleep(POLL_MS)
        }
        return true
    }

    private companion object {
        const val DIRTY_KEY = "e2e_self_test_dirty"
        const val CONTINUOUS_PLAY_KEY = "continuous_play"
        const val SCREEN_TIMEOUT_MS = 30_000L
        const val START_TIMEOUT_MS = 45_000L
        const val ADVANCE_TIMEOUT_MS = 20_000L
        const val CONDITION_TIMEOUT_MS = 10_000L
        const val POLL_MS = 100L
    }
}
