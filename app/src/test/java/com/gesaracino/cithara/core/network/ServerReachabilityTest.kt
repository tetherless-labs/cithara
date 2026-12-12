package com.gesaracino.cithara.core.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncResource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException

@OptIn(ExperimentalCoroutinesApi::class)
class ServerReachabilityTest {
    private class CountingProber : ServerProber {
        var count = 0
        val profiles = mutableListOf<ProbeProfile>()
        override suspend fun probe(profile: ProbeProfile) {
            count++
            profiles += profile
        }
    }

    private fun TestScope.reachability(
        id: MutableStateFlow<String?> = MutableStateFlow("a"),
        prober: ServerProber = CountingProber(),
    ) = ServerReachability(id, backgroundScope, prober)

    private val request = Request.Builder().url("https://music.example/rest/ping").build()

    private fun fakeResponse(network: Boolean): Response {
        val base = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").build()
        return if (network) base.newBuilder().networkResponse(base).build() else base
    }

    private fun interceptor(r: ServerReachability, active: Boolean = true, connected: () -> Boolean = { true }) =
        ServerReachabilityInterceptor(r, { active }, connected)

    private val probeRequest = request.newBuilder().tag(ReachabilityProbe::class.java, ReachabilityProbe).build()

    private fun fail(
        r: ServerReachability,
        error: IOException,
        canceled: Boolean = false,
        probe: Boolean = false,
        connected: () -> Boolean = { true },
    ) {
        try {
            interceptor(r, connected = connected).intercept(chain(canceled, if (probe) probeRequest else request) { throw error })
            fail()
        } catch (e: IOException) {
            assertSame(error, e)
        }
    }

    private var callTimeout: okio.Timeout = okio.Timeout.NONE

    private fun chain(canceled: Boolean = false, req: Request = request, result: () -> Response): Interceptor.Chain {
        val call = mock(Call::class.java)
        `when`(call.isCanceled()).thenReturn(canceled)
        `when`(call.timeout()).thenReturn(callTimeout)
        return object : Interceptor.Chain {
            override fun request() = req
            override fun proceed(request: Request) = result()
            override fun connection(): Connection? = null
            override fun call() = call
            override fun connectTimeoutMillis() = 0
            override fun withConnectTimeout(timeout: Int, unit: TimeUnit) = this
            override fun readTimeoutMillis() = 0
            override fun withReadTimeout(timeout: Int, unit: TimeUnit) = this
            override fun writeTimeoutMillis() = 0
            override fun withWriteTimeout(timeout: Int, unit: TimeUnit) = this
        }
    }

    @Test
    fun networkResponseMakesReachableWhateverTheStatus() = runTest {
        val r = reachability()
        val resp = fakeResponse(network = true).newBuilder().code(500).build()
        val out = interceptor(r).intercept(chain { resp })
        assertSame(resp, out)
        assertEquals(Reachability.REACHABLE, r.state.value)
    }

    @Test
    fun connectPhaseFailuresRecordUnreachableWithTheirCauseAndAreRethrown() = runTest {
        val cases = listOf(
            ConnectException("Connection refused") to FailureCause.CONNECT_REFUSED,
            UnknownHostException("music.example") to FailureCause.HOST_NOT_FOUND,
            NoRouteToHostException("No route to host") to FailureCause.NO_ROUTE,
            SocketTimeoutException("connect timed out") to FailureCause.CONNECT_TIMEOUT,
            SSLHandshakeException("handshake") to FailureCause.TLS,
        )
        for ((error, cause) in cases) {
            val prober = CountingProber()
            val r = reachability(prober = prober)
            fail(r, error)
            runCurrent()
            assertEquals("$cause", Reachability.UNREACHABLE, r.state.value)
            assertEquals(cause, r.condition.value.cause)
            assertEquals("no probe for $cause", 0, prober.count)
        }
    }

