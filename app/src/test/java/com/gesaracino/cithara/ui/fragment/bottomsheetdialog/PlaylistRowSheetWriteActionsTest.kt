package com.gesaracino.cithara.ui.fragment.bottomsheetdialog

import android.os.Bundle
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.dao.PinnedPlaylistDao
import com.gesaracino.cithara.database.dao.PlaylistDao
import com.gesaracino.cithara.database.dao.PlaylistSongDao
import com.gesaracino.cithara.database.dao.SyncedPlaylistDao
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/**
 * PLAYLIST-004 (F-18): the playlist's menu (the row sheet, also opened from the page's ⋮) offers Edit,
 * Edit details and Delete only for a playlist the signed-in user may change, and shows the note
 * `playlist_read_only` instead for any other. Playing, downloading, pinning and Keep synced stay.
 *
 * The real fragment is shown over a real activity, with mock tables: with no active server the
 * pinned and keep-synced flags are not read at all.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaylistRowSheetWriteActionsTest {
    private val database: AppDatabase = mock(AppDatabase::class.java).also {
        whenever(it.playlistDao()).thenReturn(mock(PlaylistDao::class.java))
        whenever(it.playlistSongDao()).thenReturn(mock(PlaylistSongDao::class.java))
        whenever(it.pinnedPlaylistDao()).thenReturn(mock(PinnedPlaylistDao::class.java))
        whenever(it.syncedPlaylistDao()).thenReturn(mock(SyncedPlaylistDao::class.java))
    }

    private val savedUser = Preferences.getUser()

    @Before
    fun signIn() {
        Preferences.setUser("alice")
    }

    @After
    fun restoreUser() {
        Preferences.setUser(savedUser)
    }

    private fun playlist(owner: String?, readonly: Boolean?) =
        Playlist(id = "p-1", name = "Road trip").also {
            it.owner = owner
            it.readonly = readonly
        }

    /** The sheet of [playlist], shown over an activity, with its view built. */
    private fun sheetOf(playlist: Playlist): View {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).also {
            it.get().setTheme(R.style.AppTheme)
        }.create().start().resume().get()
        val sheet = mockStatic(AppDatabase::class.java).use { db ->
            db.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(database)
            PlaylistRowBottomSheetDialog()
        }
        sheet.arguments = Bundle().apply { putParcelable(Constants.PLAYLIST_OBJECT, playlist) }
        sheet.show(activity.supportFragmentManager, "playlist-sheet")
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull("the sheet has a view", sheet.view)
        return sheet.view!!
    }

    private fun visible(view: View, id: Int) = view.findViewById<View>(id).visibility == View.VISIBLE

    private fun assertWriteActions(view: View, shown: Boolean, why: String) {
        assertEquals("$why: Edit", shown, visible(view, R.id.edit_playlist_row))
        assertEquals("$why: Edit details", shown, visible(view, R.id.edit_playlist_details_row))
        assertEquals("$why: Delete", shown, visible(view, R.id.delete_row))
        assertEquals("$why: the note", !shown, visible(view, R.id.playlist_read_only_note))
    }

    private fun assertReadingStays(view: View, why: String) {
        for (id in listOf(R.id.play_row, R.id.play_shuffle_row, R.id.play_next_row, R.id.add_to_queue_row, R.id.download_all_row, R.id.keep_synced_row, R.id.copy_link_row)) {
            assertEquals("$why: ${view.resources.getResourceEntryName(id)}", true, visible(view, id))
        }
    }

    @Test
    fun anOwnPlaylistHasEditEditDetailsAndDeleteAndNoNote() {
        val view = sheetOf(playlist(owner = "alice", readonly = false))

        assertWriteActions(view, shown = true, why = "own")
        assertReadingStays(view, "own")
    }

    @Test
    fun aPlaylistWithoutOwnerOrReadonlyKeepsTheActionsAsBefore() {
        val view = sheetOf(playlist(owner = null, readonly = null))

        assertWriteActions(view, shown = true, why = "unknown")
    }

    @Test
    fun theOwnerIsComparedIgnoringCase() {
        val view = sheetOf(playlist(owner = "ALICE", readonly = null))

        assertWriteActions(view, shown = true, why = "own, other case")
    }

    @Test
    fun aReadOnlyPlaylistHasNoWriteActionsAndTheNoteSaysWhy() {
        val view = sheetOf(playlist(owner = "alice", readonly = true))

        assertWriteActions(view, shown = false, why = "readonly")
        assertReadingStays(view, "readonly")
        assertEquals(view.context.getString(R.string.playlist_read_only), view.findViewById<android.widget.TextView>(R.id.playlist_read_only_note).text.toString())
    }

    @Test
    fun aSmartPlaylistOfTheAdminHasNoWriteActions() {
        val view = sheetOf(playlist(owner = "admin", readonly = true))

        assertWriteActions(view, shown = false, why = "smart")
    }

    @Test
    fun anotherUsersPlaylistHasNoWriteActionsThoughItsReadonlyIsFalse() {
        val view = sheetOf(playlist(owner = "bob", readonly = false))

        assertWriteActions(view, shown = false, why = "foreign")
        assertReadingStays(view, "foreign")
    }

    @Test
    fun anotherUsersPlaylistWithoutReadonlyHasNoWriteActions() {
        val view = sheetOf(playlist(owner = "bob", readonly = null))

        assertWriteActions(view, shown = false, why = "foreign, no readonly")
    }

    @Test
    fun theNoteIsNotShownByTheLayoutItself() {
        val inflated = android.view.LayoutInflater.from(
            android.view.ContextThemeWrapper(androidx.test.core.app.ApplicationProvider.getApplicationContext(), R.style.AppTheme),
        ).inflate(R.layout.bottom_sheet_playlist_row_dialog, null)

        assertEquals(View.GONE, inflated.findViewById<View>(R.id.playlist_read_only_note).visibility)
    }
}
