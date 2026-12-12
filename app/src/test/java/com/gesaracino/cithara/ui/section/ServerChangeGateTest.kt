package com.gesaracino.cithara.ui.section

import org.junit.Assert.*
import org.junit.Test

class ServerChangeGateTest {
    @Test fun baselineChangesAndRepeatedMaps() {
        val gate = ServerChangeGate("a", mapOf("a" to 5))
        assertFalse(gate.changed("a", mapOf("a" to 5)))
        assertTrue(gate.changed("a", mapOf("a" to 6)))
        assertFalse(gate.changed("a", mapOf("a" to 6)))
        assertFalse(gate.changed("a", mapOf("a" to 4)))
        assertFalse(gate.changed("a", mapOf("a" to 6)))
    }

    @Test fun switchesBaselineAndRapidOtherServerChangesDoNotHideActiveChange() {
        val gate = ServerChangeGate("a", mapOf("a" to 2, "b" to 3))
        assertTrue(gate.changed("a", mapOf("a" to 4, "b" to 5)))
        assertFalse(gate.changed("b", mapOf("a" to 4, "b" to 5)))
        assertTrue(gate.changed("b", mapOf("a" to 7, "b" to 6)))
        assertFalse(gate.changed("a", mapOf("a" to 7, "b" to 6)))
        assertTrue(gate.changed("a", mapOf("a" to 8, "b" to 9)))
    }

    @Test fun switchInvalidatesQueuedAndOldCompletions() {
        val queue = ServerChangeLoadQueue()
        queue.select("a")
        val old = queue.started()
        assertFalse(queue.request())
        queue.select("b")
        val current = queue.started()
        assertFalse(queue.request())
        assertFalse(queue.finished(old))
        assertTrue(queue.finished(current))
        assertFalse(queue.finished(current))
    }

    @Test fun activeServerProviderInvalidatesBeforeObserverDelivery() {
        var server = "a"
        val queue = ServerChangeLoadQueue()
        queue.setActiveServerProvider { server }
        val old = queue.started()
        assertFalse(queue.request())
        server = "b"
        assertFalse(queue.finished(old))
        val current = queue.started()
        assertFalse(queue.request())
        assertTrue(queue.finished(current))
    }
}