    @Test
    fun midExchangeFailuresLeaveTheStateAndStartExactlyOneProbe() = runTest {
        val errors = listOf(
            SocketTimeoutException("timeout"),
            SocketException("Connection reset"),
            EOFException(),
            ProtocolException("unexpected end of stream"),
            InterruptedIOException("timeout"),
        )
        for (error in errors) {
            val prober = CountingProber()
            val r = reachability(prober = prober)
            fail(r, error, canceled = error is InterruptedIOException && error !is SocketTimeoutException)
            fail(r, error) // a second one at once: single-flight and the floor
            runCurrent()
            assertEquals("$error", Reachability.UNKNOWN, r.state.value)
            assertEquals("$error", 1, prober.count)
            assertEquals(null, r.condition.value.cause)
        }
    }

    @Test
    fun aMidStreamSslExceptionLeavesTheStateAndStartsExactlyOneProbe() = runTest {
        val error = javax.net.ssl.SSLException("Read error: ssl=0x1: I/O error during system call, Connection reset by peer")
        val prober = CountingProber()
        val r = reachability(prober = prober)
        fail(r, error)
        fail(r, error)
        runCurrent()
        assertEquals(Reachability.UNKNOWN, r.state.value)
        assertEquals(1, prober.count)
        assertEquals(null, r.condition.value.cause)
    }

    @Test
    fun aFailedConfirmingProbeRecordsUnreachableAndSchedulesNothing() = runTest {
        val id = MutableStateFlow<String?>("a")
        lateinit var r: ServerReachability
        val prober = object : ServerProber {
            var count = 0
            override suspend fun probe(profile: ProbeProfile) {
                count++
                // What the tagged ping does: its own failure is recorded.
                try {
                    interceptor(r).intercept(chain(req = probeRequest) { throw SocketTimeoutException("timeout") })
                } catch (_: IOException) {
                }
            }
        }
        r = reachability(id, prober)
        fail(r, SocketTimeoutException("timeout"))
        runCurrent()
        assertEquals(Reachability.UNREACHABLE, r.state.value)
        assertEquals(FailureCause.NO_ANSWER, r.condition.value.cause)
        assertEquals(1, prober.count)
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        assertEquals(1, prober.count)
    }

    @Test
    fun aSuccessfulConfirmingProbeLeavesItReachable() = runTest {
        lateinit var r: ServerReachability
        val prober = ServerProber { interceptor(r).intercept(chain(req = probeRequest) { fakeResponse(network = true) }) }
        r = reachability(prober = prober)
        fail(r, SocketTimeoutException("timeout"))
        runCurrent()
        assertEquals(Reachability.REACHABLE, r.state.value)
    }

    @Test
    fun theConfirmingProbeIsLimitedToOnePer30SecondsWhileReachable() = runTest {
        var now = 0L
        val prober = CountingProber()
        val r = ServerReachability(MutableStateFlow("a"), backgroundScope, prober, clock = { now })
        r.recordReachable()
        r.suspect()
        runCurrent()
        now = 29_999L
        r.suspect()
        runCurrent()
        assertEquals(1, prober.count)
        now = 30_000L
        r.suspect()
        runCurrent()
        assertEquals(2, prober.count)
    }

    @Test
    fun suspectIsSingleFlight() = runTest {
        val gate = CompletableDeferred<Unit>()
        var count = 0
        val r = reachability(prober = { count++; gate.await() })
        r.suspect()
        r.suspect()
        runCurrent()
        r.suspect()
        runCurrent()
        assertEquals(1, count)
        gate.complete(Unit)
    }

    @Test
    fun suspectDoesNothingWhileUnreachable() = runTest {
        val prober = CountingProber()
        val r = reachability(prober = prober)
        r.recordUnreachable(FailureCause.CONNECT_REFUSED)
        r.suspect()
        runCurrent()
        assertEquals(0, prober.count)
    }

    @Test
    fun aFailedProbeRecordsAMidExchangeCauseAsNoAnswerAndACancelledOneNothing() = runTest {
        val r = reachability()
        fail(r, SocketException("Connection reset"), probe = true)
        assertEquals(Reachability.UNREACHABLE, r.state.value)
        assertEquals(FailureCause.NO_ANSWER, r.condition.value.cause)

        val r2 = reachability()
        fail(r2, IOException("Canceled"), canceled = true, probe = true)
        assertEquals(Reachability.UNKNOWN, r2.state.value)
    }

