package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.interfaces.ScanCallback
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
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
 * No answer of a server makes the app stop asking: whatever a server says about a podcast, share or scan operation it
 * lacks, the call fails, nothing is remembered and the next call is sent. The production repositories with their own
 * profile store, over a local server that counts the requests of each operation.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class AnswerIsNeverNotSupportedTest {
    private class Answer(val name: String, val status: Int, val body: String)

    private val web = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(web)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val asked = CopyOnWriteArrayList<String>()

    @Volatile
    private var answer = Answer("ok", 200, """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")

    @Volatile
    private var cacheControl: String? = null

    @Before
    fun setUp() {
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val operation = request.path!!.substringBefore('?').substringAfterLast('/')
                asked += operation
                val current = answer
                val builder = MockResponse.Builder().code(current.status)
                    .addHeader("Content-Type", if (current.body.startsWith("{")) "application/json" else "text/plain")
                    .body(current.body.replace("OPERATION", operation))
                cacheControl?.let { builder.addHeader("Cache-Control", it) }
                return builder.build()
            }
        }
        web.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        forget()
    }

    @After
    fun tearDown() {
        forget()
        web.shutdown()
    }

    private fun store() = ServerProfileStore()

    private fun forget() = store().remove(SubsonicClientRule.DEFAULT_SERVER_ID)

    private fun profile(): ServerProfile = store().get(SubsonicClientRule.DEFAULT_SERVER_ID)

    private fun failed(code: Int, message: String) =
        """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"$message"}}}"""

    private val answers = listOf(
        Answer("404 empty", 404, ""),
        Answer("404 text", 404, "404 page not found"),
        Answer("410 empty", 410, ""),
        Answer("410 text", 410, "This endpoint will not be implemented"),
        Answer("501 empty", 501, ""),
        Answer("501 text", 501, "Not Implemented"),
        Answer("501 with error 50", 501, failed(50, "User is not authorized")),
        Answer("error 0 not implemented", 200, failed(0, "Not implemented")),
        Answer("error 0 unknown method", 200, failed(0, "Unknown API method")),
        Answer("error 0 requested action", 200, failed(0, "Requested action OPERATION is not supported")),
        Answer("error 0 creating response", 200, failed(0, "Error creating response.")),
        Answer("error 70 view not found", 200, failed(70, "view not found")),
    )

    /** An operation as a screen asks for it; [run] hands over how it ended, once. */
    private class Operation(val name: String, val run: ((String) -> Unit) -> Unit)

    private fun podcast(end: (String) -> Unit) = PodcastRepository.ResultListener { end(it.kind.name) }

    private fun flag(end: (String) -> Unit) = java.util.function.Consumer<Boolean> { failed -> end(if (failed) "FAILED" else "DONE") }

    private fun done(end: (String) -> Unit) = java.util.function.Consumer<Boolean> { done -> end(if (done) "DONE" else "FAILED") }

    private fun scan(end: (String) -> Unit) = object : ScanCallback {
        override fun onFailed(result: ActionResult, errorCode: Int?) = end(result.name)
        override fun onSuccess(isScanning: Boolean, count: Long?) = end("DONE")
        override fun onRequested() = end("DONE")
    }

    private val operations = listOf(
        Operation("getPodcasts") { PodcastRepository().getPodcastChannels(flag(it)) },
        Operation("getNewestPodcasts") { PodcastRepository().getNewestPodcastEpisodes(20, flag(it)) },
        Operation("createPodcastChannel") { PodcastRepository().createPodcastChannel("https://feed.example/rss", podcast(it)) },
        Operation("deletePodcastChannel") { PodcastRepository().deletePodcastChannel("c1", podcast(it)) },
        Operation("deletePodcastEpisode") { PodcastRepository().deletePodcastEpisode("e1", podcast(it)) },
        Operation("downloadPodcastEpisode") { PodcastRepository().downloadPodcastEpisode("e1", podcast(it)) },
        Operation("getShares") { SharingRepository().getShares(flag(it)) },
        Operation("createShare") { end -> SharingRepository().createShare("al-1", "Album", null) { result -> end(result.name) } },
        Operation("updateShare") { SharingRepository().updateShare("s1", "Album", null, done(it)) },
        Operation("deleteShare") { SharingRepository().deleteShare("s1", done(it)) },
        Operation("startScan") { ScanRepository().startScan(scan(it)) },
        Operation("getScanStatus") { ScanRepository().getScanStatus(scan(it)) },
    )

    /** Runs [operation] once and waits for its end. */
    private fun end(operation: Operation): String {
        val ends = CopyOnWriteArrayList<String>()
        operation.run { ends += it }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (ends.isEmpty()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "${operation.name} did not end" }
            Thread.sleep(5)
        }
        return ends.first()
    }

    private fun requests(operation: String) = asked.count { it == operation }

    @Test
    fun whateverTheServerAnswersTheCallFailsNothingIsRememberedAndTheNextCallIsSent() {
        val wrong = mutableListOf<String>()
        for (current in answers) {
            answer = current
            for (operation in operations) {
                forget()
                val before = requests(operation.name)
                val ends = listOf(end(operation), end(operation))
                val sent = requests(operation.name) - before
                val case = "${operation.name}, ${current.name}"
                if (sent != 2) wrong += "$case: $sent requests for 2 calls"
                if (ends.any { it !in FAILURES }) wrong += "$case: ended $ends"
                val profile = profile()
                if (profile.unsupportedOperations.isNotEmpty() || profile.supportedOperations.isNotEmpty()) wrong += "$case: something was recorded"
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun aCopyOfTheHttpCacheRemembersNothingAndTheNextCallIsSent() {
        cacheControl = "public, max-age=0"
        val reads = operations.filter { it.name in listOf("getPodcasts", "getNewestPodcasts", "getShares") }
        for (current in listOf(Answer("404 text", 404, "404 page not found"), Answer("error 70 view not found", 200, failed(70, "view not found")))) {
            answer = current
            for (operation in reads) {
                val case = "${operation.name}, ${current.name}"
                forget()
                com.gesaracino.cithara.App.getContext().cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                val before = requests(operation.name)
                assertEquals(case, "FAILED", end(operation))
                val offline = OfflineModeState()
                offline.establish(online = false)
                try {
                    assertEquals(case, "FAILED", end(operation))
                } finally {
                    offline.restore()
                }
                assertEquals("$case: offline nothing is sent", before + 1, requests(operation.name))
                assertTrue(case, profile().unsupportedOperations.isEmpty() && profile().supportedOperations.isEmpty())

                assertEquals(case, "FAILED", end(operation))
                assertEquals("$case: asked again", before + 2, requests(operation.name))
            }
        }
    }

    private companion object {
        val FAILURES = setOf("FAILED", "FAILED_STATUS", "HTTP_ERROR")
    }
}
