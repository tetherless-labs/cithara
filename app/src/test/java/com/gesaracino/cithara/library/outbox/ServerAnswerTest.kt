package com.gesaracino.cithara.library.outbox

import com.gesaracino.cithara.library.sync.ServerChangeCounter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A screen that waits for the answer of a write (the radio editor's Save, a rating control) is
 * answered also when the server or the epoch changed meanwhile, as the other bridges do: with false, once.
 */
class ServerAnswerTest {
    private val changes = ServerChangeCounter()
    private val answers = mutableListOf<Boolean>()

    @Test fun answersTheResultWhileTheServerAndTheEpochHold() {
        val epoch = changes.current("s1")
        ServerAnswer.deliver(changes, { "s1" }, "s1", epoch, true) { answers += it }
        ServerAnswer.deliver(changes, { "s1" }, "s1", epoch, false) { answers += it }
        assertEquals(listOf(true, false), answers)
    }

    @Test fun answersFalseOnceWhenTheActiveServerChanged() {
        val epoch = changes.current("s1")
        ServerAnswer.deliver(changes, { "s2" }, "s1", epoch, true) { answers += it }
        assertEquals(listOf(false), answers)
    }

    @Test fun answersFalseOnceWhenTheEpochChanged() {
        val epoch = changes.current("s1")
        runBlocking { changes.changedSuspending("s1") }
        ServerAnswer.deliver(changes, { "s1" }, "s1", epoch, true) { answers += it }
        assertEquals(listOf(false), answers)
    }

    @Test fun answersFalseWhenThereIsNoActiveServer() {
        ServerAnswer.deliver(changes, { null }, "s1", changes.current("s1"), true) { answers += it }
        assertEquals(listOf(false), answers)
    }

    private fun source(path: String) = File("src/main/java/com/gesaracino/cithara/library/$path").readText()

    @Test fun theRadioAndRatingBridgesAnswerThroughIt() {
        val radio = source("radio/RadioOutboxBridge.kt")
        // submit and resolve: no bare epoch-guarded delivery that stays silent
        assertEquals(2, radio.split("ServerAnswer.deliver(").size - 1)
        assertTrue(!radio.contains("deliverIfCurrent"))
        // discard and keepOnDevice answer false when the server changed
        assertEquals(2, radio.split("done.accept(com.gesaracino.cithara.library.server.ActiveServer.current() == server && result)").size - 1)
        assertTrue(source("rating/RatingSubmitter.kt").contains("ServerAnswer.deliver("))
        assertTrue(!source("rating/RatingSubmitter.kt").contains("deliverIfCurrent"))
    }
}
