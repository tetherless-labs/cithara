package com.gesaracino.cithara.repository

import android.app.Application
import android.os.Looper
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.radio.RadioRead
import com.gesaracino.cithara.library.radio.RadioStationValue
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.UnsupportedOperation
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.viewmodel.RadioEditorViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.*
import org.robolectric.Shadows.shadowOf

/** Foreground acknowledgement means a durable radio intent, not a server acknowledgement. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class RadioRepositoryEditTest {
    @get:Rule val instant = InstantTaskExecutorRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val db = TestDatabases.inMemory(context)
    private val changes = ServerChangeCounter()
    private val profiles = ServerProfileStore(FakeSharedPreferences())
    private val capabilities = OperationCapabilities(profiles, { "a" }, { 1_700_000_000_000L }, RadioCapabilities.OPERATIONS)
    private var allowSave = true
    private var outcome: (String) -> WriteResult = { WriteResult.Confirmed(it) }
    private val calls = mutableListOf<Pair<WriteOperation, List<Pair<String, String>>>>()
    private val original = RadioStationValue("r1", "Old", "http://old", null)
    private var remote = listOf(original)
    private val outbox = RadioOutbox(db, changes, { RadioRead.Fresh(remote) }, { _, revision, operation, params ->
        calls += operation to params
        if (operation == WriteOperation.CREATE_INTERNET_RADIO_STATION && outcome(revision) is WriteResult.Confirmed)
            remote = remote + RadioStationValue("created", "Name", "http://stream", "http://home")
        outcome(revision)
    }, { false }, { capabilities })
    private val repository = RadioRepository(capabilities, profiles, { "a" }, changes, { _, _ -> },
        { server, epoch, action, id, name, stream, home, done ->
            val result = runBlocking {
                allowSave && when (action) {
                    "create" -> outbox.create(server, epoch, name, stream, home) != null
                    "update" -> outbox.edit(server, epoch, id, name, stream, home)
                    "delete" -> outbox.delete(server, epoch, id)
                    else -> false
                }
            }
            done.accept(result)
        })

    init {
        db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
        db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = original.id, name = original.name, streamUrl = original.stream))
    }
    @After fun close() { db.close() }
    private fun flush() = runBlocking { OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a") }
    private fun rows() = db.outboxDao().forKindSync("a", RadioOutbox.KIND)

    @Test fun createCommitsBeforeSendingAndConfirmedDeliveryUsesExactPayload() {
        val results = mutableListOf<RadioRepository.WriteResult>()
        repository.createInternetRadioStation("Name", "http://stream", "http://home") { results += it }
        assertEquals(RadioRepository.WriteResult.Kind.PENDING, results.single().kind)
        assertEquals(1, rows().size); assertTrue(calls.isEmpty())
        flush()
        assertEquals(WriteOperation.CREATE_INTERNET_RADIO_STATION, calls.single().first)
        assertEquals(listOf("name" to "Name", "streamUrl" to "http://stream", "homepageUrl" to "http://home"), calls.single().second)
        assertTrue(rows().isEmpty())
    }

    @Test fun updateAndDeleteUseTheExactIdAndParameters() {
        repository.updateInternetRadioStation("r1", "Name", "http://stream", "http://home") {}
        flush()
        assertEquals(WriteOperation.UPDATE_INTERNET_RADIO_STATION, calls.single().first)
        assertEquals(listOf("id" to "r1", "name" to "Name", "streamUrl" to "http://stream", "homepageUrl" to "http://home"), calls.single().second)
        remote = listOf(RadioStationValue("r1", "Name", "http://stream", "http://home"))
        calls.clear()
        repository.deleteInternetRadioStation("r1") {}
        flush()
        assertEquals(WriteOperation.DELETE_INTERNET_RADIO_STATION, calls.single().first)
        assertEquals(listOf("id" to "r1"), calls.single().second)
    }

    @Test fun refusalAfterEnqueueIsPersistedAndDoesNotChangeTheForegroundAcknowledgement() {
        // A write answer never decides that the operation is missing: this is an ordinary refusal of the change.
        outcome = { WriteResult.Refused(it, "SUBSONIC_10") }
        val results = mutableListOf<RadioRepository.WriteResult>()
        repository.createInternetRadioStation("Name", "http://stream", "http://home") { results += it }
        flush()
        assertEquals(RadioRepository.WriteResult.Kind.PENDING, results.single().kind)
        assertEquals(OutboxProcessor.REFUSED, rows().single().state)
    }

    @Test fun unavailableSaveAndKnownUnsupportedAreReportedWithoutDispatch() {
        allowSave = false
        val result = mutableListOf<RadioRepository.WriteResult>()
        repository.createInternetRadioStation("Name", "http://stream", "http://home") { result += it }
        assertEquals(RadioRepository.WriteResult.Kind.SERVER_ERROR_UNKNOWN, result.single().kind)
        // The server's API version predates the radio writes (1.16.0): documented, so refused at once.
        profiles.put("a", ServerProfile(apiVersion = "1.15.0"))
        repository.deleteInternetRadioStation("r1") { result += it }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(RadioRepository.WriteResult.Kind.NOT_SUPPORTED, result.last().kind)
        assertTrue(rows().isEmpty()); assertTrue(calls.isEmpty())
    }

    @Test fun aServerWithoutTheListRefusesCreateUpdateAndDeleteAtOnce() {
        profiles.put("a", ServerProfile(apiVersion = "1.8.0"))
        val results = mutableListOf<RadioRepository.WriteResult>()
        repository.createInternetRadioStation("Name", "http://stream", "http://home") { results += it }
        repository.updateInternetRadioStation("r1", "Name", "http://stream", "http://home") { results += it }
        repository.deleteInternetRadioStation("r1") { results += it }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(List(3) { RadioRepository.WriteResult.Kind.NOT_SUPPORTED }, results.map { it.kind })
        assertTrue(rows().isEmpty()); assertTrue(calls.isEmpty())
    }

    @Test fun aLegacyRecordOfAMissingOperationNeverRefusesASave() {
        val legacy = UnsupportedOperation(1_700_000_000_000L)
        profiles.put("a", ServerProfile(unsupportedOperations = RadioCapabilities.OPERATIONS.associateWith { legacy }))
        val results = mutableListOf<RadioRepository.WriteResult>()
        repository.createInternetRadioStation("Name", "http://stream", "http://home") { results += it }
        repository.updateInternetRadioStation("r1", "Name", "http://stream", "http://home") { results += it }
        repository.deleteInternetRadioStation("r1") { results += it }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(List(3) { RadioRepository.WriteResult.Kind.PENDING }, results.map { it.kind })
        assertTrue("the old records are dropped", profiles.get("a").unsupportedOperations.isEmpty())
    }

    @Test fun anAmpacheErrorZeroNeverRefusesASaveAndIsNeverRemembered() {
        // The first change is delivered and answered with Ampache's generic error 0: unresolved, not "not supported".
        outcome = { WriteResult.Uncertain(it, "SUBSONIC_0") }
        val first = mutableListOf<RadioRepository.WriteResult>()
        repository.updateInternetRadioStation("r1", "Name", "http://stream", "http://home") { first += it }
        flush()
        val second = mutableListOf<RadioRepository.WriteResult>()
        repository.deleteInternetRadioStation("r1") { second += it }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(RadioRepository.WriteResult.Kind.PENDING, first.single().kind)
        assertEquals(RadioRepository.WriteResult.Kind.PENDING, second.single().kind)
        assertTrue(profiles.get("a").unsupportedOperations.isEmpty())
    }

    @Test fun withNothingRecordedTheWritesAreQueuedAsBefore() {
        val results = mutableListOf<RadioRepository.WriteResult>()
        repository.createInternetRadioStation("Name", "http://stream", "http://home") { results += it }
        repository.updateInternetRadioStation("r1", "Name", "http://stream", "http://home") { results += it }
        repository.deleteInternetRadioStation("r1") { results += it }
        assertEquals(List(3) { RadioRepository.WriteResult.Kind.PENDING }, results.map { it.kind })
        assertTrue(rows().isNotEmpty())
    }

    @Test fun theDialogMessageOnNotSupportedOffersLocalOnlyForANewStation() {
        profiles.put("a", ServerProfile(apiVersion = "1.15.0"))
        val add = RadioEditorViewModel(context, repository)
        add.createRadio("Name", "http://stream", "http://home", null)
        shadowOf(Looper.getMainLooper()).idle()
        val addMessage = add.errorMessage.value!!
        assertEquals(context.getString(R.string.radio_dialog_not_supported_add), addMessage)
        assertTrue(addMessage, addMessage.contains(context.getString(R.string.radio_editor_source_label)) && addMessage.contains(context.getString(R.string.radio_editor_source_local)))
        val edit = RadioEditorViewModel(context, repository)
        mockStatic(ActiveServer::class.java).use { active ->
            active.`when`<String?> { ActiveServer.current() }.thenReturn("a")
            edit.setRadioToEdit(InternetRadioStation(id = "r1", ownerServerId = "a", ownerEpoch = com.gesaracino.cithara.library.LibraryGraph.serverChangeCounter.current("a")))
            edit.updateRadio("Name", "http://stream", "http://home", null)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(context.getString(R.string.radio_dialog_not_supported_edit), edit.errorMessage.value)
        assertFalse(edit.isWritePending)
        assertTrue(rows().isEmpty())
    }

    @Test fun editorDistinguishesQueuedFromFailureAndKeepsLocalActionsLocal() {
        val viewModel = RadioEditorViewModel(context, repository)
        viewModel.createRadio("Name", "http://stream", "http://home", null)
        assertEquals(true, viewModel.isSuccess.value); assertTrue(viewModel.isWritePending)
        allowSave = false
        viewModel.createRadio("Name", "http://stream", "http://home", null)
        assertEquals(false, viewModel.isSuccess.value); assertFalse(viewModel.isWritePending)
        assertEquals(context.getString(R.string.error_server_unknown), viewModel.errorMessage.value)
        profiles.put("a", ServerProfile(apiVersion = "1.15.0"))
        viewModel.createRadio("Name", "http://stream", "http://home", null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(context.getString(R.string.radio_dialog_not_supported_add), viewModel.errorMessage.value)
        assertFalse(viewModel.isWritePending)
        val local = mock(RadioRepository::class.java)
        `when`(local.isLocalStation("local_1")).thenReturn(true)
        doAnswer { invocation -> (invocation.arguments[5] as Runnable).run(); null }
            .`when`(local).updateLocalStation(any(), any(), any(), isNull(), isNull(), any())
        doAnswer { invocation -> (invocation.arguments[4] as Runnable).run(); null }
            .`when`(local).createLocalStation(any(), any(), isNull(), isNull(), any())
        doAnswer { invocation -> (invocation.arguments[1] as Runnable).run(); null }
            .`when`(local).deleteLocalStation(any(), any())
        // Local actions never need an active server or create a server outbox intent.
        val localEditor = RadioEditorViewModel(context, local)
        localEditor.setRadioToEdit(InternetRadioStation(id = "local_1"))
        localEditor.updateRadio("Local", "http://local", null, null)
        assertEquals(true, localEditor.isSuccess.value)
        assertFalse(localEditor.isWritePending)
        verify(local).updateLocalStation(eq("local_1"), eq("Local"), eq("http://local"), isNull(), isNull(), any())
        verify(local, never()).updateInternetRadioStation(any(), any(), any(), any(), any())
        localEditor.deleteRadio()
        assertEquals(true, localEditor.isSuccess.value)
        verify(local).deleteLocalStation(eq("local_1"), any())
        val localCreate = RadioEditorViewModel(context, local)
        localCreate.setLocal(true)
        localCreate.createRadio("Local", "http://local", null, null)
        assertEquals(true, localCreate.isSuccess.value)
        assertFalse(localCreate.isWritePending)
        verify(local).createLocalStation(eq("Local"), eq("http://local"), isNull(), isNull(), any())
        verify(local, never()).createInternetRadioStation(any(), any(), any(), any())
        verify(local, never()).deleteInternetRadioStation(any(), any())
    }
}
