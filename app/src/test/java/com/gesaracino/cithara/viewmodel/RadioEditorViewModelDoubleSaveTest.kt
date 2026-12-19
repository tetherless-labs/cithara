package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.repository.RadioRepository
import com.gesaracino.cithara.repository.RadioRepository.WriteListener
import com.gesaracino.cithara.repository.RadioRepository.WriteResult
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq

/**
 * A second tap on Save while the first save has not been answered changes nothing: one add (or one
 * edit) is submitted, however many times the button is pressed. When the answer keeps the dialog open
 * (an error), the next tap saves again. The repository never answers until the test says so.
 */
@RunWith(AndroidJUnit4::class)
class RadioEditorViewModelDoubleSaveTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val serverListeners = mutableListOf<WriteListener>()
    private val localCompletions = mutableListOf<Runnable>()
    private var serverCreates = 0
    private var serverUpdates = 0
    private var localCreates = 0
    private var localUpdates = 0

    private val repository = mock(RadioRepository::class.java).also { repo ->
        doReturn(true).`when`(repo).isLocalStation(eq("local_1"))
        doAnswer { serverCreates++; serverListeners += it.arguments[3] as WriteListener; null }
            .`when`(repo).createInternetRadioStation(anyOrNull(), anyOrNull(), anyOrNull(), any())
        doAnswer { serverUpdates++; serverListeners += it.arguments[4] as WriteListener; null }
            .`when`(repo).updateInternetRadioStation(any(), anyOrNull(), anyOrNull(), anyOrNull(), any())
        doAnswer { localCreates++; localCompletions += it.arguments[4] as Runnable; null }
            .`when`(repo).createLocalStation(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any())
        doAnswer { localUpdates++; localCompletions += it.arguments[5] as Runnable; null }
            .`when`(repo).updateLocalStation(any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any())
    }

    private val viewModel = RadioEditorViewModel(application, repository)
    private lateinit var activeServer: MockedStatic<ActiveServer>

    @Before
    fun signedInToServerA() {
        activeServer = mockStatic(ActiveServer::class.java)
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn("srv-a")
    }

    @After
    fun release() = activeServer.close()

    private fun editingOnTheActiveServer() {
        viewModel.setRadioToEdit(InternetRadioStation().apply {
            id = "r1"
            ownerServerId = "srv-a"
            ownerEpoch = LibraryGraph.serverChangeCounter.current("srv-a")
        })
    }

    private fun answer(index: Int, kind: WriteResult.Kind) {
        val result = mock(WriteResult::class.java)
        org.mockito.Mockito.`when`(result.kind).thenReturn(kind)
        serverListeners[index].onResult(result)
    }

    @Test
    fun twoTapsOnAddSubmitOneStation() {
        viewModel.createRadio("Station", "https://example.com/s", null, null)
        viewModel.createRadio("Station", "https://example.com/s", null, null)
        assertEquals(1, serverCreates)
    }

    @Test
    fun twoTapsOnEditSubmitOneChange() {
        editingOnTheActiveServer()
        viewModel.updateRadio("Station", "https://example.com/s", null, null)
        viewModel.updateRadio("Station", "https://example.com/s", null, null)
        assertEquals(1, serverUpdates)
    }

    @Test
    fun anAnswerThatKeepsTheDialogOpenAllowsANewSave() {
        viewModel.createRadio("Station", "https://example.com/s", null, null)
        answer(0, WriteResult.Kind.SERVER_ERROR_UNKNOWN)
        assertTrue(viewModel.errorMessage.value != null)
        viewModel.createRadio("Station", "https://example.com/s", null, null)
        assertEquals(2, serverCreates)
        answer(1, WriteResult.Kind.PENDING)
        assertEquals(true, viewModel.isSuccess.value)
    }

    @Test
    fun twoTapsOnAStationOnThePhoneSubmitOneChange() {
        viewModel.setLocal(true)
        viewModel.createRadio("Station", "https://example.com/s", null, null)
        viewModel.createRadio("Station", "https://example.com/s", null, null)
        assertEquals(1, localCreates)
        localCompletions.single().run()

        val editor = RadioEditorViewModel(application, repository)
        editor.setRadioToEdit(InternetRadioStation().apply { id = "local_1" })
        editor.updateRadio("Station", "https://example.com/s", null, null)
        editor.updateRadio("Station", "https://example.com/s", null, null)
        assertEquals(1, localUpdates)
    }
}
