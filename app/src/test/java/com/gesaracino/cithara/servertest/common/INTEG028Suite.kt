@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.repository.RadioRepository
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.RadioOutboxHarness
import com.gesaracino.cithara.servertest.support.RadioOutboxHarness.Stage
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.profile.Capabilities
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.util.UUID

/**
 * INTEG-028: an answer to the radio list that does not prove the server lacks internet radio is a failure of that one
 * request, never a verdict on the server, on every live radio server and on LMS (which has no radio list).
 *
 * The queued radio write is delivered only after a fresh read of the station list. A reverse proxy, a gateway or a
 * server in trouble can answer that read with something that looks like "no such operation" to a careless reader:
 * Ampache's own error 0 body ("Error creating response."), a 404 page, a 410 or a 501 without a Subsonic body, a 502
 * or a 503 from a gateway. The route stands in for that ([LiveRoute.answerWith]: the live server never sees the
 * request, the client gets the given answer) for the list operation only. The cases show what the production outbox
 * (`RadioOutboxHarness`: the repository, the durable submitter, `RadioOutbox`, `OutboxProcessor`, the write client)
 * does with each shape:
 *
 * - the row waits (`retry`) and is not refused, no create request is sent, and nothing is recorded about the operation
 *   in the profile's capability records (the old `Capabilities` still says the operation may be called and holds no
 *   record);
 * - once the fault is cleared and the backoff has passed, the next delivery reads the list again at once (not after
 *   a record has expired): where the server has a working list the station is delivered once and the server holds
 *   it, where it has none (LMS answers error 0 "Not implemented" to the real request) the row stays `retry` and no
 *   create request is ever sent;
 * - a second station saved after an odd answer is queued, not refused when it is saved.
 *
 * Every write goes through the production path, released by the case with `deliver()`. Every server-side fact is read
 * through the raw client of the administrator, independent of the app's cache. Each station has a unique name
 * (`it-i028-<random>`) and is removed in `finally` through the raw client as the administrator. Nothing is skipped:
 * the cases need no state another run could leave, and the expectation about what a delivery does after the fault is
 * taken from the matrix (`ServerExpectations.supportsOperation` for the list).
 *
 * Nothing prints a credential, a request line or an address.
 */
