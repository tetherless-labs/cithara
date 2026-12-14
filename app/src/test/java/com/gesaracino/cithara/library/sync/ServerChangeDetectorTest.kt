package com.gesaracino.cithara.library.sync

import com.gesaracino.cithara.database.library.dao.LibrarySyncStateDao
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.remote.*
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumList2
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import java.util.Date
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ServerChangeDetectorTest {
    private class Dao : LibrarySyncStateDao {
        val rows = mutableMapOf<Triple<String, String, String>, LibrarySyncStateEntity>()
        override suspend fun get(serverId: String, resource: String, scope: String) = rows[Triple(serverId, resource, scope)]
        override fun observe(serverId: String, resource: String, scope: String): Flow<LibrarySyncStateEntity?> = MutableStateFlow(rows[Triple(serverId, resource, scope)])
        override suspend fun newestSuccessAt(serverId: String): Long? = rows.values.filter { it.serverId == serverId && it.resource != "BOOKMARKS" }.mapNotNull { it.lastSuccessAt }.maxOrNull()
        override suspend fun upsert(state: LibrarySyncStateEntity) { rows[Triple(state.serverId, state.resource, state.scope)] = state }
    }
    private val tx = object : TransactionRunner { override suspend fun <R> run(block: suspend () -> R): R = block() }
    private fun albums(vararg ids: String) = okApiResponse { albumList2 = AlbumList2().apply { albums = ids.map { AlbumID3(id = it) } } }

    @Test fun serverCountersRetainBothChangesAndNeverReusePurgedSequence() {
        val counter = ServerChangeCounter()
        counter.changed("A"); counter.changed("B")
        assertEquals(mapOf("A" to 1L, "B" to 2L), counter.counts.value)
        counter.forget("A")
        assertEquals(mapOf("B" to 2L), counter.counts.value)
        counter.changed("A")
        assertEquals(mapOf("A" to 4L, "B" to 2L), counter.counts.value)
    }

    @Test fun concurrentServerIncrementsAreNotLost() {
        val counter = ServerChangeCounter()
        val workers = (0 until 4).map { worker ->
            Thread { repeat(200) { counter.changed(if (worker % 2 == 0) "A" else "B") } }.also { it.start() }
        }
        workers.forEach { it.join() }
        assertEquals(setOf("A", "B"), counter.counts.value.keys)
        assertEquals(800L, counter.counts.value.values.max())
        assertTrue(counter.current("A") > 0L)
        assertTrue(counter.current("B") > 0L)
    }

    @Test fun purgeCancellingManualForceDoesNotRetry() = runTest {
        val coordinator = SyncCoordinator(backgroundScope)
        val key = SyncKey("s", SyncResource.ALBUM_DETAIL, "unregistered")
        val entered = CompletableDeferred<Unit>(); var passes = 0
        val manual = async {
            coordinator.run(key, true) {
                passes++; entered.complete(Unit); kotlinx.coroutines.awaitCancellation()
            }
        }
        entered.await(); coordinator.cancelServer("s")
        assertEquals(SyncOutcome.Skipped("cancelled"), manual.await())
        assertEquals(1, passes)
    }

    @Test fun purgeWhileManualRetryWaitsForFencePreventsRestart() = runTest {
        val coordinator = SyncCoordinator(backgroundScope)
        val entered = CompletableDeferred<Unit>(); val inFence = CompletableDeferred<Unit>()
        val releaseFence = CompletableDeferred<Unit>(); var passes = 0
        val manual = async {
            coordinator.run(SyncKey("s", SyncResource.ALBUM_DETAIL, "x"), true) {
                passes++; entered.complete(Unit); kotlinx.coroutines.awaitCancellation()
            }
        }
        entered.await()
        val change = async { coordinator.withServerChangeFence("s") { inFence.complete(Unit); releaseFence.await() } }
        inFence.await()
        coordinator.cancelServer("s") // old job has already left the coordinator map
        releaseFence.complete(Unit); change.await()
        assertEquals(SyncOutcome.Skipped("cancelled"), manual.await())
        assertEquals(1, passes)
    }

}
