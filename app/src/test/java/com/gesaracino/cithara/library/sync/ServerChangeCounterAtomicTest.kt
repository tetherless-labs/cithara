package com.gesaracino.cithara.library.sync

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ServerChangeCounterAtomicTest {
    @Test fun commitAndChangeAreOrderedPerServer() {
        val counter = ServerChangeCounter()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val changed = CountDownLatch(1)
        val row = java.util.concurrent.atomic.AtomicReference<String>()
        val otherChanged = CountDownLatch(1)
        val commit = thread {
            assertTrue(counter.commitIfCurrent("a", 0, Runnable {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                row.set("old")
            }))
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val change = thread { counter.changed("a"); changed.countDown() }
        val other = thread { counter.changed("b"); otherChanged.countDown() }
        try {
            assertTrue(otherChanged.await(5, TimeUnit.SECONDS))
            val delivered = CountDownLatch(1)
            val callback = thread { counter.deliverIfCurrent("a", 0, Runnable {}); delivered.countDown() }
            assertTrue("result delivery must not wait for the transaction", delivered.await(1, TimeUnit.SECONDS))
            callback.join(1000)
            assertFalse(changed.await(100, TimeUnit.MILLISECONDS))
        } finally { release.countDown() }
        commit.join(5000); change.join(5000); other.join(5000)
        assertEquals(0L, changed.count)
        assertFalse(counter.commitIfCurrent("a", 0, Runnable { fail("stale commit") }))
        assertTrue(counter.commitIfCurrent("a", counter.current("a"), Runnable { row.set("new") }))
        assertEquals("new", row.get())
        assertFalse(counter.deliverIfCurrent("a", 0, Runnable { fail("stale delivery") }))
    }
    @Test fun reentrantChangePublishesAfterCommit() {
        val counter = ServerChangeCounter()
        assertTrue(counter.commitIfCurrent("a", 0, Runnable {
            counter.changed("a")
            assertEquals(1L, counter.current("a"))
            assertFalse(counter.counts.value.containsKey("a"))
        }))
        assertEquals(1L, counter.current("a"))
    }
    @Test fun deliveryCompletesBeforeConcurrentChangePublishes() {
        val counter = ServerChangeCounter()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val changed = CountDownLatch(1)
        val delivery = thread {
            assertTrue(counter.deliverIfCurrent("a", 0, Runnable {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                assertFalse(counter.counts.value.containsKey("a"))
            }))
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val change = thread { counter.changed("a"); changed.countDown() }
        try { assertFalse(changed.await(100, TimeUnit.MILLISECONDS)) } finally { release.countDown() }
        delivery.join(5000); change.join(5000)
        assertTrue(counter.counts.value.containsKey("a"))
        assertFalse(counter.deliverIfCurrent("a", 0, Runnable { fail("stale delivery") }))
    }

    @Test fun reentrantDeliveryChangeDoesNotDeadlock() {
        val counter = ServerChangeCounter()
        assertTrue(counter.deliverIfCurrent("a", 0, Runnable {
            counter.changed("a")
            assertFalse(counter.counts.value.containsKey("a"))
        }))
        assertTrue(counter.current("a") > 0)
    }

}
