package com.gesaracino.cithara.repository

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.database.dao.DownloadDao
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.timeout
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever

/**
 * Downloads are per server: [DownloadRepository] answers lookups for the active server, names the
 * server in every write, and gives nothing while none is active. Fake data only.
 */
class DownloadRepositoryServerTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val dao: DownloadDao = mock(DownloadDao::class.java)

    private fun repository(server: String?) = DownloadRepository(dao) { server }

    private fun row(server: String, id: String) = Download(Child(id), server)

    @Test
    fun aLookupBySongIsForTheActiveServer() {
        whenever(dao.getOne("B", "s1")).thenReturn(row("B", "s1"))
        whenever(dao.getOne("A", "s1")).thenReturn(row("A", "s1"))

        assertEquals("B", repository("B").getDownload("s1").serverId)
        verify(dao, never()).getOne(eq("A"), any())
        // The overload with a server is for a caller that captured one.
        assertEquals("A", repository("B").getDownload("A", "s1").serverId)
    }

    @Test
    fun listsAreForTheActiveServerAndChunkedForSqlite() {
        whenever(dao.getAllSync("B")).thenReturn(mutableListOf(row("B", "b1")))
        whenever(dao.getByIds(eq("B"), any())).thenAnswer { inv ->
            @Suppress("UNCHECKED_CAST")
            (inv.arguments[1] as List<String>).map { row("B", it) }
        }

        val repository = repository("B")

        assertEquals(listOf("b1"), repository.allDownloads.map { it.id })
        val ids = (1..1200).map { "s$it" }
        assertEquals(ids.toSet(), repository.getDownloads(ids).keys)
        verify(dao, never()).getAllSync("A")
        verify(dao, never()).getByIds(eq("A"), any())
        // 1,200 ids go in three reads, each within SQLite's bound-argument limit.
        verify(dao, org.mockito.Mockito.times(3)).getByIds(eq("B"), any())
    }

    @Test
    fun withoutAnActiveServerNothingIsReadAndTheTableIsNotAsked() {
        val repository = repository(null)

        assertNull(repository.getDownload("s1"))
        assertTrue(repository.getDownloads(listOf("s1")).isEmpty())
        assertTrue(repository.allDownloads.isEmpty())
        assertNull(repository.activeServer())
        assertNull(repository("").activeServer())
        verifyNoInteractions(dao)
    }

    @Test
    fun theCrossServerReadsAreTheDeviceWideOnes() {
        whenever(dao.allServersSync).thenReturn(mutableListOf(row("A", "s1"), row("B", "s1")))
        whenever(dao.failedSync).thenReturn(mutableListOf(row("A", "f1")))

        val repository = repository("B")

        assertEquals(listOf("A", "B"), repository.allDownloadsOfEveryServer.map { it.serverId })
        assertEquals(listOf("f1"), repository.failedDownloads.map { it.id })
    }

    @Test
    fun everyWriteNamesTheServerOfItsRow() {
        val repository = repository("B")
        val stamped = row("A", "s1")

        // Whatever server is active now, the write is for the row's own.
        repository.insert(stamped)
        repository.update("A", "s1")
        repository.delete("A", "s1")
        repository.deleteFailed("A", "s1")
        repository.delete("A", listOf("s1", "s2"))

        verify(dao, timeout(5000)).insert(stamped)
        verify(dao, timeout(5000)).update("A", "s1")
        verify(dao, timeout(5000)).delete("A", "s1")
        verify(dao, timeout(5000)).deleteFailed("A", "s1")
        verify(dao, timeout(5000)).deleteByIds("A", listOf("s1", "s2"))
    }

    @Test
    fun deleteAllIsDeviceWide() {
        repository("B").deleteAll()

        verify(dao, timeout(5000)).deleteAll()
    }

    @Test
    fun theLiveListFollowsAServerSwitch() {
        val active = MutableLiveData<String?>("A")
        val tables = mapOf(
            "A" to MutableLiveData<List<Download>>(listOf(row("A", "a1"))),
            "B" to MutableLiveData<List<Download>>(listOf(row("B", "b1"), row("B", "b2"))),
        )
        tables.forEach { (server, table) -> whenever(dao.getAll(server)).thenReturn(table) }

        val live: LiveData<List<Download>> = mockStatic(ActiveServer::class.java).use { server ->
            server.`when`<LiveData<String?>> { ActiveServer.serverIdLiveData() }.thenReturn(active)
            repository("A").liveDownload
        }
        val seen = mutableListOf<List<String>>()
        live.observeForever { seen += it.map { download -> "${download.serverId}/${download.id}" } }

        active.value = "B"
        // The old server's table changes after the switch: it is no longer the one being read.
        tables.getValue("A").value = emptyList()
        active.value = null

        assertEquals(listOf(listOf("A/a1"), listOf("B/b1", "B/b2"), emptyList<String>()), seen)
    }
}
