@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.library.AlbumListForm
import com.gesaracino.cithara.library.SavedListTest
import com.gesaracino.cithara.library.albumsJson
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.parameter
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner

/**
 * Home's saved album lists (newest, recent, frequent and New releases, which is asked `byYear`)
 * against every form `albumList2` can take: only a list the server really sent replaces the saved
 * one. The real synchronizer, client and database; synthetic data only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class SavedAlbumListAnswerFormTest(private val type: String, private val form: AlbumListForm) : SavedListTest() {

    private val lists = mapOf("f1" to listOf("s1", "s2"), "f2" to listOf("o1"))

    private fun synchronizer() = AlbumListSynchronizer(
        albumDao = db.libraryAlbumDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = provider,
        tx = tx,
        folderIdFor = { null },
        currentYear = { YEAR },
        clock = { clock },
    )

    private fun listKey(folder: String) = synchronizer().listKeyFor(type, SyncScopes.folder(folder))

    private fun sync(folder: String) = runBlocking { synchronizer().sync(SERVER, type, folder, true) }

    private fun successOf(folder: String) = state(SyncResource.ALBUM_LIST, listKey(folder))

    @Before
    fun saveBothFolders() {
        server.on("getAlbumList2") { okAnswer(""","albumList2":{"album":${albumsJson(lists.getValue(it.parameter("musicFolderId")!!))}}""") }
        for (folder in lists.keys) assertEquals(SyncOutcome.Success, sync(folder))
        albumListOfAnotherServer(listKey("f1"))
        runBlocking { db.libraryAlbumDao().setStarred(SERVER, "s1", 7L) }
        waitingLike(albumId = "s1")
    }

    @Test
    fun onlyAListTheServerSentReplacesTheSavedList() {
        val tables = rowsOf("library_album", "library_album_list_entry")
        val likes = rowsOf("favorite")
        val success = successOf("f1")!!.lastSuccessAt
        clock += 60_000
        server.forget()
        server.on("getAlbumList2") { okAnswer(form.payload) }

        val outcome = sync("f1")

        assertEquals("$type $form: requests", listOf("getAlbumList2"), server.operations)
        val asked = server.requests.single()
        assertEquals(if (type == AlbumListSynchronizer.NEW_RELEASES) "byYear" else type, asked.parameter("type"))
        assertEquals("f1", asked.parameter("musicFolderId"))
        if (form.emptyList) {
            assertEquals("$type $form", SyncOutcome.Success, outcome)
            assertEquals("$type $form", emptyList<String>(), listedAlbums(listKey("f1")))
            assertEquals("$type $form: success", clock, successOf("f1")!!.lastSuccessAt)
            assertNull("$type $form: no error", successOf("f1")!!.lastError)
        } else {
            assertEquals("$type $form", SyncOutcome.Failed(RemoteError.Malformed), outcome)
            assertEquals("$type $form: no row changed", tables, rowsOf("library_album", "library_album_list_entry"))
            assertEquals("$type $form: the last success time", success, successOf("f1")!!.lastSuccessAt)
            assertEquals("$type $form: the stored error", RemoteError.Malformed.code, successOf("f1")!!.lastError)
        }
        assertEquals("$type $form: the other folder", lists.getValue("f2"), listedAlbums(listKey("f2")))
        assertEquals("$type $form: the other server", listOf("theirs"), listedAlbums(listKey("f1"), OTHER_SERVER))
        assertEquals("$type $form: the waiting like", likes, rowsOf("favorite"))
    }

    companion object {
        private const val YEAR = 2026

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, {1}")
        fun cases(): List<Array<Any>> = listOf("newest", "recent", "frequent", AlbumListSynchronizer.NEW_RELEASES)
            .flatMap { type -> AlbumListForm.values().map { arrayOf<Any>(type, it) } }
    }
}