    @Test
    fun aProbeWhoseCallTimeoutExpiredRecordsNoAnswerEvenThoughTheCallIsCancelled() = runTest {
        val r = reachability()
        fail(r, InterruptedIOException("timeout"), canceled = true, probe = true)
        assertEquals(Reachability.UNREACHABLE, r.state.value)
        assertEquals(FailureCause.NO_ANSWER, r.condition.value.cause)
    }

    @Test
    fun aCancelAfterTheWholeCallTimeoutIsAnExpiryAndAnEarlyOneIsAUserCancel() = runTest {
        callTimeout = okio.Timeout().timeout(4, TimeUnit.SECONDS)
        for ((elapsedMillis, expected) in listOf(4_000L to Reachability.UNREACHABLE, 1_000L to Reachability.UNKNOWN)) {
            val r = reachability()
            var now = 0L
            val interceptor = ServerReachabilityInterceptor(r, { true }, { true }, nanoClock = { now })
            try {
                interceptor.intercept(chain(canceled = true, req = probeRequest) {
                    now += elapsedMillis * 1_000_000L
                    throw SocketException("Socket closed") // what OkHttp throws inside the chain
                })
                fail()
            } catch (_: SocketException) {
            }
            assertEquals("$elapsedMillis ms", expected, r.state.value)
        }
    }

    @Test
    fun failuresWhileTheDeviceIsNotConnectedRecordNothing() = runTest {
        val prober = CountingProber()
        val r = reachability(prober = prober)
        fail(r, ConnectException("Connection refused"), connected = { false })
        fail(r, SocketTimeoutException("timeout"), connected = { false })
        fail(r, SocketTimeoutException("timeout"), probe = true, connected = { false })
        // Connected at start, lost during the request.
        var calls = 0
        fail(r, ConnectException("Network is unreachable"), connected = { calls++ == 0 })
        runCurrent()
        assertEquals(Reachability.UNKNOWN, r.state.value)
        assertEquals(0, prober.count)
    }

    @Test
    fun gatewayStatusesSetTheProblemAndKeepItReachable() = runTest {
        for (status in listOf(502, 503, 504)) {
            val r = reachability()
            val resp = fakeResponse(network = true).newBuilder().code(status).build()
            interceptor(r).intercept(chain { resp })
            assertEquals(Reachability.REACHABLE, r.state.value)
            assertEquals(ServerProblem.GatewayError(status), r.condition.value.problem)
        }
    }

    @Test
    fun a2xxAnswerClearsTheProblemAndOtherStatusesLeaveIt() = runTest {
        val r = reachability()
        r.recordServerProblem(ServerProblem.GatewayError(503))
        interceptor(r).intercept(chain { fakeResponse(network = true).newBuilder().code(404).build() })
        assertEquals(ServerProblem.GatewayError(503), r.condition.value.problem)
        interceptor(r).intercept(chain { fakeResponse(network = true) })
        assertEquals(null, r.condition.value.problem)
    }

    @Test
    fun a2xxReadKeepsTheRedirectProblemOfAWriteAndAConfirmedWriteClearsIt() = runTest {
        val r = reachability()
        r.recordServerProblem(ServerProblem.AddressRedirects("https://music.example.test"))
        interceptor(r).intercept(chain { fakeResponse(network = true) })
        assertEquals(ServerProblem.AddressRedirects("https://music.example.test"), r.condition.value.problem)

        r.clearGatewayError()
        assertEquals(ServerProblem.AddressRedirects("https://music.example.test"), r.condition.value.problem)

        r.clearAddressRedirects()
        assertEquals(null, r.condition.value.problem)
    }

    @Test
    fun aConfirmedWriteLeavesAGatewayErrorAndASwitchOrEditClearsTheRedirect() = runTest {
        val id = MutableStateFlow<String?>("a")
        val r = reachability(id)
        runCurrent()
        r.recordServerProblem(ServerProblem.GatewayError(502))
        r.clearAddressRedirects()
        assertEquals(ServerProblem.GatewayError(502), r.condition.value.problem)

        r.recordServerProblem(ServerProblem.AddressRedirects("https://music.example.test"))
        id.value = "b"
        runCurrent()
        assertEquals(null, r.condition.value.problem)

        // An edit of the saved address clears whatever is recorded.
        r.recordServerProblem(ServerProblem.AddressRedirects("https://music.example.test"))
        r.clearServerProblem()
        assertEquals(null, r.condition.value.problem)
    }

