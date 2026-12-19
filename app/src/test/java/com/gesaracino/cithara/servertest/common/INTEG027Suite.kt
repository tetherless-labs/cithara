@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.radio.RadioDeliveryReason
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.RadioOutboxHarness
import com.gesaracino.cithara.servertest.support.RadioOutboxHarness.Stage
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.capability.CapabilityState
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.runOutboxInProcess
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingOutbox
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.robolectric.Shadows.shadowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.util.UUID

/**
 * INTEG-027: the radio outbox's delivery under failure, recovery, ordering, isolation and permission, against each live
 * radio server (account rights, connectivity, recovery, ordering, isolation and authentication). INTEG-026 shows that a station write is delivered when everything goes well; this suite shows what
 * the production outbox does when it does not, and that the answer is the documented one, on the real servers.
 *
 * Every write goes through the production path (`RadioOutboxHarness`: `RadioRepository`, the durable
 * submitter, `RadioOutbox`, `OutboxProcessor`, the write client, the route), released by the case with `deliver()` (the
 * app's in-process trigger). Every server-side fact (the station is, or is not, on the server) is read through the raw
 * client of an account that may read it, independent of the app's cache. A failure names the lifecycle stage (saved,
 * dispatched, answered, server state, reconciled, terminal) and the row's state; every assertion runs in a stage scope. Faults are injected in the route
 * (`LiveRoute`: refuse connections, replace an answer), never in the app. Waits are bounded polls; the backoff is crossed
 * by advancing the processor's clock, never by waiting.
 *
 * Cases (one behaviour each; every one is run on Navidrome, Gonic, Ampache and Nextcloud Music unless stated):
 * 1. `anAccountWithoutRadioRightsIsRefusedAndNothingIsSentAgain`: an account that
 *    `ServerExpectations.mayWriteRadio` says may not write (USER on Navidrome, Gonic and Ampache) creates a station: the
 *    row ends `refused`, the list shows it as refused, no further pass sends anything, the server holds no station, and
 *    Discard removes the row. Skipped as `not applicable` on Nextcloud Music (every account may write: stations are per
 *    user).
 * 2. `aWriteMadeWhileTheServerIsUnreachableIsRetriedOnceAndDeliveredOnce`: the route refuses connections:
 *    `retry` with one attempt, nothing on the server; reachable again, nothing is sent until the backoff has passed, then
 *    one station.
 * 3. `nothingIsSentWhileTheOfflineGateSaysOfflineAndTheWriteIsDeliveredAfterwards`: offline, not one request
 *    reaches the route and the row stays `pending` with no attempt; online, it is delivered.
 * 4. `aCreateWhoseAnswerWasLostIsUncertainReconciledAndResolvedWithoutASecondCreate`: the server
 *    applies the create and the client gets a 504 without an envelope: `uncertain`, never `retry`, one station; a second
 *    pass reconciles (still `uncertain`, no second create, the candidate is the server's station); "Use this match" maps,
 *    caches and acknowledges it; still one station.
 * 5. `aRowSavedBeforeARestartIsDeliveredByNewObjects` and `aRowLeftSendingByADeadProcessBecomesUncertainAndIsNeverReplayed`
 *    new `RadioOutbox`, `OutboxStore`, `OutboxProcessor` and `ServerChangeCounter` over the same database
 *    deliver a saved create; a row in `sending` (simulated by writing that state, see the harness) is made `uncertain`
 *    and no create is sent.
 * 6. Ordering and consistency: `anUpdateOfAPendingStationIsDeliveredAsOneCreateWithTheFinalValues`,
 *    `aPendingStationThatIsDeletedIsNeverSent`, `twoUpdatesOfAStationAreDeliveredAsOneUpdateWithTheLastValues`,
 *    `twoCreatesSavedBackToBackAreEachDeliveredOnceAndMappedToTheirOwnStation`.
 *    Concurrent delivery: `twoDeliveryPassesStartedTogetherSendOneCreateAndLeaveOneStation`,
 *    `aSecondPassStartedWhileTheFirstWaitsForItsAnswerSendsNothing` and `aChangeSavedWhileAPassIsRunningIsDeliveredExactlyOnce`
 *    (the route holds the live answer of the create, `LiveRoute.holdAnswers`, so a pass is still running).
 * 7. Isolation: `aRowIsSentOnlyWhileItsServerIsTheActiveOneAndWithItsOwnAccount` (a second `server` row, the
 *    USER account under another id, so the user of a request tells the rows apart) and
 *    `thePurgeOfAServerRemovesItsQueuedRowsAndNothingIsSentAfterIt` (the production `LibraryCacheCleaner` and
 *    `LibraryMaintenanceDao.purgeServer` inside the server's epoch fence, as an address or user change runs them).
 * 8. `aWrongSecretEndsAuthWithoutAnyRequestAndTheWriteIsDeliveredAfterTheSignIn`: the row ends `auth`, the
 *    sign-in signal is raised, no write reaches the server, a further pass sends nothing; after the secret is corrected
 *    and `OutboxStore.resumeAuthentication` runs, the write is delivered. One failed sign-in only (Navidrome locks even
 *    valid requests after five in twenty seconds).
 *
 * 9. Keeping a station on the device and why a change waits (`RadioOutbox.keepOnDevice`, the row's reason):
 *    `aStationRefusedForPermissionAfterTheSendCanBeKeptOnTheDevice` (a real refusal by an account without radio rights),
 *    `aCreateOnAServerWithoutTheRadioListStaysWaitingWithAServerProblemAndCanBeKeptOnTheDevice` (LMS) and
 *    `aListRefusedForPermissionRefusesTheCreateBeforeTheSendAndItCanBeKeptOnTheDevice` (error 50 injected on the list).
 * 10. What the profile remembers: `anOlderUnsupportedRecordOfTheListIsIgnoredAndRemovedAndTheCreateIsDelivered`,
 *    `theCapabilityRecordsOfTwoServersAreKeptApart`.
 * 11. Recovery after an odd answer: `aManualRefreshAfterAnOddAnswerMakesTheWaitingCreateDueAndItIsDelivered`,
 *    `aCreateWaitingAfterAnOddAnswerSurvivesARestartWithItsReasonAndIsDelivered`.
 *
 * Skips (all through the ledger): LMS has no radio write: every case but the one about its list is `unsupported`
 * (matrix, `createInternetRadioStation`). There a create is saved and stays `retry` with the server-problem reason (the
 * list read before every write answers error 0 "Not implemented", which proves nothing about the server), no create is
 * ever sent, and it can be kept on the device; that case is `not applicable` where the server has a radio list. The
 * permission cases are `not applicable` where every account may write (Nextcloud Music) and `needs configuration` if the
 * secrets file lacks the restricted account `init.sh` creates.
 * Nothing else is skipped: the cases need no state another run could leave, because each station has a unique name
 * (`it-i027-<random>`), is looked up by that name and is removed in `finally` through the raw client as the
 * administrator (who may delete on every server).
 *
 * Nothing prints a credential, a request line or an address; the wrong secret of case 8 is random and never shown.
 */
