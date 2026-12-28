@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library

import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.genre.GenreIndexSynchronizer
import com.gesaracino.cithara.library.genre.GenreStore
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueStore
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueSynchronizer
import com.gesaracino.cithara.library.playlist.PlaylistRevision
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.starred.StarredSynchronizer
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner

/** A saved list, the answer that fills it, and the tables a later answer may or may not change. */
enum class SavedListKind(
    val operation: String,
    val resource: SyncResource,
    val scope: String,
    val tables: List<String>,
    val filled: String,
) {
    STARRED(
        "getStarred2", SyncResource.STARRED, SyncScopes.ALL,
        listOf("library_album", "library_artist", "library_song"),
        ""","starred2":{"album":[{"id":"al1","name":"A","starred":"2026-01-01T00:00:00Z"}],"artist":[{"id":"ar1","name":"R","starred":"2026-01-01T00:00:00Z"}],"song":[{"id":"so1","title":"S","starred":"2026-01-01T00:00:00Z"}]}""",
    ),
    GENRES(
        "getGenres", SyncResource.GENRE_INDEX, SyncScopes.ALL,
        listOf("library_genre"),
        ""","genres":{"genre":[{"value":"Rock","songCount":1,"albumCount":1}]}""",
    ),
    PLAYLISTS(
        "getPlaylists", SyncResource.PLAYLIST_CATALOGUE, SyncScopes.ALL,
        listOf("playlist"),
        ""","playlists":{"playlist":[{"id":"p1","name":"P","songCount":1,"duration":1}]}""",
    ),
    ARTISTS(
        "getArtists", SyncResource.ARTIST_INDEX, SyncScopes.ALL,
        listOf("library_artist", "library_artist_list_entry"),
        ""","artists":{"index":[{"name":"A","artist":[{"id":"a1","name":"Abba"}]},{"name":"B","artist":[{"id":"b1","name":"Bach"}]}]}""",
    ),
}

/** An answer to the request of [kind] after it was filled, and whether it may change what is saved. */
class LaterAnswer(val kind: SavedListKind, val name: String, val payload: String, val keeps: Boolean, val merged: Boolean = false) {
    override fun toString() = "$kind, $name"
}

