@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.testutil.subsonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import java.net.InetAddress

/**
 * INTEG-LR: the live route of the integration suites writes a fixture only for a request whose operation got a
 * `live.scenario(...)` call. The same case is in `LiveRouteSelfTest`, which runs only against a server (`-PserverIt`);
 * this one needs none (a fake "live" server, a temporary folder), so a plain unit-test run keeps the rule.
 * The `ok` default of [RecordingDispatcher] itself, for its other users, is covered by `SanitizerTest`.
 */
@RunWith(AndroidJUnit4::class)
class LiveRouteUnnamedScenarioTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val sut = ServerUnderTest.parse("navidrome", "http://127.0.0.1:4601", null)

    private fun runRoute(route: LiveRoute, body: () -> Unit): Throwable? = try {
        route.apply(
            object : Statement() {
                override fun evaluate() = body()
            },
            Description.createTestDescription(LiveRouteUnnamedScenarioTest::class.java, "inner"),
        ).evaluate()
        null
    } catch (t: Throwable) {
        t
    }

    @Test
    fun onlyTheRequestWhoseScenarioWasNamedIsWrittenAndTheOthersAreCounted() {
        val fake = MockWebServer()
        fake.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build()
        }
        fake.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val route = LiveRoute(sut, liveBaseUrl = "http://127.0.0.1:${fake.port}", recording = true, outputRoot = { temp.root }, withLedger = false)
            val failure = runRoute(route) {
                route.scenario("ping", "named", expected = "ok")
                assertEquals(200, route.get("ping", listOf("f" to "json")).status)
                // No scenario call for getArtist: answered like any other request, but not written.
                assertEquals(200, route.get("getArtist", listOf("f" to "json", "id" to "no-such-id")).status)
                assertEquals(200, route.get("getArtist", listOf("f" to "json", "id" to "other")).status)
                route.recorder.assertNoProblems()
                assertEquals(listOf("getArtist", "getArtist"), route.recorder.unnamed)
            }
            assertEquals(null, failure)
            assertEquals(3, fake.requestCount)
        } finally {
            fake.shutdown()
        }

        val written = temp.root.walkTopDown().filter { it.isFile }.map { it.relativeTo(temp.root).path.replace('\\', '/') }.toList()
        val folder = "${LiveRoute.fixtureFolderName(sut)}-${LiveRoute.fixtureVersion(sut)}"
        assertEquals("only the named request is written", listOf("$folder/ping/named.json"), written)
        assertTrue("an unnamed request left an ok fixture", written.none { it.endsWith("/ok.json") })
    }
}
