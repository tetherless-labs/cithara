package com.gesaracino.cithara.library.catalogue

import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogueRepositoryTest {
    @Test fun observersSharePassAndReceiveCoherentSuccessAndEmpty() = runTest {
        val h = Harness(this)
        val first = mutableListOf<CatalogueState<String>>()
        val second = mutableListOf<CatalogueState<String>>()
        val a = backgroundScope.launch { h.repo.observe().toList(first) }
        val b = backgroundScope.launch { h.repo.observe().toList(second) }
        runCurrent()
        assertEquals(1, h.calls)
        assertFalse(first.last().settled)
        h.finish.complete(Unit)
        runCurrent()
        assertEquals(listOf("Jazz"), first.last().rows)
        assertEquals(listOf("Jazz"), second.last().rows)
        assertTrue(first.last().settled)
        assertFalse(first.any { it.rows.isEmpty() && it.lastSuccessAt != null })
        a.cancel(); b.cancel()
    }

    @Test fun offlineFailureAndReconnect() = runTest {
        val h = Harness(this)
        h.offline = true
        val states = mutableListOf<CatalogueState<String>>()
        backgroundScope.launch { h.repo.observe().toList(states) }
        runCurrent()
        assertTrue(states.last().settled)
        assertFalse(states.last().loadFailed)
        h.offline = false
        // A missing route is an ordinary failure.
        h.fail = RemoteError.Http(501)
        h.finish.complete(Unit)
        h.reconnects.value++
        runCurrent()
        assertTrue(states.last().settled)
        assertTrue(states.last().loadFailed)
        assertEquals("HTTP_501", states.last().lastErrorCode)
        h.fail = RemoteError.Network
        h.repo.refresh()
        runCurrent()
        assertTrue(states.last().loadFailed)
        assertEquals(RemoteError.Network.code, states.last().lastErrorCode)
    }

    @Test fun switchAndEpochDropHeldSnapshots() = runTest {
        val h = Harness(this)
        val states = mutableListOf<CatalogueState<String>>()
        backgroundScope.launch { h.repo.observe().toList(states) }
        runCurrent()
        h.active.value = "b"
        h.finish.complete(Unit)
        runCurrent()
        assertEquals("b", states.last().serverId)
        assertFalse(states.dropWhile { it.serverId != "b" }.any { it.serverId == "a" })
    }

    @Test fun serverSwitchClearsPreviousRowsBeforeNewSnapshotFinishes() = runTest {
        val h = Harness(this)
        h.offline = true
        h.rows.value = mapOf("a" to listOf("Saved"), "b" to listOf("Other"))
        val states = mutableListOf<CatalogueState<String>>()
        backgroundScope.launch { h.repo.observe().toList(states) }
        runCurrent()
        assertEquals(listOf("Saved"), states.last().rows)
        h.blockedServer = "b"
        h.active.value = "b"
        runCurrent()
        assertEquals("b", states.last().serverId)
        assertTrue(states.last().rows.isEmpty())
        h.releaseRead.complete(Unit)
        runCurrent()
        assertEquals(listOf("Other"), states.last().rows)
    }

    @Test fun purgeInvalidationIsDeliveredAfterGateReopens() = runTest {
        val h = Harness(this)
        h.offline = true
        h.rows.value = mapOf("a" to listOf("Saved"))
        val states = mutableListOf<CatalogueState<String>>()
        backgroundScope.launch { h.repo.observe().toList(states) }
        runCurrent()
        assertEquals(listOf("Saved"), states.last().rows)
        h.changes.beginPurge("a")
        h.rows.value = emptyMap()
        runCurrent()
        assertEquals(listOf("Saved"), states.last().rows)
        h.changes.endPurge("a")
        runCurrent()
        assertTrue(states.last().rows.isEmpty())
    }

    @Test fun reconnectForcesFailedAttemptAndSuccessfulEmptySettles() = runTest {
        val h = Harness(this)
        h.finish.complete(Unit)
        h.fail = RemoteError.Network
        h.nextRows = emptyList()
        val states = mutableListOf<CatalogueState<String>>()
        backgroundScope.launch { h.repo.observe().toList(states) }
        runCurrent()
        assertTrue(states.last().loadFailed)
        h.fail = null
        h.reconnects.value++
        runCurrent()
        assertEquals(listOf(false, true), h.forces)
        assertTrue(states.last().settled)
        assertTrue(states.last().rows.isEmpty())
        assertNotNull(states.last().lastSuccessAt)
        assertFalse(states.last().loadFailed)
    }

    @Test fun aStoredErrorOfAnOlderVersionReadsAsAnOrdinaryFailure() = runTest {
        val h = Harness(this)
        h.offline = true // nothing is asked: the stored state alone is read
        h.dao.upsert(LibrarySyncStateEntity("a", SyncResource.GENRE_INDEX.name, SyncScopes.ALL, null, null, null, "UNSUPPORTED", 1L, null))
        val states = mutableListOf<CatalogueState<String>>()
        backgroundScope.launch { h.repo.observe().toList(states) }
        runCurrent()
        assertEquals("UNSUPPORTED", states.last().lastErrorCode)
        assertTrue(states.last().loadFailed)
    }

    @Test fun failureRetainsSavedRows() = runTest {
        val h = Harness(this)
        h.rows.value = mapOf("a" to listOf("Saved"))
        h.fail = RemoteError.Network
        h.finish.complete(Unit)
        val states = mutableListOf<CatalogueState<String>>()
        backgroundScope.launch { h.repo.observe().toList(states) }
        runCurrent()
        assertEquals(listOf("Saved"), states.last().rows)
        assertTrue(states.last().loadFailed)
        assertTrue(states.last().settled)
    }

    private class Harness(test: TestScope) {
        val active = MutableStateFlow<String?>("a")
        val reconnects = MutableStateFlow(0L)
        val changes = ServerChangeCounter(test.backgroundScope)
        val dao = FakeLibrarySyncStateDao()
        val state = SyncStateStore(dao) { 100L }
        val coordinator = SyncCoordinator(test.backgroundScope)
        val rows = MutableStateFlow<Map<String, List<String>>>(emptyMap())
        var calls = 0
        val forces = mutableListOf<Boolean>()
        var nextRows = listOf("Jazz")
        var offline = false
        var fail: RemoteError? = null
        val finish = CompletableDeferred<Unit>()
        var blockedServer: String? = null
        val releaseRead = CompletableDeferred<Unit>()
        private val tx = object : TransactionRunner { override suspend fun <R> run(block: suspend () -> R): R = block() }
        val repo = CatalogueRepository(
            SyncResource.GENRE_INDEX, active, { active.value }, { rows }, {
                if (it == blockedServer) releaseRead.await()
                rows.value[it].orEmpty()
            },
            state, coordinator, tx, changes, ReconnectRevalidator(reconnects, test.backgroundScope, state::get),
            { offline }, { server, force, origin ->
                val key = SyncKey(server, SyncResource.GENRE_INDEX, SyncScopes.ALL)
                coordinator.run(key, force, origin) {
                    if (offline) SyncOutcome.Skipped("offline") else {
                        calls++
                        forces += force
                        finish.await()
                        state.beginAttempt(key)
                        val error = fail
                        if (error == null) {
                            rows.value = rows.value + (server to nextRows)
                            state.markSuccess(key, true, null)
                            SyncOutcome.Success
                        } else {
                            state.markFailure(key, error)
                            SyncOutcome.Failed(error)
                        }
                    }
                }
            }, test.backgroundScope,
        )
    }
}