@RunWith(AndroidJUnit4::class)
class INTEG028Suite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val expectations get() = sut.expectations

    /** Whether the matrix says the server has a working radio list: then a station is delivered once the fault is gone. */
    private val listWorks get() = expectations.supportsOperation(LIST)

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private fun admin(): ServerUnderTest.Account = sut.assumeAccount(AccountRole.ADMIN)

    private val adminClient by lazy { live.client(admin()) }

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, name, expected = expected)
    }

    private fun measure(text: String) = println("INTEG-028 measure: ${sut.name} $text")

    private fun uniqueStem(): String = "it-i028-" + UUID.randomUUID().toString().replace("-", "").take(10)

    private fun envelopeOf(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse
    }

    private fun ok(call: Call<ApiResponse>): SubsonicResponse {
        val envelope = envelopeOf(call)
        assertEquals("status (error code ${envelope.error?.code})", ResponseStatus.OK, envelope.status)
        return envelope
    }

    /** The stations the server lists for [client]'s account, read through the raw client (independent of the app's cache). */
    private fun stationsOf(client: Subsonic, scenarioName: String = "list"): List<InternetRadioStation> {
        scenario(LIST, scenarioName, "the stations of the server: id, name, streamUrl, homePageUrl")
        return ok(client.internetRadioClient.getInternetRadioStations()).internetRadioStations?.internetRadioStations.orEmpty()
    }

    private fun stationsNamed(name: String, scenarioName: String = "list"): List<InternetRadioStation> =
        stationsOf(adminClient, scenarioName).filter { it.name == name }

    /** Removes what this case made (names start with [prefix]); on a server without a list there is nothing to remove. A failure is printed, not thrown over the case's own. */
    private fun cleanUp(prefix: String) {
        if (!listWorks) return
        try {
            for (station in stationsOf(adminClient, "cleanup").filter { it.name.orEmpty().startsWith(prefix) }) {
                scenario("deleteInternetRadioStation", "cleanup", "removes the station this case made")
                envelopeOf(adminClient.internetRadioClient.deleteInternetRadioStation(station.id!!))
            }
        } catch (e: Exception) {
            measure("cleanup of the stations named $prefix failed: ${e.javaClass.simpleName}")
        }
    }

    private fun createParams(name: String) = mapOf("name" to name, "streamUrl" to RADIO_STREAM, "homepageUrl" to RADIO_HOME)

    private fun createdRequests(h: RadioOutboxHarness) = h.writeRequests("createInternetRadioStation")

    private fun listRequests(h: RadioOutboxHarness): Int {
        h.drain()
        return h.operationsSeen().count { it == LIST }
    }

    /** The odd answer that the route gives to the radio list in place of the live server's. */
    private class Shape(val label: String, val status: Int, val contentType: String?, val body: String)

    /** Injects [shape] for the radio list only: the live server never sees those requests. */
    private fun inject(shape: Shape) = live.answerWith(setOf(LIST), shape.status, shape.contentType, shape.body)

    /**
     * Nothing was recorded about the list in the profile: the old capability record is absent (the operation may be
     * called) and the profile's map of unsupported operations holds nothing.
     */
    private fun assertNothingRecorded(h: RadioOutboxHarness, created: RadioOutboxHarness.StationWrite) {
        h.checkAt(Stage.ANSWERED, created) {
            assertTrue("the radio list was recorded as not supported", Capabilities(serverId = { h.serverId }).shouldCall(LIST))
            assertTrue("the profile holds a record of an unsupported operation: ${h.profile().unsupportedOperations.keys}", h.profile().unsupportedOperations.isEmpty())
        }
    }

    /** After the fault: the delivery reads the list again and, where the server has one, the station is delivered once; else it keeps waiting and nothing is sent. */
    private fun deliverAfterTheFault(h: RadioOutboxHarness, created: RadioOutboxHarness.StationWrite, name: String) {
        live.clearFaults()
        h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
        val listsBefore = listRequests(h)
        h.deliver()
        if (listWorks) {
            h.assertDispatched(created, createParams(name))
            h.awaitAnswered(created)
            h.checkAt(Stage.ANSWERED, created) { assertTrue("the list was not read again", listRequests(h) > listsBefore) }
            val station = h.atStage(Stage.SERVER_STATE, created) {
                val found = stationsNamed(name)
                assertEquals("the number of stations of that name on the server", 1, found.size)
                assertEquals("streamUrl", RADIO_STREAM, found.single().streamUrl)
                found.single()
            }
            h.assertReconciled(created, station.id!!, RadioOutboxHarness.Station(name, RADIO_STREAM, RADIO_HOME))
            h.assertTerminal(created)
        } else {
            h.awaitDelivery()
            h.checkAt(Stage.ANSWERED, created) {
                assertTrue("the list was not read again", listRequests(h) > listsBefore)
                assertEquals("the row of a server without a list after the fault", "retry", h.rowOf(created)?.state)
                assertTrue("a create was sent to a server without a list", createdRequests(h).isEmpty())
            }
            // Past the backoff again: still nothing is sent.
            h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
            h.deliverAndAwait()
            h.checkAt(Stage.ANSWERED, created) {
                assertEquals("the row after a second pass", "retry", h.rowOf(created)?.state)
                assertTrue("a create was sent to a server without a list", createdRequests(h).isEmpty())
            }
        }
    }

    /**
     * One shape on the radio list: a new station is saved, the first delivery gets [shape] for the list, the row is
     * `retry` (not `refused`), no create is sent and nothing is recorded; the fault is cleared and a delivery past the
     * backoff delivers the station (or, with no list on the server, leaves it waiting with no create ever sent).
     */
    private fun listAnsweredWith(shape: Shape) {
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "list-${shape.label}", "no create while the list is answered oddly; one once the list answers")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                inject(shape)
                h.deliverAndAwait()
                h.drain()
                h.checkAt(Stage.ANSWERED, created) {
                    assertTrue("the route gave no odd answer", live.injectedAnswers >= 1)
                    assertEquals("the row after the odd list answer", "retry", h.rowOf(created)?.state)
                    assertTrue("a create was sent although the list could not be read", createdRequests(h).isEmpty())
                }
                assertNothingRecorded(h, created)
                // The server's own list cannot be read while the route answers it in the server's place: every request
                // reaches the live server through the route, so "no create request seen" is the proof that nothing was made.
                measure("the list answered with ${shape.label}: the create waits, ${live.injectedAnswers} odd answer(s), no create sent")

                deliverAfterTheFault(h, created, name)
                measure("after the fault: ${if (listWorks) "delivered once" else "still waiting, no create sent"}")
            } finally {
                live.clearFaults()
                cleanUp(name)
            }
        }
    }

    // ---- the shapes ------------------------------------------------------------------------------------------------

    /** Ampache's body for an error it has no word for: HTTP 200, a Subsonic envelope with error 0. */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-001")
    fun aListAnsweredWithAnErrorZeroBodyKeepsTheCreateWaitingAndIsReadAgain() = listAnsweredWith(
        Shape(
            "error-zero", 200, "application/json",
            """{"subsonic-response":{"status":"failed","version":"1.16.1","type":"ampache","serverVersion":"8.4.0","openSubsonic":true,"error":{"code":0,"message":"Error creating response.","helpUrl":"https://host.invalid/api/subsonic"}}}""",
        ),
    )

    /** A web server or a proxy without the route: HTTP 404 with a plain-text page and no Subsonic envelope. */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-001")
    fun aListAnsweredWith404PlainTextKeepsTheCreateWaitingAndIsReadAgain() =
        listAnsweredWith(Shape("404-text", 404, "text/plain", "404 page not found"))

    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-001")
    fun aListAnsweredWith410WithoutABodyKeepsTheCreateWaitingAndIsReadAgain() =
        listAnsweredWith(Shape("410", 410, null, ""))

    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-001")
    fun aListAnsweredWith501WithoutABodyKeepsTheCreateWaitingAndIsReadAgain() =
        listAnsweredWith(Shape("501", 501, null, ""))

    /** A gateway that got no answer from the server. */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-001")
    fun aListAnsweredWith502WithoutABodyKeepsTheCreateWaitingAndIsReadAgain() =
        listAnsweredWith(Shape("502", 502, null, ""))

    /** A server that is temporarily unavailable. */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-001")
    fun aListAnsweredWith503WithoutABodyKeepsTheCreateWaitingAndIsReadAgain() =
        listAnsweredWith(Shape("503", 503, null, ""))

    // ---- a second save after an odd answer -----------------------------------------------------------------------------

    /**
     * After the first delivery got a 404 for the list, a second station is saved: the repository queues it
     * (`PENDING`, a fresh row, nothing sent), it is not refused when it is saved. Once the fault is cleared both are
     * delivered (a server with a list) or both keep waiting with no create ever sent (LMS).
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-001")
    fun aSecondStationSavedAfterAnOddListAnswerIsQueuedAndNotRefusedWhenSaved() {
        val stem = uniqueStem()
        val nameA = "$stem-a"
        val nameB = "$stem-b"
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "second-save-after-404", "both creates are delivered once the list answers; none before")
                val a = h.createStation(nameA, RADIO_STREAM, RADIO_HOME)
                inject(Shape("404-text", 404, "text/plain", "404 page not found"))
                h.deliverAndAwait()
                h.checkAt(Stage.ANSWERED, a) { assertEquals("the first row after the 404", "retry", h.rowOf(a)?.state) }

                val attempt = h.tryCreateStation(nameB, RADIO_STREAM, RADIO_HOME)
                measure("a create saved after the list answered 404: the repository says ${attempt.kind}")
                h.checkAt(Stage.SAVED, attempt.write) {
                    assertEquals("the second create was refused when it was saved", RadioRepository.WriteResult.Kind.PENDING, attempt.kind)
                    assertNotNull("the second change was not saved", attempt.write)
                    assertEquals("rows after the second save", 2, h.radioRows().size)
                }
                val b = attempt.write!!
                h.drain()
                h.checkAt(Stage.SAVED, b) { assertTrue("a create was sent before delivery", createdRequests(h).isEmpty()) }
                assertNothingRecorded(h, a)

                live.clearFaults()
                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                h.deliver()
                if (listWorks) {
                    h.assertAcknowledged(a)
                    h.assertAcknowledged(b)
                    h.drain()
                    h.checkAt(Stage.ANSWERED, b) {
                        assertEquals("the names the creates carried, in order", listOf(nameA, nameB), createdRequests(h).map { it.requestUrl!!.queryParameter("name") })
                    }
                    h.atStage(Stage.SERVER_STATE, b) {
                        assertEquals("stations named as the first", 1, stationsNamed(nameA).size)
                        assertEquals("stations named as the second", 1, stationsNamed(nameB).size)
                    }
                    h.checkAt(Stage.TERMINAL, b) { assertTrue("an outbox row is left", h.radioRows().isEmpty()) }
                } else {
                    h.awaitDelivery()
                    h.drain()
                    h.checkAt(Stage.ANSWERED, b) {
                        assertEquals("the first row on a server without a list", "retry", h.rowOf(a)?.state)
                        assertTrue("the second row on a server without a list is waiting", h.rowOf(b)?.state in setOf("pending", "retry"))
                        assertTrue("a create was sent to a server without a list", createdRequests(h).isEmpty())
                    }
                }
            } finally {
                live.clearFaults()
                cleanUp(stem)
            }
        }
    }

    private companion object {
        const val LIST = "getInternetRadioStations"

        /** The radio stream of the `aux` services as the host reaches it (INTEG-026 uses the same). */
        const val RADIO_STREAM = "http://127.0.0.1:4632/test.ogg"
        const val RADIO_HOME = "http://127.0.0.1:4632/"
    }
}
