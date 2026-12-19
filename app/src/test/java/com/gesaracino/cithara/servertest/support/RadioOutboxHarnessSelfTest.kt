@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.support

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.radio.RadioDeliveryReason
import com.gesaracino.cithara.subsonic.capability.CapabilityState
import com.gesaracino.cithara.servers.AccountRole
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
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * A small stand-in for a radio server: the Subsonic shapes the harness needs (`ping`, `getOpenSubsonicExtensions`,
 * `getInternetRadioStations`, create, update and delete of a station) over an in-memory list, with the knobs the
 * self-tests need. Not a server under test: it tests the harness and the route, so those self-tests do not need a
 * live server (they run inside the integration gate like the other support self-tests).
 */
internal class FakeRadioServer(
    /** What `ping` says the server is (`ampache` switches the production home-page rule on in the harness). */
    var type: String = "navidrome",
    /** Ampache's own behaviour: a create or an update without `homepageUrl` fails with error 0. */
    var requiresHomepage: Boolean = false,
    /** Navidrome's, Gonic's and Ampache's: a create, update or delete is error 50 for this user (null: for nobody). */
    var refuseWritesFor: String? = null,
    /** Token sign-in only: a request whose token is not `md5(secret + salt)` is error 40 (null: every request passes). */
    var expectedSecret: String? = null,
) {
    class Station(val id: String, var name: String, var stream: String, var homepage: String?)

    val stations = java.util.Collections.synchronizedList(ArrayList<Station>())
    private val counts = ConcurrentHashMap<String, AtomicInteger>()
    private val nextId = AtomicInteger(1)
    private val server = MockWebServer()

    val address: String get() = "http://127.0.0.1:${server.port}"

    fun count(operation: String): Int = counts[operation]?.get() ?: 0

    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    fun stop() {
        try {
            server.shutdown()
        } catch (_: Exception) {
        }
    }

    private fun envelope(extra: String = "", status: String = "ok", error: String? = null): MockResponse {
        val body = buildString {
            append("""{"subsonic-response":{"status":"$status","version":"1.16.1","type":"$type","serverVersion":"1.0","openSubsonic":true""")
            if (extra.isNotEmpty()) append(",").append(extra)
            if (error != null) append(",").append(error)
            append("}}")
        }
        return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(body).build()
    }

    private fun failure(code: Int, message: String) = envelope(status = "failed", error = """"error":{"code":$code,"message":"$message"}""")

    private fun json(text: String?) = if (text == null) "null" else "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun md5(text: String): String =
        java.security.MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun answer(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        val operation = url.pathSegments.last()
        counts.computeIfAbsent(operation) { AtomicInteger() }.incrementAndGet()
        val isWrite = operation in setOf("createInternetRadioStation", "updateInternetRadioStation", "deleteInternetRadioStation")
        expectedSecret?.let { secret ->
            val salt = url.queryParameter("s").orEmpty()
            val token = url.queryParameter("t").orEmpty()
            if (token != md5(secret + salt)) return failure(40, "wrong username or password")
        }
        if (isWrite && refuseWritesFor != null && url.queryParameter("u") == refuseWritesFor) return failure(50, "not authorized")
        return when (operation) {
            "ping" -> envelope()
            "getOpenSubsonicExtensions" -> envelope(""""openSubsonicExtensions":[]""")
            "getInternetRadioStations" -> synchronized(stations) {
                if (stations.isEmpty()) envelope(""""internetRadioStations":{}""")
                else envelope(""""internetRadioStations":{"internetRadioStation":[${stations.joinToString(",") {
                    """{"id":${json(it.id)},"name":${json(it.name)},"streamUrl":${json(it.stream)},"homePageUrl":${json(it.homepage)}}"""
                }}]}""")
            }
            "createInternetRadioStation" -> {
                val name = url.queryParameter("name")
                val stream = url.queryParameter("streamUrl")
                val homepage = url.queryParameter("homepageUrl")
                if (name == null || stream == null) failure(10, "missing parameter")
                else if (requiresHomepage && homepage == null) failure(0, "Error creating response.")
                else {
                    stations += Station("st-${nextId.getAndIncrement()}", name, stream, homepage?.takeIf { it.isNotBlank() })
                    envelope()
                }
            }
            "updateInternetRadioStation" -> {
                val station = stations.firstOrNull { it.id == url.queryParameter("id") }
                if (station == null) failure(70, "not found")
                else if (requiresHomepage && url.queryParameter("homepageUrl") == null) failure(0, "Error creating response.")
                else {
                    station.name = url.queryParameter("name") ?: station.name
                    station.stream = url.queryParameter("streamUrl") ?: station.stream
                    station.homepage = url.queryParameter("homepageUrl")?.takeIf { it.isNotBlank() }
                    envelope()
                }
            }
            "deleteInternetRadioStation" -> if (stations.removeAll { it.id == url.queryParameter("id") }) envelope() else failure(70, "not found")
            else -> failure(0, "Not implemented")
        }
    }
}

