package com.gesaracino.cithara.ui.fragment

import android.content.DialogInterface
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowDialog

/** BS-000-740 on the real playlist page: the choice, its confirmation, and what stays waiting. */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PlaylistPageVisibilityChoiceTest : VisibilityScreenTest() {

    /** A rename waits on Ampache, the playlist shown with [visibility]; then the server is out of reach if [offline]. */
    private fun aRenameWaits(visibility: Boolean?, offline: Boolean = true) {
        openTheList("ampache", visibility)
        rename("Renamed")
        assertEquals(listOf("conflict_visibility"), rows().map { it.state })
        assertEquals("nothing is sent until the choice", emptyList<String>(), writes())
        if (offline) {
            deviceNetwork(false)
            settle()
        }
        server.forget()
    }

    private fun dialog() = (ShadowDialog.getLatestDialog() as AlertDialog?)?.takeIf { it.isShowing }

    private fun AlertDialog.publishButton() = findViewById<Button>(R.id.playlist_publish_apply_button)!!

    private fun AlertDialog.cancelButton() = findViewById<Button>(R.id.playlist_publish_cancel_button)!!

    private fun confirmation(): AlertDialog {
        val dialog = dialog()!!
        assertEquals(
            activity.getString(R.string.playlist_visibility_confirm_message, "Renamed"),
            dialog.findViewById<TextView>(R.id.playlist_publish_message)!!.text.toString(),
        )
        assertEquals(text(R.string.playlist_visibility_apply_public), dialog.publishButton().text.toString())
        assertEquals(text(android.R.string.cancel), dialog.cancelButton().text.toString())
        return dialog
    }

    private fun assertNothingStored() {
        assertEquals(listOf("conflict_visibility"), rows().map { it.state })
        assertEquals(listOf<Boolean?>(null), choices())
        assertEquals("no request of the playlist", emptyList<String>(), server.named().filter { it != "ping" })
    }

    private fun assertStored(public: Boolean) {
        assertEquals(listOf("pending"), rows().map { it.state })
        assertEquals(listOf<Boolean?>(public), choices())
        assertEquals("no request while offline", emptyList<String>(), server.named())
        assertTrue("the card is gone", inWindow(R.id.playlist_conflict_card).isEmpty())
        assertTrue("the edit is marked as waiting", inWindow(R.id.playlist_pending_label).isNotEmpty())
    }

    @Test
    fun aPublicPlaylistIsOfferedBothAndNeitherNeedsAConfirmation() {
        aRenameWaits(true)
        assertEquals(
            listOf(
                text(R.string.playlist_visibility_apply_private), text(R.string.playlist_visibility_apply_public),
                text(R.string.playlist_conflict_server),
            ),
            labels(),
        )
        assertEquals("none is stressed", 1, buttons().map { it.currentTextColor to it.backgroundTintList?.defaultColor }.distinct().size)
        assertTrue(shown(R.id.action_message_description).single().startsWith(text(R.string.playlist_visibility_state_public)))
        tap(R.string.playlist_visibility_apply_public)
        assertEquals(null, dialog())
        assertStored(true)
    }

    @Test
    fun makePrivateIsStoredAtOnce() {
        aRenameWaits(null)
        tap(R.string.playlist_visibility_apply_private)
        assertEquals(null, dialog())
        assertStored(false)
    }

    @Test
    fun anUnknownVisibilityIsMadePublicOnlyAfterTheConfirmation() {
        aRenameWaits(null)
        tap(R.string.playlist_visibility_apply_public)
        assertNothingStored()
        confirmation().publishButton().performClick()
        settle()
        assertStored(true)
    }

    @Test
    fun cancelAndBackStoreNothing() {
        aRenameWaits(null)
        tap(R.string.playlist_visibility_apply_public)
        confirmation().cancelButton().performClick()
        settle()
        assertEquals(null, dialog())
        assertNothingStored()
        tap(R.string.playlist_visibility_apply_public)
        @Suppress("DEPRECATION")
        confirmation().onBackPressed()
        settle()
        assertEquals(null, dialog())
        assertNothingStored()
    }

    @Test
    fun aRotationClosesTheConfirmationAndStoresNothing() {
        aRenameWaits(null)
        tap(R.string.playlist_visibility_apply_public)
        val open = confirmation()
        controller!!.recreate()
        settle()
        assertFalse(open.isShowing)
        assertNothingStored()
        assertEquals("the card is there again", 3, buttons().size)
    }

    @Test
    fun anEditBetweenTheCardAndTheConfirmationStoresNothingAndShowsTheNewCard() {
        aRenameWaits(null)
        tap(R.string.playlist_visibility_apply_public)
        val open = confirmation()
        rename("Again")
        open.publishButton().performClick()
        settle()
        assertEquals(listOf<Boolean?>(null, null), choices())
        assertEquals(emptyList<String>(), server.named())
        assertTrue(
            shown(R.id.action_message_description).single()
                .endsWith(activity.resources.getQuantityString(R.plurals.playlist_visibility_covers, 2, 2)),
        )
        assertEquals(3, buttons().size)
    }

    @Test
    fun aWholeListWriteOffersNoPrivateAndAsksBeforeItPublishes() {
        openTheList("ampache", false)
        reorder()
        assertEquals(listOf("conflict_visibility"), rows().map { it.state })
        assertEquals(listOf(text(R.string.playlist_visibility_apply_public), text(R.string.playlist_conflict_server)), labels())
        assertTrue(text(R.string.playlist_visibility_reason_whole_list) in shown(R.id.action_message_description).single())
        deviceNetwork(false)
        settle()
        server.forget()
        tap(R.string.playlist_visibility_apply_public)
        assertNothingStored()
        dialog()!!.publishButton().performClick()
        settle()
        assertStored(true)
    }

    @Test
    fun onlineTheChosenEditIsDelivered() {
        aRenameWaits(true, offline = false)
        // The server takes the write: the read that proves "private" finds it.
        val answers = server.otherwise
        server.otherwise = { if (it == "updatePlaylist") public = false; answers(it) }
        tap(R.string.playlist_visibility_apply_private)
        server.await("the rename is sent") { writes().isNotEmpty() }
        settle()
        assertEquals(listOf("updatePlaylist"), writes())
        assertEquals(emptyList<String>(), rows().map { it.state })
    }

    @Test
    fun useServerVersionDiscardsAsBefore() {
        aRenameWaits(true, offline = false)
        tap(R.string.playlist_conflict_server)
        server.await("the change is gone") { rows().isEmpty() }
        settle()
        assertEquals(emptyList<String>(), writes())
        assertTrue(inWindow(R.id.playlist_conflict_card).isEmpty())
        assertEquals(listOf("List"), shown(R.id.playlist_name_label))
    }

    @Test
    fun aWaitingRenameKeepsItsNameAfterARefreshAndAReopening() {
        aRenameWaits(true, offline = false)
        navController.navigateUp()
        settle()
        openPage()
        settle()
        assertEquals(listOf("Renamed"), shown(R.id.playlist_name_label))
        assertTrue("it is marked as waiting", inWindow(R.id.playlist_conflict_card).isNotEmpty())
        inWindow(R.id.playlist_page_swipe_refresh).single().let {
            val refresh = it as com.gesaracino.cithara.ui.components.PageSwipeRefreshLayout
            val field = androidx.swiperefreshlayout.widget.SwipeRefreshLayout::class.java.getDeclaredField("mListener")
                .apply { isAccessible = true }
            (field.get(refresh) as androidx.swiperefreshlayout.widget.SwipeRefreshLayout.OnRefreshListener).onRefresh()
        }
        settle()
        assertEquals(listOf("Renamed"), shown(R.id.playlist_name_label))
        assertEquals(
            "the list's name",
            "Renamed",
            kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                com.gesaracino.cithara.library.LibraryGraph.database.playlistDao().getPlaylistName(subsonic.serverId, "p1")
            },
        )
    }
}
