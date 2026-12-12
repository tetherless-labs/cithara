package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.repository.SharingRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.whenever

/**
 * PLAYLIST-005 (F-18): the editor hands selected occurrences to the durable enqueue seam. The
 * outbox, not this ViewModel, filters duplicates against a fresh server base.
 */
class PlaylistEditorViewModelAddToExistingTest {
    @get:Rule val instantTaskExecutor = InstantTaskExecutorRule()

    private val repository: PlaylistRepository = mock(PlaylistRepository::class.java)
    private val callback: PlaylistRepository.AddToPlaylistCallback = mock(PlaylistRepository.AddToPlaylistCallback::class.java)
    private val existing = Playlist("pl-9").also { it.name = "Road trip" }

    private fun viewModel(vararg songIds: String) =
        PlaylistEditorViewModel(mock(Application::class.java), repository, mock(SharingRepository::class.java)).also { vm ->
            vm.setSongsToAdd(ArrayList(songIds.map { Child(it) }))
        }

    @Test
    fun selectedOccurrencesGoToDurableEnqueueAndQueuedResultReturnsToCaller() {
        whenever(repository.addSongsToPlaylistModels(any<String>(), any<List<Child>>(), anyOrNull<Boolean>(), any())).thenAnswer { invocation ->
            (invocation.arguments[3] as PlaylistRepository.AddToPlaylistCallback).onQueued()
            null
        }
        val viewModel = viewModel("a", "a", "b")

        viewModel.addSongsToExisting(existing, callback)

        val additions = argumentCaptor<List<Child>>()
        verify(repository).addSongsToPlaylistModels(eq("pl-9"), additions.capture(), isNull(), eq(callback))
        assertEquals(listOf("a", "a", "b"), additions.firstValue.map { it.id })
        verify(callback).onQueued()
        verify(repository, never()).createPlaylist(any(), any(), any(), any())
    }

    @Test
    fun playlistReuseCheckStillPassesTheRepositoryAnswerThrough() {
        val existingAnswer = Playlist("pl-9").also { it.name = "Road trip" }
        whenever(repository.findPlaylistTheServerWouldReuse(eq("Road trip"), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            (invocation.arguments[1] as java.util.function.Consumer<Playlist?>).accept(existingAnswer)
        }
        val asked = mutableListOf<Playlist?>()

        viewModel("a").findPlaylistTheServerWouldReuse("Road trip") { asked += it }

        assertEquals(listOf(existingAnswer), asked)
    }
}
