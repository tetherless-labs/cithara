package com.gesaracino.cithara.service

import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * FU-84: Ampache replaces the list of a save within 2 s of the previous one but keeps no current
 * song, so the saves of the play queue are debounced: a burst gives one save, after the quiet time,
 * with the position at send time, and a stop flushes the pending one.
 */
@RunWith(AndroidJUnit4::class)
class QueueSaveSchedulerTest {
    private val looper = Looper.getMainLooper()
    private var syncing = true
    private var played = true
    private var alive = true
    private var position = 0L
    private var playing = false
    private val saved = mutableListOf<Long>()

    private lateinit var scheduler: QueueSaveScheduler

    private fun scheduler(): QueueSaveScheduler {
        scheduler = QueueSaveScheduler(
            handler = Handler(looper),
            canSave = { alive && syncing && played },
            save = { saved += position },
            // The service's periodic save while playing.
            afterTimerSave = { if (playing) scheduler.schedule(PERIODIC_MS) },
        )
        return scheduler
    }

    private fun advance(ms: Long) = shadowOf(looper).idleFor(Duration.ofMillis(ms))

    @Test
    fun aBurstOfPlayStateChangesWithinTwoSecondsSendsOneSaveWithTheLastPosition() {
        val s = scheduler()
        // A stream that rebuffers: not playing, playing, not playing, about once a second.
        position = 1_000
        s.schedule(QUIET_MS)
        advance(1_000)
        position = 2_000
        s.schedule(QUIET_MS)
        advance(1_000)
        position = 3_000
        s.schedule(QUIET_MS)
        advance(QUIET_MS - 1)
        assertTrue("nothing is sent while the state keeps changing", saved.isEmpty())

        position = 7_500 // the position is read at send time
        advance(1)

        assertEquals(listOf(7_500L), saved)
        assertFalse(s.isPending)
    }

    @Test
    fun aSinglePauseSendsOneSaveAfterTheQuietTime() {
        val s = scheduler()
        position = 42_000
        s.schedule(QUIET_MS)
        assertTrue(s.isPending)

        advance(QUIET_MS - 1)
        assertTrue(saved.isEmpty())
        advance(1)
        advance(60_000)

        assertEquals(listOf(42_000L), saved)
        assertFalse(s.isPending)
    }

    @Test
    fun theQuietTimeIsLongerThanAmpachesTwoSecondWindow() {
        assertTrue(QUIET_MS > 2_000L)
        val source = File(root(), "src/main/java/com/gesaracino/cithara/service/BaseMediaService.kt").readText()
        assertTrue(Regex("""QUEUE_SAVE_QUIET_MS\s*=\s*3000L""").containsMatchIn(source))
    }

    @Test
    fun aPendingSaveIsSentOnFlushWithTheCurrentPositionAndNotAgainLater() {
        val s = scheduler()
        position = 10_000
        s.schedule(QUIET_MS)
        advance(500)
        position = 10_500

        s.flush()

        assertEquals(listOf(10_500L), saved)
        assertFalse(s.isPending)
        advance(60_000)
        assertEquals("the timer was cancelled by the flush", 1, saved.size)
    }

    @Test
    fun flushWithNothingPendingSendsNothing() {
        scheduler().flush()
        assertTrue(saved.isEmpty())
    }

    @Test
    fun flushAfterTheSaveWasAlreadySentSendsNothingMore() {
        val s = scheduler()
        s.schedule(QUIET_MS)
        advance(QUIET_MS)
        assertEquals(1, saved.size)

        s.flush()

        assertEquals(1, saved.size)
    }

    @Test
    fun nothingIsSavedOrFlushedWhileSyncingIsOff() {
        syncing = false
        val s = scheduler()

        s.schedule(QUIET_MS)
        assertFalse(s.isPending)
        advance(60_000)
        s.flush()

        assertTrue(saved.isEmpty())
    }

    @Test
    fun switchingSyncingOffWhileASaveIsPendingStopsItEvenOnFlush() {
        val s = scheduler()
        s.schedule(QUIET_MS)
        syncing = false

        s.flush()
        advance(60_000)

        assertTrue(saved.isEmpty())
    }

    @Test
    fun nothingIsSavedBeforeSomethingPlayedSinceTheRestore() {
        played = false
        val s = scheduler()

        s.schedule(QUIET_MS)
        advance(60_000)

        assertTrue(saved.isEmpty())
    }

    @Test
    fun aDestroyedServiceSendsNothing() {
        val s = scheduler()
        s.schedule(QUIET_MS)
        alive = false

        advance(60_000)

        assertTrue(saved.isEmpty())
    }

    @Test
    fun cancelDropsThePendingSave() {
        val s = scheduler()
        s.schedule(QUIET_MS)

        s.cancel()
        advance(60_000)
        s.flush()

        assertTrue(saved.isEmpty())
        assertFalse(s.isPending)
    }

    @Test
    fun whilePlayingTheTimerSaveRepeatsEveryPeriodAndAFlushDoesNotReschedule() {
        val s = scheduler()
        playing = true
        s.schedule(DEBOUNCE_MS)
        advance(DEBOUNCE_MS)
        assertEquals(1, saved.size)
        advance(PERIODIC_MS)
        assertEquals(2, saved.size)

        // A stop while a periodic save is pending: sent once, nothing scheduled afterwards.
        s.flush()
        assertEquals(3, saved.size)
        advance(5 * PERIODIC_MS)
        assertEquals(3, saved.size)
    }

    @Test
    fun theSecondRequestOfAPausePlayPauseSequenceReplacesTheFirst() {
        val s = scheduler()
        s.schedule(QUIET_MS) // pause
        advance(1_000)
        s.schedule(DEBOUNCE_MS) // play: the queue sync debounce
        advance(DEBOUNCE_MS - 1)
        assertTrue(saved.isEmpty())
        advance(1)

        assertEquals(1, saved.size)
    }

    @Test
    fun theServiceSendsThePauseSaveOnlyThroughTheDebounceAndFlushesOnDestroy() {
        val source = File(root(), "src/main/java/com/gesaracino/cithara/service/BaseMediaService.kt").readText()
        val pause = body(source, "override fun onIsPlayingChanged(")
        assertFalse("the pause no longer saves at once", pause.contains("savePlayQueueToServer"))
        assertTrue(pause.contains("queueSaves.schedule(QUEUE_SAVE_QUIET_MS)"))
        // The only direct save is the one the debounce calls.
        assertEquals(1, Regex("""savePlayQueueToServer\(""").findAll(source).count())

        val destroy = body(source, "override fun onDestroy()")
        assertTrue(destroy.substringBefore("serviceDestroyed = true").contains("queueSaves.flush()"))
        assertTrue(destroy.contains("queueSaves.cancel()"))
        assertTrue(
            "the resume point stays immediate",
            pause.contains("saveResumePoint(") &&
                body(source, "private fun saveResumePoint(").contains("MediaManager.setResumePoint("),
        )
    }

    private fun root(): File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    /** The body of a method, from its signature to the matching closing brace. */
    private fun body(source: String, signature: String): String {
        val start = source.indexOf(signature)
        assertTrue("$signature not found", start >= 0)
        val open = source.indexOf('{', source.indexOf(')', start))
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return source.substring(open, i + 1)
            }
        }
        error("unbalanced braces after $signature")
    }

    private companion object {
        const val QUIET_MS = 3_000L
        const val DEBOUNCE_MS = 2_000L
        const val PERIODIC_MS = 30_000L
    }
}
