package com.gesaracino.cithara.ui.dialog

import com.gesaracino.cithara.testutil.awaitOnTheMainThread
import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.repository.SharingRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.viewmodel.PlaylistEditorViewModel
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.MockedStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.whenever
import kotlinx.coroutines.flow.MutableStateFlow
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.OfflineMode
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.util.function.Consumer

/**
 * PLAYLIST-005 (F-18): creating a playlist whose name is one the server would reuse and refill asks first.
 * The real dialog and view model run over a mocked repository, whose check ([PlaylistRepository.findPlaylistTheServerWouldReuse])
 * answers at once with the playlist it is told to (null: no clash). Each answer must do what its button says:
 * "Add songs" adds to the existing playlist and creates nothing, "Replace songs" is the plain create (the server
 * refills the playlist), Cancel sends nothing and leaves the editor open with its Save button back.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaylistEditorDialogSameNameTest {

    // What Robolectric's network says is not this test's business: online, fixed (a test goes offline on its own).
    private val realOfflineSource = OfflineNotice.offlineSource
    private lateinit var activeServer: MockedStatic<com.gesaracino.cithara.library.server.ActiveServer>
    private lateinit var networkGraph: MockedStatic<NetworkGraph>

    @Before
    fun beOnline() {
        OfflineNotice.offlineSource = { false }
        activeServer = mockStatic(com.gesaracino.cithara.library.server.ActiveServer::class.java)
        activeServer.`when`<String?> { com.gesaracino.cithara.library.server.ActiveServer.current() }
            .thenReturn("playlist-same-name-test-server")
        activeServer.`when`<kotlinx.coroutines.flow.StateFlow<String?>> { com.gesaracino.cithara.library.server.ActiveServer.serverId }
            .thenReturn(MutableStateFlow("playlist-same-name-test-server"))
        val online = mock(OfflineMode::class.java).also { whenever(it.current()).thenReturn(false) }
        networkGraph = mockStatic(NetworkGraph::class.java)
        networkGraph.`when`<OfflineMode> { NetworkGraph.offlineMode }.thenReturn(online)
    }

    @After
    fun restoreTheOfflineSource() {
        activeServer.close()
        networkGraph.close()
        OfflineNotice.offlineSource = realOfflineSource
    }

    private val repository: PlaylistRepository = mock(PlaylistRepository::class.java)
    private val existing = Playlist("pl-9").also { it.name = "Road trip" }

    private fun answerWith(reused: Playlist?) {
        whenever(repository.findPlaylistTheServerWouldReuse(eq("Road trip"), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            (it.arguments[1] as Consumer<Playlist?>).accept(reused)
        }
        whenever(repository.getPlaylistSongs(any<String>())).thenReturn(MutableLiveData(emptyList<Child>()))
    }

    /** The editor dialog opened with one song to add, the name typed and Save tapped; the editor and the dialog shown, if any. */
    private fun tapSave(): Pair<AlertDialog, AlertDialog?> {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).also {
            it.get().setTheme(R.style.AppTheme)
        }.create().start().resume().get()
        // The dialog takes its view model from the activity: this one has the mocked repository.
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PlaylistEditorViewModel::class.java
                    .getDeclaredConstructor(Application::class.java, PlaylistRepository::class.java, SharingRepository::class.java)
                    .apply { isAccessible = true }
                    .newInstance(ApplicationProvider.getApplicationContext<Application>(), repository, mock(SharingRepository::class.java)) as T
        }
        ViewModelProvider(activity, factory).get(PlaylistEditorViewModel::class.java)

        val editor = PlaylistEditorDialog(null)
        editor.arguments = Bundle().apply { putParcelableArrayList(Constants.TRACKS_OBJECT, arrayListOf(Child("a"))) }
        editor.show(activity.supportFragmentManager, "editor")
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = editor.dialog as AlertDialog
        assertNotNull("the editor is showing", dialog)
        dialog.findViewById<TextView>(R.id.playlist_name_text_view)!!.text = "Road trip"
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        return dialog to (ShadowDialog.getLatestDialog() as? AlertDialog)?.takeIf { it !== dialog }
    }

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<Application>().getString(id)

    @Test
    fun noPlaylistOfThatNameCreatesAtOnceWithNoQuestion() {
        answerWith(null)

        val (_, question) = tapSave()

        assertEquals("no question", null, question)
        verify(repository).createPlaylist(isNull(), eq("Road trip"), eq(arrayListOf("a")), any())
        verify(repository, never()).addSongToPlaylist(any(), any(), any(), any())
    }

    @Test
    fun aPlaylistOfThatNameAsksWhichOfTheThreeAndSendsNothingYet() {
        answerWith(existing)

        val (editor, question) = tapSave()

        assertEquals(null, question)
        assertTrue(editor.isShowing)
        assertEquals(android.view.View.VISIBLE, editor.findViewById<android.view.View>(R.id.playlist_name_conflict_card)!!.visibility)
        assertEquals(text(R.string.playlist_name_exists_add), editor.findViewById<TextView>(R.id.action_message_primary)!!.text.toString())
        assertEquals(text(R.string.playlist_name_exists_replace), editor.findViewById<TextView>(R.id.action_message_secondary)!!.text.toString())
        assertEquals(text(R.string.playlist_name_exists_cancel), editor.findViewById<TextView>(R.id.action_message_tertiary)!!.text.toString())
        val message = editor.findViewById<TextView>(R.id.action_message_description)!!.text.toString()
        assertTrue("the message names the playlist: $message", message.contains("Road trip"))
        verify(repository, never()).createPlaylist(any(), any(), any(), any())
        verify(repository, never()).addSongToPlaylist(any(), any(), any(), any())
    }

    @Test
    fun addSongsAddsToTheExistingPlaylistAndCreatesNothing() {
        answerWith(existing)
        val (editor, _) = tapSave()

        editor.findViewById<android.view.View>(R.id.action_message_primary)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val callback = org.mockito.kotlin.argumentCaptor<PlaylistRepository.AddToPlaylistCallback>()
        verify(repository).addSongsToPlaylistModels(eq("pl-9"), any(), isNull(), callback.capture())
        verify(repository, never()).addSongToPlaylist(any(), any(), any(), any())
        verify(repository, never()).createPlaylist(any(), any(), any(), any())
        // Online the queued add goes out at once: it says it is done, not that it waits.
        callback.firstValue.onQueued()
        // The text waits for the phone's answer about a likely question, off the main thread.
        awaitOnTheMainThread { ShadowToast.getLatestToast() != null }
        assertEquals("Added to Road trip", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun aReplaceQueuedOfflineSaysItIsKeptOnThePhone() {
        answerWith(existing)
        val (editor, _) = tapSave()
        editor.findViewById<android.view.View>(R.id.action_message_secondary)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val callback = org.mockito.kotlin.argumentCaptor<PlaylistRepository.PlaylistActionCallback>()
        verify(repository).enqueueTrackReplacement(eq("pl-9"), isNull(), any(), eq("replace"), callback.capture())

        OfflineNotice.offlineSource = { true }
        callback.firstValue.onQueued()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(text(R.string.playlist_tracks_pending), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun replaceSongsIsTheCreateTheServerAnswersByRefillingThePlaylist() {
        answerWith(existing)
        val (editor, _) = tapSave()

        editor.findViewById<android.view.View>(R.id.action_message_secondary)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val callback = org.mockito.kotlin.argumentCaptor<PlaylistRepository.PlaylistActionCallback>()
        verify(repository).enqueueTrackReplacement(eq("pl-9"), isNull(), any(), eq("replace"), callback.capture())
        verify(repository, never()).createPlaylist(any(), any(), any(), any())
        callback.firstValue.onQueued()
        // The server's type is not known: writing the whole list will probably wait for the user's choice.
        awaitOnTheMainThread { ShadowToast.getLatestToast() != null }
        assertEquals(text(R.string.playlist_saved_may_ask), ShadowToast.getTextOfLatestToast())
        verify(repository, never()).addSongsToPlaylistModels(any(), any(), any(), any())
    }

    @Test
    fun cancelSendsNothingAndLeavesTheEditorOpenWithSaveBack() {
        answerWith(existing)
        val (editor, _) = tapSave()

        editor.findViewById<android.view.View>(R.id.action_message_tertiary)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        verify(repository, never()).createPlaylist(any(), any(), any(), any())
        verify(repository, never()).addSongsToPlaylistModels(any(), any(), any(), any())
        assertTrue("the editor is still open, for another name", editor.isShowing)
        assertTrue("Save is usable again", editor.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
    }
    @Test
    fun queuedMainDeliveryRejectsServerSwitchAndChange() {
        val counter = com.gesaracino.cithara.library.sync.ServerChangeCounter()
        var active: String? = "a"
        var actions = 0
        val queued = Runnable { PlaylistEditorDialog.runForRequest(counter, "a", 0, { active }, Runnable { actions++ }) }
        active = "b"
        queued.run()
        assertEquals(0, actions)
        active = "a"
        counter.changed("a")
        queued.run()
        assertEquals(0, actions)
        PlaylistEditorDialog.runForRequest(counter, "a", counter.current("a"), { active }, Runnable { actions++ })
        assertEquals(1, actions)
    }

    @Test
    fun workerAnswerQueuedBeforeChangeDoesNotCreate() {
        var reply: Consumer<Playlist?>? = null
        whenever(repository.findPlaylistTheServerWouldReuse(eq("Road trip"), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            reply = it.arguments[1] as Consumer<Playlist?>
        }
        tapSave()
        val worker = Thread { reply!!.accept(null) }
        worker.start(); worker.join()
        val server = com.gesaracino.cithara.library.server.ActiveServer.current() ?: ""
        com.gesaracino.cithara.library.LibraryGraph.serverChangeCounter.changed(server)
        shadowOf(Looper.getMainLooper()).idle()
        verify(repository, never()).createPlaylist(any(), any(), any(), any())
    }

}
