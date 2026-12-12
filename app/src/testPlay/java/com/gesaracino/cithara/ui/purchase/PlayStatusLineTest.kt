package com.gesaracino.cithara.ui.purchase

import com.gesaracino.cithara.util.AccessState
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayStatusLineTest {
    @Test
    fun anUnlockedAppSaysThankYou() {
        assertEquals(PlayStatusLine.UNLOCKED, statusLine(AccessState.Unlocked, purchasePending = false))
    }

    @Test
    fun theTrialShowsTheTimeLeft() {
        assertEquals(PlayStatusLine.TRIAL, statusLine(AccessState.Trial(2, 3), purchasePending = false))
    }

    @Test
    fun afterTheTrialPlaybackAndDownloadsAreSaidToBeLocked() {
        assertEquals(PlayStatusLine.LOCKED, statusLine(AccessState.Locked, purchasePending = false))
    }

    @Test
    fun aPendingPurchaseIsShownInsteadOfTheTrialOrLockLine() {
        assertEquals(PlayStatusLine.PENDING, statusLine(AccessState.Locked, purchasePending = true))
        assertEquals(PlayStatusLine.PENDING, statusLine(AccessState.Trial(1, 1), purchasePending = true))
    }

    @Test
    fun aConfirmedPurchaseBeatsAPendingFlag() {
        assertEquals(PlayStatusLine.UNLOCKED, statusLine(AccessState.Unlocked, purchasePending = true))
    }
}