@RunWith(AndroidJUnit4::class)
class INTEG027Suite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val expectations get() = sut.expectations

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private fun admin(): ServerUnderTest.Account = sut.assumeAccount(AccountRole.ADMIN)

    private val adminClient by lazy { live.client(admin()) }

    /** The account that owns the music of the dataset: on Nextcloud Music the library is the user's (the administrator's lists no album), as INTEG-025's rating cases use. */
    private fun owner(): ServerUnderTest.Account = sut.assumeAccount(AccountRole.USER)

    private val ownerClient by lazy { live.client(owner()) }

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, name, expected = expected)
    }

    private fun measure(text: String) = println("INTEG-027 measure: ${sut.name} $text")

    private fun skip(category: SkipCategory, reason: String): Nothing = SkipLedger.skip(category, reason)

    private fun uniqueStem(): String = "it-i027-" + UUID.randomUUID().toString().replace("-", "").take(10)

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
        scenario("getInternetRadioStations", scenarioName, "the stations of the server: id, name, streamUrl, homePageUrl")
        return ok(client.internetRadioClient.getInternetRadioStations()).internetRadioStations?.internetRadioStations.orEmpty()
    }

    private fun stationsNamed(name: String, scenarioName: String = "list"): List<InternetRadioStation> =
        stationsOf(adminClient, scenarioName).filter { it.name == name }

    /** Removes what this case made (names start with [prefix]); a failure is printed, not thrown over the case's own. */
    private fun cleanUp(prefix: String) {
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

    /**
     * The delivery pass of [created] has been released: DISPATCHED (one create with these values and the account's
     * user), ANSWERED, SERVER_STATE (exactly one station of that name, with the values), RECONCILED, TERMINAL.
     */
    private fun lifecycleAfterDelivery(h: RadioOutboxHarness, created: RadioOutboxHarness.StationWrite, name: String): InternetRadioStation {
        h.assertDispatched(created, createParams(name))
        h.awaitAnswered(created)
        val station = h.atStage(Stage.SERVER_STATE, created) {
            val found = stationsNamed(name)
            assertEquals("the number of stations of that name on the server", 1, found.size)
            assertEquals("streamUrl", RADIO_STREAM, found.single().streamUrl)
            assertEquals("homePageUrl", RADIO_HOME, found.single().homePageUrl)
            assertFalse("the station has no id", found.single().id.isNullOrBlank())
            found.single()
        }
        h.assertReconciled(created, station.id!!, RadioOutboxHarness.Station(name, RADIO_STREAM, RADIO_HOME))
        h.assertTerminal(created)
        return station
    }

    private fun createdRequests(h: RadioOutboxHarness) = h.writeRequests("createInternetRadioStation")

    // ---- 1. permission -----------------------------------------------------------------------------------------------

    /** The account the secrets file has, of a role that the expectations say may not write radio (USER first), or the skip. */
    private fun restrictedAccount(): ServerUnderTest.Account {
        val restricted = (listOf(AccountRole.USER) + AccountRole.values().filter { it != AccountRole.USER })
            .filter { !expectations.mayWriteRadio(it) }
        if (restricted.none { expectations.hasAccount(it) }) {
            skip(SkipCategory.NOT_APPLICABLE, "every account of ${expectations.displayName} may write radio stations (they are per user): there is no refusal to show")
        }
        restricted.firstOrNull { sut.account(it) != null }?.let { return sut.account(it)!! }
        return sut.assumeAccount(restricted.first { expectations.hasAccount(it) })
    }

    /**
     * The account without the right creates a station through the production path. The create is
     * dispatched once with that account's user; the server answers error 50; the row ends `refused` (not `retry`, not
     * `uncertain`), the list shows the station as refused, a further delivery, with the clock past any backoff, sends
     * nothing and changes neither state, revision nor attempts, the server (read as the administrator) holds no
     * station, and Discard (what the card's action runs) removes the row and the station from the list.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-001", "SUB-ERR-003")
    fun anAccountWithoutRadioRightsIsRefusedAndNothingIsSentAgain() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val account = restrictedAccount()
        val stem = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, account).use { h ->
            try {
                scenario("createInternetRadioStation", "refused-without-rights", "the server refuses the create of an account without radio rights (error 50)")
                val created = h.createStation(stem, RADIO_STREAM, RADIO_HOME)
                h.deliver()
                h.assertDispatched(created, createParams(stem))
                h.awaitDelivery()
                h.awaitState(created, "refused", seconds = 10)
                val refused = h.rowOf(created)!!
                measure("a create by the ${account.role} account: refused after ${refused.attempts} attempts")

                h.atStage(Stage.RECONCILED, created) {
                    val shown = h.overlay().filter { it.pendingKey == created.key }
                    assertEquals("the list shows the refused station once", 1, shown.size)
                    assertEquals("the station's name in the list", stem, shown.single().name)
                    assertEquals("the pending state the list shows", "refused", shown.single().pendingState)
                }

                // A further delivery, the clock past any backoff: a refused row is not retried (it is not even a known work).
                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                h.drain()
                val requestsBefore = live.requestCount
                h.deliverAndAwait()
                h.drain()
                h.checkAt(Stage.ANSWERED, created) {
                    assertEquals("another create was sent", 1, createdRequests(h).size)
                    assertEquals("a request reached the route in the further pass", requestsBefore, live.requestCount)
                    assertEquals("the refused row changed in the further pass", refused, h.rowOf(created))
                }

                h.atStage(Stage.SERVER_STATE, created) {
                    assertTrue("the refused station is on the server", stationsNamed(stem).isEmpty())
                }

                h.checkAt(Stage.TERMINAL, created) { assertTrue("Discard did not remove the refused row", h.discard(created)) }
                h.atStage(Stage.TERMINAL, created) {
                    assertNull("the row is still there after Discard", h.rowOf(created))
                    assertTrue("the list still shows the discarded station", h.overlay().none { it.pendingKey == created.key || it.name == stem })
                }
            } finally {
                cleanUp(stem)
            }
        }
    }

    // ---- 2. unreachable before dispatch --------------------------------------------------------------------------------

    /**
     * The route refuses connections, so nothing reaches the server and the failure comes before any dispatch:
     * the row is `retry` with one attempt. When the route listens again nothing is sent until the processor's clock is
     * past the backoff (a pass is not a retry); then exactly one station is created and every stage completes.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aWriteMadeWhileTheServerIsUnreachableIsRetriedOnceAndDeliveredOnce() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "unreachable-then-reachable", "one create after the route is reachable again")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                live.refuseConnections()
                h.deliverAndAwait()
                h.awaitState(created, "retry", seconds = 10)
                val failed = h.rowOf(created)!!
                h.checkAt(Stage.ANSWERED, created) {
                    assertEquals("attempts after the unreachable pass", 1, failed.attempts)
                    assertTrue("a create request reached the route while connections were refused", createdRequests(h).isEmpty())
                }

                live.acceptConnections()
                h.atStage(Stage.SERVER_STATE, created) {
                    assertTrue("a station exists although nothing was delivered", stationsNamed(name).isEmpty())
                }
                h.drain()
                val requestsBefore = live.requestCount
                h.deliverAndAwait()
                h.drain()
                h.checkAt(Stage.ANSWERED, created) {
                    assertEquals("a request was sent before the backoff had passed", requestsBefore, live.requestCount)
                    assertEquals("the row changed before the backoff had passed", failed, h.rowOf(created))
                }

                h.clock.advance(OutboxProcessor.backoffMillis(1) + 1_000)
                h.deliver()
                lifecycleAfterDelivery(h, created, name)
            } finally {
                live.clearFaults()
                cleanUp(name)
            }
        }
    }

    // ---- 3. offline gate -------------------------------------------------------------------------------------------------

    /**
     * While the trigger's offline supplier says offline, the delivery pass does not run: not the create and
     * not even the list read reach the route, and the row keeps `pending` with no attempt. Online, it is delivered.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun nothingIsSentWhileTheOfflineGateSaysOfflineAndTheWriteIsDeliveredAfterwards() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "offline-then-online", "one create once the app is online")
                h.offline = true
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.drain()
                val requestsBefore = live.requestCount
                h.deliverAndAwait()
                h.drain()
                h.checkAt(Stage.SAVED, created) {
                    assertEquals("a request reached the route while the gate said offline", requestsBefore, live.requestCount)
                    val row = h.rowOf(created)!!
                    assertEquals("state while offline", "pending", row.state)
                    assertEquals("attempts while offline", 0, row.attempts)
                }

                h.offline = false
                h.deliver()
                lifecycleAfterDelivery(h, created, name)
            } finally {
                cleanUp(name)
            }
        }
    }

    // ---- 4. answer lost ---------------------------------------------------------------------------------------------------

    /**
     * The route forwards the create (the server applies it) and hands the client a 504 without a
     * Subsonic envelope. The row is `uncertain` (never `retry`, which would send a second create), the server holds one
     * station. A second pass, past any backoff, reconciles: the row stays `uncertain`, no second create is sent, and the
     * candidate the outbox recorded is the server's station. "Use this match" (`RadioOutbox.resolveCandidate`) accepts it:
     * mapped, cached, acknowledged, and the server still holds one station.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-002")
    fun aCreateWhoseAnswerWasLostIsUncertainReconciledAndResolvedWithoutASecondCreate() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "answer-lost", "the server applies the create; the client's answer is lost")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                live.replaceAnswers(setOf("createInternetRadioStation"), times = 1)
                h.deliver()
                h.assertDispatched(created, createParams(name))
                h.awaitDelivery()
                h.awaitState(created, "uncertain", seconds = 10)
                h.checkAt(Stage.ANSWERED, created) { assertEquals("answers replaced by the route", 1, live.replacedAnswers) }
                val station = h.atStage(Stage.SERVER_STATE, created) {
                    val found = stationsNamed(name)
                    assertEquals("the server applied the create exactly once", 1, found.size)
                    found.single()
                }

                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                h.deliverAndAwait()
                h.drain()
                h.checkAt(Stage.ANSWERED, created) {
                    assertEquals("a second create was sent", 1, createdRequests(h).size)
                    assertEquals("the row after the reconcile pass", "uncertain", h.rowOf(created)?.state)
                }
                h.atStage(Stage.RECONCILED, created) {
                    assertEquals("the candidate the outbox recorded is not the server's station", station.id, h.pendingCandidate(created))
                    assertEquals("the list shows the waiting create as", "uncertain", h.pendingState(created))
                }

                h.checkAt(Stage.RECONCILED, created) { assertTrue("Use this match was not accepted", h.resolveCandidate(created)) }
                h.assertReconciled(created, station.id!!, RadioOutboxHarness.Station(name, RADIO_STREAM, RADIO_HOME))
                h.assertTerminal(created)
                h.atStage(Stage.SERVER_STATE, created) {
                    assertEquals("stations of that name after Use this match", 1, stationsNamed(name).size)
                }
            } finally {
                live.clearFaults()
                cleanUp(name)
            }
        }
    }

    // ---- 5. restart --------------------------------------------------------------------------------------------------------

    /**
     * A create saved by one set of objects is delivered by new ones over the same database: a new
     * `RadioOutbox`, `OutboxStore`, `OutboxProcessor` and `ServerChangeCounter`, as a new process builds them.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aRowSavedBeforeARestartIsDeliveredByNewObjects() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "after-restart", "one create, sent by the objects of a new process")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                val before = h.processor
                h.restart()
                h.checkAt(Stage.SAVED, created) {
                    assertTrue("the restart did not build a new processor", before !== h.processor)
                    assertEquals("the row did not survive the restart", "pending", h.rowOf(created)?.state)
                }
                h.deliver()
                lifecycleAfterDelivery(h, created, name)
            } finally {
                cleanUp(name)
            }
        }
    }

    /**
     * A process that dies after it started the dispatch leaves the row in `sending`. THIS CASE SIMULATES THAT
     * DEATH: it saves a create and writes the `sending` state through `OutboxDao.updateDelivery` (what the processor does
     * just before it calls the handler), without sending anything. A new processor must make the row `uncertain` and must
     * not send a create: it cannot know whether the dead process's request reached the server.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aRowLeftSendingByADeadProcessBecomesUncertainAndIsNeverReplayed() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "left-sending", "no create: the dead process's attempt is never replayed")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.leaveSendingLikeADeadProcess(created)
                h.checkAt(Stage.SAVED, created) { assertEquals("the simulated state", "sending", h.rowOf(created)?.state) }
                h.restart()
                h.deliverAndAwait()
                h.drain()
                h.awaitState(created, "uncertain", seconds = 10)
                h.checkAt(Stage.ANSWERED, created) { assertTrue("a create was sent for a row left sending", createdRequests(h).isEmpty()) }
                h.atStage(Stage.SERVER_STATE, created) {
                    assertTrue("a station exists although nothing was sent", stationsNamed(name).isEmpty())
                }
            } finally {
                cleanUp(name)
            }
        }
    }

    /**
     * A process that died after the claim but before the pre-dispatch write: the marker is still `false`, so nothing was
     * ever sent and the create is delivered normally, once, after the restart.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aRowClaimedButNeverDispatchedIsSentExactlyOnceAfterARestart() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "claimed-never-dispatched", "one create after the restart: the marker proved nothing was sent")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.leaveClaimedButNeverDispatched(created)
                h.checkAt(Stage.SAVED, created) { assertEquals("the simulated state", "sending", h.rowOf(created)?.state) }
                h.restart()
                h.deliverAndAwait()
                h.drain()
                h.assertAcknowledged(created)
                h.checkAt(Stage.ANSWERED, created) { assertEquals("exactly one create", 1, createdRequests(h).size) }
                h.atStage(Stage.SERVER_STATE, created) {
                    assertEquals("exactly one station", 1, stationsNamed(name).size)
                    assertTrue("no row is left", h.rowOf(created) == null)
                }
            } finally {
                cleanUp(name)
            }
        }
    }

    /** A row of a previous app version (no `dispatched` field) left `sending`: never replayed, `uncertain`. */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aLegacyRowLeftSendingWithoutTheMarkerIsNeverReplayed() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "legacy-left-sending", "no create: the absence of the marker is never proof that nothing was sent")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.leaveLegacySendingWithoutTheMarker(created)
                h.checkAt(Stage.SAVED, created) { assertEquals("the simulated state", "sending", h.rowOf(created)?.state) }
                h.restart()
                h.deliverAndAwait()
                h.drain()
                h.awaitState(created, "uncertain", seconds = 10)
                h.checkAt(Stage.ANSWERED, created) { assertTrue("a create was sent for a legacy row left sending", createdRequests(h).isEmpty()) }
                h.atStage(Stage.SERVER_STATE, created) {
                    assertTrue("a station exists although nothing was sent", stationsNamed(name).isEmpty())
                }
            } finally {
                cleanUp(name)
            }
        }
    }

    // ---- 6. ordering and consistency -----------------------------------------------------------------------------------------

    /**
     * The editor edits a station that is still pending by its temporary key. The edit folds into the pending
     * create: one row, one create request carrying the updated values, no update request, and the server holds the
     * final values once (and nothing under the first name).
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun anUpdateOfAPendingStationIsDeliveredAsOneCreateWithTheFinalValues() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val stem = uniqueStem()
        val first = "$stem-first"
        val final = "$stem-final"
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "create-then-update", "one create with the final values")
                val created = h.createStation(first, RADIO_STREAM, RADIO_HOME)
                h.updatePendingStation(created, final, RADIO_STREAM_UPDATED, RADIO_HOME)
                h.deliver()
                h.assertDispatched(created, mapOf("name" to final, "streamUrl" to RADIO_STREAM_UPDATED, "homepageUrl" to RADIO_HOME))
                h.awaitAnswered(created)
                h.drain()
                h.checkAt(Stage.ANSWERED, created) { assertTrue("an update request was sent", h.writeRequests("updateInternetRadioStation").isEmpty()) }
                val station = h.atStage(Stage.SERVER_STATE, created) {
                    assertTrue("the first values reached the server", stationsNamed(first).isEmpty())
                    val found = stationsNamed(final)
                    assertEquals("stations with the final name", 1, found.size)
                    assertEquals("streamUrl", RADIO_STREAM_UPDATED, found.single().streamUrl)
                    found.single()
                }
                h.assertReconciled(created, station.id!!, RadioOutboxHarness.Station(final, RADIO_STREAM_UPDATED, RADIO_HOME))
                h.assertTerminal(created)
            } finally {
                cleanUp(stem)
            }
        }
    }

    /**
     * A station created and then deleted before delivery leaves no row and sends nothing, not even a read:
     * the server never hears of it.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aPendingStationThatIsDeletedIsNeverSent() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "create-then-delete", "no create: the station was deleted before delivery")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.deletePendingStation(created)
                h.checkAt(Stage.SAVED, created) { assertNull("a row of the dropped create remains", h.rowOf(created)) }
                h.drain()
                val requestsBefore = live.requestCount
                h.deliverAndAwait()
                h.drain()
                h.checkAt(Stage.ANSWERED, created) {
                    assertEquals("a request reached the route for a dropped create", requestsBefore, live.requestCount)
                    assertTrue("a create request was sent", createdRequests(h).isEmpty())
                }
                h.atStage(Stage.SERVER_STATE, created) {
                    assertTrue("the dropped station is on the server", stationsNamed(name).isEmpty())
                }
                h.atStage(Stage.TERMINAL, created) {
                    assertTrue("no outbox row is left", h.radioRows().isEmpty())
                    assertTrue("the list still shows the dropped station", h.overlay().none { it.name == name })
                }
            } finally {
                cleanUp(name)
            }
        }
    }

    /**
     * An existing station (made and delivered through the harness) is updated twice before delivery. The
     * second save replaces the first: one update request, with the last values, and the server holds them.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun twoUpdatesOfAStationAreDeliveredAsOneUpdateWithTheLastValues() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val stem = uniqueStem()
        val name = "$stem-base"
        val intermediate = "$stem-one"
        val last = "$stem-two"
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "update-baseline", "the station the updates apply to")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.deliver()
                val station = lifecycleAfterDelivery(h, created, name)
                val id = station.id!!

                scenario("updateInternetRadioStation", "two-updates", "one update with the last values")
                h.updateStation(id, intermediate, RADIO_STREAM, RADIO_HOME)
                val second = h.updateStation(id, last, RADIO_STREAM_UPDATED, RADIO_HOME)
                h.checkAt(Stage.SAVED, second) { assertEquals("rows after two saves of one station", 1, h.radioRows().size) }
                h.deliver()
                h.assertDispatched(second, mapOf("id" to id, "name" to last, "streamUrl" to RADIO_STREAM_UPDATED))
                h.awaitAnswered(second)
                h.drain()
                h.atStage(Stage.SERVER_STATE, second) {
                    val found = stationsOf(adminClient).filter { it.name.orEmpty().startsWith(stem) }
                    assertEquals("stations of this case", listOf(last), found.map { it.name })
                    assertEquals("the station's id", id, found.single().id)
                    assertEquals("streamUrl", RADIO_STREAM_UPDATED, found.single().streamUrl)
                    assertEquals("homePageUrl", RADIO_HOME, found.single().homePageUrl)
                }
                h.assertReconciled(second, id, RadioOutboxHarness.Station(last, RADIO_STREAM_UPDATED, RADIO_HOME))
                h.assertTerminal(second)
                h.checkAt(Stage.TERMINAL, second) { assertEquals("update requests in all", 1, h.writeRequests("updateInternetRadioStation").size) }
            } finally {
                cleanUp(stem)
            }
        }
    }

    /**
     * Two different creates saved back to back (the submitter keeps the per-server order) are each delivered
     * once and each mapped to its own station: the mapping of the first row is the station named as the first, and
     * likewise the second.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun twoCreatesSavedBackToBackAreEachDeliveredOnceAndMappedToTheirOwnStation() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val stem = uniqueStem()
        val nameA = "$stem-a"
        val nameB = "$stem-b"
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "two-creates", "each create delivered once, mapped to its own station")
                val a = h.createStation(nameA, RADIO_STREAM, RADIO_HOME)
                val b = h.createStation(nameB, RADIO_STREAM, RADIO_HOME)
                h.checkAt(Stage.SAVED, b) { assertEquals("rows after two creates", 2, h.radioRows().size) }
                h.deliver()
                h.assertAcknowledged(a)
                h.assertAcknowledged(b)
                h.drain()
                h.checkAt(Stage.ANSWERED, b) {
                    val sent = createdRequests(h).map { it.requestUrl!!.queryParameter("name") }
                    assertEquals("the names the creates carried, in order", listOf(nameA, nameB), sent)
                }
                val (stationA, stationB) = h.atStage(Stage.SERVER_STATE, b) {
                    val a1 = stationsNamed(nameA)
                    val b1 = stationsNamed(nameB)
                    assertEquals("stations named as the first", 1, a1.size)
                    assertEquals("stations named as the second", 1, b1.size)
                    assertNotEquals("both creates made the same station", a1.single().id, b1.single().id)
                    a1.single() to b1.single()
                }
                h.assertReconciled(a, stationA.id!!, RadioOutboxHarness.Station(nameA, RADIO_STREAM, RADIO_HOME))
                h.assertReconciled(b, stationB.id!!, RadioOutboxHarness.Station(nameB, RADIO_STREAM, RADIO_HOME))
                h.checkAt(Stage.TERMINAL, b) { assertTrue("an outbox row is left", h.radioRows().isEmpty()) }
            } finally {
                cleanUp(stem)
            }
        }
    }

    // ---- 6b. duplicate and concurrent delivery -----------------------------------------------------------------------------

    /**
     * One saved create, two delivery passes started together (both `deliver()` before either is awaited): the
     * processor runs one at a time, so exactly one create reaches the server, which holds one station, the row is
     * acknowledged and the cache reconciled. A delivery pass run twice for one saved change is not two changes.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun twoDeliveryPassesStartedTogetherSendOneCreateAndLeaveOneStation() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "two-passes-together", "one create although two delivery passes were started together")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                val first = h.deliver()
                val second = h.deliver()
                h.awaitPass(first)
                h.awaitPass(second)
                lifecycleAfterDelivery(h, created, name)
                h.drain()
                h.checkAt(Stage.TERMINAL, created) {
                    assertEquals("create requests in all", 1, createdRequests(h).size)
                    assertEquals("stations of that name on the server", 1, stationsNamed(name).size)
                }
            } finally {
                cleanUp(name)
            }
        }
    }

    /**
     * Deterministic overlap: the route holds the live answer of the create, so the first pass is still running
     * (the row is `sending`) when a second pass is started. The second pass must send nothing; once the answer is
     * released the first pass confirms the create, and there is one create request and one station.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aSecondPassStartedWhileTheFirstWaitsForItsAnswerSendsNothing() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "second-pass-during-first", "one create although a second pass ran while the first waited for the answer")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                live.holdAnswers(setOf("createInternetRadioStation"))
                val first = h.deliver()
                h.awaitHeldAnswer(created)
                h.checkAt(Stage.DISPATCHED, created) {
                    assertEquals("the row while the answer is held", "sending", h.rowOf(created)?.state)
                    assertEquals("create requests while the first pass waits", 1, createdRequests(h).size)
                }
                val second = h.deliver()
                h.checkAt(Stage.DISPATCHED, created) {
                    assertFalse("the first pass ended before its answer was released", first.isCompleted)
                }
                live.releaseAnswers()
                h.awaitPass(first)
                h.awaitPass(second)
                lifecycleAfterDelivery(h, created, name)
                h.drain()
                h.checkAt(Stage.TERMINAL, created) {
                    assertEquals("create requests in all", 1, createdRequests(h).size)
                    assertEquals("stations of that name on the server", 1, stationsNamed(name).size)
                }
            } finally {
                live.clearFaults()
                cleanUp(name)
            }
        }
    }

    /**
     * A change saved while a delivery pass is in progress: the route holds the answer of the first create for a few
     * seconds, so its pass is running when a second, different create is saved. Each change is delivered exactly once, in order, whether
     * the running pass takes the second row or a later pass does: two create requests in all, one station of each name,
     * each mapped to its own station, no row left.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aChangeSavedWhileAPassIsRunningIsDeliveredExactlyOnce() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val stem = uniqueStem()
        val nameA = "$stem-a"
        val nameB = "$stem-b"
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "saved-during-a-pass", "each create delivered once although the second was saved while the first pass ran")
                val a = h.createStation(nameA, RADIO_STREAM, RADIO_HOME)
                // The answer of the first create is held for [HOLD_SECONDS] seconds (the route lets it go by itself after that), so its
                // pass is running for the whole of the save below. A local save never waits for the network (REM-001, AC-1): the
                // second save returns while the first answer is still held, which is shown without timing, from the state of the
                // pass, the row and the hold; the latency figure is evidence only, with a bound far below the hold's length.
                live.holdAnswers(setOf("createInternetRadioStation"), maxHoldSeconds = HOLD_SECONDS)
                val running = h.deliver()
                h.awaitHeldAnswer(a)
                val started = System.nanoTime()
                val b = h.createStation(nameB, RADIO_STREAM, RADIO_HOME)
                val savedAfterMs = (System.nanoTime() - started) / 1_000_000
                measure("the second create was saved $savedAfterMs ms after the first pass was found waiting for its answer")
                // The barrier: the first answer is still held and nothing released it, so the save did not wait for it.
                assertTrue("the first delivery pass had ended when the second save returned: the barrier proves nothing", running.isActive)
                assertEquals("answers held when the second save returned", 1, live.heldAnswers)
                assertEquals("state of the first row when the second save returned", OutboxProcessor.SENDING, h.rowOf(a)?.state)
                assertTrue("the second save took $savedAfterMs ms: it waited for the dispatch in flight (the hold lasts ${HOLD_SECONDS * 1000} ms)", savedAfterMs < HOLD_SECONDS * 1000 - 1000)
                h.checkAt(Stage.SAVED, b) {
                    assertEquals("create requests when the second change was saved", 1, createdRequests(h).size)
                }
                live.releaseAnswers()
                h.awaitPass(running)
                h.deliver()
                h.assertAcknowledged(a)
                h.assertAcknowledged(b)
                h.drain()
                h.checkAt(Stage.ANSWERED, b) {
                    val sent = createdRequests(h).map { it.requestUrl!!.queryParameter("name") }
                    assertEquals("the names the creates carried, in order", listOf(nameA, nameB), sent)
                }
                val (stationA, stationB) = h.atStage(Stage.SERVER_STATE, b) {
                    val a1 = stationsNamed(nameA)
                    val b1 = stationsNamed(nameB)
                    assertEquals("stations named as the first", 1, a1.size)
                    assertEquals("stations named as the second", 1, b1.size)
                    a1.single() to b1.single()
                }
                h.assertReconciled(a, stationA.id!!, RadioOutboxHarness.Station(nameA, RADIO_STREAM, RADIO_HOME))
                h.assertReconciled(b, stationB.id!!, RadioOutboxHarness.Station(nameB, RADIO_STREAM, RADIO_HOME))
                h.checkAt(Stage.TERMINAL, b) { assertTrue("an outbox row is left", h.radioRows().isEmpty()) }
            } finally {
                live.clearFaults()
                cleanUp(stem)
            }
        }
    }

    // ---- 6b. network independence through a kind every server supports ------------------------------------------------------

    /**
     * The network-independence invariant of a local save (REM-001, AC-1) on EVERY server, LMS included, through a kind that all of
     * them support: a rating. Radio is unsupported on LMS, so case 6 skips there; here the production path is the same, with
     * `RatingOutbox`, `OutboxStore`, `OutboxProcessor` (claim, send, commit) and `OutboxWriteClient` over the route.
     *
     * The route holds the answer of the first `setRating` for [HOLD_SECONDS] seconds, so the delivery pass of the first rating is
     * running when the second rating, of another song, is saved. The save returns while the first answer is still held (the pass
     * is running, the route holds one answer, the first row is `sending`, the second is saved and not sent), within a bound far
     * below the hold's length. Then, released: each rating is sent exactly once, in order, each song has its value on the server,
     * and no row is left. Nothing here is radio: a harness for every kind is OBX-07, not this case.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-002")
    fun aRatingSavedWhileTheDeliveryOfAnotherIsHeldReturnsAtOnceOnAnyServer() {
        sut.assumeOperationSupported("setRating")
        ownerClient
        val first = songNamed(RATE_HELD_SONG)
        val second = songNamed(RATE_HELD_SONG_2)
        val firstBefore = ratingOf(first.id)
        val secondBefore = ratingOf(second.id)
        val firstWanted = if (firstBefore == 4) 3 else 4
        val secondWanted = if (secondBefore == 5) 2 else 5
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.gesaracino.cithara.library.LibraryGraph.database
        val field = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val previous = field.get(null)
        val database = TestDatabases.inMemory(context)
        field.set(null, database)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            scenario("setRating", "saved-during-a-held-delivery", "each rating delivered once although the second was saved while the first answer was held")
            val server = live.server(owner())
            database.serverDao().insertNew(server)
            val changes = ServerChangeCounter()
            val store = OutboxStore(database, changes)
            val outbox = RatingOutbox(database, store, changes, OutboxWriteClient(LibraryRemoteDataSourceFactory(database.serverDao())))
            val processor = com.gesaracino.cithara.library.outbox.OutboxProcessor(database.outboxDao(), store, changes, listOf(outbox))
            fun save(id: String, stars: Int) = runBlocking {
                outbox.enqueue(server.serverId, changes.current(server.serverId), RatingItemType.SONG, id, stars, System.currentTimeMillis())
            }
            fun awaitUntil(what: String, seconds: Long, condition: () -> Boolean) {
                val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(seconds)
                while (true) {
                    shadowOf(Looper.getMainLooper()).idle()
                    if (condition()) return
                    if (System.nanoTime() > deadline) throw AssertionError("timed out after $seconds s waiting for $what")
                    Thread.sleep(25)
                }
            }
            fun pass() = scope.launch { runOutboxInProcess({ server.serverId }, { false }, processor) }
            fun rows() = database.outboxDao().forKindSync(server.serverId, RatingOutbox.KIND)
            live.takeRequests()

            live.holdAnswers(setOf("setRating"), maxHoldSeconds = HOLD_SECONDS)
            assertTrue("the first rating was not saved", save(first.id, firstWanted))
            val running = pass()
            awaitUntil("the answer of the first setRating to be held by the route", 30) { live.heldAnswers >= 1 }

            val started = System.nanoTime()
            val savedSecond = save(second.id, secondWanted)
            val savedAfterMs = (System.nanoTime() - started) / 1_000_000
            measure("the second rating was saved $savedAfterMs ms after the first pass was found waiting for its answer")
            // The barrier: the first answer is still held and nothing released it, so the save did not wait for the network.
            assertTrue("the second rating was not saved", savedSecond)
            assertTrue("the first delivery pass had ended when the second save returned: the barrier proves nothing", running.isActive)
            assertEquals("answers held when the second save returned", 1, live.heldAnswers)
            assertEquals("states of the rows when the second save returned (first sending, second saved and not sent)",
                listOf(OutboxProcessor.SENDING, OutboxProcessor.PENDING), rows().sortedBy { it.createdAt }.map { it.state })
            assertTrue("the second save took $savedAfterMs ms: it waited for the dispatch in flight (the hold lasts ${HOLD_SECONDS * 1000} ms)", savedAfterMs < HOLD_SECONDS * 1000 - 1000)
            assertEquals("setRating requests when the second change was saved", 1, setRatingRequests(live.takeRequests()))

            live.releaseAnswers()
            awaitUntil("the first pass to end", 60) { running.isCompleted }
            // A later pass takes what the first did not (whether or not the first pass took the second row too).
            val later = pass()
            awaitUntil("the later pass to end", 60) { later.isCompleted }
            awaitUntil("no row to be left", 60) { rows().isEmpty() }
            assertEquals("setRating requests of the second rating and any resend of the first", 1, setRatingRequests(live.takeRequests()))
            assertEquals("the first song's rating on the server", firstWanted, ratingOf(first.id))
            assertEquals("the second song's rating on the server", secondWanted, ratingOf(second.id))
        } finally {
            live.clearFaults()
            scope.cancel()
            field.set(null, previous)
            try {
                database.close()
            } catch (_: Exception) {
            }
            for ((song, before) in listOf(first to firstBefore, second to secondBefore)) {
                runCatching { if (ratingOf(song.id) != before) ownerClient.mediaAnnotationClient.setRating(song.id, before).execute() }
            }
        }
    }

    /** A song of the dataset album INTEG-025's rating cases use (mp3 files, so on all five servers: the Ogg albums are not on every one). */
    private fun songNamed(title: String): com.gesaracino.cithara.subsonic.models.Child {
        scenario("getAlbumList2", "held-rating-album", "the dataset album whose songs this case rates")
        val album = ok(ownerClient.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null)).albumList2?.albums.orEmpty()
            .firstOrNull { it.name == RATE_HELD_ALBUM }
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset album '$RATE_HELD_ALBUM' is not on ${sut.name}: load the dataset (tools/api-compat)")
        scenario("getAlbum", "held-rating-song", "the dataset song this case rates")
        val found = ok(ownerClient.browsingClient.getAlbum(album.id!!)).album?.songs.orEmpty().firstOrNull { it.title == title }
        return found ?: skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset song '$title' is not on ${sut.name}: load the dataset (tools/api-compat)")
    }

    private fun ratingOf(songId: String): Int {
        scenario("getSong", "held-rating-read-back", "the song with its userRating")
        return ok(ownerClient.browsingClient.getSong(songId)).song?.userRating ?: 0
    }

    private fun setRatingRequests(requests: List<mockwebserver3.RecordedRequest>) = requests.count { it.requestUrl?.pathSegments?.lastOrNull() == "setRating" }

    // ---- 7. isolation ------------------------------------------------------------------------------------------------------

    /**
     * Two `server` rows in the case's database (the administrator's, and the USER account's credentials under
     * another id, so the user of a request tells whose client sent it; where the server has no USER account the
     * administrator's under another id). A create is saved on the administrator's server and the active server is
     * switched to the other: nothing is sent and the row stays `pending`. Switched back, it is delivered with the
     * administrator's account, never the other's.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aRowIsSentOnlyWhileItsServerIsTheActiveOneAndWithItsOwnAccount() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        val other = sut.account(AccountRole.USER) ?: admin()
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                val otherId = h.addServer(other, "it-${sut.name}-i027-other")
                scenario("createInternetRadioStation", "inactive-server", "nothing is sent while another server is active; then one create with the row's own account")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.activeServerId = otherId
                h.drain()
                val requestsBefore = live.requestCount
                h.deliverAndAwait()
                h.drain()
                h.checkAt(Stage.SAVED, created) {
                    assertEquals("a request reached the route while the other server was active", requestsBefore, live.requestCount)
                    val row = h.rowOf(created)!!
                    assertEquals("state of the row of the inactive server", "pending", row.state)
                    assertEquals("attempts of the row of the inactive server", 0, row.attempts)
                }

                h.activeServerId = h.serverId
                h.deliver()
                lifecycleAfterDelivery(h, created, name)
                h.checkAt(Stage.DISPATCHED, created) {
                    val sentBy = createdRequests(h).single().requestUrl?.queryParameter("u")
                    assertEquals("the create was sent with the row's own account", h.account.user, sentBy)
                    if (other.user != h.account.user) assertNotEquals("the create was sent with the other server's account", other.user, sentBy)
                }
                measure("two server rows; the other row ${if (other.user != h.account.user) "has another account" else "has the same account"}")
            } finally {
                cleanUp(name)
            }
        }
    }

    /**
     * The app removes a server's queued rows when the server is deleted or its address or user is changed. A
     * create is saved, then the production purge of the server runs as the app runs it (`LibraryGraph.mutateServerAndPurge`:
     * the epoch fence, `LibraryCacheCleaner`, `LibraryMaintenanceDao.purgeServer`; the `server` row is kept, as an address
     * or user change keeps it): the row is gone and a delivery sends nothing.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun thePurgeOfAServerRemovesItsQueuedRowsAndNothingIsSentAfterIt() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "purged-server", "no create: the server's queued rows were purged")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.checkAt(Stage.SAVED, created) { assertNotNull("the row to purge", h.rowOf(created)) }
                h.purgeServer()
                h.checkAt(Stage.SAVED, created) {
                    assertNull("the row survived the purge", h.rowOf(created))
                    assertTrue("a radio row survived the purge", h.radioRows().isEmpty())
                }
                h.drain()
                val requestsBefore = live.requestCount
                h.deliverAndAwait()
                h.drain()
                h.checkAt(Stage.ANSWERED, created) {
                    assertEquals("a request was sent after the purge", requestsBefore, live.requestCount)
                    assertTrue("a create was sent after the purge", createdRequests(h).isEmpty())
                }
                h.atStage(Stage.SERVER_STATE, created) {
                    assertTrue("a station exists although the create was purged", stationsNamed(name).isEmpty())
                }
            } finally {
                cleanUp(name)
            }
        }
    }

    // ---- 8. authentication ---------------------------------------------------------------------------------------------------

    /**
     * The server row's secret is wrong (a random string, never shown). The delivery pass ends the row in `auth`
     * and raises the sign-in signal for the server; no write reaches the server; a second pass sends nothing at all. After
     * the row's secret is corrected and `OutboxStore.resumeAuthentication` runs (what a sign-in does) the write is
     * delivered. Exactly one request is signed with the wrong secret, because Navidrome refuses even valid requests
     * after five failed sign-ins in twenty seconds.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-AUTH-001")
    fun aWrongSecretEndsAuthWithoutAnyRequestAndTheWriteIsDeliveredAfterTheSignIn() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "wrong-secret-then-sign-in", "no create with a wrong secret; one after the sign-in")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.setSecret("wrong-" + UUID.randomUUID().toString().replace("-", ""))
                h.deliverAndAwait()
                h.awaitState(created, "auth", seconds = 10)
                h.drain()
                h.checkAt(Stage.ANSWERED, created) {
                    assertEquals("the sign-in signals raised", listOf(h.serverId), h.authenticationSignals.toList())
                    assertTrue("a create reached the server with a wrong secret", createdRequests(h).isEmpty())
                }
                val stuck = h.rowOf(created)!!

                val requestsBefore = live.requestCount
                h.deliverAndAwait()
                h.drain()
                h.checkAt(Stage.ANSWERED, created) {
                    assertEquals("a request was sent for a row waiting for the sign-in", requestsBefore, live.requestCount)
                    assertEquals("the row changed in the second pass", stuck, h.rowOf(created))
                }

                h.setSecret(admin().secret)
                h.resumeAuthentication()
                h.checkAt(Stage.SAVED, created) { assertEquals("the row after the sign-in", "pending", h.rowOf(created)?.state) }
                h.deliver()
                lifecycleAfterDelivery(h, created, name)
            } finally {
                cleanUp(name)
            }
        }
    }

    // ---- 9. keeping a station on the device; why a change waits ------------------------------------------------------------

    private fun errorFiftyBody() = """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":50,"message":"not authorized"}}}"""

    private fun ampacheErrorZeroBody() =
        """{"subsonic-response":{"status":"failed","version":"1.16.1","type":"ampache","serverVersion":"8.4.0","openSubsonic":true,"error":{"code":0,"message":"Error creating response.","helpUrl":"https://host.invalid/api/subsonic"}}}"""

    /** The one station the device holds after a keep: the same name, stream address and home page as the create had. */
    private fun assertKeptOnTheDevice(h: RadioOutboxHarness, created: RadioOutboxHarness.StationWrite, name: String) {
        h.atStage(Stage.TERMINAL, created) {
            val local = h.localStations()
            assertEquals("stations on the device", 1, local.size)
            assertEquals("name on the device", name, local.single().name)
            assertEquals("stream address on the device", RADIO_STREAM, local.single().streamUrl)
            assertEquals("home page on the device", RADIO_HOME, local.single().homePageUrl)
            assertNull("the row is still there after the keep", h.rowOf(created))
            assertTrue("a radio row is left", h.radioRows().isEmpty())
            assertEquals("the list shows the kept station once", 1, h.overlay().count { it.name == name })
        }
    }

    /**
     * A real refusal, then "Keep on this device": the account without radio rights (`mayWriteRadio` says so) creates
     * a station; the server answers error 50 to the create, the row ends `refused` with the permission-after-send
     * reason; keeping it turns it into exactly one station of the device with the same name, stream address and home
     * page, the row is gone, the server (read as the administrator) holds no such station and a further delivery sends
     * nothing.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-001")
    fun aStationRefusedForPermissionAfterTheSendCanBeKeptOnTheDevice() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val account = restrictedAccount()
        val stem = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, account).use { h ->
            try {
                scenario("createInternetRadioStation", "refused-then-kept", "the server refuses the create of an account without radio rights (error 50)")
                val created = h.createStation(stem, RADIO_STREAM, RADIO_HOME)
                h.deliver()
                h.assertDispatched(created, createParams(stem))
                h.awaitDelivery()
                h.awaitState(created, "refused", seconds = 10)
                h.checkAt(Stage.ANSWERED, created) {
                    assertEquals("the reason the refused row keeps", RadioDeliveryReason.PERMISSION_AFTER_SEND, h.reasonOf(created))
                    assertTrue("a station of the device exists before the keep", h.localStations().isEmpty())
                }

                h.checkAt(Stage.TERMINAL, created) { assertTrue("Keep on this device was not accepted", h.keepOnDevice(created)) }
                assertKeptOnTheDevice(h, created, stem)
                h.atStage(Stage.SERVER_STATE, created) { assertTrue("the kept station is on the server", stationsNamed(stem).isEmpty()) }

                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                h.drain()
                val requestsBefore = live.requestCount
                h.deliverAndAwait()
                h.drain()
                h.checkAt(Stage.TERMINAL, created) {
                    assertEquals("a request reached the route after the keep", requestsBefore, live.requestCount)
                    assertEquals("create requests in all", 1, createdRequests(h).size)
                }
                measure("a create by the ${account.role} account: refused, then kept on the device; nothing sent again")
            } finally {
                cleanUp(stem)
            }
        }
    }

    /**
     * A server whose radio list is not supported (LMS: error 0 "Not implemented", no documented radio): the answer to
     * the list read proves nothing about the server, so a create is saved and stays `retry` with the server-problem
     * reason, never refused and never sent; a pass past the backoff changes nothing; it can be kept on the device. Skipped
     * as `not applicable` where the server has a radio list.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-003")
    fun aCreateOnAServerWithoutTheRadioListStaysWaitingWithAServerProblemAndCanBeKeptOnTheDevice() {
        if (expectations.supportsOperation("getInternetRadioStations")) {
            skip(SkipCategory.NOT_APPLICABLE, "${expectations.displayName} has a radio list: the other cases cover its writes")
        }
        val name = uniqueStem()
        RadioOutboxHarness.open(live, admin()).use { h ->
            scenario("getInternetRadioStations", "no-list", "the server's own way of answering a radio list it does not have")
            val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
            h.deliverAndAwait()
            h.awaitState(created, "retry", seconds = 10)
            h.drain()
            h.checkAt(Stage.ANSWERED, created) {
                assertEquals("the reason the waiting row keeps", RadioDeliveryReason.SERVER_PROBLEM, h.reasonOf(created))
                assertTrue("a create was sent to a server without a radio list", createdRequests(h).isEmpty())
                assertTrue("the profile holds a record of an unsupported operation", h.profile().unsupportedOperations.isEmpty())
                assertEquals("what the profile knows about the list", CapabilityState.UNKNOWN, h.listState())
            }

            h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
            h.deliverAndAwait()
            h.drain()
            h.checkAt(Stage.ANSWERED, created) {
                assertEquals("the row after a pass past the backoff", "retry", h.rowOf(created)?.state)
                assertEquals("the reason after a second pass", RadioDeliveryReason.SERVER_PROBLEM, h.reasonOf(created))
                assertTrue("a create was sent to a server without a radio list", createdRequests(h).isEmpty())
            }

            h.checkAt(Stage.TERMINAL, created) { assertTrue("Keep on this device was not accepted", h.keepOnDevice(created)) }
            assertKeptOnTheDevice(h, created, name)
            h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
            h.drain()
            val requestsBefore = live.requestCount
            h.deliverAndAwait()
            h.drain()
            h.checkAt(Stage.TERMINAL, created) {
                assertEquals("a request reached the route after the keep", requestsBefore, live.requestCount)
                assertTrue("a create was sent", createdRequests(h).isEmpty())
            }
            measure("a create on a server without a radio list: retry with a server problem, no create sent, kept on the device")
        }
    }

    /**
     * Error 50 on the list read comes before any create: the route answers the list with "not authorized" (HTTP 200, a
     * Subsonic error 50). The row is `refused` with the permission-before-send reason, no create request reaches the
     * server, and the station can be kept on the device.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-001")
    fun aListRefusedForPermissionRefusesTheCreateBeforeTheSendAndItCanBeKeptOnTheDevice() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "list-refused-then-kept", "no create: the list read is refused for permission")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                live.answerWith(setOf("getInternetRadioStations"), 200, "application/json", errorFiftyBody())
                h.deliverAndAwait()
                h.awaitState(created, "refused", seconds = 10)
                h.drain()
                h.checkAt(Stage.ANSWERED, created) {
                    assertEquals("the reason the refused row keeps", RadioDeliveryReason.PERMISSION_BEFORE_SEND, h.reasonOf(created))
                    assertTrue("the route gave no error 50", live.injectedAnswers >= 1)
                    assertTrue("a create was sent although the list was refused", createdRequests(h).isEmpty())
                }
                live.clearFaults()
                h.checkAt(Stage.TERMINAL, created) { assertTrue("Keep on this device was not accepted", h.keepOnDevice(created)) }
                assertKeptOnTheDevice(h, created, name)
                h.atStage(Stage.SERVER_STATE, created) { assertTrue("a station exists on the server", stationsNamed(name).isEmpty()) }
                h.drain()
                assertTrue("a create was sent after the keep", createdRequests(h).isEmpty())
            } finally {
                live.clearFaults()
                cleanUp(name)
            }
        }
    }

    // ---- 10. what the profile remembers ----------------------------------------------------------------------------------------

    /**
     * A profile written by an older build can hold an "unsupported" record of the radio list. It is not used: before
     * the save the record is put into the harness server's profile; the save is not refused, the delivery reads the list
     * (a list request reaches the route) and delivers the create, and the record is gone from the profile (and the list
     * is remembered as supported).
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-003")
    fun anOlderUnsupportedRecordOfTheListIsIgnoredAndRemovedAndTheCreateIsDelivered() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                h.putLegacyUnsupported("getInternetRadioStations")
                h.checkAt(Stage.SAVED) { assertEquals("the older record to start from", setOf("getInternetRadioStations"), h.legacyUnsupported()) }
                scenario("createInternetRadioStation", "older-record", "one create although an older build recorded the list as unsupported")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.drain()
                val listsBefore = h.operationsSeen().count { it == "getInternetRadioStations" }
                h.deliver()
                lifecycleAfterDelivery(h, created, name)
                h.drain()
                h.checkAt(Stage.TERMINAL, created) {
                    assertTrue("the list was not read before the create", h.operationsSeen().count { it == "getInternetRadioStations" } > listsBefore)
                    assertEquals("the older record is still in the profile", emptySet<String>(), h.legacyUnsupported())
                    assertTrue("the list is not remembered as supported", "getInternetRadioStations" in h.supportedOperations())
                    assertEquals("the state of the list", CapabilityState.SUPPORTED, h.listState())
                }
            } finally {
                cleanUp(name)
            }
        }
    }

    /**
     * Two `server` rows: what is remembered about one is not known for the other. An older "unsupported" record is put
     * on the second server, a create is delivered on the first: the first remembers the list as supported, the second
     * does not (its state is unknown, nothing is stored for it), its older record is untouched by the first's work
     * and, once its own state is read, is removed without touching the first.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun theCapabilityRecordsOfTwoServersAreKeptApart() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                val otherId = h.addServer(admin(), "it-${sut.name}-i027-records")
                h.putLegacyUnsupported("getInternetRadioStations", otherId)
                scenario("createInternetRadioStation", "two-servers-records", "one create on the first server; nothing remembered for the second")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.deliver()
                lifecycleAfterDelivery(h, created, name)
                h.checkAt(Stage.TERMINAL, created) {
                    assertEquals("the first server's list", CapabilityState.SUPPORTED, h.listState())
                    assertTrue("a record for the second server", h.supportedOperations(otherId).isEmpty())
                    assertEquals("the second server's older record is untouched by the first's work", setOf("getInternetRadioStations"), h.legacyUnsupported(otherId))
                    assertEquals("the second server's list", CapabilityState.UNKNOWN, h.listState(otherId))
                    assertTrue("the second server's older record is still there after its state was read", h.legacyUnsupported(otherId).isEmpty())
                    assertTrue("reading the second server stored something for it", h.supportedOperations(otherId).isEmpty())
                    assertEquals("the first server's list after the second was read", CapabilityState.SUPPORTED, h.listState())
                }
                measure("records are kept per server: supported on one, unknown on the other")
            } finally {
                cleanUp(name)
            }
        }
    }

    // ---- 11. recovery after an odd answer ----------------------------------------------------------------------------------------

    /**
     * A create waits (`retry`, backed off) after the route answered the list with a 503. The fault is cleared and the
     * production manual refresh of the Radio tab (`RadioRepository.refreshInternetRadioStations`, as the harness wires
     * the repository) runs for that server: its list request is sent, the list is remembered as supported, the row is due
     * at once (the clock is not advanced) and the next delivery delivers it. Before the refresh a delivery sends nothing
     * and nothing is remembered.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-001")
    fun aManualRefreshAfterAnOddAnswerMakesTheWaitingCreateDueAndItIsDelivered() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "manual-refresh", "one create after the manual refresh made the row due")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                live.answerWith(setOf("getInternetRadioStations"), 503, null, "")
                h.deliverAndAwait()
                h.awaitState(created, "retry", seconds = 10)
                h.checkAt(Stage.ANSWERED, created) {
                    assertFalse("a backed-off row is due", h.isDue(created))
                    assertEquals("what the profile knows about the list after a 503", CapabilityState.UNKNOWN, h.listState())
                    assertTrue("a create was sent", createdRequests(h).isEmpty())
                }

                live.clearFaults()
                h.drain()
                val requestsBefore = live.requestCount
                h.deliverAndAwait()
                h.drain()
                h.checkAt(Stage.ANSWERED, created) { assertEquals("a request was sent before the backoff had passed", requestsBefore, live.requestCount) }

                scenario("getInternetRadioStations", "manual-refresh", "the stations of the server: the manual refresh's request")
                val listsBefore = h.operationsSeen().count { it == "getInternetRadioStations" }
                val refresh = h.refreshList()
                h.checkAt(Stage.ANSWERED, created) {
                    assertFalse("the manual refresh was reported as failed", refresh.failed)
                    assertEquals("list requests the refresh sent", listsBefore + 1, h.operationsSeen().count { it == "getInternetRadioStations" })
                    assertEquals("the list is remembered after the refresh", CapabilityState.SUPPORTED, h.listState())
                }
                h.awaitDue(created)
                h.checkAt(Stage.ANSWERED, created) { assertEquals("the row after the refresh", "retry", h.rowOf(created)?.state) }

                h.deliver()
                lifecycleAfterDelivery(h, created, name)
            } finally {
                live.clearFaults()
                cleanUp(name)
            }
        }
    }

    /**
     * A restart in the middle of an ambiguous failure: the route answers the list with Ampache's error 0 body, the
     * create is `retry` with the server-problem reason; new production objects over the same database (a restart) still
     * show `retry` with the reason; the fault is cleared and, past the backoff, the create is delivered.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-001")
    fun aCreateWaitingAfterAnOddAnswerSurvivesARestartWithItsReasonAndIsDelivered() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val name = uniqueStem()
        adminClient
        RadioOutboxHarness.open(live, admin()).use { h ->
            try {
                scenario("createInternetRadioStation", "restart-after-odd-answer", "one create after the restart and the fault")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                live.answerWith(setOf("getInternetRadioStations"), 200, "application/json", ampacheErrorZeroBody())
                h.deliverAndAwait()
                h.awaitState(created, "retry", seconds = 10)
                h.checkAt(Stage.ANSWERED, created) {
                    assertEquals("the reason before the restart", RadioDeliveryReason.SERVER_PROBLEM, h.reasonOf(created))
                    assertTrue("a create was sent", createdRequests(h).isEmpty())
                }

                val before = h.processor
                h.restart()
                h.checkAt(Stage.SAVED, created) {
                    assertTrue("the restart did not build a new processor", before !== h.processor)
                    assertEquals("the row after the restart", "retry", h.rowOf(created)?.state)
                    assertEquals("the reason after the restart", RadioDeliveryReason.SERVER_PROBLEM, h.reasonOf(created))
                }

                live.clearFaults()
                h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
                h.deliver()
                lifecycleAfterDelivery(h, created, name)
            } finally {
                live.clearFaults()
                cleanUp(name)
            }
        }
    }

    private companion object {
        /** How long the route holds the first create's answer in the case of a change saved while a pass runs (it lets go by itself after that). */
        const val HOLD_SECONDS = 4L

        /** The dataset songs the held-rating case rates: the two mp3 songs of the album INTEG-025's rating cases use (their ratings are restored). */
        const val RATE_HELD_ALBUM = "Long Road Home"
        const val RATE_HELD_SONG = "Long Road Home"
        const val RATE_HELD_SONG_2 = "Short Way Home"

        /** The radio stream of the `aux` services as the host reaches it (INTEG-026 uses the same). */
        const val RADIO_STREAM = "http://127.0.0.1:4632/test.ogg"
        const val RADIO_STREAM_UPDATED = "http://127.0.0.1:4632/updated.ogg"
        const val RADIO_HOME = "http://127.0.0.1:4632/"
    }
}
