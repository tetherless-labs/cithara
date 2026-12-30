@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.repository

import android.app.Application
import android.os.Looper
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.interfaces.ScanCallback
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.medialibraryscanning.MediaLibraryScanningService
import com.gesaracino.cithara.subsonic.api.podcast.PodcastService
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.feedback.LegacyActionMessages
import com.gesaracino.cithara.viewmodel.PodcastChannelPageViewModel
import com.gesaracino.cithara.viewmodel.SettingViewModel
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * BS-002-013 (002-8): a library scan, an episode download on the server and a share link that fail tell the user. Each
 * command runs through the repository and view model the screen uses and the app's HTTP client, against a local server;
 * the words are chosen as the screen chooses them.
 */
@RunWith(AndroidJUnit4::class)
class CommandFailureTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val specification = SpecificationRule()

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val network = OfflineModeState()

    private enum class Answer { OK, REFUSED, NOT_ALLOWED, SERVER_ERROR, NONE, CUT }

    @Volatile private var answer = Answer.OK
    private val received = CopyOnWriteArrayList<String>()
    private var serverUp = true

    /** How a command ended, and the words the screen shows for it (none when it succeeded). */
    private class Told(val result: ActionResult?, val words: String)

    private inner class Command(
        val name: String,
        val operation: String,
        @StringRes val refused: Int,
        @StringRes val notAllowed: Int,
        @StringRes val offline: Int,
        /** Gives the app's client of this command a short read limit; its interceptors, cache and retry setting stay. */
        val shortenReadLimit: () -> Unit,
        val give: () -> Told,
    )

    private val scan = Command(
        "library scan", "startScan", R.string.scan_failed, R.string.scan_not_administrator, R.string.scan_offline,
        shortenReadLimit = {
            val client = App.getSubsonicClientInstance(false)
            shorten(client, client.mediaLibraryScanningClient, "mediaLibraryScanningService", MediaLibraryScanningService::class.java)
        },
        give = ::startScan,
    )

    private val episodeDownload = Command(
        "episode download", "downloadPodcastEpisode", R.string.podcast_action_failed, R.string.podcast_action_failed,
        R.string.podcast_download_offline,
        shortenReadLimit = {
            val client = App.getSubsonicClientInstance(false)
            shorten(client, client.podcastClient, "podcastService", PodcastService::class.java)
        },
        give = ::downloadEpisode,
    )

    /** A share link gets a new client for each command: its own 20 s read limit stays. */
    private val shareLink = Command(
        "share link", "createShare", R.string.share_failed, R.string.share_failed, R.string.share_offline,
        shortenReadLimit = {},
        give = ::createShare,
    )

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val operation = request.requestUrl!!.pathSegments.last()
                if (operation !in COMMANDS) return json(""""status":"ok"""")
                received += operation
                return when (answer) {
                    Answer.OK -> json(""""status":"ok"${OK_BODY.getValue(operation)}""")
                    Answer.REFUSED -> json(""""status":"failed","error":{"code":70,"message":"no"}""")
                    Answer.NOT_ALLOWED -> json(""""status":"failed","error":{"code":50,"message":"no"}""")
                    Answer.SERVER_ERROR -> MockResponse.Builder().code(500).body("error page").build()
                    Answer.NONE -> MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build()
                    Answer.CUT -> MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()
                }
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        NetworkGraph.offlineMode
        network.establish(online = true)
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        network.restore()
        stopServer()
    }

    // ---- refused, failed, no connection, and again ------------------------------------------------------------------------

    @Test
    fun aScanThatFailsSaysSoAndCanBeStartedAgain() = assertFailuresAreTold(scan)

    @Test
    fun anEpisodeDownloadThatFailsSaysSoAndCanBeAskedAgain() = assertFailuresAreTold(episodeDownload)

    @Test
    fun aShareLinkThatFailsSaysSoAndCanBeCreatedAgain() = assertFailuresAreTold(shareLink)

    private fun assertFailuresAreTold(command: Command) {
        // A first success, which the server allows to be kept: no later command may take it as its own result.
        assertEquals(ActionResult.DONE, command.give().result)

        for ((failure, words) in listOf(
            Answer.REFUSED to command.refused,
            Answer.NOT_ALLOWED to command.notAllowed,
            Answer.SERVER_ERROR to command.refused,
        )) {
            answer = failure
            val told = command.give()
            assertEquals("$failure", ActionResult.FAILED, told.result)
            assertEquals("$failure", app.getString(words), told.words)
        }

        answer = Answer.OK
        assertEquals("the user tries again", ActionResult.DONE, command.give().result)
        assertEquals("each command reached the server", List(5) { command.operation }, received.toList())

        // The server is gone: the connection is refused.
        stopServer()
        val away = command.give()
        assertEquals(ActionResult.FAILED, away.result)
        assertTrue("set-up: the app is offline", NetworkGraph.offlineMode.current())
        assertEquals(app.getString(command.offline), away.words)

        // The phone has no network.
        network.restore()
        network.establish(online = false)
        val noNetwork = command.give()
        assertEquals(ActionResult.FAILED, noNetwork.result)
        assertEquals(app.getString(command.offline), noNetwork.words)
    }

    // ---- no answer --------------------------------------------------------------------------------------------------------

    @Test
    fun aScanWithoutAnAnswerCanBeStartedAgain() = assertCanBeGivenAgain(scan)

    @Test
    fun anEpisodeDownloadWithoutAnAnswerCanBeAskedAgain() = assertCanBeGivenAgain(episodeDownload)

    @Test
    fun aShareLinkWithoutAnAnswerCanBeCreatedAgain() = assertCanBeGivenAgain(shareLink)

    /** The connection is cut after the request: no success, not even the kept one, and the command can be given again. */
    private fun assertCanBeGivenAgain(command: Command) {
        assertEquals(ActionResult.DONE, command.give().result)

        answer = Answer.CUT
        val told = command.give()
        assertNotEquals("no answer is no success", ActionResult.DONE, told.result)
        assertFalse("the app is not offline", NetworkGraph.offlineMode.current())

        answer = Answer.OK
        val before = received.size
        assertEquals("the user tries again", ActionResult.DONE, command.give().result)
        assertTrue("the second command reached the server", received.size > before)
    }

    @Test
    @KnownDeviation("BS-002-013", "after no answer the library scan is told with the words of a refusal: Couldn't start the scan\\.")
    fun aScanWithoutAnAnswerIsNotToldAsAFailure() = assertNotConfirmed(scan)

    @Test
    @KnownDeviation("BS-002-013", "after no answer the episode download is told with the words of a refusal: Couldn’t save podcast change")
    fun anEpisodeDownloadWithoutAnAnswerIsNotToldAsAFailure() = assertNotConfirmed(episodeDownload)

    @Test
    @KnownDeviation("BS-002-013",
        "after no answer the share link is told with the words of a refusal: Couldn't create the share\\. The server didn't confirm it\\.")
    fun aShareLinkWithoutAnAnswerIsNotToldAsAFailure() = assertNotConfirmed(shareLink)

    private fun assertNotConfirmed(command: Command) {
        command.shortenReadLimit()
        answer = Answer.REFUSED
        val refusal = command.give()
        assertEquals("set-up: the words of a refusal", app.getString(command.refused), refusal.words)

        for ((silence, what) in listOf(Answer.NONE to "no answer", Answer.CUT to "a cut connection")) {
            answer = silence
            val before = received.size
            val told = command.give()
            assertNotEquals("set-up: no answer is no success", ActionResult.DONE, told.result)
            assertTrue("set-up: the command reached the server", received.size > before)
            assertFalse("set-up: the app is not offline", NetworkGraph.offlineMode.current())
            assertTrue(
                "after $what the ${command.name} is told with the words of a refusal: ${told.words}",
                told.words != refusal.words && told.words.contains("confirm"),
            )
        }
    }

    // ---- the commands, as the screens give them -----------------------------------------------------------------------------

    private fun startScan(): Told {
        var told: Told? = null
        SettingViewModel(app).launchScan(object : ScanCallback {
            override fun onFailed(result: ActionResult) = onFailed(result, null)

            override fun onFailed(result: ActionResult, errorCode: Int?) {
                told = Told(result, app.getString(LegacyActionMessages.scanText(result, errorCode)))
            }

            override fun onRequested() {
                told = Told(ActionResult.DONE, "")
            }

            override fun onSuccess(isScanning: Boolean, count: Long?) {
                told = Told(ActionResult.DONE, "")
            }
        })
        waitFor("the scan") { told != null }
        return told!!
    }

    private fun downloadEpisode(): Told {
        var told: Told? = null
        PodcastChannelPageViewModel(app).requestPodcastEpisodeDownload(PodcastEpisode(id = "e1")) { result ->
            val words = if (result == ActionResult.DONE) "" else app.getString(LegacyActionMessages.podcastDownloadText(result))
            told = Told(result, words)
        }
        waitFor("the episode download") { told != null }
        return told!!
    }

    private fun createShare(): Told {
        var outcome: ActionResult? = null
        var posted = false
        SharingRepository(ServerOperations.forServer("srv-command", ServerProfileStore(FakeSharedPreferences())))
            .createShare("al-1", "Album", null) { outcome = it }
            .observeForever { posted = true }
        waitFor("the share link") { posted }
        val text = LegacyActionMessages.shareText(outcome)
        return Told(outcome, if (text == 0) "" else app.getString(text))
    }

    private fun <T> shorten(client: Subsonic, owner: Any, field: String, service: Class<T>) {
        val retrofit = RetrofitClient(client).retrofit
        val http = (retrofit.callFactory() as OkHttpClient).newBuilder().readTimeout(1, TimeUnit.SECONDS).build()
        owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
            .set(owner, retrofit.newBuilder().client(http).build().create(service))
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        // Past the client's own read limit, which ends a command without an answer.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(RetrofitClient.READ_TIMEOUT_SECONDS + 10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            check(System.nanoTime() < deadline) { "timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    private fun stopServer() {
        if (serverUp) mock.shutdown()
        serverUp = false
    }

    /** An answer that a cache may keep. */
    private fun json(members: String) = MockResponse.Builder().code(200)
        .addHeader("Content-Type", "application/json")
        .addHeader("Cache-Control", "public, max-age=600")
        .body("""{"subsonic-response":{"version":"1.16.1",$members}}""")
        .build()

    private companion object {
        val OK_BODY = mapOf(
            "startScan" to ""","scanStatus":{"scanning":true,"count":1}""",
            "downloadPodcastEpisode" to "",
            "createShare" to ""","shares":{"share":[{"id":"s1","url":"http://x/share/s1"}]}""",
        )
        val COMMANDS = OK_BODY.keys
    }
}