/**
 * INTEG-026: the radio outbox harness ([RadioOutboxHarness]) and the route's fault hooks, against a stand-in
 * server ([FakeRadioServer]). Every stage of a write, each fault and the stage-naming messages are shown, and no
 * message holds an address, a user or a secret. Runs in the gated package like the other support self-tests.
 */
@RunWith(AndroidJUnit4::class)
class RadioOutboxHarnessSelfTest {

    private val fake = FakeRadioServer().also { it.start() }

    private val sut = ServerUnderTest.parse(
        gateName = "navidrome",
        gateBaseUrl = fake.address,
        secretsText = "SERVER='navidrome'\nADMIN_USER='selftest-admin'\nADMIN_SECRET='selftest-secret-4711'\nADMIN_AUTH='token'\n" +
            "USER_USER='selftest-user'\nUSER_SECRET='selftest-secret-0815'\nUSER_AUTH='token'\n",
    )

    private val live = LiveRoute(sut, liveBaseUrl = fake.address, recording = false, withLedger = false)

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SkipLedger()).around(live)

    @After
    fun stopFake() = fake.stop()

    private val admin get() = sut.assumeAccount(AccountRole.ADMIN)

    private fun open(): RadioOutboxHarness = RadioOutboxHarness.open(live, admin)

    private fun assertClean(message: String?) {
        val text = message.orEmpty()
        assertFalse("the message holds an address: $text", text.contains("127.0.0.1"))
        assertFalse("the message holds the user", text.contains("selftest-admin"))
        assertFalse("the message holds a secret", text.contains("selftest-secret"))
        assertFalse("the message holds a query", text.contains("?") && text.contains("="))
    }

    // ---- the production path, every stage ---------------------------------------------------------------------------

    @Test
    fun aStationIsCreatedUpdatedAndDeletedThroughTheProductionOutboxAtEveryStage() {
        open().use { h ->
            assertEquals("the profile the refresher recorded", "navidrome", h.profile().type)

            val created = h.createStation("st-a", "http://stream/a", "http://home/a")
            assertEquals("SAVED: no request before delivery ran", 0, fake.count("createInternetRadioStation"))
            assertEquals("the submitter asked for delivery once", 1, h.deliveryRequests)
            assertEquals(listOf("pending"), h.radioRows().map { it.state })
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-a", "streamUrl" to "http://stream/a", "homepageUrl" to "http://home/a"))
            h.awaitAnswered(created)
            val id = h.atStage(RadioOutboxHarness.Stage.SERVER_STATE, created) { fake.stations.single { it.name == "st-a" }.id }
            h.assertReconciled(created, id, RadioOutboxHarness.Station("st-a", "http://stream/a", "http://home/a"))
            h.assertTerminal(created)
            assertEquals(id, h.mappedId(created.key))

            val updated = h.updateStation(id, "st-b", "http://stream/a", "http://home/a")
            h.deliver()
            h.assertDispatched(updated, mapOf("id" to id, "name" to "st-b", "streamUrl" to "http://stream/a"))
            h.awaitAnswered(updated)
            h.atStage(RadioOutboxHarness.Stage.SERVER_STATE, updated) { assertEquals("st-b", fake.stations.single().name) }
            h.assertReconciled(updated, id, RadioOutboxHarness.Station("st-b", "http://stream/a", "http://home/a"))
            h.assertTerminal(updated)

            val deleted = h.deleteStation(id)
            h.deliver()
            h.assertDispatched(deleted, mapOf("id" to id))
            h.awaitAnswered(deleted)
            h.atStage(RadioOutboxHarness.Stage.SERVER_STATE, deleted) { assertTrue(fake.stations.isEmpty()) }
            h.assertReconciled(deleted, id, null)
            h.assertTerminal(deleted)

            assertEquals("no answer was replaced by default", 0, live.replacedAnswers)
            assertTrue("the harness records the operations it saw", h.operationsSeen().containsAll(listOf("createInternetRadioStation", "updateInternetRadioStation", "deleteInternetRadioStation")))
        }
    }

    @Test
    fun theHomePageRuleOfAmpacheIsActiveThroughTheProfileTheRefresherRecorded() {
        fake.type = "ampache"
        fake.requiresHomepage = true
        open().use { h ->
            assertEquals("ampache", h.profile().type)
            val created = h.createStation("st-ampache", "http://stream/x", null)
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-ampache", "homepageUrl" to " "))
            h.awaitAnswered(created)
            val id = fake.stations.single().id
            h.assertReconciled(created, id, RadioOutboxHarness.Station("st-ampache", "http://stream/x", null))
            h.assertTerminal(created)
        }
    }

    @Test
    fun nothingIsSentWhileTheOfflineGateSaysOfflineAndTheWriteIsDeliveredAfterwards() {
        open().use { h ->
            val created = h.createStation("st-off", "http://stream/o", null)
            h.offline = true
            h.deliverAndAwait()
            h.drain()
            assertEquals("nothing is sent offline", 0, fake.count("createInternetRadioStation"))
            assertEquals("pending", h.rowOf(created)?.state)
            h.offline = false
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-off"), absent = setOf("homepageUrl"))
            h.awaitAnswered(created)
        }
    }

    // ---- diagnostics --------------------------------------------------------------------------------------------------

    @Test
    fun aRefusedWriteFailsTheAnsweredStageAndTheMessageNamesTheStageTheRowAndTheRequestCount() {
        fake.refuseWritesFor = "selftest-admin"
        open().use { h ->
            val created = h.createStation("st-no", "http://stream/n", null)
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-no"))
            val failure = try {
                h.awaitAnswered(created)
                null
            } catch (e: AssertionError) {
                e
            }
            assertNotNull("a refused write passed the answered stage", failure)
            val message = failure!!.message!!
            assertTrue(message, message.contains("stage answered not reached"))
            assertTrue(message, message.contains("last completed stage: dispatched"))
            assertTrue(message, message.contains("state=refused"))
            assertTrue(message, message.contains("write requests of createInternetRadioStation: 1"))
            assertClean(message)
            h.deliverAndAwait()
            assertEquals("a refused write is not sent again", 1, fake.count("createInternetRadioStation"))
            assertEquals("refused", h.rowOf(created)?.state)
        }
    }

    @Test
    fun aTimeoutNamesTheLastCompletedStage() {
        open().use { h ->
            val created = h.createStation("st-wait", "http://stream/w", null)
            val failure = try {
                h.awaitState(created, "refused", seconds = 1)
                null
            } catch (e: AssertionError) {
                e
            }
            assertNotNull("the wait did not time out", failure)
            val message = failure!!.message!!
            assertTrue(message, message.contains("timed out"))
            assertTrue(message, message.contains("stage answered not reached"))
            assertTrue(message, message.contains("last completed stage: saved"))
            assertTrue(message, message.contains("state=pending"))
            assertClean(message)
        }
    }

    @Test
    fun aFailedCheckOfAStageIsReportedWithThatStage() {
        open().use { h ->
            val failure = try {
                h.atStage(RadioOutboxHarness.Stage.SERVER_STATE) { fail("the station is not on the server") }
                null
            } catch (e: AssertionError) {
                e
            }
            val message = failure!!.message!!
            assertTrue(message, message.contains("stage server state not reached"))
            assertTrue(message, message.contains("check failed: the station is not on the server"))
        }
    }

    @Test
    fun aWriteThatIsSentBeforeDeliveryRanFailsTheSavedStage() {
        // The harness holds delivery: a request before deliver() would mean the repository sent it itself.
        open().use { h ->
            h.createStation("st-held", "http://stream/h", null)
            h.drain()
            assertEquals(0, h.writeRequests("createInternetRadioStation").size)
            assertEquals(0, fake.count("createInternetRadioStation"))
        }
    }

    @Test
    fun aWriteRequestThatReachesTheServerBetweenTheSaveAndTheCheckFailsTheSavedStage() {
        open().use { h ->
            // What a regression that sent the write itself would do: a create reaches the server after the save was
            // answered and before the SAVED checks. Only a drained count can see it.
            h.afterRepositoryAnswered = {
                live.get("createInternetRadioStation", listOf("name" to "st-early", "streamUrl" to "http://stream/e", "f" to "json"))
            }
            val failure = try {
                h.createStation("st-early", "http://stream/e", null)
                null
            } catch (e: AssertionError) {
                e
            }
            assertNotNull("the SAVED stage did not fail although a create reached the server before delivery ran", failure)
            val message = failure!!.message!!
            assertTrue(message, message.contains("a createInternetRadioStation request was sent before delivery ran"))
            assertTrue(message, message.contains("stage saved not reached"))
            assertTrue(message, message.contains("last completed stage: none"))
            assertClean(message)
            assertEquals("the stand-in saw the early create", 1, fake.count("createInternetRadioStation"))
        }
    }

    @Test
    fun theLastCompletedStageIsPerWriteNotPerCase() {
        open().use { h ->
            val first = h.createStation("st-first", "http://stream/1", null)
            h.deliverAndAwait()
            h.awaitAnswered(first)
            h.assertTerminal(first)
            // The first write completed its stages; the second write fails at SAVED and must not name the first's.
            h.afterRepositoryAnswered = {
                live.get("createInternetRadioStation", listOf("name" to "st-early", "streamUrl" to "http://stream/e", "f" to "json"))
            }
            val failure = try {
                h.createStation("st-second", "http://stream/2", null)
                null
            } catch (e: AssertionError) {
                e
            }
            assertNotNull("the second write's SAVED stage did not fail", failure)
            val message = failure!!.message!!
            assertTrue(message, message.contains("stage saved not reached"))
            assertTrue(message, message.contains("last completed stage: none"))
        }
    }

    @Test
    fun checkAtNamesTheStageWithoutCompletingIt() {
        open().use { h ->
            val created = h.createStation("st-check", "http://stream/c", null)
            val failure = try {
                h.checkAt(RadioOutboxHarness.Stage.TERMINAL, created) { fail("a count was wrong") }
                null
            } catch (e: AssertionError) {
                e
            }
            val message = failure!!.message!!
            assertTrue(message, message.contains("stage terminal not reached"))
            assertTrue(message, message.contains("check failed: a count was wrong"))
            assertTrue("a check does not complete its stage: $message", message.contains("last completed stage: saved"))
            assertEquals("a passing check returns its value", 7, h.checkAt(RadioOutboxHarness.Stage.TERMINAL, created) { 7 })
        }
    }

    // ---- faults ---------------------------------------------------------------------------------------------------------

    @Test
    fun whenConnectionsAreRefusedNothingReachesTheServerAndTheWriteIsRetriedOnceItCanBeReached() {
        open().use { h ->
            val created = h.createStation("st-refused", "http://stream/r", null)
            live.refuseConnections()
            h.deliverAndAwait()
            h.drain()
            assertEquals("nothing reached the server", 0, fake.count("createInternetRadioStation"))
            val row = h.rowOf(created)
            assertEquals("retry", row?.state)
            assertEquals(1, row?.attempts)
            assertTrue(fake.stations.isEmpty())

            live.acceptConnections()
            h.clock.advance(OutboxProcessor.backoffMillis(1) + 1_000)
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-refused"))
            h.awaitAnswered(created)
            assertEquals(1, fake.stations.size)
            assertEquals("one create in all", 1, fake.count("createInternetRadioStation"))
        }
    }

    @Test
    fun whenTheAnswerIsLostTheServerAppliedTheCreateAndTheRowIsNotConfirmedNorSentAgain() {
        open().use { h ->
            val created = h.createStation("st-lost", "http://stream/l", null)
            live.replaceAnswers(setOf("createInternetRadioStation"), times = 1)
            h.deliverAndAwait()
            h.drain()
            assertEquals("the server applied it", 1, fake.stations.size)
            assertEquals("one answer was replaced", 1, live.replacedAnswers)
            assertEquals("uncertain", h.rowOf(created)?.state)

            h.deliverAndAwait()
            h.drain()
            assertEquals("no second create", 1, fake.count("createInternetRadioStation"))
            assertEquals(1, fake.stations.size)
            assertNotNull("the row is still there", h.rowOf(created))
            assertNull("an uncertain create is never acknowledged by the pass alone", h.mappedId(created.key))
        }
    }

    @Test
    fun aFaultThatIsClearedLeavesTheRouteAsItWas() {
        open().use { h ->
            live.replaceAnswers(setOf("createInternetRadioStation"))
            live.clearFaults()
            val created = h.createStation("st-clear", "http://stream/c", null)
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-clear"))
            h.awaitAnswered(created)
            assertEquals(0, live.replacedAnswers)
        }
    }

    // ---- extensions for INTEG-027 -------------------------------------------------------------------------------------------------

    @Test
    fun anUpdateOfAPendingStationFoldsIntoItsCreateAndADeleteDropsIt() {
        open().use { h ->
            val created = h.createStation("st-fold", "http://stream/f", null)
            val before = h.rowOf(created)!!
            val folded = h.updatePendingStation(created, "st-fold-2", "http://stream/f2", null)
            assertEquals("still one create row", 1, h.radioRows().size)
            assertEquals("a new revision", false, folded.revision == before.revision)
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-fold-2", "streamUrl" to "http://stream/f2"))
            h.awaitAnswered(created)
            assertEquals("no update request", 0, fake.count("updateInternetRadioStation"))
            assertEquals(listOf("st-fold-2"), fake.stations.map { it.name })

            val dropped = h.createStation("st-drop", "http://stream/d", null)
            h.deletePendingStation(dropped)
            assertNull("no row is left", h.rowOf(dropped))
            h.deliverAndAwait()
            h.drain()
            assertEquals("a dropped create is never sent", 1, fake.count("createInternetRadioStation"))
        }
    }

    @Test
    fun aFoldIntoARowThatIsNotPendingIsReportedAtTheSavedStage() {
        fake.refuseWritesFor = "selftest-admin"
        open().use { h ->
            val created = h.createStation("st-nf", "http://stream/n", null)
            h.deliverAndAwait()
            h.awaitState(created, "refused", seconds = 5)
            val failure = try {
                h.updatePendingStation(created, "st-nf-2", "http://stream/n", null)
                null
            } catch (e: AssertionError) {
                e
            }
            val message = failure!!.message!!
            assertTrue(message, message.contains("not pending"))
            assertClean(message)
        }
    }

    @Test
    fun aRestartBuildsNewProductionObjectsOverTheSameDatabaseAndADeadProcessesRowIsNeverReplayed() {
        open().use { h ->
            val created = h.createStation("st-restart", "http://stream/r", null)
            val oldProcessor = h.processor
            h.restart()
            assertTrue("a new processor", oldProcessor !== h.processor)
            assertNotNull("the row survived in the database", h.rowOf(created))
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-restart"))
            h.awaitAnswered(created)
            assertEquals(1, fake.stations.size)

            val dead = h.createStation("st-dead", "http://stream/x", null)
            h.leaveSendingLikeADeadProcess(dead)
            assertEquals("sending", h.rowOf(dead)?.state)
            h.restart()
            h.deliverAndAwait()
            h.drain()
            assertEquals("uncertain", h.rowOf(dead)?.state)
            assertEquals("never replayed blindly", 1, fake.count("createInternetRadioStation"))
        }
    }

    @Test
    fun aRefusedWriteShowsItsStateInTheOverlayAndDiscardRemovesIt() {
        fake.refuseWritesFor = "selftest-admin"
        open().use { h ->
            val created = h.createStation("st-disc", "http://stream/d", null)
            assertEquals("pending", h.pendingState(created))
            h.deliverAndAwait()
            h.awaitState(created, "refused", seconds = 5)
            assertEquals("refused", h.pendingState(created))
            assertTrue("discarded", h.discard(created))
            assertNull(h.rowOf(created))
            assertNull("the overlay no longer shows it", h.pendingState(created))
        }
    }

    @Test
    fun theCandidateOfALostCreateIsFoundByReconcileAndAcceptedThroughTheProductionResolve() {
        open().use { h ->
            val created = h.createStation("st-cand", "http://stream/c", "http://home/c")
            live.replaceAnswers(setOf("createInternetRadioStation"), times = 1)
            h.deliverAndAwait()
            h.awaitState(created, "uncertain", seconds = 5)
            assertNull("no candidate before reconcile", h.pendingCandidate(created))
            h.clock.advance(OutboxProcessor.backoffMillis(1) + 1_000)
            h.deliverAndAwait()
            val id = fake.stations.single().id
            assertEquals(id, h.pendingCandidate(created))
            assertTrue(h.resolveCandidate(created))
            h.assertReconciled(created, id, RadioOutboxHarness.Station("st-cand", "http://stream/c", "http://home/c"))
            h.assertTerminal(created)
            assertEquals(1, fake.count("createInternetRadioStation"))
        }
    }

    @Test
    fun aWrongSecretEndsAuthAndAResumeAfterTheSecretIsFixedDelivers() {
        open().use { h ->
            h.setSecret("not-the-secret-" + java.util.UUID.randomUUID())
            fake.expectedSecret = "selftest-secret-4711"
            val created = h.createStation("st-auth", "http://stream/a", null)
            h.deliverAndAwait()
            h.awaitState(created, "auth", seconds = 5)
            assertEquals(listOf(h.serverId), h.authenticationSignals)
            assertEquals("no create reached the server", 0, fake.count("createInternetRadioStation"))
            h.setSecret("selftest-secret-4711")
            h.resumeAuthentication()
            assertEquals("pending", h.rowOf(created)?.state)
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-auth"))
            h.awaitAnswered(created)
        }
    }

    @Test
    fun aSwitchedActiveServerSendsNothingOfTheOtherServersRowAndTheSwitchBackDelivers() {
        open().use { h ->
            h.addServer(sut.assumeAccount(AccountRole.USER), "it-selftest-other")
            val created = h.createStation("st-iso", "http://stream/i", null)
            h.activeServerId = "it-selftest-other"
            h.drain()
            val before = live.requestCount
            h.deliverAndAwait()
            assertEquals("nothing reached the route", before, live.requestCount)
            assertEquals("pending", h.rowOf(created)?.state)
            h.activeServerId = h.serverId
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-iso"))
            h.awaitAnswered(created)
        }
    }

    @Test
    fun theProductionPurgeRemovesTheServersRowsAndNothingIsSentAfterIt() {
        open().use { h ->
            val created = h.createStation("st-purge", "http://stream/p", null)
            h.purgeServer()
            assertNull("the row is gone", h.rowOf(created))
            h.drain()
            val before = live.requestCount
            h.deliverAndAwait()
            assertEquals("nothing is sent", before, live.requestCount)
            assertEquals(0, fake.count("createInternetRadioStation"))
        }
    }

    @Test
    fun twoCreatesSavedBackToBackAreEachDeliveredOnceAndMappedToTheirOwnStation() {
        open().use { h ->
            val a = h.createStation("st-one", "http://stream/1", null)
            val b = h.createStation("st-two", "http://stream/2", null)
            h.deliver()
            h.assertAcknowledged(a)
            h.assertAcknowledged(b)
            assertEquals(2, fake.count("createInternetRadioStation"))
            val one = fake.stations.single { it.name == "st-one" }.id
            val two = fake.stations.single { it.name == "st-two" }.id
            h.assertReconciled(a, one, RadioOutboxHarness.Station("st-one", "http://stream/1", null))
            h.assertReconciled(b, two, RadioOutboxHarness.Station("st-two", "http://stream/2", null))
        }
    }

    // ---- keeping a station on the device, the reasons a change waits, the records of a profile, the manual refresh ----------

    private val listOperation = "getInternetRadioStations"
    private val ampacheError0 = """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"Error creating response."}}}"""
    private val error50 = """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":50,"message":"not authorized"}}}"""

    @Test
    fun aStationRefusedForPermissionAfterTheSendIsKeptOnTheDeviceAndNothingIsSentAgain() {
        fake.refuseWritesFor = "selftest-admin"
        open().use { h ->
            val created = h.createStation("st-keep", "http://stream/k", "http://home/k")
            h.deliverAndAwait()
            h.awaitState(created, "refused")
            assertEquals(RadioDeliveryReason.PERMISSION_AFTER_SEND, h.reasonOf(created))
            assertTrue("the station is not on the device yet", h.localStations().isEmpty())
            assertTrue("the station is kept", h.keepOnDevice(created))
            val local = h.localStations().single()
            assertEquals("st-keep", local.name)
            assertEquals("http://stream/k", local.streamUrl)
            assertEquals("http://home/k", local.homePageUrl)
            assertNull("the row is gone", h.rowOf(created))
            assertTrue("the server holds none", fake.stations.isEmpty())
            h.drain()
            val before = live.requestCount
            h.deliverAndAwait()
            assertEquals("a further delivery sends nothing", before, live.requestCount)
            assertEquals("one create in all", 1, fake.count("createInternetRadioStation"))
        }
    }

    @Test
    fun aListThatFailsWithErrorZeroKeepsTheCreateWaitingWithAServerProblemAndItCanBeKept() {
        open().use { h ->
            val created = h.createStation("st-odd", "http://stream/o", null)
            live.answerWith(setOf(listOperation), 200, "application/json", ampacheError0)
            h.deliverAndAwait()
            h.awaitState(created, "retry")
            assertEquals(RadioDeliveryReason.SERVER_PROBLEM, h.reasonOf(created))
            h.drain()
            assertTrue("no create was sent", h.writeRequests("createInternetRadioStation").isEmpty())
            assertEquals(1, live.injectedAnswers)
            assertTrue(h.keepOnDevice(created))
            assertEquals(listOf("st-odd"), h.localStations().map { it.name })
            assertNull(h.rowOf(created))
            assertEquals("the odd answer left no old record", emptySet<String>(), h.legacyUnsupported())
        }
    }

    @Test
    fun aListRefusedWithErrorFiftyRefusesTheCreateForPermissionBeforeTheSend() {
        open().use { h ->
            val created = h.createStation("st-perm", "http://stream/p", null)
            live.answerWith(setOf(listOperation), 200, "application/json", error50)
            h.deliverAndAwait()
            h.awaitState(created, "refused")
            assertEquals(RadioDeliveryReason.PERMISSION_BEFORE_SEND, h.reasonOf(created))
            h.drain()
            assertTrue(h.writeRequests("createInternetRadioStation").isEmpty())
            assertTrue(h.keepOnDevice(created))
            assertEquals(listOf("st-perm"), h.localStations().map { it.name })
        }
    }

    @Test
    fun aKeepOfARowThatCannotBeKeptReportsFalseAndChangesNothing() {
        open().use { h ->
            val created = h.createStation("st-wait", "http://stream/w", null)
            assertFalse("a pending row is not kept", h.keepOnDevice(created))
            assertTrue(h.localStations().isEmpty())
            assertEquals("pending", h.rowOf(created)?.state)
            assertNull("a pending row has no reason", h.reasonOf(created))
        }
    }

    @Test
    fun anOlderUnsupportedRecordOfTheListIsIgnoredAndRemovedAndTheCreateIsDelivered() {
        open().use { h ->
            h.putLegacyUnsupported(listOperation)
            assertEquals(setOf(listOperation), h.legacyUnsupported())
            val created = h.createStation("st-legacy", "http://stream/l", null)
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-legacy"))
            h.awaitAnswered(created)
            assertTrue("the list was read", h.operationsSeen().contains(listOperation))
            assertEquals("the older record is gone", emptySet<String>(), h.legacyUnsupported())
            assertEquals(CapabilityState.SUPPORTED, h.listState())
            assertTrue("the list is remembered as supported", listOperation in h.supportedOperations())
        }
    }

    @Test
    fun aManualRefreshThatSucceedsRemembersTheListAndMakesABackedOffCreateDue() {
        open().use { h ->
            val created = h.createStation("st-refresh", "http://stream/r", null)
            live.answerWith(setOf(listOperation), 503, null, "")
            h.deliverAndAwait()
            h.awaitState(created, "retry")
            assertFalse("a backed-off row is not due", h.isDue(created))
            assertEquals("a failure remembers nothing", CapabilityState.UNKNOWN, h.listState())
            live.clearFaults()
            h.drain()
            val before = live.requestCount
            h.deliverAndAwait()
            assertEquals("nothing is sent before the backoff has passed", before, live.requestCount)

            val refreshed = h.refreshList()
            assertFalse("the refresh was answered", refreshed.failed)
            assertEquals(CapabilityState.SUPPORTED, h.listState())
            h.awaitDue(created)
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-refresh"))
            h.awaitAnswered(created)
        }
    }

    @Test
    fun aManualRefreshThatFailsChangesNoCapabilityAndLeavesTheRowBackedOff() {
        open().use { h ->
            val created = h.createStation("st-refresh-fail", "http://stream/f", null)
            live.answerWith(setOf(listOperation), 503, null, "")
            h.deliverAndAwait()
            h.awaitState(created, "retry")
            val refreshed = h.refreshList()
            assertTrue("a 503 is a failure", refreshed.failed)
            assertEquals(CapabilityState.UNKNOWN, h.listState())
            assertFalse(h.isDue(created))
        }
    }

    @Test
    fun aRestartKeepsAWaitingCreateWithItsReasonAndItIsDeliveredOnceTheServerAnswers() {
        open().use { h ->
            val created = h.createStation("st-restart", "http://stream/s", null)
            live.answerWith(setOf(listOperation), 200, "application/json", ampacheError0)
            h.deliverAndAwait()
            h.awaitState(created, "retry")
            assertEquals(RadioDeliveryReason.SERVER_PROBLEM, h.reasonOf(created))
            h.restart()
            assertEquals("retry", h.rowOf(created)?.state)
            assertEquals(RadioDeliveryReason.SERVER_PROBLEM, h.reasonOf(created))
            live.clearFaults()
            h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-restart"))
            h.awaitAnswered(created)
        }
    }

    @Test
    fun theRecordsOfTwoServersAreKeptApart() {
        open().use { h ->
            val other = h.addServer(admin, "it-selftest-other")
            h.putLegacyUnsupported(listOperation, other)
            val created = h.createStation("st-iso", "http://stream/i", null)
            h.deliver()
            h.assertDispatched(created, mapOf("name" to "st-iso"))
            h.awaitAnswered(created)
            assertEquals(CapabilityState.SUPPORTED, h.listState())
            assertEquals("the other server's older record is untouched by this server's work", setOf(listOperation), h.legacyUnsupported(other))
            assertEquals("nothing supported for the other server", emptySet<String>(), h.supportedOperations(other))
            assertEquals(CapabilityState.UNKNOWN, h.listState(other))
            assertEquals("reading the other server removed its own older record", emptySet<String>(), h.legacyUnsupported(other))
            assertEquals("this server is still supported", CapabilityState.SUPPORTED, h.listState())
        }
        assertEquals("the profile of an added server is removed at close", emptySet<String>(), com.gesaracino.cithara.subsonic.profile.ServerProfileStore().get("it-selftest-other").unsupportedOperations.keys)
    }
}
