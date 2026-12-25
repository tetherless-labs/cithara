package com.gesaracino.cithara.library.favorites

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.dao.FavoriteDao
import com.gesaracino.cithara.interfaces.StarCallback
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class FavoriteOutboxProcessorTest {
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private class FakeFavoriteDao(rows: List<Favorite> = emptyList()) : FavoriteDao {
        override fun markRefused(serverId: String, timestamp: Long, code: String): Int = 0
        override fun clearRefusal(serverId: String, timestamp: Long): Int = 0
        override fun maxTimestamp(): Long = getAll().maxOfOrNull { it.timestamp } ?: 0L
        val rows = rows.toMutableList()
        var reads = 0
        val readsFor = mutableListOf<String>()

        override fun getAll(): List<Favorite> = rows.toList()

        override fun getForServer(serverId: String): List<Favorite> {
            reads++
            readsFor += serverId
            return rows.filter { it.serverId == serverId }.sortedBy { it.timestamp }
        }

        override fun insert(favorite: Favorite) {
            rows += favorite
        }

        override fun delete(favorite: Favorite) {
            rows.removeAll { it.timestamp == favorite.timestamp }
        }

        override fun deleteAll() {
            rows.clear()
        }

        fun timestamps() = rows.map { it.timestamp }.sorted()
    }

    /** Records every request. By default it answers at once with [answer]; [hold] keeps the callbacks instead. */
    private class FakeSender : FavoriteSender {
        data class Call(val action: String, val id: String)

        val calls = mutableListOf<Call>()
        val held = mutableListOf<StarCallback>()
        var hold = false
        var neverAnswer = false

        /** What the next answers are, by item id. Anything missing answers `success`. */
        val answers = mutableMapOf<String, String>()
        var onSend: (Call) -> Unit = {}

        /**
         * SYNC-001: the classified answer to a request, like `FavoriteRepository` gives it. A request
         * for which it returns `null` is answered through [answers] as before.
         */
        var outcome: (Call) -> ApiOutcome? = { null }

        override fun star(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) =
            record("star", id, albumId, artistId, starCallback)

        override fun unstar(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) =
            record("unstar", id, albumId, artistId, starCallback)

        private fun record(action: String, id: String?, albumId: String?, artistId: String?, cb: StarCallback) {
            val item = id ?: albumId ?: artistId ?: error("no id")
            val call = Call(action, item)
            calls += call
            onSend(call)
            if (neverAnswer) return
            if (hold) {
                held += cb
                return
            }
            val classified = outcome(call)
            if (classified != null) {
                (cb as StarOutcomeCallback).onOutcome(classified)
                return
            }
            answer(cb, answers[item] ?: "success")
        }

        fun answer(cb: StarCallback, result: String) = when (result) {
            "success" -> cb.onSuccess()
            "refused" -> cb.onRefused()
            else -> cb.onError()
        }
    }

    private inner class Harness(
        testScope: TestScope,
        rows: List<Favorite> = emptyList(),
        active: String? = "A",
        answerTimeoutMillis: Long = 60_000L,
    ) {
        val dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScope.testScheduler)
        val dao = FakeFavoriteDao(rows)
        val sender = FakeSender()
        val activeServer = MutableStateFlow(active)
        var flushed = 0

        /** Offline mode, as `OfflineMode.current()` reports it. */
        var offline = false

        /** The clock of the retry delays, in milliseconds. A test moves it by hand. */
        var now = 1_000L
        val scope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val processor = FavoriteOutboxProcessor(
            favoriteDao = dao,
            sender = sender,
            coordinator = SyncCoordinator(CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }),
            onFlushed = { flushed++ },
            activeServerId = activeServer,
            scope = scope,
            dispatchers = object : DispatcherProvider {
                override val main = dispatcher
                override val default = dispatcher
                override val io = dispatcher
            },
            answerTimeoutMillis = answerTimeoutMillis,
            nowMillis = { now },
            isOffline = { offline },
            onFlushEnded = { ended += it },
            onStarConfirmed = { server, row ->
                confirmed += server to row.itemKey()
                requestsSentWhenConfirmed += sender.calls.size
                rowsLeftWhenConfirmed += dao.timestamps().size
            },
        )

        /** How many requests had been sent, and how many rows were left, each time the download hook ran. */
        val requestsSentWhenConfirmed = mutableListOf<Int>()
        val rowsLeftWhenConfirmed = mutableListOf<Int>()

        /** The (server, item) pairs whose star the server confirmed, as the download hook saw them. */
        val confirmed = mutableListOf<Pair<String, String>>()

        /** The servers a flush ended for (the wake-up is worked out again at each). */
        val ended = mutableListOf<String>()
    }

    private fun fav(timestamp: Long, song: String? = null, album: String? = null, artist: String? = null,
                    toStar: Boolean = true, server: String? = "A") =
        Favorite(timestamp, song, album, artist, toStar, server)

    @Test
    fun aConfirmedAlbumAndArtistStarStartTheDownloadHookOnceEach() = runTest {
        val h = Harness(this, listOf(fav(1, album = "al"), fav(2, artist = "ar"), fav(3, song = "so")))

        h.processor.flush()

        assertEquals(listOf("A" to "album:al", "A" to "artist:ar"), h.confirmed)
    }

    @Test
    fun twoConfirmedAlbumStarsStartTheDownloadHookForBothOnlyAfterBothRowsWereProcessed() = runTest {
        val h = Harness(this, listOf(fav(1, album = "one"), fav(2, album = "two")))

        h.processor.flush()

        assertEquals(listOf("A" to "album:one", "A" to "album:two"), h.confirmed)
        // Both requests were sent and both rows removed before the first hook call, so no later
        // confirmation of the pass can move the favourite version under a lookup the hook started.
        assertEquals(listOf(2, 2), h.requestsSentWhenConfirmed)
        assertEquals(listOf(0, 0), h.rowsLeftWhenConfirmed)
    }

    @Test
    fun anUnstarARefusedStarAndAFailedStarDoNotStartTheDownloadHook() = runTest {
        val h = Harness(
            this,
            listOf(fav(1, album = "off", toStar = false), fav(2, artist = "gone"), fav(3, album = "fail")),
        )
        h.sender.answers["gone"] = "refused"
        h.sender.answers["fail"] = "error"

        h.processor.flush()

        assertTrue(h.confirmed.isEmpty())
    }

    @Test
    fun aStarConfirmedAfterTheActiveServerChangedDoesNotStartTheDownloadHook() = runTest {
        val h = Harness(this, listOf(fav(1, album = "al")))
        h.sender.onSend = { h.activeServer.value = "B" }

        h.processor.flush()

        assertTrue(h.confirmed.isEmpty())
    }

    @Test
    fun sendsOnlyTheActiveServersRowsAndRetainsUnscopedLegacyRows() = runTest {
        val h = Harness(
            this,
            listOf(
                fav(1, song = "mine"),
                fav(2, song = "other", server = "B"),
                fav(3, album = "legacy", server = null),
                fav(4, artist = "ar", toStar = false),
            ),
        )

        val outcome = h.processor.flush()

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(
            listOf(
                FakeSender.Call("star", "mine"),
                FakeSender.Call("unstar", "ar"),
            ),
            h.sender.calls,
        )
        assertEquals(listOf("A"), h.dao.readsFor)
        // Neither the other server's row nor the unscoped legacy row may be sent or deleted.
        assertEquals(listOf(2L, 3L), h.dao.timestamps())
    }

    @Test
    fun theNewestRowPerItemWinsAndOlderRowsAreDeleted() = runTest {
        val h = Harness(
            this,
            listOf(
                fav(1, song = "s", toStar = true),
                fav(2, song = "s", toStar = false),
                fav(3, song = "s", toStar = true),
                fav(4, album = "s", toStar = false), // another kind of item with the same id
            ),
        )

        h.processor.flush()

        assertEquals(listOf(FakeSender.Call("star", "s"), FakeSender.Call("unstar", "s")), h.sender.calls)
        assertEquals(emptyList<Long>(), h.dao.timestamps())
    }

    @Test
    fun olderRowsAreDeletedEvenWhenTheNewestStaysQueued() = runTest {
        val h = Harness(this, listOf(fav(1, song = "s", toStar = true), fav(2, song = "s", toStar = false)))
        h.sender.answers["s"] = "error"

        val outcome = h.processor.flush()

        assertEquals(SyncOutcome.Failed(RemoteError.Network), outcome)
        assertEquals(listOf(FakeSender.Call("unstar", "s")), h.sender.calls)
        assertEquals(listOf(2L), h.dao.timestamps())
    }

    @Test
    fun aRefusedRowIsDeleted() = runTest {
        val h = Harness(this, listOf(fav(1, song = "s")))
        h.sender.answers["s"] = "refused"

        assertEquals(SyncOutcome.Success, h.processor.flush())

        assertEquals(emptyList<Long>(), h.dao.timestamps())
        assertEquals(1, h.flushed)
    }

    @Test
    fun anErrorKeepsTheRowAndDoesNotReportAChange() = runTest {
        val h = Harness(this, listOf(fav(1, song = "ok"), fav(2, song = "bad")))
        h.sender.answers["bad"] = "error"

        val outcome = h.processor.flush()

        assertEquals(SyncOutcome.Failed(RemoteError.Network), outcome)
        assertEquals(listOf(2L), h.dao.timestamps())
        // The accepted row did change something.
        assertEquals(1, h.flushed)
    }

    @Test
    fun onFlushedIsNotCalledWhenNothingChanged() = runTest {
        val allFail = Harness(this, listOf(fav(1, song = "a"), fav(2, song = "b")))
        allFail.sender.answers["a"] = "error"
        allFail.sender.answers["b"] = "error"
        allFail.processor.flush()
        assertEquals(0, allFail.flushed)

        val empty = Harness(this)
        assertEquals(SyncOutcome.Skipped("empty"), empty.processor.flush())
        assertEquals(0, empty.flushed)

        val onlyOtherServer = Harness(this, listOf(fav(1, song = "a", server = "B")))
        onlyOtherServer.processor.flush()
        assertEquals(0, onlyOtherServer.flushed)
        assertTrue(onlyOtherServer.sender.calls.isEmpty())
    }

    @Test
    fun onFlushedIsCalledOnceWhenSomethingChanged() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a"), fav(2, song = "b"), fav(3, song = "c")))

        h.processor.flush()

        assertEquals(1, h.flushed)
    }

    @Test
    fun noActiveServerSendsAndReadsNothing() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a", server = null)), active = null)

        assertEquals(SyncOutcome.Skipped("no-server"), h.processor.flush())

        assertTrue(h.sender.calls.isEmpty())
        assertEquals(0, h.dao.reads)
        assertEquals(listOf(1L), h.dao.timestamps())
        assertEquals(0, h.flushed)
    }

    @Test
    fun aServerSwitchDuringTheFlushStopsSendingFurtherRows() = runTest {
        val h = Harness(this, listOf(fav(1, song = "first"), fav(2, song = "second"), fav(3, song = "third")))
        h.sender.onSend = { h.activeServer.value = "B" }

        val outcome = h.processor.flush()

        assertEquals(SyncOutcome.Skipped("server-changed"), outcome)
        assertEquals(listOf(FakeSender.Call("star", "first")), h.sender.calls)
        // The row that was sent and answered is deleted, the rest is left for the next flush.
        assertEquals(listOf(2L, 3L), h.dao.timestamps())
    }

    @Test
    fun concurrentFlushesShareOnePass() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        h.sender.hold = true

        val first = async { h.processor.flush() }
        val second = async { h.processor.flush() }
        runCurrent()
        assertEquals(1, h.sender.calls.size)
        assertEquals(1, h.dao.reads)
        assertTrue(first.isActive && second.isActive)

        h.sender.answer(h.sender.held.single(), "success")
        advanceUntilIdle()

        assertEquals(SyncOutcome.Success, first.await())
        assertEquals(SyncOutcome.Success, second.await())
        assertEquals(1, h.sender.calls.size)
        assertEquals(1, h.dao.reads)
        assertEquals(1, h.flushed)
        assertEquals(emptyList<Long>(), h.dao.timestamps())
    }

    @Test
    fun aFlushAfterTheFirstPassFinishedStartsANewPass() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        h.sender.answers["a"] = "error"

        h.processor.flush()
        h.processor.flush()

        assertEquals(2, h.sender.calls.size)
        assertEquals(2, h.dao.reads)
    }

    @Test
    fun aRequestThatIsNeverAnsweredIsKeptAfterTheTimeout() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")), answerTimeoutMillis = 5_000L)
        h.sender.neverAnswer = true

        val result = async { h.processor.flush() }
        runCurrent()
        assertTrue(result.isActive)
        advanceUntilIdle()

        assertEquals(SyncOutcome.Failed(RemoteError.Network), result.await())
        assertEquals(listOf(1L), h.dao.timestamps())
        assertEquals(0, h.flushed)
    }

    @Test
    fun requestFlushReturnsAtOnceAndRunsInTheScope() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))

        h.processor.requestFlush()
        assertTrue(h.sender.calls.isEmpty())
        advanceUntilIdle()

        assertEquals(listOf(FakeSender.Call("star", "a")), h.sender.calls)
        assertEquals(1, h.flushed)
    }

    // ---- SYNC-001 (F-10, SUB-ERR-001): the answer's meaning decides what happens to a row ----

    private fun answerAll(h: Harness, outcome: ApiOutcome) {
        h.sender.outcome = { outcome }
    }

    // ---- OUX-3.06: delivery follows connectivity

    @Test
    fun aFlushWhileOfflineSendsNothing() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        h.offline = true

        assertEquals(SyncOutcome.Skipped("offline"), h.processor.flush())

        assertEquals(0, h.sender.calls.size)
        assertEquals(listOf(1L), h.dao.timestamps())
    }

    @Test
    fun eightNetworkFailuresWhileOfflineAreNotCountedAndTheNextFlushSendsAndDeletesTheRow() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        // The server goes out of reach while each request is in flight: offline mode is on when the failure arrives.
        answerAll(h, ApiOutcome.Network(IOException()))
        h.sender.onSend = { h.offline = true }
        repeat(8) { pass ->
            val outcome = h.processor.flush()
            assertEquals("pass $pass", SyncOutcome.Failed(RemoteError.Network), outcome)
            h.offline = false
            h.now += FavoriteOutcomePolicy.MAX_DELAY_MILLIS
        }
        assertEquals(8, h.sender.calls.size)

        h.sender.onSend = {}
        answerAll(h, ApiOutcome.Ok)
        assertEquals(SyncOutcome.Success, h.processor.flush())

        assertEquals(9, h.sender.calls.size)
        assertEquals(emptyList<Long>(), h.dao.timestamps())
    }

    @Test
    fun aFailedLikeHasAWakeUpDelayUntilItUsesUpItsAttemptsAndOnlyForItsServer() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        assertEquals("nothing failed yet", null, h.processor.nextRetryInMillis("A"))
        answerAll(h, ApiOutcome.Http(502))

        h.processor.flush()
        assertEquals(listOf("A"), h.ended)
        assertEquals("the first backoff is 30 s", FavoriteOutcomePolicy.BASE_DELAY_MILLIS, h.processor.nextRetryInMillis("A"))
        assertEquals("another server's wake-up is not this one's", null, h.processor.nextRetryInMillis("B"))

        h.now += 10_000L
        assertEquals(20_000L, h.processor.nextRetryInMillis("A"))
        h.now += FavoriteOutcomePolicy.MAX_DELAY_MILLIS
        assertEquals("a delay that has passed is not a time to wait for (no 0 ms wake-up)", null, h.processor.nextRetryInMillis("A"))

        repeat(7) {
            h.processor.flush()
            h.now += FavoriteOutcomePolicy.MAX_DELAY_MILLIS
        }
        assertEquals("eight answers used up the row: it waits for a reconnect, not for a wake-up", null, h.processor.nextRetryInMillis("A"))

        h.processor.onReconnect()
        assertEquals("a reconnect starts the budget again", null, h.processor.nextRetryInMillis("A"))
    }

    @Test
    fun aDiscardedLikeLeavesNoWakeUp() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Http(502))
        h.processor.flush()
        assertEquals(FavoriteOutcomePolicy.BASE_DELAY_MILLIS, h.processor.nextRetryInMillis("A"))

        h.dao.delete(fav(1, song = "a")) // Discard in the waiting list: the row goes, the state would stay
        h.processor.forgetRowsWithoutRow("A")

        assertEquals("a state outliving its row schedules nothing", null, h.processor.nextRetryInMillis("A"))
    }

    @Test
    fun aPassForgetsTheStateOfARowThatIsGone() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Http(502))
        h.processor.flush()
        h.dao.delete(fav(1, song = "a"))

        h.processor.flush()

        assertEquals(null, h.processor.nextRetryInMillis("A"))
    }

    @Test
    fun anAnswerThatIsNotCountedLeavesNoTimeToWakeFor() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.WrongCredentials)

        h.processor.flush()
        h.now += FavoriteOutcomePolicy.MAX_DELAY_MILLIS

        assertEquals(null, h.processor.nextRetryInMillis("A"))
    }

    @Test
    fun aWakeUpThatFoundTheServerSilentMovesTheLikeOnAndItStopsAtTheCap() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Http(502))
        h.processor.flush()
        assertEquals(FavoriteOutcomePolicy.BASE_DELAY_MILLIS, h.processor.nextRetryInMillis("A"))

        var wakeUps = 0
        while (true) {
            val next = h.processor.nextRetryInMillis("A") ?: break
            assertTrue("never at or before now", next > 0L)
            h.now += next
            h.processor.postponeUnanswered("A")
            wakeUps++
            assertTrue("bounded", wakeUps < 20)
        }

        assertEquals("one attempt was spent by the flush, seven by silent wake-ups", 7, wakeUps)
        assertEquals("nothing was sent by the silent wake-ups", 1, h.sender.calls.size)
        assertEquals(listOf(1L), h.dao.timestamps())
    }

    @Test
    fun writesAnswered502WhilePingsAnswer200StopAfterEightAttemptsEvenThoughEveryWakeUpClearsTheGatewayError() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Http(502))
        h.processor.flush()

        var cycles = 0
        while (h.processor.nextRetryInMillis("A") != null) {
            h.now += h.processor.nextRetryInMillis("A")!!
            // The wake-up's ping got a 200: the cleared gateway error delivers (COR-46) without the reconnect's reset.
            h.processor.onGatewayCleared()
            advanceUntilIdle()
            assertTrue("bounded", ++cycles < 20)
        }

        assertEquals("the like was sent 8 times and then left alone", 8, h.sender.calls.size)
        assertEquals(null, h.processor.nextRetryInMillis("A"))
        assertEquals(SyncOutcome.Skipped("retry-limit"), h.processor.flush())
        assertEquals(listOf(1L), h.dao.timestamps())
    }

    @Test
    fun aClearedGatewayErrorSendsAnExhaustedLikeOnceAndKeepsItsCountSoNoWakeUpOpens() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Http(502))
        repeat(8) {
            h.processor.flush()
            h.now += FavoriteOutcomePolicy.MAX_DELAY_MILLIS
        }
        assertEquals(8, h.sender.calls.size)
        assertEquals(SyncOutcome.Skipped("retry-limit"), h.processor.flush())

        h.processor.onGatewayCleared()
        advanceUntilIdle()

        assertEquals("sent once more", 9, h.sender.calls.size)
        assertEquals("the count is kept: no wake-up", null, h.processor.nextRetryInMillis("A"))
        assertEquals("and a plain flush is held back again", SyncOutcome.Skipped("retry-limit"), h.processor.flush())
        assertEquals(9, h.sender.calls.size)
    }

    @Test
    fun aClearedGatewayErrorDeletesAnExhaustedLikeTheServerNowAccepts() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Http(502))
        repeat(8) {
            h.processor.flush()
            h.now += FavoriteOutcomePolicy.MAX_DELAY_MILLIS
        }

        answerAll(h, ApiOutcome.Ok)
        h.processor.onGatewayCleared()
        advanceUntilIdle()

        assertEquals(emptyList<Long>(), h.dao.timestamps())
    }

    @Test
    fun aClearedGatewayErrorSendsALikeBelowItsCapAtOnceAndCountsItsNextFailure() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Http(502))
        h.processor.flush()
        assertEquals(1, h.sender.calls.size)

        h.processor.onGatewayCleared()
        advanceUntilIdle()

        assertEquals("due at once, without waiting for its delay", 2, h.sender.calls.size)
        assertEquals(FavoriteOutcomePolicy.delayMillis(2), h.processor.nextRetryInMillis("A"))
    }

    @Test
    fun aFlushThatSentNothingBecauseTheAppIsOfflineEndsNoWakeUp() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        h.offline = true

        h.processor.flush()

        assertEquals(emptyList<String>(), h.ended)
        assertEquals(null, h.processor.nextRetryInMillis("A"))
    }

    @Test
    fun aReconnectResetsTheBudgetOfARowGivenUpOnAndTheNextFlushSendsAndDeletesIt() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Network(IOException()))
        repeat(8) {
            h.processor.flush()
            h.now += FavoriteOutcomePolicy.MAX_DELAY_MILLIS
        }
        assertEquals(SyncOutcome.Skipped("retry-limit"), h.processor.flush())
        assertEquals(8, h.sender.calls.size)

        answerAll(h, ApiOutcome.Ok)
        h.processor.onReconnect()
        advanceUntilIdle()

        assertEquals("the reconnect flush sent it", 9, h.sender.calls.size)
        assertEquals(emptyList<Long>(), h.dao.timestamps())
    }

    @Test
    fun error70DeletesTheRow() = runTest {
        val h = Harness(this, listOf(fav(1, song = "gone")))
        answerAll(h, ApiOutcome.NotFound)

        assertEquals(SyncOutcome.Success, h.processor.flush())

        assertEquals(emptyList<Long>(), h.dao.timestamps())
        assertEquals(1, h.flushed)
    }

    @Test
    fun anAcceptedRowIsDeleted() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Ok)

        assertEquals(SyncOutcome.Success, h.processor.flush())

        assertEquals(emptyList<Long>(), h.dao.timestamps())
    }

    @Test
    fun plainError0KeepsTheRow() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.ServerError(0, "Something went wrong"))

        val outcome = h.processor.flush()

        assertEquals(listOf(1L), h.dao.timestamps())
        assertEquals(0, h.flushed)
        // An error 0 may be a throttled sign-in (LMS): the work may try again.
        assertEquals(SyncOutcome.Failed(RemoteError.Network), outcome)
    }

    @Test
    fun error40KeepsTheRow() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.WrongCredentials)

        h.processor.flush()

        assertEquals(listOf(1L), h.dao.timestamps())
        assertEquals(0, h.flushed)
    }

    @Test
    fun error41KeepsTheRow() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.MethodRefused(41))

        h.processor.flush()

        assertEquals(listOf(1L), h.dao.timestamps())
    }

    @Test
    fun everySignInErrorKeepsTheRow() = runTest {
        for (outcome in listOf(
            ApiOutcome.WrongCredentials,
            ApiOutcome.MethodRefused(41),
            ApiOutcome.MethodRefused(42),
            ApiOutcome.AuthConflict(44),
        )) {
            val h = Harness(this, listOf(fav(1, song = "a")))
            answerAll(h, outcome)

            val result = h.processor.flush()

            assertEquals("$outcome", listOf(1L), h.dao.timestamps())
            assertTrue("$outcome", result is SyncOutcome.Failed && !result.error.retryable)
            assertEquals("AUTH", (result as SyncOutcome.Failed).error.code)
        }
    }

    /** Error 43 is the app's own mistake: the like is kept as refused, and the pass does not ask for a sign-in. */
    @Test
    fun error43KeepsTheRowAndAsksForNoSignIn() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.AuthConflict(43))

        val outcome = h.processor.flush()

        assertEquals(listOf(1L), h.dao.timestamps())
        assertEquals(SyncOutcome.Failed(RemoteError.Subsonic(43)), outcome)
        assertFalse((outcome as SyncOutcome.Failed).error.signInRequired)
    }

    @Test
    fun error50KeepsTheRow() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.NotAuthorized)

        val outcome = h.processor.flush()

        assertEquals(listOf(1L), h.dao.timestamps())
        assertEquals(0, h.flushed)
        // Error 50 is not a sign-in error: the code stays SUBSONIC_50 and the pass is not stopped by it.
        assertEquals(SyncOutcome.Failed(RemoteError.Subsonic(50)), outcome)
    }

    @Test
    fun error50AndOtherServerErrorsDoNotStopThePass() = runTest {
        val h = Harness(this, listOf(fav(1, song = "refused"), fav(2, song = "other"), fav(3, song = "fine")))
        h.sender.outcome = {
            when (it.id) {
                "refused" -> ApiOutcome.NotAuthorized
                "other" -> ApiOutcome.ServerError(60, "Trial period is over")
                else -> ApiOutcome.Ok
            }
        }

        h.processor.flush()

        assertEquals(listOf("refused", "other", "fine"), h.sender.calls.map { it.id })
        assertEquals(listOf(1L, 2L), h.dao.timestamps())
    }

    @Test
    fun error40StopsThePassAndKeepsEveryLaterRow() = runTest {
        val h = Harness(this, listOf(fav(1, song = "sent"), fav(2, song = "locked"), fav(3, song = "later"), fav(4, album = "later-too")))
        h.sender.outcome = { if (it.id == "locked") ApiOutcome.WrongCredentials else ApiOutcome.Ok }

        val outcome = h.processor.flush()

        // One failed sign-in, not a burst of them.
        assertEquals(listOf("sent", "locked"), h.sender.calls.map { it.id })
        assertEquals(listOf(2L, 3L, 4L), h.dao.timestamps())
        assertEquals(1, h.flushed)
        assertEquals(SyncOutcome.Failed(RemoteError.Subsonic(40)), outcome)
    }

    @Test
    fun aSignInStopCountsNoAttemptAndHoldsNothingBack() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.WrongCredentials)

        repeat(10) { h.processor.flush() }
        // The limiter let go (Navidrome: 20 s): the next pass sends the row at once and delivers it.
        answerAll(h, ApiOutcome.Ok)
        assertEquals(SyncOutcome.Success, h.processor.flush())

        assertEquals(11, h.sender.calls.size)
        assertEquals(emptyList<Long>(), h.dao.timestamps())
    }

    /** What the app's sender hears for an answer to a like: the write client's reading of it, as the outbox gets it. */
    private fun heard(answer: ApiOutcome) = FavoriteWriteSender.outcomeOf(OutboxWriteClient.classify("r", answer))

    @Test
    fun a404IsUnknownAndGivenUpOnAfterEightAttemptsWithinTheRun() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, heard(ApiOutcome.Http(404)))

        for (pass in 1..7) {
            val outcome = h.processor.flush()
            assertEquals("pass $pass", pass, h.sender.calls.size)
            assertTrue("pass $pass", outcome is SyncOutcome.Failed && outcome.error.retryable)
            h.now += FavoriteOutcomePolicy.MAX_DELAY_MILLIS
        }
        // The limit is reached: the row stays in the table and is not sent again in this run.
        repeat(4) {
            assertEquals(SyncOutcome.Skipped("retry-limit"), h.processor.flush())
            h.now += FavoriteOutcomePolicy.MAX_DELAY_MILLIS
        }

        assertEquals(8, h.sender.calls.size)
        assertEquals(listOf(1L), h.dao.timestamps())
        assertEquals(0, h.flushed)
    }

    /** The table says for an answer as it came what the outbox does with the sender's reading of it. */
    @Test
    fun thePolicyTableDecidesAsTheAppsSenderReports() {
        val answers = listOf(
            ApiOutcome.Ok, ApiOutcome.NotFound, ApiOutcome.CacheOnly, ApiOutcome.Network(IOException()),
            ApiOutcome.WrongCredentials, ApiOutcome.MethodRefused(41), ApiOutcome.AuthConflict(44), ApiOutcome.Http(401),
            ApiOutcome.NotAuthorized, ApiOutcome.MissingParameter, ApiOutcome.VersionMismatch(20), ApiOutcome.AuthConflict(43),
            ApiOutcome.ServerError(60, null), ApiOutcome.ServerError(0, null), ApiOutcome.ServerError(7, null),
        ) + listOf(302, 400, 403, 404, 408, 410, 421, 425, 429, 500, 501, 502).map { ApiOutcome.Http(it) }
        for (answer in answers) {
            val told = FavoriteOutcomePolicy.decide(answer)
            val heard = FavoriteOutcomePolicy.decide(heard(answer))
            assertEquals("$answer delete", heard.delete, told.delete)
            assertEquals("$answer stop", heard.stopPass, told.stopPass)
            assertEquals("$answer budget", heard.budget, told.budget)
        }
    }

    @Test
    fun anUnknownAnswerStopsThePassSoALaterLikeWaits() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a"), fav(2, song = "b")))
        answerAll(h, heard(ApiOutcome.Http(404)))

        h.processor.flush()

        assertEquals(listOf("a"), h.sender.calls.map { it.id })
        assertEquals(listOf(1L, 2L), h.dao.timestamps())
    }

    @Test
    fun a500IsRetriedWithAGrowingDelay() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, heard(ApiOutcome.Http(500)))

        // First failure: held back for 30 s. The pass reports a failure the work retries.
        assertEquals(SyncOutcome.Failed(RemoteError.Network), h.processor.flush())
        assertEquals(1, h.sender.calls.size)
        h.now += 29_999
        assertEquals(SyncOutcome.Failed(RemoteError.Network), h.processor.flush())
        assertEquals(1, h.sender.calls.size)
        h.now += 1
        h.processor.flush()
        assertEquals(2, h.sender.calls.size)
        // Second failure: 60 s.
        h.now += 59_999
        h.processor.flush()
        assertEquals(2, h.sender.calls.size)
        h.now += 1
        h.processor.flush()
        assertEquals(3, h.sender.calls.size)
        // Third failure: 120 s.
        h.now += 119_999
        h.processor.flush()
        assertEquals(3, h.sender.calls.size)
        h.now += 1
        h.processor.flush()
        assertEquals(4, h.sender.calls.size)

        assertEquals(listOf(1L), h.dao.timestamps())
    }

    @Test
    fun a500ThatPassesIsDeliveredAfterTheDelay() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Http(500))
        h.processor.flush()

        answerAll(h, ApiOutcome.Ok)
        h.now += FavoriteOutcomePolicy.BASE_DELAY_MILLIS

        assertEquals(SyncOutcome.Success, h.processor.flush())
        assertEquals(emptyList<Long>(), h.dao.timestamps())
        assertEquals(1, h.flushed)
    }

    @Test
    fun a500IsRetriedAnEighthTimeAndThenGivenUpOnWithinTheRun() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Http(500))

        repeat(12) {
            h.processor.flush()
            h.now += FavoriteOutcomePolicy.MAX_DELAY_MILLIS
        }

        assertEquals(8, h.sender.calls.size)
        assertEquals(listOf(1L), h.dao.timestamps())
        assertEquals(SyncOutcome.Skipped("retry-limit"), h.processor.flush())
    }

    @Test
    fun aRowThatWaitsDoesNotHoldBackTheOthers() = runTest {
        val h = Harness(this, listOf(fav(1, song = "bad")))
        h.sender.outcome = { if (it.id == "bad") ApiOutcome.Http(500) else ApiOutcome.Ok }
        h.processor.flush()
        h.dao.insert(fav(2, song = "new"))

        h.processor.flush()

        assertEquals(listOf("bad", "new"), h.sender.calls.map { it.id })
        assertEquals(listOf(1L), h.dao.timestamps())
    }

    @Test
    fun aNewDecisionForTheItemStartsWithAFreshBudget() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a", toStar = true)))
        answerAll(h, ApiOutcome.Http(500))
        h.processor.flush()

        // The user unstars it while the like waits: the newer row is sent at once.
        h.dao.insert(fav(2, song = "a", toStar = false))
        h.processor.flush()

        assertEquals(listOf(FakeSender.Call("star", "a"), FakeSender.Call("unstar", "a")), h.sender.calls)
        assertEquals(listOf(2L), h.dao.timestamps())
    }

    @Test
    fun aNetworkFailureIsRetriedWithADelayAndStopsThePass() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a"), fav(2, song = "b")))
        answerAll(h, ApiOutcome.Network(IOException("unreachable")))

        assertEquals(SyncOutcome.Failed(RemoteError.Network), h.processor.flush())

        // The server is out of reach: the second row is not tried.
        assertEquals(listOf("a"), h.sender.calls.map { it.id })
        assertEquals(listOf(1L, 2L), h.dao.timestamps())

        // "a" is held back for 30 s, so the next pass tries "b" (one request), which fails and stops it.
        h.processor.flush()
        assertEquals(listOf("a", "b"), h.sender.calls.map { it.id })
        h.now += FavoriteOutcomePolicy.BASE_DELAY_MILLIS
        h.sender.outcome = { ApiOutcome.Ok }
        assertEquals(SyncOutcome.Success, h.processor.flush())
        assertEquals(listOf("a", "b", "a", "b"), h.sender.calls.map { it.id })
        assertEquals(emptyList<Long>(), h.dao.timestamps())
    }

    @Test
    fun aNetworkFailureIsGivenUpOnAfterTheLimitWithinTheRun() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Network(IOException()))

        repeat(12) {
            h.processor.flush()
            h.now += FavoriteOutcomePolicy.MAX_DELAY_MILLIS
        }

        assertEquals(8, h.sender.calls.size)
        assertEquals(listOf(1L), h.dao.timestamps())
    }

    @Test
    fun theOfflineAnswerKeepsTheRowStopsThePassAndCountsNothing() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a"), fav(2, song = "b")))
        answerAll(h, ApiOutcome.CacheOnly)

        repeat(20) {
            assertEquals(SyncOutcome.Failed(RemoteError.NotNetworkFresh), h.processor.flush())
        }

        // Every pass sends the first row and only it, with no delay and no limit: the server was never asked.
        assertEquals(List(20) { "a" }, h.sender.calls.map { it.id })
        assertEquals(listOf(1L, 2L), h.dao.timestamps())
        assertEquals(0, h.flushed)

        // Back online, the next pass sends everything.
        answerAll(h, ApiOutcome.Ok)
        assertEquals(SyncOutcome.Success, h.processor.flush())
        assertEquals(emptyList<Long>(), h.dao.timestamps())
    }

    @Test
    fun aRedirectKeepsTheLikeRowAsRetryableAndItIsSentOnceTheAddressWorks() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a"), fav(2, song = "b")))
        answerAll(h, ApiOutcome.Http(301))

        // Retryable (the work retries), the pass stops, and the rows stay.
        assertEquals(SyncOutcome.Failed(RemoteError.Network), h.processor.flush())
        assertEquals(listOf("a"), h.sender.calls.map { it.id })
        assertEquals(listOf(1L, 2L), h.dao.timestamps())

        h.now += FavoriteOutcomePolicy.delayMillis(1)
        answerAll(h, ApiOutcome.Ok)
        assertEquals(SyncOutcome.Success, h.processor.flush())
        assertEquals(emptyList<Long>(), h.dao.timestamps())
    }

    @Test
    fun aRateLimitStopsThePassAndWaits() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a"), fav(2, song = "b")))
        answerAll(h, ApiOutcome.Http(429))

        assertEquals(SyncOutcome.Failed(RemoteError.Http(429)), h.processor.flush())

        assertEquals(listOf("a"), h.sender.calls.map { it.id })
        assertEquals(listOf(1L, 2L), h.dao.timestamps())
    }

    @Test
    fun anUnusableAnswerKeepsTheRowAndIsRetried() = runTest {
        val h = Harness(this, listOf(fav(1, song = "a")))
        answerAll(h, ApiOutcome.Malformed)

        assertEquals(SyncOutcome.Failed(RemoteError.Network), h.processor.flush())
        assertEquals(listOf(1L), h.dao.timestamps())
    }

    @Test
    fun olderRowsOfAnItemAreStillDeletedWhenTheNewestIsHeldBack() = runTest {
        val h = Harness(this, listOf(fav(1, song = "s", toStar = true), fav(2, song = "s", toStar = false)))
        answerAll(h, ApiOutcome.Http(500))
        h.processor.flush()
        h.dao.insert(fav(0, song = "s", toStar = true)) // an older leftover

        h.processor.flush() // held back: nothing is sent, the leftover is redundant

        assertEquals(1, h.sender.calls.size)
        assertEquals(listOf(2L), h.dao.timestamps())
    }

    // ---- the policy table, shared with the notification heart ----

    @Test
    fun onlyOkAndNotFoundDelete() {
        val all = listOf(
            ApiOutcome.Ok, ApiOutcome.NotFound, ApiOutcome.NotAuthorized, ApiOutcome.WrongCredentials,
            ApiOutcome.MethodRefused(41), ApiOutcome.MethodRefused(42), ApiOutcome.AuthConflict(43), ApiOutcome.AuthConflict(44),
            ApiOutcome.MissingParameter, ApiOutcome.VersionMismatch(20), ApiOutcome.VersionMismatch(30),
            ApiOutcome.Http(501), ApiOutcome.ServerError(0, null), ApiOutcome.ServerError(60, "x"),
            ApiOutcome.Http(401), ApiOutcome.Http(404), ApiOutcome.Http(429), ApiOutcome.Http(500), ApiOutcome.Http(503),
            ApiOutcome.Http(301), ApiOutcome.Network(IOException()), ApiOutcome.CacheOnly, ApiOutcome.Malformed,
        )
        for (outcome in all) {
            val deletes = FavoriteOutcomePolicy.decide(outcome).delete
            assertEquals("$outcome", outcome == ApiOutcome.Ok || outcome == ApiOutcome.NotFound, deletes)
        }
    }

    @Test
    fun theNotificationHeartTreatsOnlyAFinalNoAsARefusal() {
        val refusals = listOf(
            ApiOutcome.NotFound, ApiOutcome.NotAuthorized, ApiOutcome.MissingParameter, ApiOutcome.VersionMismatch(20),
            ApiOutcome.VersionMismatch(30), ApiOutcome.ServerError(60, "x"),
        )
        val queued = listOf(
            ApiOutcome.Ok, ApiOutcome.WrongCredentials, ApiOutcome.MethodRefused(41), ApiOutcome.MethodRefused(42),
            ApiOutcome.AuthConflict(43), ApiOutcome.AuthConflict(44),
            ApiOutcome.ServerError(0, null), ApiOutcome.Http(501), ApiOutcome.Http(401), ApiOutcome.Http(404),
            ApiOutcome.Http(429), ApiOutcome.Http(500), ApiOutcome.Http(301), ApiOutcome.Network(IOException()), ApiOutcome.CacheOnly,
            ApiOutcome.Malformed,
        )
        refusals.forEach { assertTrue("$it", FavoriteOutcomePolicy.isFinalRefusal(it)) }
        queued.forEach { assertFalse("$it", FavoriteOutcomePolicy.isFinalRefusal(it)) }
    }

    @Test
    fun theDelayDoublesFromHalfAMinuteAndStopsAtQuarterOfAnHour() {
        val minutes = (1..8).map { FavoriteOutcomePolicy.delayMillis(it) / 1000.0 / 60 }
        assertEquals(listOf(0.5, 1.0, 2.0, 4.0, 8.0, 15.0, 15.0, 15.0), minutes)
        assertEquals(15 * 60_000L, FavoriteOutcomePolicy.delayMillis(Int.MAX_VALUE))
    }
}
