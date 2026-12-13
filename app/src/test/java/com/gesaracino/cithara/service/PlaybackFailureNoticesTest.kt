package com.gesaracino.cithara.service

import com.gesaracino.cithara.util.PlaybackFailureReason
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class PlaybackFailureNoticesTest {
    @Before
    @After
    fun reset() = PlaybackFailureNotices.resetForTest()

    @Test
    fun noNoticeAtFirst() {
        assertNull(PlaybackFailureNotices.current.value)
        assertNull(PlaybackFailureNotices.currentValue())
    }

    @Test
    fun reportPublishesTheNoticeWithAnIncreasingId() {
        val first = PlaybackFailureNotices.report("s1", PlaybackFailureReason.NO_CONNECTION, null)
        assertEquals(first, PlaybackFailureNotices.current.value)
        assertEquals(first, PlaybackFailureNotices.currentValue())
        assertEquals("s1", first.mediaId)
        assertEquals(PlaybackFailureReason.NO_CONNECTION, first.reason)

        val second = PlaybackFailureNotices.report("s1", PlaybackFailureReason.SERVER_ERROR, 30)
        assertTrue(second.id > first.id)
        assertEquals(30, PlaybackFailureNotices.currentValue()?.subsonicCode)
    }

    @Test
    fun theSameFailureReportedTwiceIsTwoNotices() {
        val a = PlaybackFailureNotices.report("s1", PlaybackFailureReason.SERVER_STOPPED, null)
        val b = PlaybackFailureNotices.report("s1", PlaybackFailureReason.SERVER_STOPPED, null)
        assertNotEquals(a.id, b.id)
        assertNotEquals(a, b)
    }

    @Test
    fun clearWithdrawsTheNotice() {
        PlaybackFailureNotices.report(null, PlaybackFailureReason.OTHER, null)
        PlaybackFailureNotices.clear()
        assertNull(PlaybackFailureNotices.current.value)
        PlaybackFailureNotices.clear()
        assertNull(PlaybackFailureNotices.currentValue())
    }

    @Test
    fun markShownIsTrueOnlyTheFirstTimePerId() {
        val a = PlaybackFailureNotices.report("s1", PlaybackFailureReason.NO_CONNECTION, null)
        assertTrue(PlaybackFailureNotices.markShown(a.id))
        assertFalse(PlaybackFailureNotices.markShown(a.id))
        val b = PlaybackFailureNotices.report("s1", PlaybackFailureReason.NO_CONNECTION, null)
        assertTrue(PlaybackFailureNotices.markShown(b.id))
    }

    @Test
    fun markShownIsTrueForOneOfManyThreads() {
        val id = PlaybackFailureNotices.report("s1", PlaybackFailureReason.NO_CONNECTION, null).id
        val winners = AtomicInteger()
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val done = CountDownLatch(8)
        repeat(8) {
            pool.execute {
                start.await()
                if (PlaybackFailureNotices.markShown(id)) winners.incrementAndGet()
                done.countDown()
            }
        }
        start.countDown()
        done.await()
        pool.shutdown()
        assertEquals(1, winners.get())
    }
}
