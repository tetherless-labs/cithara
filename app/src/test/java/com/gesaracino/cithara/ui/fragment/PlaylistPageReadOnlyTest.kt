package com.gesaracino.cithara.ui.fragment

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.io.File

/**
 * PLAYLIST-004 (F-18): the playlist page. For a playlist the signed-in user may not change, the note
 * `playlist_read_only` shows under the title and the song menu has no Remove from playlist; the page's
 * ⋮ opens the playlist's menu, which has no Edit, Rename or Delete (see `PlaylistRowSheetWriteActionsTest`).
 *
 * The decision itself is `PlaylistWriteAccess`; here are what the page does with it, and the layout
 * of the note in portrait and landscape.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistPageReadOnlyTest {
    private val activity: AppCompatActivity by lazy {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        controller.create().get()
    }

    private fun inflate(layout: Int): View = activity.layoutInflater.inflate(layout, FrameLayout(activity), false)

    private val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private fun source(path: String) = File(root, "src/main/java/com/gesaracino/cithara/$path").readText()

    // ---- what the page does with the decision

    @Test
    fun theNoteIsShownOnlyForAPlaylistTheUserCannotChange() {
        assertEquals(View.VISIBLE, PlaylistPageFragment.readOnlyNoteVisibility(false))
        assertEquals(View.GONE, PlaylistPageFragment.readOnlyNoteVisibility(true))
    }

    @Test
    fun theSongMenuRemovesBySongIndexOnlyOnAPlaylistTheUserCanChange() {
        // songMenuIndex(index, writing, writable)
        assertEquals("own, idle", 3, PlaylistPageFragment.songMenuIndex(3, false, true))
        assertEquals("own, a write is out", -1, PlaylistPageFragment.songMenuIndex(3, true, true))
        assertEquals("read-only or foreign", -1, PlaylistPageFragment.songMenuIndex(3, false, false))
        assertEquals("read-only, a write is out", -1, PlaylistPageFragment.songMenuIndex(3, true, false))
        assertEquals("the first song of an own playlist", 0, PlaylistPageFragment.songMenuIndex(0, false, true))
    }

    @Test
    fun thePageAsksTheDecisionForTheNoteAndTheMenuIndex() {
        val page = source("ui/fragment/PlaylistPageFragment.java")

        assertTrue(page.contains("readOnlyNoteVisibility(PlaylistWriteAccess.canChange(playlistPageViewModel.getPlaylist()))"))
        assertTrue(page.contains("songMenuIndex(index, playlistPageViewModel.isWriting(), writable)"))
        assertTrue(page.contains("PlaylistWriteAccess.canChange(playlistPageViewModel.getPlaylist())"))
    }

    @Test
    fun theSongMenuShowsRemoveFromPlaylistOnlyWithAnIndex() {
        // SongBottomSheetDialog: `if (playlistId != null && itemPosition != -1)`, so an index of -1 hides it.
        val sheet = source("ui/fragment/bottomsheetdialog/SongBottomSheetDialog.java")

        assertTrue(sheet.contains("if (playlistId != null && itemPosition != -1) {\n            removeFromPlaylist.setVisibility(View.VISIBLE);"))
    }

    // ---- the layout of the note

    private fun assertNote(layout: Int) {
        val page = inflate(layout)
        val note = page.findViewById<TextView>(R.id.playlist_read_only_label)
        assertNotNull("the page has the note", note)
        assertEquals("hidden until the page knows the playlist is read-only", View.GONE, note.visibility)
        assertEquals(activity.getString(R.string.playlist_read_only), note.text.toString())

        val duration = page.findViewById<View>(R.id.playlist_duration_label)
        val pending = page.findViewById<View>(R.id.playlist_pending_label)
        val buttons = page.findViewById<View>(R.id.playlist_page_button_layout)
        val constraints = (note.parent as ConstraintLayout)
        val card = page.findViewById<View>(R.id.playlist_conflict_card)
        assertNotNull("pending status is present in both orientations", pending)
        assertNotNull("conflict card is present in both orientations", card)
        assertEquals("pending status follows duration", duration.id,
            (pending!!.layoutParams as ConstraintLayout.LayoutParams).topToBottom)
        assertEquals("conflict card follows pending status", pending!!.id,
            (card!!.layoutParams as ConstraintLayout.LayoutParams).topToBottom)
        assertEquals("read-only note follows the card and pending status", card!!.id,
            (note.layoutParams as ConstraintLayout.LayoutParams).topToBottom)
        assertEquals("the buttons hang under the note, which takes no room while gone", note.id, (buttons.layoutParams as ConstraintLayout.LayoutParams).topToBottom)
        assertEquals("all in one block", constraints, buttons.parent)
        assertTrue((note.parent as ViewGroup).indexOfChild(note) > (note.parent as ViewGroup).indexOfChild(duration))
    }

    @Test
    fun thePortraitLayoutHasTheNoteBetweenTheDurationAndTheButtons() = assertNote(R.layout.fragment_playlist_page)

    @Test
    @Config(qualifiers = "w800dp-h360dp-land")
    fun theLandscapeLayoutHasTheNoteBetweenTheDurationAndTheButtons() {
        assertNotNull("this is the landscape layout", inflate(R.layout.fragment_playlist_page).findViewById<View>(R.id.playlist_info_scroll_view))
        assertNote(R.layout.fragment_playlist_page)
    }
}
