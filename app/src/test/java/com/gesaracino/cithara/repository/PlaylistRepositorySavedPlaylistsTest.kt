package com.gesaracino.cithara.repository

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.dao.PlaylistDao
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.Playlist
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.whenever

/**
 * [PlaylistRepository.getSavedPlaylists] (AOS-6), the data of the Library tab's Playlist section: the
 * saved playlists of the active server, which follows a server switch like the Playlists screen and
 * Home do. The DAO is a mock over one LiveData per server, as Room gives.
 */
class PlaylistRepositorySavedPlaylistsTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val activeServer = MutableLiveData<String?>("a")
    private val tables = mapOf(
        "a" to MutableLiveData<List<Playlist>>(listOf(Playlist("a1"), Playlist("a2"))),
        "b" to MutableLiveData<List<Playlist>>(listOf(Playlist("b1"))),
    )
    private val playlistDao = mock(PlaylistDao::class.java).also { dao ->
        tables.forEach { (server, table) -> whenever(dao.getAll(server)).thenReturn(table) }
    }
    private val database = mock(AppDatabase::class.java).also { whenever(it.playlistDao()).thenReturn(playlistDao) }

    private fun savedPlaylists(): LiveData<List<Playlist>> =
        mockStatic(AppDatabase::class.java).use { db ->
            db.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(database)
            mockStatic(ActiveServer::class.java).use { active ->
                active.`when`<LiveData<String?>> { ActiveServer.serverIdLiveData() }.thenReturn(activeServer)
                PlaylistRepository().savedPlaylists
            }
        }

    private fun ids(playlists: List<Playlist>) = playlists.map { it.id }

    @Test
    fun itIsTheSavedPlaylistsOfTheActiveServer() {
        val seen = mutableListOf<List<String>>()
        savedPlaylists().observeForever { seen += ids(it) }

        assertEquals(listOf(listOf("a1", "a2")), seen)
    }

    @Test
    fun aServerSwitchShowsTheNewServersPlaylistsOnly() {
        val seen = mutableListOf<List<String>>()
        savedPlaylists().observeForever { seen += ids(it) }

        activeServer.value = "b"
        // The old server's table changes after the switch: it is no longer the one being read.
        tables.getValue("a").value = listOf(Playlist("a1"))

        assertEquals(listOf(listOf("a1", "a2"), listOf("b1")), seen)
    }

    @Test
    fun noActiveServerIsNoPlaylistsAndTheTableIsNotAsked() {
        activeServer.value = null
        val seen = mutableListOf<List<String>>()
        savedPlaylists().observeForever { seen += ids(it) }

        assertEquals(listOf(emptyList<String>()), seen)
    }

    @Test
    fun aTableThatChangesEmitsAgain() {
        val seen = mutableListOf<List<String>>()
        savedPlaylists().observeForever { seen += ids(it) }

        tables.getValue("a").value = listOf(Playlist("a2"))

        assertEquals(listOf(listOf("a1", "a2"), listOf("a2")), seen)
    }
}
