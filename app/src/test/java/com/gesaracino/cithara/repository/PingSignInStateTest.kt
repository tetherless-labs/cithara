package com.gesaracino.cithara.repository

import com.gesaracino.cithara.core.network.PingSignInState
import com.gesaracino.cithara.core.network.ProbeProfile
import com.gesaracino.cithara.core.network.ServerProber
import com.gesaracino.cithara.core.network.ServerReachability
import com.gesaracino.cithara.subsonic.models.Error
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a ping answer says about the sign-in flag: 40 to 44 set it, 50 does not, `ok` clears it. */
@OptIn(ExperimentalCoroutinesApi::class)
class PingSignInStateTest {
    private val noProbe = ServerProber { _: ProbeProfile -> }

    private fun TestScope.reachability() = ServerReachability(MutableStateFlow("a"), backgroundScope, noProbe)

    private fun failed(code: Int?) = SubsonicResponse().apply {
        status = ResponseStatus.FAILED
        error = Error().apply { this.code = code }
    }

    private fun ok() = SubsonicResponse().apply { status = ResponseStatus.OK }

    @Test
    fun theSignInCodesSetTheFlag() = runTest {
        for (code in listOf(40, 41, 42, 44)) {
            val r = reachability()
            PingSignInState.record(r, failed(code))
            assertEquals("error $code", true, r.condition.value.signInNeeded)
        }
    }

    @Test
    fun error43IsAClientErrorAndDoesNotSetTheFlag() = runTest {
        val r = reachability()
        PingSignInState.record(r, failed(43))
        assertEquals(false, r.condition.value.signInNeeded)
    }

    @Test
    fun error50DoesNotSetTheFlagBecauseTheCredentialsWereAccepted() = runTest {
        val r = reachability()
        PingSignInState.record(r, failed(50))
        assertEquals(false, r.condition.value.signInNeeded)
    }

    @Test
    fun otherFailuresAndMissingCodesChangeNothing() = runTest {
        for (code in listOf(0, 10, 20, 30, 70, null)) {
            val r = reachability()
            PingSignInState.record(r, failed(code))
            assertEquals("error $code", false, r.condition.value.signInNeeded)
        }
        val r = reachability()
        r.recordSignInRefused()
        PingSignInState.record(r, failed(50))
        PingSignInState.record(r, null)
        assertEquals("an unread answer keeps the flag", true, r.condition.value.signInNeeded)
    }

    @Test
    fun anOkAnswerClearsTheFlag() = runTest {
        val r = reachability()
        r.recordSignInRefused()
        PingSignInState.record(r, ok())
        assertEquals(false, r.condition.value.signInNeeded)
    }
}
