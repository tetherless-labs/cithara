package com.gesaracino.cithara.repository

import com.gesaracino.cithara.database.dao.QueueDao
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.timeout
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * The saved queue is one per server: [QueueRepository] stamps every row with the server active when
 * the write was asked for, reads only that server's rows, and does nothing without a server. Fake data only.
 */
class QueueRepositoryServerTest {
    private val dao: QueueDao = mock(QueueDao::class.java)

    private fun repository(server: String?) = QueueRepository(dao) { server }

    @Test
    fun aWriteStampsEveryRowWithTheActiveServerAndReplacesOnlyItsRows() {
        @Suppress("UNCHECKED_CAST")
        val captor = ArgumentCaptor.forClass(List::class.java) as ArgumentCaptor<List<Queue>>
        whenever(dao.getAllSimple("A")).thenReturn(mutableListOf(Queue(Child("old")).apply { serverId = "A" }))

        repository("A").insertAll(listOf(Child("new")), false, 1)

        verify(dao, timeout(5000)).replaceQueue(org.mockito.kotlin.eq("A"), captor.capture())
        assertEquals(listOf("old", "new"), captor.value.map { it.id })
        assertEquals(listOf("A", "A"), captor.value.map { it.serverId })
        assertEquals(listOf(0, 1), captor.value.map { it.trackOrder })
        verify(dao, never()).getAllSimple("B")
    }

    @Test
    fun readsAreForTheActiveServerOnly() {
        whenever(dao.getAllSimple("B")).thenReturn(mutableListOf(Queue(Child("b1")).apply { serverId = "B" }))
        whenever(dao.getAllSimple("A")).thenReturn(mutableListOf(Queue(Child("a1")).apply { serverId = "A" }))
        whenever(dao.count("B")).thenReturn(1)
        whenever(dao.getLastPlayed("B")).thenReturn(Queue(Child("b1")).apply { serverId = "B" })

        val repository = repository("B")

        assertEquals(listOf("b1"), repository.media.map { it.id })
        assertEquals(1, repository.count())
        assertEquals("b1", repository.lastPlayedMedia.id)
        verify(dao, never()).getAllSimple("A")
        verify(dao, never()).count("A")
    }

    @Test
    fun otherWritesCarryTheActiveServer() {
        val repository = repository("A")

        repository.delete(3)
        repository.setLastPlayedTimestamp("s1")
        repository.setResumePoint("s1", 4000L)
        repository.deleteAll()

        verify(dao, timeout(5000)).delete("A", 3)
        verify(dao, timeout(5000)).setLastPlay(org.mockito.kotlin.eq("A"), org.mockito.kotlin.eq("s1"), org.mockito.kotlin.any())
        verify(dao, timeout(5000)).setResumePoint(org.mockito.kotlin.eq("A"), org.mockito.kotlin.eq("s1"), org.mockito.kotlin.any(), org.mockito.kotlin.eq(4000L))
        verify(dao, timeout(5000)).deleteAll("A")
    }

    @Test
    fun signOutClearsTheServerBeingLeftEvenWhenNoneIsActiveAnymore() {
        // The server preference is already cleared when the reset runs: the id captured earlier is passed in.
        repository(null).deleteAll("A")

        verify(dao, timeout(5000)).deleteAll("A")
    }

    @Test
    fun withoutAServerNothingIsReadOrWritten() {
        val repository = repository(null)

        assertEquals(emptyList<Child>(), repository.media)
        assertEquals(0, repository.count())
        assertNull(repository.lastPlayedMedia)
        repository.insert(Child("x"), true, 0)
        repository.insertAll(listOf(Child("x")), true, 0)
        repository.delete(0)
        repository.deleteAll()
        repository.deleteAll(null)
        repository.deleteRange(0, listOf("x"))
        repository.setLastPlayedTimestamp("x")
        repository.setResumePoint("x", 1L)

        Thread.sleep(200) // the writes would have gone to the executor
        verifyNoInteractions(dao)
    }
}
