package com.gesaracino.cithara.library

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryRuntimeTest {
    @Test
    fun startRunsEveryStarterOnce() {
        val a = AtomicInteger()
        val b = AtomicInteger()
        LibraryRuntime.start(AtomicBoolean(false), { true }, listOf({ a.incrementAndGet() }, { b.incrementAndGet() }))
        assertEquals(1, a.get())
        assertEquals(1, b.get())
    }

    @Test
    fun startIsIdempotent() {
        val started = AtomicBoolean(false)
        val count = AtomicInteger()
        repeat(3) { LibraryRuntime.start(started, { true }, listOf({ count.incrementAndGet() })) }
        assertEquals(1, count.get())
    }

    @Test
    fun nonMainProcessStartsNothing() {
        val started = AtomicBoolean(false)
        val count = AtomicInteger()
        LibraryRuntime.start(started, { false }, listOf({ count.incrementAndGet() }))
        assertEquals(0, count.get())
        assertFalse(started.get())
    }

    @Test
    fun nonMainProcessDoesNotBlockALaterMainStart() {
        val started = AtomicBoolean(false)
        val count = AtomicInteger()
        LibraryRuntime.start(started, { false }, listOf({ count.incrementAndGet() }))
        LibraryRuntime.start(started, { true }, listOf({ count.incrementAndGet() }))
        assertEquals(1, count.get())
    }

    @Test
    fun aFailingStarterDoesNotStopTheOthers() {
        val count = AtomicInteger()
        LibraryRuntime.start(
            AtomicBoolean(false),
            { true },
            listOf({ throw IllegalStateException("boom") }, { count.incrementAndGet() }),
        )
        assertEquals(1, count.get())
    }

    // ---- SYNC-003: a play flush every time offline mode ends

    @Test
    fun theFirstValueOfTheReconnectCountIsTheBaselineAndRequestsNothing() = runTest {
        val reconnects = MutableStateFlow(7L)
        val flushes = AtomicInteger()
        backgroundScope.launch { LibraryRuntime.flushOnReconnect(reconnects) { flushes.incrementAndGet() } }

        runCurrent()

        assertEquals(0, flushes.get())
    }

    @Test
    fun everyRiseOfTheReconnectCountRequestsAFlush() = runTest {
        val reconnects = MutableStateFlow(0L)
        val flushes = AtomicInteger()
        backgroundScope.launch { LibraryRuntime.flushOnReconnect(reconnects) { flushes.incrementAndGet() } }
        runCurrent()

        reconnects.value = 1L
        runCurrent()
        assertEquals(1, flushes.get())

        reconnects.value = 2L
        runCurrent()
        reconnects.value = 3L
        runCurrent()
        assertEquals(3, flushes.get())
    }

    @Test
    fun aFlushThatThrowsDoesNotEndTheCollector() = runTest {
        val reconnects = MutableStateFlow(0L)
        val flushes = AtomicInteger()
        backgroundScope.launch {
            LibraryRuntime.flushOnReconnect(reconnects) {
                flushes.incrementAndGet()
                if (flushes.get() == 1) throw IllegalStateException("boom")
            }
        }
        runCurrent()

        reconnects.value = 1L
        runCurrent()
        reconnects.value = 2L
        runCurrent()

        assertEquals(2, flushes.get())
    }

    // ---- COR-46: a cleared gateway error delivers, at most once per 5 minutes per server

    @Test
    fun theGatewayFloorLetsTheFirstClearThroughAndHoldsRepeatsForFiveMinutes() {
        val floor = LibraryRuntime.GATEWAY_CLEARED_FLOOR_MILLIS
        assertEquals(5 * 60_000L, floor)
        assertTrue(LibraryRuntime.gatewayDeliveryDue(null, 1_000L))
        assertFalse(LibraryRuntime.gatewayDeliveryDue(1_000L, 1_000L))
        assertFalse(LibraryRuntime.gatewayDeliveryDue(1_000L, 1_000L + floor - 1))
        assertTrue(LibraryRuntime.gatewayDeliveryDue(1_000L, 1_000L + floor))
        // A clock that went back never blocks delivery.
        assertTrue(LibraryRuntime.gatewayDeliveryDue(5_000L, 1_000L))
    }

    @Test
    fun aClearedGatewayErrorOfTheActiveServerDeliversWithAFloorPerServer() = runTest {
        val cleared = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)
        val calls = mutableListOf<String>()
        var now = 10_000L
        var active: String? = "s1"
        backgroundScope.launch {
            LibraryRuntime.deliverOnGatewayCleared(cleared, { active }, { now }) { calls += "deliver@$now" }
        }
        runCurrent()

        cleared.emit("s1")
        runCurrent()
        assertEquals(listOf("deliver@10000"), calls)

        now += 60_000L
        cleared.emit("s1")
        runCurrent()
        assertEquals(1, calls.size)

        // Another server has its own floor, but only the active one delivers.
        cleared.emit("s2")
        runCurrent()
        assertEquals(1, calls.size)
        active = "s2"
        cleared.emit("s2")
        runCurrent()
        assertEquals(2, calls.size)

        now += LibraryRuntime.GATEWAY_CLEARED_FLOOR_MILLIS
        active = "s1"
        cleared.emit("s1")
        runCurrent()
        assertEquals(3, calls.size)
    }

    @Test
    fun aDeliveryThatThrowsDoesNotEndTheGatewayCollector() = runTest {
        val cleared = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)
        val calls = AtomicInteger()
        var now = 0L
        backgroundScope.launch {
            LibraryRuntime.deliverOnGatewayCleared(cleared, { "s1" }, { now }) {
                if (calls.incrementAndGet() == 1) throw IllegalStateException("boom")
            }
        }
        runCurrent()
        cleared.emit("s1")
        runCurrent()
        now += LibraryRuntime.GATEWAY_CLEARED_FLOOR_MILLIS
        cleared.emit("s1")
        runCurrent()
        assertEquals(2, calls.get())
    }

    // ---- OUX-3.06: a reconnect makes retry rows due and flushes likes, then requests work

    @Test
    fun aReconnectMakesRetryRowsDueAndFlushesLikesThenRequestsWork() = runTest {
        val reconnects = MutableStateFlow(0L)
        val calls = mutableListOf<String>()
        backgroundScope.launch {
            LibraryRuntime.flushOnReconnect(reconnects) {
                LibraryRuntime.deliverOnReconnect(
                    activeServer = { "s1" },
                    makeRetryDue = { server, now -> calls += "due:$server:$now"; 2 },
                    requestFavoriteFlush = { calls += "favorites" },
                    requestOutboxWork = { calls += "outbox" },
                    requestPlayFlush = { calls += "plays" },
                    now = { 42L },
                )
            }
        }
        runCurrent()
        assertTrue("baseline requests nothing", calls.isEmpty())

        reconnects.value = 1L
        runCurrent()

        assertEquals(listOf("due:s1:42", "favorites", "outbox", "plays"), calls)
    }

    // ---- OTH-09: the same reconnect lets the waiting downloads go and sends the failed ones again

    @Test
    fun aReconnectRetriesTheDownloadsAfterTheOutboxRequests() = runTest {
        val reconnects = MutableStateFlow(0L)
        val calls = mutableListOf<String>()
        backgroundScope.launch {
            LibraryRuntime.flushOnReconnect(reconnects) {
                LibraryRuntime.deliverOnReconnect(
                    activeServer = { "s1" },
                    makeRetryDue = { _, _ -> calls += "due"; 0 },
                    requestFavoriteFlush = { calls += "favorites" },
                    requestOutboxWork = { calls += "outbox" },
                    requestPlayFlush = { calls += "plays" },
                    retryDownloads = { calls += "downloads" },
                )
            }
        }
        runCurrent()
        assertTrue("baseline retries nothing", calls.isEmpty())

        reconnects.value = 1L
        runCurrent()

        assertEquals(listOf("due", "favorites", "outbox", "plays", "downloads"), calls)
    }

    @Test
    fun aFailureOfTheDownloadRetryIsLoggedAndDoesNotCrashTheReconnect() = runTest {
        val calls = mutableListOf<String>()

        LibraryRuntime.deliverOnReconnect(
            activeServer = { "s1" },
            makeRetryDue = { _, _ -> 0 },
            requestFavoriteFlush = { calls += "favorites" },
            requestOutboxWork = { calls += "outbox" },
            requestPlayFlush = { calls += "plays" },
            retryDownloads = { throw IllegalStateException("boom") },
        )

        assertEquals(listOf("favorites", "outbox", "plays"), calls)
    }

    @Test
    fun withoutAnActiveServerOrWhenMakingRowsDueFailsTheRequestsStillGoOut() = runTest {
        val calls = mutableListOf<String>()
        LibraryRuntime.deliverOnReconnect(
            activeServer = { null },
            makeRetryDue = { _, _ -> calls += "due"; 0 },
            requestFavoriteFlush = { calls += "favorites" },
            requestOutboxWork = { calls += "outbox" },
            requestPlayFlush = { calls += "plays" },
        )
        assertEquals(listOf("favorites", "outbox", "plays"), calls)

        calls.clear()
        LibraryRuntime.deliverOnReconnect(
            activeServer = { "s1" },
            makeRetryDue = { _, _ -> throw IllegalStateException("boom") },
            requestFavoriteFlush = { calls += "favorites" },
            requestOutboxWork = { calls += "outbox" },
            requestPlayFlush = { calls += "plays" },
        )
        assertEquals(listOf("favorites", "outbox", "plays"), calls)
    }

    @Test
    fun processNameMatchingThePackageIsMain() {
        assertTrue(LibraryRuntime.isMainProcess("com.gesaracino.cithara", "com.gesaracino.cithara"))
    }

    @Test
    fun errorActivityProcessIsNotMain() {
        assertFalse(LibraryRuntime.isMainProcess("com.gesaracino.cithara:error_activity", "com.gesaracino.cithara"))
    }

    @Test
    fun unknownProcessNameIsTreatedAsMain() {
        assertTrue(LibraryRuntime.isMainProcess(null, "com.gesaracino.cithara"))
        assertTrue(LibraryRuntime.isMainProcess("", "com.gesaracino.cithara"))
    }

    @Test
    fun cmdlineIsTrimmedOfTrailingNulsAndWhitespace() {
        val bytes = "com.gesaracino.cithara\u0000\u0000 \n".toByteArray()
        assertEquals("com.gesaracino.cithara", LibraryRuntime.parseCmdline(bytes))
        assertEquals("com.gesaracino.cithara:error_activity", LibraryRuntime.parseCmdline("com.gesaracino.cithara:error_activity\u0000".toByteArray()))
    }
}
