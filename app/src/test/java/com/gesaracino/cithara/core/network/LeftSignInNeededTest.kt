package com.gesaracino.cithara.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The car's replicated sign-in state is dropped when the status leaves SignInNeeded, and only then. */
class LeftSignInNeededTest {
    @Test fun signInNeededToOnlineIsTrue() =
        assertTrue(leftSignInNeeded(ConnectionStatus.SignInNeeded, ConnectionStatus.Online))

    @Test fun signInNeededToNoNetworkIsTrue() =
        assertTrue(leftSignInNeeded(ConnectionStatus.SignInNeeded, ConnectionStatus.NoNetwork))

    @Test fun onlineToSignInNeededIsFalse() =
        assertFalse(leftSignInNeeded(ConnectionStatus.Online, ConnectionStatus.SignInNeeded))

    @Test fun signInNeededToSignInNeededIsFalse() =
        assertFalse(leftSignInNeeded(ConnectionStatus.SignInNeeded, ConnectionStatus.SignInNeeded))

    @Test fun onlineToOnlineIsFalse() =
        assertFalse(leftSignInNeeded(ConnectionStatus.Online, ConnectionStatus.Online))
}
