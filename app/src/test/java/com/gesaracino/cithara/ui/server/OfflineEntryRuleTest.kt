package com.gesaracino.cithara.ui.server

import org.junit.Assert.assertEquals
import org.junit.Test

/** OUX-3.11: "Open offline" is offered only for a failure that says nothing about the credentials. */
class OfflineEntryRuleTest {
    private val offered = listOf(
        ServerStatus.DeviceOffline,
        ServerStatus.Unreachable(),
        ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.HOST_NOT_FOUND),
        ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.REFUSED),
        ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.TIMEOUT),
    )

    private val notOffered = listOf(
        null,
        ServerStatus.Checking,
        ServerStatus.PasswordNeeded,
        ServerStatus.Online("Navidrome 0.64.2"),
        ServerStatus.WrongCredentials(),
        ServerStatus.MethodRefused,
        ServerStatus.AuthConflict("conflict"),
        ServerStatus.CertificateRefused,
        ServerStatus.Failed("HTTP 500"),
    )

    @Test
    fun aNetworkFailureWithASecretAndASavedLibraryIsOffered() {
        for (status in offered) {
            assertEquals("$status", true, OfflineEntryRule.allowed(status, hasSecret = true, hasSavedLibrary = true))
        }
    }

    @Test
    fun withoutASavedLibraryNothingIsOffered() {
        for (status in offered) {
            assertEquals("$status", false, OfflineEntryRule.allowed(status, hasSecret = true, hasSavedLibrary = false))
        }
    }

    @Test
    fun withoutAStoredSecretNothingIsOffered() {
        for (status in offered) {
            assertEquals("$status", false, OfflineEntryRule.allowed(status, hasSecret = false, hasSavedLibrary = true))
            assertEquals("$status", false, OfflineEntryRule.allowed(status, hasSecret = false, hasSavedLibrary = false))
        }
    }

    @Test
    fun aFailureThatSaysSomethingAboutTheCredentialsOrTheAddressIsNeverOffered() {
        for (status in notOffered) {
            assertEquals("$status", false, OfflineEntryRule.allowed(status, hasSecret = true, hasSavedLibrary = true))
        }
    }
}
