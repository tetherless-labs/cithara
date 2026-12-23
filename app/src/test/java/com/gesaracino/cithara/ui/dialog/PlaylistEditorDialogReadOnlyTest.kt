package com.gesaracino.cithara.ui.dialog

import android.os.Bundle
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.dao.PinnedPlaylistDao
import com.gesaracino.cithara.database.dao.PlaylistDao
import com.gesaracino.cithara.database.dao.PlaylistSongDao
import com.gesaracino.cithara.database.dao.SyncedPlaylistDao
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.isNull
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * PLAYLIST-004 (F-18): the playlist editor dialog does not save a playlist the signed-in user may not
 * change, even when it is reached (a stale sheet, a link): Save sends nothing and says
 * `playlist_read_only`. An own playlist is renamed as before, which is the control.
 *
 * The real dialog and view model run over a mock server that records every request.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaylistEditorDialogReadOnlyTest {
    private val mock = MockWebServer()
    private val requests = CopyOnWriteArrayList<String>()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "playlist-editor-readonly-test-server")

    // The offline-mode state is process-wide: each test states it (online, server not known to be down) and puts it back.
    private val offlineMode = OfflineModeState()

    private val database: AppDatabase = mock(AppDatabase::class.java).also {
        whenever(it.playlistDao()).thenReturn(mock(PlaylistDao::class.java))
        whenever(it.playlistSongDao()).thenReturn(mock(PlaylistSongDao::class.java))
        whenever(it.pinnedPlaylistDao()).thenReturn(mock(PinnedPlaylistDao::class.java))
        whenever(it.syncedPlaylistDao()).thenReturn(mock(SyncedPlaylistDao::class.java))
    }

    private val savedUser = Preferences.getUser()

    @Before
    fun startServer() {
        offlineMode.establish(online = true)
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.requestUrl!!.pathSegments.last()
                return MockResponse.Builder().addHeader("Content-Type", "application/json").body(OK_BODY).build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        Preferences.setUser("alice")
        // The write client resolves its origin from the saved server row, not the mutable session.
        runBlocking(Dispatchers.IO) {
            val libraryDatabase = LibraryGraph.database
            libraryDatabase.openHelper.writableDatabase.execSQL(
                "DELETE FROM library_sync_state WHERE server_id = ?", arrayOf(subsonic.serverId),
            )
            libraryDatabase.serverDao().insert(subsonic.server().copy(username = "alice"))
        }
    }

    @After
    fun stopServer() {
        offlineMode.restore()
        mock.shutdown()
        runBlocking(Dispatchers.IO) {
            val libraryDatabase = LibraryGraph.database
            libraryDatabase.openHelper.writableDatabase.execSQL(
                "DELETE FROM library_sync_state WHERE server_id = ?", arrayOf(subsonic.serverId),
            )
            libraryDatabase.serverDao().getById(subsonic.serverId)?.let(libraryDatabase.serverDao()::delete)
        }
        Preferences.setUser(savedUser)
    }

    private fun playlist(owner: String?, readonly: Boolean?) =
        Playlist(id = "p-1", name = "Road trip").also {
            it.owner = owner
            it.readonly = readonly
        }

    /** The editor dialog opened on [playlist], over an activity, with the Save button of the dialog. */
    private fun save(playlist: Playlist): AlertDialog {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).also {
            it.get().setTheme(R.style.AppTheme)
        }.create().start().resume().get()
        val dialog = mockStatic(AppDatabase::class.java).use { db ->
            db.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(database)
            val editor = PlaylistEditorDialog(null)
            editor.arguments = Bundle().apply { putParcelable(Constants.PLAYLIST_OBJECT, playlist) }
            editor.show(activity.supportFragmentManager, "editor")
            shadowOf(Looper.getMainLooper()).idle()
            editor.dialog as AlertDialog
        }
        assertNotNull("the dialog is showing", dialog)
        ShadowToast.reset()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        return dialog
    }

    private fun writesSent() = requests.filter { it == "updatePlaylist" || it == "createPlaylist" }

    @Test
    fun saveOnAReadOnlyPlaylistSendsNothingAndSaysWhy() {
        val dialog = save(playlist(owner = "alice", readonly = true))

        assertEquals(subsonicText(R.string.playlist_read_only), ShadowToast.getTextOfLatestToast())
        Thread.sleep(300) // a write, if there were one, is sent from a worker thread
        assertEquals(emptyList<String>(), writesSent())
        assertTrue("the dialog stays open", dialog.isShowing)
    }

    @Test
    fun saveOnAnotherUsersPlaylistSendsNothingAndSaysWhy() {
        val dialog = save(playlist(owner = "bob", readonly = false))

        assertEquals(subsonicText(R.string.playlist_read_only), ShadowToast.getTextOfLatestToast())
        Thread.sleep(300)
        assertEquals(emptyList<String>(), writesSent())
        assertTrue(dialog.isShowing)
    }

    @Test
    fun saveOnAnOwnPlaylistQueuesRenameWithoutClaimingServerConfirmation() {
        var savedCallback: Consumer<Boolean>? = null
        val dialog = mockStatic(com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge::class.java).use { bridge ->
            bridge.`when`<Unit> {
                com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.enqueue(
                    any(), any(), isNull(), isNull(), any(),
                )
            }.thenAnswer { invocation ->
                @Suppress("UNCHECKED_CAST")
                savedCallback = invocation.arguments[4] as Consumer<Boolean>
                Unit
            }
            save(playlist(owner = "alice", readonly = false)).also {
                bridge.verify {
                    com.gesaracino.cithara.library.playlist.PlaylistMetadataBridge.enqueue(any(), any(), isNull(), isNull(), any())
                }
            }
        }

        assertNotNull("rename was offered to the local queue", savedCallback)
        savedCallback!!.accept(true)
        shadowOf(Looper.getMainLooper()).idle()

        // Online the queued rename goes out at once: "Playlist saved", not the pending text (OUX-2.09).
        assertEquals(subsonicText(R.string.playlist_editor_dialog_action_save_success), ShadowToast.getTextOfLatestToast())
        assertTrue("queue acceptance closes the editor", !dialog.isShowing)
        assertEquals("queue acceptance sends no server write", emptyList<String>(), writesSent())
    }

    private fun subsonicText(id: Int) = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getString(id)

    private companion object {
        const val OK_BODY = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
    }
}
