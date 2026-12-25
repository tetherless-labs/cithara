@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.library.AlbumListForm
import com.gesaracino.cithara.library.SavedListTest
import com.gesaracino.cithara.library.albumPages
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.parameter
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.scanStatusAnswer
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A page of the album catalogue pass, in every form `albumList2` can take, at the first and at a
 * later page. Only a list the server really sent may change what is saved: an answer without one
 * fails the pass, which then sweeps nothing and records no success; an explicit empty list ends it.
 * The real synchronizer, client and database; synthetic data only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class CatalogueAnswerFormTest(private val form: AlbumListForm, private val page: Int) : SavedListTest() {

    private val catalogues = mapOf("f1" to listOf("s1", "s2", "s3"), "f2" to listOf("o1", "o2"))

    private fun listKey(folder: String) = AlbumCatalogueSynchronizer.listKey(SyncScopes.folder(folder))

    private fun synchronizer() = AlbumCatalogueSynchronizer(
        albumDao = db.libraryAlbumDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = provider,
        tx = tx,
        folderIdFor = { null },
        clock = { clock },
        pageSize = PAGE_SIZE,
    )

    private fun sync(folder: String) = runBlocking { synchronizer().sync(SERVER, folder, true) }

    private fun successOf(folder: String) = state(SyncResource.ALBUM_CATALOGUE, SyncScopes.folder(folder))

    @Before
    fun saveBothFolders() {
        server.on("getScanStatus") { scanStatusAnswer(false) }
        server.on("getAlbumList2") { albumPages(catalogues.getValue(it.parameter("musicFolderId")!!))(it) }
        for (folder in catalogues.keys) assertEquals(SyncOutcome.Success, sync(folder))
        albumListOfAnotherServer(listKey("f1"))
        runBlocking { db.libraryAlbumDao().setStarred(SERVER, "s1", 7L) }
        waitingLike(albumId = "s1")
    }

    @Test
    fun onlyAListTheServerSentChangesTheSavedCatalogue() {
        val tables = rowsOf("library_album", "library_album_list_entry")
        val likes = rowsOf("favorite")
        val success = successOf("f1")!!.lastSuccessAt
        clock += 60_000
        server.forget()
        // The form is served once, then the end of the list: a client that took it for a full page would
        // go on to sweep, and not ask for ever.
        val served = AtomicBoolean()
        server.on("getAlbumList2") {
            if (page == 2 && it.parameter("offset") == "0") albumPages(catalogues.getValue("f1"))(it)
            else if (served.compareAndSet(false, true)) okAnswer(form.payload)
            else okAnswer(""","albumList2":{}""")
        }

        val outcome = sync("f1")

        val offsets = server.requests.filter { it.requestUrl!!.encodedPath.endsWith("getAlbumList2") }.map { it.parameter("offset") }
        assertEquals("$form: requests", if (page == 1) listOf("0") else listOf("0", "$PAGE_SIZE"), offsets)
        if (form.emptyList) {
            assertEquals("$form", SyncOutcome.Success, outcome)
            assertEquals("$form: what the earlier pages listed stays, the rest is swept",
                catalogues.getValue("f1").take((page - 1) * PAGE_SIZE), listedAlbums(listKey("f1")))
            assertEquals("$form: success", clock, successOf("f1")!!.lastSuccessAt)
            assertNull("$form: no error", successOf("f1")!!.lastError)
        } else {
            assertEquals("$form", SyncOutcome.Failed(RemoteError.Malformed), outcome)
            assertEquals("$form: nothing swept", catalogues.getValue("f1"), listedAlbums(listKey("f1")))
            assertEquals("$form: the last success time", success, successOf("f1")!!.lastSuccessAt)
            assertEquals("$form: the stored error", RemoteError.Malformed.code, successOf("f1")!!.lastError)
            if (page == 1) assertEquals("$form: no row changed", tables, rowsOf("library_album", "library_album_list_entry"))
        }
        assertEquals("$form: the other folder", catalogues.getValue("f2"), listedAlbums(listKey("f2")))
        assertEquals("$form: the other server", listOf("theirs"), listedAlbums(listKey("f1"), OTHER_SERVER))
        assertEquals("$form: the waiting like", likes, rowsOf("favorite"))
        assertNotNull("$form: the liked album", runBlocking { db.libraryAlbumDao().getAlbum(SERVER, "s1") }!!.starred)
    }

    companion object {
        private const val PAGE_SIZE = 2

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, page {1}")
        fun cases(): List<Array<Any>> = AlbumListForm.values().flatMap { form -> listOf(1, 2).map { arrayOf<Any>(form, it) } }
    }
}
