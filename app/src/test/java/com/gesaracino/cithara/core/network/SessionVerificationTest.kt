package com.gesaracino.cithara.core.network

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.models.Error
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OUX-3.11: a session opened offline is unverified until the first authenticated answer, which
 * clears the mark silently (the signal that clears "Sign in needed"). A refusal sets "Sign in needed"
 * and leaves the session unverified.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class SessionVerificationTest {
    private val noProbe = ServerProber { _: ProbeProfile -> }

    private fun TestScope.reachability() = ServerReachability(
        MutableStateFlow("a"), backgroundScope, noProbe, onSignedIn = Preferences::markSessionVerified,
    )

    private fun ok() = SubsonicResponse().apply { status = ResponseStatus.OK }

    private fun failed(code: Int) = SubsonicResponse().apply {
        status = ResponseStatus.FAILED
        error = Error().apply { this.code = code }
    }

    @After
    fun clear() = Preferences.setSessionUnverified(false)

    @Test
    fun theFlagIsOffByDefaultAndSurvivesReading() {
        assertEquals(false, Preferences.isSessionUnverified())
        Preferences.setSessionUnverified(true)
        assertEquals(true, Preferences.isSessionUnverified())
    }

    @Test
    fun anAuthenticatedPingAnswerClearsTheFlagWithoutAnyNotice() = runTest {
        val r = reachability()
        Preferences.setSessionUnverified(true)
        PingSignInState.record(r, ok())
        assertEquals(false, Preferences.isSessionUnverified())
        assertEquals(false, r.condition.value.signInNeeded)
    }

    @Test
    fun aSuccessfulSyncClearsTheFlagThroughSignInSignals() = runTest {
        val r = reachability()
        Preferences.setSessionUnverified(true)
        SignInSignals({ "a" }, { r }).onSignedIn("a")
        assertEquals(false, Preferences.isSessionUnverified())
    }

    @Test
    fun anAnswerForAnotherServerLeavesTheFlag() = runTest {
        val r = reachability()
        Preferences.setSessionUnverified(true)
        SignInSignals({ "a" }, { r }).onSignedIn("b")
        assertEquals(true, Preferences.isSessionUnverified())
    }

    @Test
    fun anAuthenticationRefusalSetsSignInNeededAndLeavesTheSessionUnverified() = runTest {
        val r = reachability()
        Preferences.setSessionUnverified(true)
        PingSignInState.record(r, failed(40))
        assertEquals(true, r.condition.value.signInNeeded)
        assertEquals(true, Preferences.isSessionUnverified())
        // The later accepted answer clears both.
        PingSignInState.record(r, ok())
        assertEquals(false, r.condition.value.signInNeeded)
        assertEquals(false, Preferences.isSessionUnverified())
    }

    // The network returns while the session is unverified: one ping, whose answer decides (COR-33).

    private fun TestScope.checking(answer: SubsonicResponse?, probes: MutableList<ProbeProfile>): ServerReachability {
        lateinit var r: ServerReachability
        r = ServerReachability(
            MutableStateFlow("a"), backgroundScope,
            { profile ->
                probes += profile
                PingSignInState.record(r, answer)
            },
            onSignedIn = Preferences::markSessionVerified,
            isSessionUnverified = Preferences::isSessionUnverified,
        )
        return r
    }

    private suspend fun TestScope.networkReturns(r: ServerReachability) {
        r.recheckAfterNetworkChange()
        advanceTimeBy(ServerReachability.NETWORK_DEBOUNCE_MILLIS)
        runCurrent()
    }

    @Test
    fun anUnverifiedSessionIsAskedOnceWhenTheNetworkReturnsAndAnAcceptedAnswerVerifiesIt() = runTest {
        val probes = mutableListOf<ProbeProfile>()
        val r = checking(ok(), probes)
        r.recordReachable()
        Preferences.setSessionUnverified(true)
        networkReturns(r)
        assertEquals(listOf(ProbeProfile.BACKGROUND), probes)
        assertEquals(false, Preferences.isSessionUnverified())
        // Verified now: a later network return asks nothing.
        networkReturns(r)
        assertEquals(1, probes.size)
    }

    @Test
    fun aVerifiedSessionIsNotAskedWhenTheNetworkReturns() = runTest {
        val probes = mutableListOf<ProbeProfile>()
        val r = checking(ok(), probes)
        r.recordReachable()
        networkReturns(r)
        assertEquals(0, probes.size)
    }

    @Test
    fun aRefusalWhenTheNetworkReturnsSetsSignInNeededAndAsksOnlyOnce() = runTest {
        val probes = mutableListOf<ProbeProfile>()
        val r = checking(failed(40), probes)
        r.recordReachable()
        Preferences.setSessionUnverified(true)
        networkReturns(r)
        assertEquals(1, probes.size)
        assertEquals(true, r.condition.value.signInNeeded)
        assertEquals(true, Preferences.isSessionUnverified())
        // Nothing polls: no second ask until the network changes again.
        advanceTimeBy(10 * 60_000L)
        runCurrent()
        assertEquals(1, probes.size)
    }

    @Test
    fun aRecordedReachableAnswerAloneDoesNotVerifyTheSession() = runTest {
        val r = reachability()
        Preferences.setSessionUnverified(true)
        r.recordReachable()
        assertEquals(true, Preferences.isSessionUnverified())
    }
}
