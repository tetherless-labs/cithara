package com.gesaracino.cithara.repository

import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import java.util.function.Consumer

class PlaylistRepositoryMetadataTest {
    @Test fun combinedSavePassesBothNameAndOrderedTracksAndReportsQueued() {
        val db = mock(AppDatabase::class.java)
        mockStatic(AppDatabase::class.java).use { staticDb ->
            staticDb.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(db)
            var capturedName: String? = null
            var capturedTracks: List<String>? = null
            val repository = object : PlaylistRepository(ServerChangeCounter()) {
                override fun enqueueMetadata(id: String, name: String, songs: ArrayList<String>, callback: Consumer<Boolean>) {
                    assertEquals("p", id)
                    capturedName = name
                    capturedTracks = songs.toList()
                    callback.accept(true)
                }
            }
            var outcome = "none"
            repository.updatePlaylist("p", "New name", arrayListOf("a", "a", "b"), object : PlaylistRepository.PlaylistActionCallback {
                override fun onSuccess() { outcome = "success" }
                override fun onFailure() { outcome = "failure" }
                override fun onQueued() { outcome = "queued" }
            })
            assertEquals("New name", capturedName)
            assertEquals(listOf("a", "a", "b"), capturedTracks)
            assertEquals("queued", outcome)
        }
    }
}
