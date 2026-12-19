package com.gesaracino.cithara.repository

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import com.gesaracino.cithara.library.server.ActiveServer
import org.mockito.Mockito.mockStatic
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * API-031 / REM-004 (S5): the REAL [ResumeBookmarkSync.savePosition], [ResumeBookmarkSync.complete] and the real
 * Preferences, Room and fence. A bookmark read is held by a barrier job in the network queue ([ResumeBookmarkSync.requests]),
 * which is where the read of `syncOutcome` runs. Waits are on barriers; elapsed times are evidence only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class ResumeSaveBehindReadTest {
    // JVM only: ActiveServer is a process singleton that keeps the preferences of the first test that touched it,
    // so it is answered by a static mock (per thread, opened inside each test body). LibraryGraph keeps its database.
    private val server = "rem004"
    private inline fun <T> withActiveServer(body: () -> T): T = mockStatic(ActiveServer::class.java).use {
        it.`when`<String?> { ActiveServer.current() }.thenReturn(server); body()
    }

    @Before fun setUp() = runBlocking(Dispatchers.IO) {
        App.getInstance().preferences.edit().clear().commit()
        LibraryGraph.database.clearAllTables()
        LibraryGraph.database.serverDao().insertNew(Server(server, server, "user", "secret", "https://example.test", 0, false, null))
    }
    private val gates = mutableListOf<CompletableDeferred<Unit>>()
    @After fun tearDown() {
        gates.forEach { it.complete(Unit) } }

    private fun save(id: String, position: Long) =
        ResumeBookmarkSync.savePosition(id, position, "t", null, null, null, null, "podcast", 0, null)

    /** Everything queued locally so far has run. */
    private suspend fun drainLocal() { withTimeout(20_000) { ResumeBookmarkSync.local.enqueue(server) {}.join() } }

    /** Holds the network queue like a bookmark read that does not answer. */
    private fun holdRead(): Pair<CompletableDeferred<Unit>, kotlinx.coroutines.Job> {
        val started = CompletableDeferred<Unit>(); val gate = CompletableDeferred<Unit>(); gates += gate
        val job = ResumeBookmarkSync.requests.enqueue(server) { started.complete(Unit); gate.await() }
        runBlocking { withTimeout(20_000) { started.await() } }
        return gate to job
    }

    @Test fun theLocalPointIsReadableWhileTheBookmarkReadIsHeld() = runBlocking(Dispatchers.IO) { withActiveServer {
        val (gate, read) = holdRead()
        val t0 = System.nanoTime()
        save("L", 27_942)
        var seen: Long? = null
        withTimeout(20_000) { while (seen == null) { seen = Preferences.resumePointForBookmark(server, "L", "L")?.position; if (seen == null) kotlinx.coroutines.delay(5) } }
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("OUTBOX-MEASURE REM-004 local point readable after $ms ms while the read is held (readActive=${read.isActive})")
        assertTrue("the read is still held when the point is readable", read.isActive)
        assertEquals(27_942L, seen)
        assertTrue("readable within 250 ms (was $ms ms)", ms <= 250)
        gate.complete(Unit); read.join() }
    }

    @Test fun saveCompleteSaveOfTheSameItemKeepsTheOrder() = runBlocking(Dispatchers.IO) { withActiveServer {
        val (gate, read) = holdRead()
        save("L", 10_000)
        ResumeBookmarkSync.complete("L", "L", true)
        save("L", 20_000)
        drainLocal()
        assertTrue("the read is still held", read.isActive)
        val point = Preferences.resumePointForBookmark(server, "L", "L")!!
        assertEquals(20_000L, point.position)
        // The later save superseded the completion's tombstone: one row, the new position.
        val rows = LibraryGraph.database.outboxDao().forServer(server)
        assertEquals(1, rows.size)
        assertEquals(BookmarkPositionOutbox.KIND, rows.single().kind)
        assertTrue(rows.single().payload.contains(point.uploadToken!!))
        gate.complete(Unit); read.join() }
    }

    @Test fun aReadHeldWhileSavesHappenStillMergesAndAnAcknowledgementStillOutdatesIt() = runBlocking(Dispatchers.IO) { withActiveServer {
        val (gate, read) = holdRead()
        // The read started here: it captured these.
        val generation = Preferences.serverResumeGeneration(server)
        val invalidation = Preferences.serverResumeInvalidation(server)
        save("L", 10_000); save("L", 12_000); drainLocal()
        val merged = Preferences.mergeServerResumePointsIfValid(server, generation, invalidation, emptyMap())
        assertNotNull("a local save must not make the answer outdated", merged)
        assertEquals(12_000L, merged!!.single().position)
        assertEquals(12_000L, Preferences.resumePointForBookmark(server, "L", "L")!!.position)
        // An acknowledgement still outdates an answer that started before it.
        val before = Preferences.serverResumeGeneration(server)
        Preferences.acknowledgeResumePoint(server, Preferences.resumePointForBookmark(server, "L", "L")!!)
        assertNull(Preferences.mergeServerResumePointsIfValid(server, before - 1, invalidation, emptyMap()))
        // So does a deletion.
        val gen2 = Preferences.serverResumeGeneration(server)
        Preferences.clearResumePointFor(server, "L", "L")
        assertNull(Preferences.mergeServerResumePointsIfValid(server, gen2, invalidation, emptyMap()))
        gate.complete(Unit); read.join() }
    }
}
