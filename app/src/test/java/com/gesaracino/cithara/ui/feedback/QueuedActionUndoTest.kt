package com.gesaracino.cithara.ui.feedback

import com.gesaracino.cithara.core.network.ConnectionStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Undo is offered for a queued change only when it will not be sent at once. */
class QueuedActionUndoTest {
    @Test
    fun onlineOffersNoUndoButOfflineAndSignInDo() {
        assertFalse(QueuedActionText.offersUndo(ConnectionStatus.Online))
        assertTrue(QueuedActionText.offersUndo(ConnectionStatus.NoNetwork))
        assertTrue(QueuedActionText.offersUndo(ConnectionStatus.SignInNeeded))
    }
}
