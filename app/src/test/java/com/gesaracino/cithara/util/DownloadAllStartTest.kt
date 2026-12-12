package com.gesaracino.cithara.util

import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.function.Consumer

/** The album sheet's Download while the tracks have not arrived: one request (the sheet's own), never a second. */
class DownloadAllStartTest {
    private val events = mutableListOf<String>()
    private val clock = FakeDelayer()
    private var saved: List<Child>? = null

    private fun start() = DownloadAllStart(
        delayer = clock,
        showLoading = { events += "loading" },
        loadSaved = ResumeStart.SavedAlbumLoader { t: Consumer<List<Child>>, none: Runnable ->
            val s = saved
            if (s == null) none.run() else t.accept(s)
        },
        queue = { events += "queue:${it.joinToString(",") { c -> c.id }}" },
        showWaiting = { events += "waiting" },
        showNoSongs = { events += "none:offline=$it" },
    )

    private fun song(n: Int) = Child(id = "s$n")

    @Test
    fun theSheetsAnswerWithinTwoSecondsQueuesAndTheTimerDoesNothing() {
        val d = start().also { it.start(offline = false) }
        d.answered(listOf(song(1), song(2)))
        saved = listOf(song(9))
        clock.fire()

        assertEquals(listOf("loading", "queue:s1,s2"), events)
    }

    @Test
    fun atTwoSecondsSavedTracksAreQueuedAndTheLateAnswerIsIgnored() {
        saved = listOf(song(1), song(2))
        val d = start().also { it.start(offline = false) }
        clock.fire()
        d.answered(listOf(song(1), song(2), song(3)))

        assertEquals(listOf("loading", "queue:s1,s2"), events)
    }

    @Test
    fun atTwoSecondsWithNothingSavedTheTapSaysItWaitsThenTheLateAnswerQueues() {
        val d = start().also { it.start(offline = false) }
        clock.fire()
        assertEquals(listOf("loading", "waiting"), events)

        d.answered(listOf(song(1)))

        assertEquals(listOf("loading", "waiting", "queue:s1"), events)
    }

    @Test
    fun afterTheWaitingMessageAFailureSaysSo() {
        val d = start().also { it.start(offline = false) }
        clock.fire()
        d.answered(emptyList())

        assertEquals(listOf("loading", "waiting", "none:offline=false"), events)
    }

    @Test
    fun offlineReadsThePhonesCopyOnlyAndSendsNothingToWaitFor() {
        saved = listOf(song(1))
        start().start(offline = true)
        saved = null
        start().start(offline = true)

        assertEquals(listOf("queue:s1", "none:offline=true"), events)
        assertEquals(emptyList<Long>(), clock.waits)
    }
}
