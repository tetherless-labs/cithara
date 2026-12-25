@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.library.SavedListTest
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.parameter
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals

/**
 * The base of the tests of a saved artist index: the folders `f1` (Abba, Bach), `f2` (Cher) and the
 * whole library saved by real passes, a list of another server, and a like that is still waiting.
 */
abstract class SavedArtistIndexTest : SavedListTest() {

    protected fun synchronizer() = ArtistIndexSynchronizer(
        artistDao = db.libraryArtistDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = provider,
        tx = tx,
        changes = changes,
        folderIdFor = { null },
        clock = { clock },
    )

    protected fun sync(folder: String?): SyncOutcome = runBlocking { synchronizer().sync(SERVER, folder, true) }

    protected fun listKey(folder: String?) = ArtistIndexSynchronizer.listKey(SyncScopes.folder(folder))

    protected fun indexState(folder: String?) = state(SyncResource.ARTIST_INDEX, SyncScopes.folder(folder))!!

    protected fun artistRows() = rowsOf("library_artist", "library_artist_list_entry")

    protected fun saveTheIndexes() {
        server.on("getArtists") { request ->
            val names = INDEXES.getValue(request.parameter("musicFolderId") ?: WHOLE)
            val artists = names.joinToString(",") { """{"id":"$it","name":"$it"}""" }
            okAnswer(""","artists":{"index":[{"name":"A","artist":[$artists]}]}""")
        }
        for (folder in listOf("f1", "f2", null)) assertEquals(SyncOutcome.Success, sync(folder))
        runBlocking {
            db.libraryArtistDao().upsertPageKeepingStars(
                OTHER_SERVER,
                listOf(com.gesaracino.cithara.subsonic.models.ArtistID3(id = "theirs", name = "Theirs").toEntity(OTHER_SERVER, clock)),
                listOf(
                    com.gesaracino.cithara.database.library.entity.LibraryArtistListEntryEntity(
                        OTHER_SERVER, listKey("f1"), "theirs", 0, 1L,
                    ),
                ),
            )
        }
        waitingLike(artistId = "abba")
    }

    companion object {
        private const val WHOLE = "whole library"
        val INDEXES = mapOf("f1" to listOf("abba", "bach"), "f2" to listOf("cher"), WHOLE to listOf("abba", "bach", "cher"))

        fun saved(folder: String?): List<String> = INDEXES.getValue(folder ?: WHOLE)
    }
}
