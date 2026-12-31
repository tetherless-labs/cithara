package com.gesaracino.cithara.ui.fragment

import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.LibraryGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowDialog

/**
 * "Make this playlist public?" names the playlist as the phone holds it now. Without the network, a page whose view is
 * made again shows the name it was opened with: the dialog does not take that one.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PlaylistPublishConfirmationNameTest : VisibilityScreenTest() {
    private var name = "List"

    @Test
    fun aNameThatWaitsToBeSentIsNamed() {
        openAPrivateAmpacheList()
        reorder()
        rename("Waiting name")
        makeThePageAgainWithoutTheNetwork()

        assertEquals(message("Waiting name"), messageOfTheDialog())
    }

    @Test
    fun aNameDeliveredSinceThePageWasOpenedIsNamed() {
        openAPrivateAmpacheList()
        renameOnTheServerToo("Renamed")
        reorder()
        makeThePageAgainWithoutTheNetwork()

        assertEquals(message("Renamed"), messageOfTheDialog())
    }

    @Test
    fun aWaitingNameThatWasDiscardedIsNotNamed() {
        openAPrivateAmpacheList()
        renameOnTheServerToo("Renamed")
        reorder()
        rename("Dropped")
        tap(R.string.playlist_conflict_server)
        assertEquals("nothing waits", emptyList<String>(), rows().map { it.kind })
        reorder()
        makeThePageAgainWithoutTheNetwork()

        assertEquals(message("Renamed"), messageOfTheDialog())
    }

    private fun openAPrivateAmpacheList() {
        openTheList(public = false)
        server.otherwise = {
            when (it.substringBefore("(")) {
                "getPlaylist" -> server.ok(
                    ""","type":"ampache","playlist":{"id":"p1","name":"$name","songCount":2,"public":false,"entry":[""" +
                        """{"id":"one","albumId":"al1","title":"Song one"},{"id":"two","albumId":"al1","title":"Song two"}]}""",
                )
                "getPlaylists" -> server.ok(""","type":"ampache","playlists":{"playlist":[{"id":"p1","name":"$name","songCount":2,"public":false}]}""")
                else -> null
            }
        }
    }

    private fun renameOnTheServerToo(new: String) {
        name = new
        rename(new)
        assertEquals("the rename is delivered", emptyList<String>(), rows().map { it.kind })
        assertEquals(new, stored())
    }

    private fun makeThePageAgainWithoutTheNetwork() {
        deviceNetwork(false)
        settle()
        navController.navigate(R.id.playlistEditorFragment, requireNotNull(navController.currentBackStackEntry?.arguments))
        settle()
        navController.navigateUp()
        settle()
    }

    private fun stored() = runBlocking(Dispatchers.IO) { LibraryGraph.database.playlistDao().getPlaylistName(subsonic.serverId, "p1") }

    private fun message(name: String) = activity.getString(R.string.playlist_visibility_confirm_message, name)

    /** Taps the card's "make public" and reads the dialog: no request is made for it. */
    private fun messageOfTheDialog(): String {
        val requests = server.named()
        tap(R.string.playlist_visibility_apply_public)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals(true, dialog.isShowing)
        assertEquals("no request for the dialog", requests, server.named())
        return dialog.findViewById<TextView>(R.id.playlist_publish_message)!!.text.toString()
    }
}
