package com.gesaracino.cithara.ui.fragment

import android.content.DialogInterface
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.ui.dialog.PlaylistEditorDialog
import com.gesaracino.cithara.ui.feedback.PlaylistEditText
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.viewmodel.PlaylistChooserViewModel
import com.gesaracino.cithara.viewmodel.PlaylistEditorViewModel
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowDialog

/** After an edit that will probably wait for the choice, online, the app says so instead of "done" (BS-000-740). */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PlaylistEditMayAskTest : VisibilityScreenTest() {

    private val mayAsk get() = text(R.string.playlist_saved_may_ask)

    /** The app runs with the stored [type] and a phone that knows the playlist as [known]. */
    private fun phone(type: String, known: Boolean?) {
        openTheList(type, known)
        navController.navigateUp()
        settle()
        phoneKnows(known)
    }

    private fun said(action: String, indices: List<Int> = emptyList(), switch: Boolean = false): String {
        var answer = 0
        PlaylistEditText.after(
            R.string.playlist_editor_dialog_action_save_success, R.string.playlist_tracks_pending, "p1", action, indices, switch,
        ) { answer = it }
        server.await("an answer") { answer != 0 }
        return text(answer)
    }

    private val done get() = text(R.string.playlist_editor_dialog_action_save_success)

    @Test
    fun ampacheAsksAboutAPublicAndAnUnknownPlaylistButNotAPrivateOne() {
        phone("ampache", true)
        assertEquals("rename or addition", mayAsk, said("append"))
        assertEquals("with the switch", done, said("append", switch = true))
        phoneKnows(null)
        assertEquals("unknown", mayAsk, said("append"))
        phoneKnows(false)
        assertEquals("private", done, said("append"))
        assertEquals("private, removal of the second song", done, said("remove", listOf(1)))
        assertEquals("private, removal of the first song", mayAsk, said("remove", listOf(0)))
        assertEquals("private, new order", mayAsk, said("replace"))
        assertEquals("private, undo", mayAsk, said("undo"))
    }

    @Test
    fun navidromeNeverSaysIt() {
        phone("navidrome", true)
        for (action in listOf("append", "replace", "undo")) assertEquals(action, done, said(action))
        assertEquals(done, said("remove", listOf(0)))
        assertEquals(done, said("append", switch = true))
    }

    @Test
    fun anUnknownServerSaysItForANewOrderAndForEveryEditOfAPublicPlaylist() {
        phone("other", true)
        assertEquals("public: rename or addition", mayAsk, said("append"))
        assertEquals("public: removal of the first song", mayAsk, said("remove", listOf(0)))
        assertEquals("public: removal of the second song", mayAsk, said("remove", listOf(1)))
        assertEquals("public: with the switch", done, said("append", switch = true))
        assertEquals(mayAsk, said("replace"))
        for (known in listOf(false, null)) {
            phoneKnows(known)
            assertEquals("B=$known", done, said("append"))
            assertEquals("B=$known", done, said("remove", listOf(0)))
            assertEquals("B=$known", mayAsk, said("replace"))
        }
    }

    @Test
    fun offlineTheTextStaysAsItWas() {
        phone("ampache", true)
        deviceNetwork(false)
        settle()
        assertEquals(text(R.string.playlist_tracks_pending), said("replace"))
    }

    @Test
    fun anAdditionFromTheChooser() {
        phone("ampache", true)
        val chooser = ViewModelProvider(activity)[PlaylistChooserViewModel::class.java]
        chooser.setSongsToAdd(arrayListOf(Child("three")))
        chooser.forgetVisibility()
        chooser.addSongsToPlaylist(activity, android.app.Dialog(activity), activity, "p1", "List")
        server.await("a message") { bars().isNotEmpty() }
        assertEquals(listOf(mayAsk), bars())
        assertEquals(listOf(text(R.string.action_feedback_view)), shown(com.google.android.material.R.id.snackbar_action))
    }

    @Test
    fun anAdditionWithTheSwitchFromTheChooserIsAdded() {
        phone("ampache", true)
        val chooser = ViewModelProvider(activity)[PlaylistChooserViewModel::class.java]
        chooser.setSongsToAdd(arrayListOf(Child("three")))
        chooser.setIsPlaylistPublic(true)
        chooser.addSongsToPlaylist(activity, android.app.Dialog(activity), activity, "p1", "List")
        server.await("a message") { bars().isNotEmpty() }
        assertEquals(listOf(activity.getString(R.string.action_feedback_added_to_playlist, "List")), bars())
        chooser.forgetVisibility()
    }

    @Test
    fun aRenameInTheDialog() {
        phone("ampache", true)
        val editor = PlaylistEditorDialog(null)
        editor.arguments = Bundle().apply { putParcelable(Constants.PLAYLIST_OBJECT, Playlist("p1", "List")) }
        editor.show(activity.supportFragmentManager, "editor")
        settle()
        val dialog = editor.dialog as AlertDialog
        dialog.findViewById<TextView>(R.id.playlist_name_text_view)!!.text = "Renamed"
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        server.await("a message") { bars().isNotEmpty() }
        assertEquals(listOf(mayAsk), bars())
    }

    @Test
    fun aNewOrderFromTheSongEditor() {
        phone("ampache", false)
        val editor = ViewModelProvider(activity)[PlaylistEditorViewModel::class.java]
        editor.setPlaylistToEdit(Playlist("p1", "List"))
        server.await("the songs") { editor.playlistSongLiveList.value?.size == 2 }
        java.util.Collections.swap(editor.playlistSongLiveList.value!!, 0, 1)
        editor.saveTracks()
        server.await("a result") { editor.saveResult.value != null }
        assertEquals(mayAsk, text(editor.saveResult.value!!))
    }

    @Test
    fun aRemovalFromTheSongMenu() {
        openTheList("ampache", true)
        val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment)!!
        val page = host.childFragmentManager.fragments.filterIsInstance<PlaylistPageFragment>().single()
        val songs = androidx.lifecycle.ViewModelProvider(activity)[com.gesaracino.cithara.viewmodel.PlaylistPageViewModel::class.java]
            .playlistSongLiveList.value!!
        (page as ClickCallback).onMediaLongClick(Bundle().apply { putParcelable(Constants.TRACK_OBJECT, songs[1]) })
        settle()
        val sheet = (all(activity.supportFragmentManager)
            .filterIsInstance<com.gesaracino.cithara.ui.fragment.bottomsheetdialog.SongBottomSheetDialog>().single().dialog)!!
        sheet.findViewById<android.view.View>(R.id.remove_from_playlist_text_view)!!.performClick()
        server.await("a message") { bars().isNotEmpty() }
        assertEquals(listOf(mayAsk), bars())
        assertEquals("Undo stays", listOf(activity.getString(com.gesaracino.cithara.ui.feedback.ActionFeedback.UNDO_LABEL)), shown(com.google.android.material.R.id.snackbar_action))
        ShadowDialog.reset()
    }
}
