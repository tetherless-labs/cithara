package com.gesaracino.cithara.ui.adapter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RadioPendingCardTest {
    @Test fun conflictShowsTheConflictCard() {
        assertEquals(RadioPendingCard.CONFLICT, RadioPendingCard.of("conflict"))
    }

    @Test fun refusedEditOrAddShowsTheRefusedCard() {
        assertEquals(RadioPendingCard.REFUSED, RadioPendingCard.of("refused"))
    }

    @Test fun refusedDeleteShowsTheRefusedCard() {
        assertEquals(RadioPendingCard.REFUSED, RadioPendingCard.of("delete:refused"))
    }

    @Test fun everyOtherStateShowsNoCard() {
        for (state in listOf(null, "pending", "sending", "retry", "auth", "uncertain",
            "delete:pending", "delete:retry", "delete:auth", "delete:uncertain", "delete:sending")) {
            assertNull("state $state", RadioPendingCard.of(state))
        }
    }
}
