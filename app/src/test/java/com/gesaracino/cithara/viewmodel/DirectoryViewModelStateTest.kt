package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.repository.DirectoryRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Directory
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import java.util.function.Consumer

/**
 * OUX-2.05: the directory pages follow the shared state machine, per folder id. The repository is a
 * mock whose requests the test ends one at a time: an answer posts the directory, then reports.
 */
class DirectoryViewModelStateTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class Request(val id: String, private val live: MutableLiveData<Directory>, private val outcome: Consumer<Boolean>) {
        fun answer(vararg names: String) {
            live.value = Directory(children = names.map { Child(it) }, id = id, name = "Folder $id")
            outcome.accept(false)
        }

        fun fail() = outcome.accept(true)
    }

    private val requests = mutableListOf<Request>()
    private val repository = mock(DirectoryRepository::class.java).also { repo ->
        doAnswer { invocation ->
            val live = MutableLiveData<Directory>()
            @Suppress("UNCHECKED_CAST")
            requests += Request(invocation.arguments[0] as String, live, invocation.arguments[1] as Consumer<Boolean>)
            live
        }.`when`(repo).getMusicDirectory(any<String>(), any<Consumer<Boolean>>())
    }
    private val offline = MutableLiveData(false)
    private var reconnectsAtStart = 0L
    private val viewModel by lazy { DirectoryViewModel(mock(Application::class.java), repository, offline, reconnectsAtStart) }

    /** Keeps the page's state observed, as a screen does, and returns a reader of it. */
    private fun watch(id: String): () -> SectionState? {
        var seen: SectionState? = null
        viewModel.state(id).observeForever { seen = it }
        return { seen }
    }

    @Test
    fun beforeTheAnswerThePageIsLoading() {
        val state = watch("a")
        viewModel.load("a")
        assertEquals(SectionState.LOADING, state())
    }

    @Test
    fun offlineAPageNeverLoadedSaysNothingIsSaved() {
        offline.value = true
        val state = watch("a")
        viewModel.load("a")
        requests.single().fail()
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state())
    }

    @Test
    fun anOnlineFailureWithoutDataIsTheCouldNotUpdateMessage() {
        val state = watch("a")
        viewModel.load("a")
        requests.single().fail()
        assertEquals(SectionState.NOTICE_ONLY, state())
    }

    @Test
    fun anAnswerWithChildrenIsDataAndAnEmptyOneIsEmpty() {
        val full = watch("a")
        val empty = watch("b")
        viewModel.load("a")
        viewModel.load("b")
        requests[0].answer("x", "y")
        requests[1].answer()
        assertEquals(SectionState.DATA, full())
        assertEquals(SectionState.EMPTY, empty())
    }

    @Test
    fun theDataIsKeptPerIdAndSurvivesAFailedReload() {
        val parent = watch("parent")
        viewModel.load("parent")
        requests[0].answer("one")
        viewModel.load("child")
        requests[1].fail()

        // Back to the parent: its answer is still there, the new request fails and adds the notice.
        var shown: Directory? = null
        viewModel.getDirectory("parent").observeForever { shown = it }
        assertEquals("Folder parent", shown?.name)
        viewModel.load("parent")
        requests[2].fail()
        assertEquals(SectionState.DATA_WITH_NOTICE, parent())
        assertEquals("Folder parent", shown?.name)
        assertNull(viewModel.getDirectory("child").value)
    }

    @Test
    fun offlineTheKeptPageStaysDataWithoutASecondNotice() {
        val parent = watch("parent")
        viewModel.load("parent")
        requests[0].answer("one")
        offline.value = true
        assertEquals(SectionState.DATA, parent())
    }

    @Test
    fun aRequestOnItsWayIsNotSentTwice() {
        watch("a")
        viewModel.load("a")
        viewModel.load("a")
        assertEquals(1, requests.size)
    }

    @Test
    fun aReconnectReloadsAFailedVisiblePageOnce() {
        val state = watch("a")
        viewModel.load("a")
        requests[0].fail()
        assertEquals(SectionState.NOTICE_ONLY, state())

        viewModel.onReconnects(1)
        assertEquals(2, requests.size)
        assertEquals(SectionState.LOADING, state())
        requests[1].answer("x")
        assertEquals(SectionState.DATA, state())

        // The same count again, and a reconnect when nothing failed, send nothing.
        viewModel.onReconnects(1)
        viewModel.onReconnects(2)
        assertEquals(2, requests.size)
    }

    @Test
    fun aReconnectBeforeTheViewModelExistedIsNotCounted() {
        reconnectsAtStart = 3
        val state = watch("a")
        viewModel.load("a")
        requests[0].fail()
        viewModel.onReconnects(3)
        assertEquals(1, requests.size)
        assertEquals(SectionState.NOTICE_ONLY, state())
    }

    @Test
    fun theKeptPagesAreBounded() {
        for (i in 0 until 40) viewModel.load("d$i")
        requests.forEach { it.answer("x") }
        // The oldest are gone: loading one again asks the server and holds nothing until it answers.
        assertNull(viewModel.getDirectory("d0").value)
        assertEquals(40, requests.size)
    }
}
