package com.gesaracino.cithara.ui.server

import com.gesaracino.cithara.subsonic.SubsonicApiException
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.function.BiConsumer

/** The last used server is written when a sign-in succeeds, and never otherwise. */
class SignInCallbackTest {
    private val preferences = FakeSharedPreferences()
    private val lastUsed = LastUsedServer(preferences)

    private var accepted = 0
    private val refusals = mutableListOf<Pair<Exception, ServerStatus>>()

    private fun callback(serverId: String = "server-1", connected: Boolean = true) = SignInCallback(
        serverId,
        lastUsed,
        { accepted++ },
        BiConsumer { error, status -> refusals += error to status },
        { connected },
    )

    @Test
    fun nothingIsRecordedBeforeTheAnswer() {
        callback()
        assertNull(lastUsed.get())
    }

    @Test
    fun aSuccessRecordsTheServerAndGoesOn() {
        callback("server-1").onSuccess("p", "t", "s")
        assertEquals("server-1", lastUsed.get())
        assertEquals(1, accepted)
        assertEquals(0, refusals.size)
    }

    @Test
    fun aSuccessWithTheSoftwareNamedRecordsItToo() {
        callback("server-2").onSuccess("p", "t", "s", "navidrome", "0.64.2")
        assertEquals("server-2", lastUsed.get())
        assertEquals(1, accepted)
    }

    @Test
    fun anErrorRecordsNothing() {
        callback().onError(SubsonicApiException(40, "Wrong username or password"))
        assertNull(lastUsed.get())
        assertEquals(0, accepted)
        assertEquals(ServerStatus.WrongCredentials(), refusals.single().second)
    }

    @Test
    fun aNetworkFailureRecordsNothing() {
        callback().onNetworkFailure(Exception("timeout"))
        assertNull(lastUsed.get())
        assertEquals(0, accepted)
        assertEquals(ServerStatus.Unreachable(), refusals.single().second)
    }

    @Test
    fun aFailureKeepsTheServerThatWasLastUsed() {
        lastUsed.set("server-1")
        callback("server-2").onError(Exception("500"))
        assertEquals("server-1", lastUsed.get())
    }

    @Test
    fun anErrorWithNoNetworkAtAllIsTheDeviceBeingOffline() {
        callback(connected = false).onError(Exception("504"))
        assertEquals(ServerStatus.DeviceOffline, refusals.single().second)
    }

    @Test
    fun aPasswordConsentIsPassedOnAndNothingIsRecordedOrReported() {
        val asked = mutableListOf<Exception>()
        val refusal = SubsonicApiException(41, "Token authentication not supported")
        val callback = SignInCallback(
            "server-1", lastUsed, { accepted++ }, BiConsumer { e, s -> refusals += e to s }, { true },
            java.util.function.Consumer { asked += it },
        )

        callback.onPasswordConsentNeeded(refusal)

        assertEquals(listOf<Exception>(refusal), asked)
        assertNull(lastUsed.get())
        assertEquals(0, accepted)
        assertEquals(0, refusals.size)
    }

    @Test
    fun aCallbackThatCannotAskGetsTheRefusalAsAnError() {
        callback().onPasswordConsentNeeded(SubsonicApiException(41, "Token authentication not supported"))

        assertEquals(ServerStatus.MethodRefused, refusals.single().second)
        assertNull(lastUsed.get())
    }

    @Test
    fun theLastUsedServerIsForgottenOnlyWhenItIsTheOneDeleted() {
        lastUsed.set("server-1")
        lastUsed.forget("server-2")
        assertEquals("server-1", lastUsed.get())
        lastUsed.forget("server-1")
        assertNull(lastUsed.get())
    }

    @Test
    fun itIsNotAKeyOfTheSettingsScreen() {
        // Kept apart from the signed-in server, which logging out clears.
        assertEquals("last_used_server_id", LastUsedServer.KEY)
        lastUsed.set("server-1")
        assertNull(preferences.getString("server_id", null))
    }
}
