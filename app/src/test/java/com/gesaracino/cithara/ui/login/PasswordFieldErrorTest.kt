package com.gesaracino.cithara.ui.login

import com.gesaracino.cithara.ui.server.ServerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** RT-02: the password field keeps no error that an earlier test or an earlier address left. */
class PasswordFieldErrorTest {
    private val wrong = "Wrong username or password"

    @Test
    fun aRefusedSignInSetsTheError() {
        assertEquals(wrong, PasswordFieldError.afterTest(ServerStatus.WrongCredentials(), wrong))
    }

    @Test
    fun everyOtherResultClearsIt() {
        val others = listOf(
            ServerStatus.Online("Navidrome 0.64.2"),
            ServerStatus.Unreachable(),
            ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.REFUSED),
            ServerStatus.CertificateRefused,
            ServerStatus.DeviceOffline,
            ServerStatus.MethodRefused,
            ServerStatus.AuthConflict("x"),
            ServerStatus.Failed("x"),
        )
        for (status in others) assertNull(status.toString(), PasswordFieldError.afterTest(status, wrong))
    }

    @Test
    fun theSequenceOfRt02LeavesNoStaleError() {
        // wrong password, then refused connection: no error remains
        var error: CharSequence? = PasswordFieldError.afterTest(ServerStatus.WrongCredentials(), wrong)
        assertEquals(wrong, error)
        error = PasswordFieldError.afterTest(ServerStatus.Unreachable(ServerStatus.Unreachable.Reason.REFUSED), wrong)
        assertNull(error)
    }

    @Test
    fun anEditOfTheAddressOrUserDropsTheTestsError() {
        assertNull(PasswordFieldError.afterAddressOrUserEdit(wrong, wrong))
    }

    @Test
    fun anEditKeepsAnyOtherErrorOfTheField() {
        assertEquals("Required", PasswordFieldError.afterAddressOrUserEdit("Required", wrong))
        assertNull(PasswordFieldError.afterAddressOrUserEdit(null, wrong))
    }
}