/**
 * A list member sent as `null` is read by the parser like a member left out (SUB-RESP-002), and is
 * still no statement that there is nothing: the code that replaces saved rows must keep them. So
 * must a list with items of which none has an id. A member left out inside its container, or an
 * empty list, is the server's "empty". Real synchronizers, client and database; synthetic data only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class NullListMemberTest(private val answer: LaterAnswer) : SavedListTest() {

    private val kind = answer.kind

    private fun sync(): SyncOutcome = runBlocking {
        when (kind) {
            SavedListKind.STARRED -> StarredSynchronizer(
                albumDao = db.libraryAlbumDao(), artistDao = db.libraryArtistDao(), songDao = db.librarySongDao(),
                favoriteDao = db.favoriteDao(), serverDao = db.serverDao(), stateStore = store, policy = SyncPolicy(),
                coordinator = coordinator, remoteFactory = provider, tx = tx, clock = { clock },
                currentServer = { SERVER }, changes = changes,
            ).sync(SERVER, true)
            SavedListKind.GENRES -> GenreIndexSynchronizer(
                GenreStore(db.libraryGenreDao(), MutableStateFlow(SERVER)), store, SyncPolicy(), coordinator, provider,
                tx, changes, { false }, { SERVER }, { clock },
            ).sync(SERVER, true)
            SavedListKind.PLAYLISTS -> PlaylistCatalogueSynchronizer(
                PlaylistCatalogueStore(db), store, SyncPolicy(), coordinator, provider, tx, changes,
                PlaylistRevision(), { false }, { SERVER }, { clock },
            ).sync(SERVER, true)
            SavedListKind.ARTISTS -> ArtistIndexSynchronizer(
                artistDao = db.libraryArtistDao(), serverDao = db.serverDao(), stateStore = store, policy = SyncPolicy(),
                coordinator = coordinator, remoteFactory = provider, tx = tx, changes = changes,
                folderIdFor = { null }, clock = { clock },
            ).sync(SERVER, null, true)
        }
    }

    private fun savedState() = state(kind.resource, kind.scope)!!

    @Before
    fun fill() {
        server.on(kind.operation) { okAnswer(kind.filled) }
        assertEquals(SyncOutcome.Success, sync())
        // Still waiting to be sent: no later answer may remove it.
        if (kind == SavedListKind.STARRED) waitingLike(albumId = "al1")
    }

    @Test
    fun onlyAStatementOfTheServerChangesTheSavedList() {
        val saved = rowsOf(*kind.tables.toTypedArray())
        val likes = rowsOf("favorite")
        val success = savedState().lastSuccessAt
        clock += 60_000
        server.forget()
        server.on(kind.operation) { okAnswer(answer.payload) }

        val outcome = sync()

        assertEquals("$answer: requests", listOf(kind.operation), server.operations)
        if (answer.keeps) {
            assertEquals("$answer", SyncOutcome.Failed(RemoteError.Malformed), outcome)
            assertEquals("$answer: rows", saved, rowsOf(*kind.tables.toTypedArray()))
            assertEquals("$answer: the last success time", success, savedState().lastSuccessAt)
            assertEquals("$answer: the stored error", RemoteError.Malformed.code, savedState().lastError)
        } else {
            assertEquals("$answer", SyncOutcome.Success, outcome)
            assertNotEquals("$answer: rows", saved, rowsOf(*kind.tables.toTypedArray()))
            assertEquals("$answer: success", clock, savedState().lastSuccessAt)
            assertNull("$answer: no error", savedState().lastError)
        }
        if (answer.merged) {
            val starred = listOf("library_album", "library_artist", "library_song")
                .flatMap { column("SELECT id FROM $it WHERE starred IS NOT NULL") }
            assertTrue("$answer: $starred", starred.containsAll(listOf("al1", "ar1", "so1")))
        }
        assertEquals("$answer: the waiting like", likes, rowsOf("favorite"))
    }

    companion object {
        private fun kept(kind: SavedListKind, name: String, payload: String) = LaterAnswer(kind, name, payload, keeps = true)
        private fun emptied(kind: SavedListKind, name: String, payload: String) = LaterAnswer(kind, name, payload, keeps = false)

        private fun merged(kind: SavedListKind, name: String, payload: String) =
            LaterAnswer(kind, name, payload, keeps = false, merged = true)

        /** A `starred2` answer with the items given for one list, and the saved item in each other one. */
        private fun starred(
            album: String = """{"id":"al1","name":"A","starred":"2026-01-01T00:00:00Z"}""",
            artist: String = """{"id":"ar1","name":"R","starred":"2026-01-01T00:00:00Z"}""",
            song: String = """{"id":"so1","title":"S","starred":"2026-01-01T00:00:00Z"}""",
        ) = ""","starred2":{"album":[$album],"artist":[$artist],"song":[$song]}"""

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = listOf(
            kept(SavedListKind.STARRED, "album null", ""","starred2":{"album":null}"""),
            kept(SavedListKind.STARRED, "artist null", ""","starred2":{"artist":null}"""),
            kept(SavedListKind.STARRED, "song null", ""","starred2":{"song":null}"""),
            emptied(SavedListKind.STARRED, "no list members", ""","starred2":{}"""),
            emptied(SavedListKind.STARRED, "empty lists", ""","starred2":{"album":[],"artist":[],"song":[]}"""),
            // Each list by itself: the two others are as they should be.
            kept(SavedListKind.STARRED, "no album has an id", starred(album = """{"name":"no id"},{"id":" ","name":"blank"}""")),
            kept(SavedListKind.STARRED, "no artist has an id", starred(artist = """{"name":"no id"},{"id":" ","name":"blank"}""")),
            kept(SavedListKind.STARRED, "no song has an id", starred(song = """{"title":"no id"},{"id":" ","title":"blank"}""")),
            // Not whole: the saved item of that list stays.
            merged(SavedListKind.STARRED, "one album of two has an id", starred(album = """{"id":"al2","name":"B","starred":"2026-01-02T00:00:00Z"},{"name":"no id"}""")),
            merged(SavedListKind.STARRED, "one artist of two has an id", starred(artist = """{"id":"ar2","name":"S","starred":"2026-01-02T00:00:00Z"},{"name":"no id"}""")),
            merged(SavedListKind.STARRED, "one song of two has an id", starred(song = """{"id":"so2","title":"T","starred":"2026-01-02T00:00:00Z"},{"title":"no id"}""")),
            kept(SavedListKind.GENRES, "genre null", ""","genres":{"genre":null}"""),
            emptied(SavedListKind.GENRES, "no list member", ""","genres":{}"""),
            kept(SavedListKind.PLAYLISTS, "playlist null", ""","playlists":{"playlist":null}"""),
            emptied(SavedListKind.PLAYLISTS, "no list member", ""","playlists":{}"""),
            kept(SavedListKind.ARTISTS, "no container", ""),
            kept(SavedListKind.ARTISTS, "container null", ""","artists":null"""),
            kept(SavedListKind.ARTISTS, "index null", ""","artists":{"index":null}"""),
            kept(SavedListKind.ARTISTS, "artists of a group null", ""","artists":{"index":[{"name":"A","artist":[{"id":"a1","name":"Abba"}]},{"name":"B","artist":null}]}"""),
            kept(SavedListKind.ARTISTS, "artists without id", ""","artists":{"index":[{"name":"A","artist":[{"name":"no id"}]}]}"""),
            emptied(SavedListKind.ARTISTS, "no index", ""","artists":{}"""),
            emptied(SavedListKind.ARTISTS, "an empty index", ""","artists":{"index":[]}"""),
            kept(SavedListKind.ARTISTS, "only a group without its list", ""","artists":{"index":[{"name":"A"}]}"""),
            kept(SavedListKind.ARTISTS, "only groups without artists", ""","artists":{"index":[{"name":"A","artist":[]},{"name":"B"}]}"""),
            emptied(SavedListKind.ARTISTS, "a group without its list", ""","artists":{"index":[{"name":"A","artist":[{"id":"a1","name":"Abba"}]},{"name":"B"}]}"""),
        ).map { arrayOf<Any>(it) }
    }
}
