package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.repository.DirectoryRepository
import com.gesaracino.cithara.subsonic.models.Artist
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Index
import com.gesaracino.cithara.subsonic.models.Indexes
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import java.util.function.Consumer

/** OUX-2.05: the top level of a music folder follows the shared state machine, per folder id. */
class IndexViewModelStateTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class Request(val id: String?, private val live: MutableLiveData<Indexes>, private val outcome: Consumer<Boolean>) {
        /** An answer with this many artists and this many songs of its own. */
        fun answer(artists: Int = 0, songs: Int = 0) {
            live.value = Indexes().apply {
                indices = listOf(Index().apply { this.artists = (1..artists).map { Artist("a$it") } })
                children = (1..songs).map { Child("s$it") }
            }
            outcome.accept(false)
        }

        fun fail() = outcome.accept(true)
    }

    private val requests = mutableListOf<Request>()
    private val repository = mock(DirectoryRepository::class.java).also { repo ->
        doAnswer { invocation ->
            val live = MutableLiveData<Indexes>()
            @Suppress("UNCHECKED_CAST")
            requests += Request(invocation.arguments[0] as String?, live, invocation.arguments[2] as Consumer<Boolean>)
            live
        }.`when`(repo).getIndexes(anyOrNull<String>(), anyOrNull<Long>(), any<Consumer<Boolean>>())
    }
    private val offline = MutableLiveData(false)
    private val viewModel by lazy { IndexViewModel(mock(Application::class.java), repository, offline, 0L) }

    private fun watch(id: String): () -> SectionState? {
        var seen: SectionState? = null
        viewModel.state(id).observeForever { seen = it }
        return { seen }
    }

    @Test
    fun offlineAFolderNeverOpenedIsTheOfflineText() {
        offline.value = true
        val state = watch("f")
        viewModel.load("f")
        requests.single().fail()
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state())
    }

    @Test
    fun anOnlineFailureIsCouldNotUpdateAndLoadingComesFirst() {
        val state = watch("f")
        viewModel.load("f")
        assertEquals(SectionState.LOADING, state())
        requests.single().fail()
        assertEquals(SectionState.NOTICE_ONLY, state())
    }

    @Test
    fun artistsOrOwnSongsAreDataAndNothingIsEmpty() {
        val withArtists = watch("a")
        val withSongs = watch("b")
        val nothing = watch("c")
        listOf("a", "b", "c").forEach { viewModel.load(it) }
        requests[0].answer(artists = 2)
        requests[1].answer(songs = 1)
        requests[2].answer()
        assertEquals(SectionState.DATA, withArtists())
        assertEquals(SectionState.DATA, withSongs())
        assertEquals(SectionState.EMPTY, nothing())
    }

    @Test
    fun theIndexesAreKeptPerIdAndAFailedReloadAddsTheNotice() {
        val state = watch("f")
        viewModel.load("f")
        requests[0].answer(artists = 1)
        viewModel.load("f")
        requests[1].fail()
        assertEquals(SectionState.DATA_WITH_NOTICE, state())
        assertNotNull(viewModel.getIndexes("f").value)
    }

    @Test
    fun aReconnectReloadsAFailedFolderOnce() {
        val state = watch("f")
        viewModel.load("f")
        requests[0].fail()
        viewModel.onReconnects(1)
        viewModel.onReconnects(1)
        assertEquals(2, requests.size)
        requests[1].answer(artists = 1)
        assertEquals(SectionState.DATA, state())
    }
}
