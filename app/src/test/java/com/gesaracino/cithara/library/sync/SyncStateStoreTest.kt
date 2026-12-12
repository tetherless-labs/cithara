package com.gesaracino.cithara.library.sync

import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.remote.RemoteError
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SyncStateStoreTest {
    private var now = 1_000L
    private val dao = FakeLibrarySyncStateDao()
    private val store = SyncStateStore(dao) { now }
    private val key = SyncKey("A", SyncResource.ALBUM_CATALOGUE, SyncScopes.ALL)

    @Test
    fun getReturnsNullForAMissingRow() = runTest {
        assertNull(store.get(key))
    }

    @Test
    fun beginAttemptCreatesTheRowThenIncrementsTheGeneration() = runTest {
        assertEquals(1L, store.beginAttempt(key))
        val first = store.get(key)!!
        assertEquals("ALBUM_CATALOGUE", first.resource)
        assertEquals("all", first.scope)
        assertEquals(1L, first.generation)
        assertEquals(1_000L, first.lastAttemptAt)
        assertNull(first.lastSuccessAt)

        now = 2_000L
        assertEquals(2L, store.beginAttempt(key))
        assertEquals(2_000L, store.get(key)!!.lastAttemptAt)
    }

    @Test
    fun markSuccessFullPassSetsAllFields() = runTest {
        store.beginAttempt(key)
        store.markFailure(key, RemoteError.Network)
        now = 5_000L
        store.markSuccess(key, fullPass = true, changeToken = "tok")

        val s = store.get(key)!!
        assertEquals(5_000L, s.lastSuccessAt)
        assertEquals(5_000L, s.lastFullPassAt)
        assertEquals("tok", s.changeToken)
        assertNull(s.lastError)
        assertEquals(1L, s.generation)
        assertEquals(1_000L, s.lastAttemptAt)
    }

    @Test
    fun markSuccessPartialKeepsFullPassAndToken() = runTest {
        store.markSuccess(key, fullPass = true, changeToken = "tok")
        now = 9_000L
        store.markSuccess(key, fullPass = false, changeToken = "ignored")

        val s = store.get(key)!!
        assertEquals(9_000L, s.lastSuccessAt)
        assertEquals(1_000L, s.lastFullPassAt)
        assertEquals("tok", s.changeToken)
    }

    @Test
    fun markFailureKeepsLastSuccessAndStoresTheCodeOnly() = runTest {
        store.beginAttempt(key)
        store.markSuccess(key, fullPass = true, changeToken = "tok")
        now = 3_000L
        store.markFailure(key, RemoteError.Http(503))

        val s = store.get(key)!!
        assertEquals("HTTP_503", s.lastError)
        assertEquals(1_000L, s.lastSuccessAt)
        assertEquals("tok", s.changeToken)
    }

    @Test
    fun markOnAMissingRowCreatesItWithGenerationZero() = runTest {
        store.markFailure(key, RemoteError.Malformed)
        assertEquals(0L, store.get(key)!!.generation)
        assertEquals("MALFORMED", store.get(key)!!.lastError)

        val other = key.copy(scope = "f1")
        store.markSuccess(other, fullPass = false, changeToken = null)
        assertEquals(0L, store.get(other)!!.generation)
        assertNotNull(store.get(other)!!.lastSuccessAt)
    }

    @Test
    fun keysAreIndependent() = runTest {
        store.beginAttempt(key)
        assertNull(store.get(key.copy(serverId = "B")))
        assertNull(store.get(key.copy(resource = SyncResource.ALBUM_LIST)))
        assertNull(store.get(key.copy(scope = "f1")))
    }

    @Test
    fun observeEmitsUpdates() = runTest {
        assertNull(store.observe(key).first())
        store.beginAttempt(key)
        assertEquals(1L, store.observe(key).first()!!.generation)
        store.beginAttempt(key)
        assertEquals(2L, store.observe(key).first()!!.generation)
    }
}
