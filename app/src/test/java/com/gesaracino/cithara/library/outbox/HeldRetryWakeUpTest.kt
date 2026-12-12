package com.gesaracino.cithara.library.outbox

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** COR-42 (P3-I2-E-02): a wake-up asks the server first and requests work only when it answers. */
class HeldRetryWakeUpTest {
    private class Fixture(var answers: Boolean, var server: String? = "A") {
        val events = mutableListOf<String>()
        val wakeUp = HeldRetryWakeUp(
            activeServer = { server },
            probe = { events += "probe"; answers },
            requestOutbox = { events += "outbox" },
            requestLikes = { events += "likes" },
            postpone = { events += "postpone:$it" },
        )
    }

    @Test fun aServerThatDoesNotAnswerGetsOneProbeAndNoOutboxWork() = runTest {
        val f = Fixture(answers = false)

        f.wakeUp.run()

        assertEquals(listOf("probe", "postpone:A"), f.events)
    }

    @Test fun aServerThatAnswersGetsTheOutboxWorkAndTheLikeFlushOnce() = runTest {
        val f = Fixture(answers = true)

        f.wakeUp.run()

        assertEquals(listOf("probe", "outbox", "likes"), f.events)
    }

    @Test fun withNoActiveServerNothingRuns() = runTest {
        val f = Fixture(answers = true, server = null)

        f.wakeUp.run()

        assertEquals(emptyList<String>(), f.events)
    }
}
