package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.RadioRepository
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.viewmodel.RadioEditorViewModel.Change
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq

/**
 * The radio editor names what it did when a write succeeds: a deleted station is "deleted", not
 * "updated", and a deletion waiting for the server says so. The repository is a mock that answers at
 * once, for the stations stored on the device.
 */
class RadioEditorViewModelMessageTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val localId = "local_1"

    private val repository = mock(RadioRepository::class.java).also { repo ->
        doReturn(true).`when`(repo).isLocalStation(eq(localId))
        doAnswer { (it.arguments[4] as Runnable).run(); null }
            .`when`(repo).createLocalStation(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any())
        doAnswer { (it.arguments[5] as Runnable).run(); null }
            .`when`(repo).updateLocalStation(any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any())
        doAnswer { (it.arguments[1] as Runnable).run(); null }
            .`when`(repo).deleteLocalStation(any(), any())
    }

    private val viewModel = RadioEditorViewModel(mock(Application::class.java), repository)

    private fun editing(id: String) = viewModel.setRadioToEdit(InternetRadioStation().apply {
        this.id = id
        name = "Station"
    })

    /** The message the dialog shows for the last write, which must have succeeded. */
    private fun messageShown(): Int {
        assertTrue("the write succeeded", viewModel.isSuccess.value == true)
        return RadioEditorViewModel.successMessage(viewModel.lastChange, viewModel.isWritePending)
    }

    @Test
    fun deletingAStationSaysItWasDeleted() {
        editing(localId)
        viewModel.deleteRadio()

        assertEquals(Change.DELETED, viewModel.lastChange)
        assertEquals(R.string.radio_editor_dialog_deleted, messageShown())
    }

    @Test
    fun savingAnEditedStationSaysItWasUpdated() {
        editing(localId)
        viewModel.updateRadio("Station", "https://example.com/stream", null, null)

        assertEquals(R.string.radio_editor_dialog_updated, messageShown())
    }

    @Test
    fun addingAStationSaysItWasAdded() {
        viewModel.setLocal(true)
        viewModel.createRadio("Station", "https://example.com/stream", null, null)

        assertEquals(R.string.radio_editor_dialog_added, messageShown())
    }

    @Test
    fun aSaveAfterADeleteInTheSameDialogSaysUpdatedAgain() {
        editing(localId)
        viewModel.deleteRadio()
        viewModel.updateRadio("Station", "https://example.com/stream", null, null)

        assertEquals(R.string.radio_editor_dialog_updated, messageShown())
    }

    @Test
    fun eachChangeHasItsOwnMessage() {
        assertEquals(R.string.radio_editor_dialog_added, RadioEditorViewModel.successMessage(Change.ADDED, false))
        assertEquals(R.string.radio_editor_dialog_updated, RadioEditorViewModel.successMessage(Change.UPDATED, false))
        assertEquals(R.string.radio_editor_dialog_deleted, RadioEditorViewModel.successMessage(Change.DELETED, false))
    }

    @Test
    fun aDeletionWaitingForTheServerSaysSoAndOtherChangesKeepTheirMessage() {
        assertEquals(R.string.radio_pending_delete, RadioEditorViewModel.successMessage(Change.DELETED, true))
        assertEquals(R.string.radio_pending_saved, RadioEditorViewModel.successMessage(Change.ADDED, true))
        assertEquals(R.string.radio_pending_saved, RadioEditorViewModel.successMessage(Change.UPDATED, true))
    }
}