    @Test
    fun a401SetsTheSignInFlagAndRecordedSignInClearsIt() = runTest {
        val r = reachability()
        interceptor(r).intercept(chain { fakeResponse(network = true).newBuilder().code(401).build() })
        assertEquals(true, r.condition.value.signInNeeded)
        assertEquals(Reachability.REACHABLE, r.state.value)
        r.recordSignedIn()
        assertEquals(false, r.condition.value.signInNeeded)
    }

    @Test
    fun clearingASetSignInFlagReportsTheActiveServerAndClearingAnUnsetOneDoesNot() = runTest {
        val r = reachability()
        val cleared = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.signInCleared.collect { cleared += it } }
        r.recordSignedIn()
        assertEquals(emptyList<String>(), cleared)
        r.recordSignInRefused()
        r.recordSignedIn()
        assertEquals(listOf("a"), cleared)
        r.recordSignedIn()
        assertEquals(listOf("a"), cleared)
    }

    @Test
    fun clearingAGatewayErrorReportsTheActiveServerOnceAndOtherClearsReportNothing() = runTest {
        val r = reachability()
        val cleared = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.gatewayCleared.collect { cleared += it } }
        // No problem recorded: nothing.
        r.clearGatewayError()
        assertEquals(emptyList<String>(), cleared)
        // A gateway error: one report; a second clear without a new error: none.
        r.recordServerProblem(ServerProblem.GatewayError(502))
        r.clearGatewayError()
        assertEquals(listOf("a"), cleared)
        r.clearGatewayError()
        assertEquals(listOf("a"), cleared)
        // A redirect problem stays and reports nothing.
        r.recordServerProblem(ServerProblem.AddressRedirects("https://other.example"))
        r.clearGatewayError()
        assertEquals(ServerProblem.AddressRedirects("https://other.example"), r.condition.value.problem)
        assertEquals(listOf("a"), cleared)
        // A new error reports again; a 2xx through the interceptor does too.
        r.recordServerProblem(ServerProblem.GatewayError(503))
        interceptor(r).intercept(chain { fakeResponse(network = true) })
        assertEquals(listOf("a", "a"), cleared)
    }

    @Test
    fun aSyncSuccessAndAnAuthSyncFailureFeedTheFlagThroughSignInSignals() = runTest {
        val r = reachability()
        val signals = SignInSignals({ "a" }, { r })
        val key = SyncKey("a", SyncResource.ALBUM_CATALOGUE, "")
        signals.onSyncOutcome(key, SyncOutcome.Failed(RemoteError.Subsonic(40)))
        assertEquals(true, r.condition.value.signInNeeded)
        signals.onSyncOutcome(key, SyncOutcome.Skipped("fresh"))
        assertEquals(true, r.condition.value.signInNeeded)
        signals.onSyncOutcome(key, SyncOutcome.Failed(RemoteError.Subsonic(50)))
        assertEquals(true, r.condition.value.signInNeeded)
        signals.onSyncOutcome(key, SyncOutcome.Success)
        assertEquals(false, r.condition.value.signInNeeded)
    }

    @Test
    fun anOutboxWriteThatNeedsAuthenticationSetsTheFlagAndASignInClearsIt() = runTest {
        val r = reachability()
        val signals = SignInSignals({ "a" }, { r })
        signals.onWriteNeedsAuthentication("a")
        assertEquals(true, r.condition.value.signInNeeded)
        signals.onSignedIn("a")
        assertEquals(false, r.condition.value.signInNeeded)
    }

    @Test
    fun evidenceAboutAnotherServerNeverTouchesTheFlag() = runTest {
        val r = reachability()
        val signals = SignInSignals({ "a" }, { r })
        signals.onWriteNeedsAuthentication("b")
        signals.onSyncOutcome(SyncKey("b", SyncResource.ALBUM_CATALOGUE, ""), SyncOutcome.Failed(RemoteError.Subsonic(41)))
        assertEquals(false, r.condition.value.signInNeeded)
        r.recordSignInRefused()
        signals.onSignedIn("b")
        signals.onSyncOutcome(SyncKey("b", SyncResource.ALBUM_CATALOGUE, ""), SyncOutcome.Success)
        assertEquals(true, r.condition.value.signInNeeded)
    }

    @Test
    fun aCacheOnlyGatewayAnswerChangesNothing() = runTest {
        val r = reachability()
        interceptor(r).intercept(chain { fakeResponse(network = false).newBuilder().code(504).build() })
        assertEquals(ServerCondition(), r.condition.value)
    }

    @Test
    fun conditionChangesNeverCountAsReconnects() = runTest {
        val counter = ReconnectCounter()
        val r = ServerReachability(MutableStateFlow("a"), backgroundScope, CountingProber(), counter)
        r.recordUnreachable(FailureCause.CONNECT_REFUSED)
        r.recordServerProblem(ServerProblem.GatewayError(503))
        r.recordSignInRefused()
        r.recordSignedIn()
        r.clearServerProblem()
        assertEquals(0L, counter.count.value)
    }

    @Test
    fun aServerSwitchResetsCauseProblemAndSignInFlag() = runTest {
        val id = MutableStateFlow<String?>("a")
        val r = reachability(id)
        runCurrent()
        r.recordUnreachable(FailureCause.TLS)
        r.recordServerProblem(ServerProblem.GatewayError(502))
        r.recordSignInRefused()
        id.value = "b"
        runCurrent()
        assertEquals(Reachability.UNKNOWN, r.state.value)
        assertEquals(ServerCondition(), r.condition.value)
    }

    @Test
    fun reachableClearsTheCause() = runTest {
        val r = reachability()
        r.recordUnreachable(FailureCause.CONNECT_REFUSED)
        r.recordReachable()
        assertEquals(null, r.condition.value.cause)
    }

    @Test
    fun cancelledCallDoesNotChangeState() = runTest {
        val r = reachability()
        try {
            interceptor(r).intercept(chain(canceled = true) { throw IOException("Canceled") })
        } catch (_: IOException) {
        }
        assertEquals(Reachability.UNKNOWN, r.state.value)
    }

    @Test
    fun cacheOnlyResponseLeavesStateUnchanged() = runTest {
        val r = reachability()
        interceptor(r).intercept(chain { fakeResponse(network = false) })
        assertEquals(Reachability.UNKNOWN, r.state.value)
        r.recordUnreachable()
        interceptor(r).intercept(chain { fakeResponse(network = false) })
        assertEquals(Reachability.UNREACHABLE, r.state.value)
    }

    @Test
    fun otherServerUrlIsIgnored() = runTest {
        val r = reachability()
        try {
            interceptor(r, active = false).intercept(chain { throw IOException() })
        } catch (_: IOException) {
        }
        interceptor(r, active = false).intercept(chain { fakeResponse(network = true) })
        assertEquals(Reachability.UNKNOWN, r.state.value)
    }

    @Test
    fun activeServerChangeResetsToUnknown() = runTest {
        val id = MutableStateFlow<String?>("a")
        val r = reachability(id)
        runCurrent()
        r.recordUnreachable()
        id.value = "b"
        runCurrent()
        assertEquals(Reachability.UNKNOWN, r.state.value)
    }

    // ---------------------------------------------------------------------------- reconnect count (P7-D3)

    private fun TestScope.counted(
        id: MutableStateFlow<String?> = MutableStateFlow("a"),
    ): Pair<ServerReachability, ReconnectCounter> {
        val counter = ReconnectCounter()
        return ServerReachability(id, backgroundScope, CountingProber(), counter) to counter
    }

    @Test
    fun aFastUnreachableThenReachableFlipIsCountedOnce() = runTest {
        val (r, counter) = counted()

        // Nothing collects between the two writes.
        r.recordUnreachable()
        r.recordReachable()

        assertEquals(1L, counter.count.value)
    }

    @Test
    fun firstValueOnlineToOnlineAndStillOfflineAreNotCounted() = runTest {
        val (r, counter) = counted()

        r.recordReachable() // UNKNOWN to REACHABLE: online to online
        r.recordReachable()
        assertEquals(0L, counter.count.value)

        r.recordUnreachable()
        r.recordUnreachable() // still offline
        assertEquals(0L, counter.count.value)
    }

    @Test
    fun repeatedFastFlipsCountEach() = runTest {
        val (r, counter) = counted()

        repeat(3) {
            r.recordUnreachable()
            r.recordReachable()
        }

        assertEquals(3L, counter.count.value)
    }

    @Test
    fun aServerSwitchThatResetsUnreachableCountsAsBackOnline() = runTest {
        val id = MutableStateFlow<String?>("a")
        val (r, counter) = counted(id)
        runCurrent()
        r.recordUnreachable()
        assertEquals(0L, counter.count.value)

        id.value = "b" // the reset to UNKNOWN: offline state true to false
        runCurrent()

        assertEquals(Reachability.UNKNOWN, r.state.value)
        assertEquals(1L, counter.count.value)
    }

    @Test
    fun aServerSwitchWhileReachableCountsNothing() = runTest {
        val id = MutableStateFlow<String?>("a")
        val (r, counter) = counted(id)
        runCurrent()
        r.recordReachable()

        id.value = "b"
        runCurrent()

        assertEquals(0L, counter.count.value)
    }

    @Test
    fun noProbeWhileUnreachableHoweverLongTheWait() = runTest {
        val prober = CountingProber()
        val r = reachability(prober = prober)
        r.recordUnreachable()
        runCurrent()
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        assertEquals(Reachability.UNREACHABLE, r.state.value)
        assertEquals(0, prober.count)
    }

    @Test
    fun lastReachedIsSetOnReachableAndClearedOnServerChange() = runTest {
        val id = MutableStateFlow<String?>("a")
        var now = 1_000L
        val r = ServerReachability(id, backgroundScope, CountingProber(), clock = { now })
        runCurrent()
        assertEquals(null, r.lastReachedAtMillis)

        r.recordReachable()
        assertEquals(1_000L, r.lastReachedAtMillis)

        now = 5_000L
        r.recordUnreachable() // a failure keeps the last time it answered
        assertEquals(1_000L, r.lastReachedAtMillis)

        id.value = "b"
        runCurrent()
        assertEquals(null, r.lastReachedAtMillis)
    }

    @Test
    fun probeNowProbesOnceAndSwallowsFailures() = runTest {
        val prober = CountingProber()
        reachability(prober = prober).probeNow()
        assertEquals(1, prober.count)

        val failing = reachability(prober = { throw IOException("down") })
        failing.probeNow() // does not throw
    }

    @Test
    fun probeNowUsesTheBackgroundProfileUnlessAskedOtherwise() = runTest {
        val prober = CountingProber()
        val r = reachability(prober = prober)
        r.probeNow()
        r.probeNow(ProbeProfile.USER)
        assertEquals(listOf(ProbeProfile.BACKGROUND, ProbeProfile.USER), prober.profiles)
    }

    // ------------------------------------------------------------------------- network change (OUX-1.02)

    @Test
    fun aNetworkReturnWhileUnreachableProbesOnceAfterTheDebounce() = runTest {
        val prober = CountingProber()
        val r = reachability(prober = prober)
        r.recordUnreachable()
        r.recheckAfterNetworkChange()
        runCurrent()
        advanceTimeBy(ServerReachability.NETWORK_DEBOUNCE_MILLIS - 1)
        runCurrent()
        assertEquals(0, prober.count)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, prober.count)
        assertEquals(listOf(ProbeProfile.BACKGROUND), prober.profiles)
    }

    @Test
    fun twoNetworkEventsInsideTheDebounceGiveOneProbe() = runTest {
        val prober = CountingProber()
        val r = reachability(prober = prober)
        r.recordUnreachable()
        r.recheckAfterNetworkChange()
        advanceTimeBy(500)
        r.recheckAfterNetworkChange()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, prober.count)
    }

    @Test
    fun aFailedNetworkProbeSchedulesNothing() = runTest {
        lateinit var r: ServerReachability
        var probes = 0
        r = reachability(
            prober = {
                probes++
                try {
                    interceptor(r).intercept(chain(req = probeRequest) { throw SocketTimeoutException("timeout") })
                } catch (_: IOException) {
                }
            },
        )
        r.recordUnreachable()
        r.recheckAfterNetworkChange()
        advanceTimeBy(ServerReachability.NETWORK_DEBOUNCE_MILLIS)
        runCurrent()
        assertEquals(1, probes)
        assertEquals(Reachability.UNREACHABLE, r.state.value)
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        assertEquals(1, probes)
    }

    @Test
    fun aNetworkEventWhileReachableProbesNothing() = runTest {
        val prober = CountingProber()
        val r = reachability(prober = prober)
        r.recordReachable()
        r.recheckAfterNetworkChange()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(0, prober.count)
    }

    @Test
    fun noProbeWhenTheDeviceHasNoNetworkAtTheEndOfTheDebounce() = runTest {
        val prober = CountingProber()
        var connected = true
        val r = ServerReachability(MutableStateFlow("a"), backgroundScope, prober, isDeviceConnected = { connected })
        r.recordUnreachable()
        r.recheckAfterNetworkChange()
        connected = false
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(0, prober.count)
    }

    @Test
    fun aServerSwitchCancelsThePendingNetworkProbe() = runTest {
        val id = MutableStateFlow<String?>("a")
        val prober = CountingProber()
        val r = reachability(id = id, prober = prober)
        runCurrent()
        r.recordUnreachable()
        r.recheckAfterNetworkChange()
        id.value = "b"
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(0, prober.count)
    }

    /** A prober that stays in flight until [release]. */
    private class GatedProber : ServerProber {
        val gate = CompletableDeferred<Unit>()
        val profiles = mutableListOf<ProbeProfile>()
        override suspend fun probe(profile: ProbeProfile) {
            profiles += profile
            gate.await()
        }
    }

    @Test
    fun twoConcurrentUserProbesSendOnePing() = runTest {
        val prober = GatedProber()
        val r = reachability(prober = prober)
        val a = launch { r.probeNow(ProbeProfile.USER) }
        val b = launch { r.probeNow(ProbeProfile.USER) }
        runCurrent()
        assertEquals(listOf(ProbeProfile.USER), prober.profiles)
        prober.gate.complete(Unit)
        runCurrent()
        assertEquals(true, a.isCompleted && b.isCompleted)
        assertEquals(1, prober.profiles.size)
    }

    @Test
    fun aBackgroundProbeDuringAUserProbeJoinsIt() = runTest {
        val prober = GatedProber()
        val r = reachability(prober = prober)
        val a = launch { r.probeNow(ProbeProfile.USER) }
        runCurrent()
        val b = launch { r.probeNow(ProbeProfile.BACKGROUND) }
        runCurrent()
        assertEquals(listOf(ProbeProfile.USER), prober.profiles)
        prober.gate.complete(Unit)
        runCurrent()
        assertEquals(true, a.isCompleted && b.isCompleted)
    }

    @Test
    fun aUserProbeDuringABackgroundProbeStartsItsOwn() = runTest {
        val prober = GatedProber()
        val r = reachability(prober = prober)
        launch { r.probeNow(ProbeProfile.BACKGROUND) }
        runCurrent()
        val u1 = launch { r.probeNow(ProbeProfile.USER) }
        val u2 = launch { r.probeNow(ProbeProfile.USER) }
        runCurrent()
        assertEquals(listOf(ProbeProfile.BACKGROUND, ProbeProfile.USER), prober.profiles)
        prober.gate.complete(Unit)
        runCurrent()
        assertEquals(true, u1.isCompleted && u2.isCompleted)
        assertEquals(2, prober.profiles.size)
    }

    @Test
    fun aCallAfterTheProbeEndedSendsANewPing() = runTest {
        val prober = CountingProber()
        val r = reachability(prober = prober)
        r.probeNow(ProbeProfile.USER)
        r.probeNow(ProbeProfile.USER)
        r.probeNow(ProbeProfile.BACKGROUND)
        assertEquals(3, prober.count)
    }

    @Test
    fun cancellingOneWaitingCallerDoesNotCancelTheSharedProbe() = runTest {
        val prober = GatedProber()
        val r = reachability(prober = prober)
        val a = launch { r.probeNow(ProbeProfile.USER) }
        val b = launch { r.probeNow(ProbeProfile.USER) }
        runCurrent()
        a.cancel()
        runCurrent()
        assertEquals(false, b.isCompleted)
        prober.gate.complete(Unit)
        runCurrent()
        assertEquals(true, b.isCompleted)
        assertEquals(false, b.isCancelled)
        assertEquals(1, prober.profiles.size)
    }
}
