package com.gesaracino.cithara.library.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AnswerOrderTest {
    private val order = AnswerOrder()

    @Test fun answersThatComeInTheOrderOfTheReadsAreBothUsed() {
        val first = order.send()
        val second = order.send()
        assertTrue(order.use(first))
        assertTrue(order.use(second))
        assertEquals(second, order.lastUsed)
    }

    @Test fun anOlderAnswerIsNotUsedAfterANewerOne() {
        val first = order.send()
        val second = order.send()
        assertTrue(order.use(second))
        assertFalse(order.use(first))
        assertEquals(second, order.lastUsed)
    }

    @Test fun aNewerReadThatFailedOrIsStillOutDoesNotRefuseTheOlderAnswer() {
        val first = order.send()
        val second = order.send()
        // The newer read brings nothing: it is never asked about.
        assertTrue(order.use(first))
        assertFalse(order.isLast(first))
        assertTrue(order.isLast(second))
    }

    @Test fun aChangeRefusesEveryReadSentBeforeIt() {
        val first = order.send()
        val second = order.send()
        val allowed = order.changed()
        assertTrue(first < allowed && second < allowed)
        assertFalse(order.use(first))
        assertFalse(order.use(second))
        assertFalse(order.isLast(second))
        val after = order.send()
        assertTrue(after >= allowed)
        assertTrue(order.use(after))
    }

    @Test fun aChangeAfterAnAnswerRefusesTheOlderReadStillOut() {
        val first = order.send()
        val second = order.send()
        assertTrue(order.use(first))
        order.changed()
        assertFalse(order.use(second))
    }

    @Test fun severalThreadsGetDifferentNumbersAndNoAnswerOlderThanTheUsedOneGetsIn() {
        val threads = 8
        val each = 500
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val numbers = Collections.synchronizedList(mutableListOf<Long>())
        repeat(threads) {
            pool.execute {
                start.await()
                repeat(each) {
                    val read = order.send()
                    numbers += read
                    order.use(read)
                }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))

        assertEquals(threads * each, numbers.toSet().size)
        assertEquals("the newest answer is the one used", numbers.max(), order.lastUsed)
        assertFalse(order.use(order.lastUsed - 1))
    }
}
