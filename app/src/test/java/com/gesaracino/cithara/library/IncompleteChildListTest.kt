@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library

import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RobolectricTestRunner
import java.util.Date

/** What the phone already holds of the album or artist before the answer under test. */
enum class SavedChildren { NONE, TWELVE, THE_FIRST_THREE, ONE_STARRED_TRACK }

/** How the answer under test is read: the saved children kept, or replaced by the [children] sent. */
class ChildAnswer(
    val name: String,
    val saved: SavedChildren,
    private val count: String?,
    private val list: String?,
    val children: Int,
    val accepted: Boolean,
    /** The ids saved after an accepted answer, when they are not the first [children] ones. */
    val savedIds: List<String>? = null,
) {
    /** The members of the parent object: the count and the list as given, each left out when null. */
    fun members(countMember: String, listMember: String, item: (Int) -> String): String {
        val items = if (list == ITEMS) (1..children).joinToString(",", "[", "]") { item(it) } else list
        return listOfNotNull(count?.let { "\"$countMember\":$it" }, items?.let { "\"$listMember\":$it" })
            .joinToString("") { ",$it" }
    }

    override fun toString() = name

    companion object {
        const val ITEMS = "items"
    }
}

private fun kept(name: String, count: String?, list: String?, children: Int = 0, saved: SavedChildren = SavedChildren.TWELVE) =
    ChildAnswer(name, saved, count, list, children, accepted = false)

private fun taken(name: String, count: String?, list: String?, children: Int = 0, saved: SavedChildren = SavedChildren.TWELVE) =
    ChildAnswer(name, saved, count, list, children, accepted = true)

private fun songJson(number: Int) = """{"id":"t%02d","title":"Track $number","albumId":"al","track":$number}""".format(number)

private val twelveEntriesOfThreeTracks = (0..11).joinToString(",", "[", "]") { songJson(it % 3 + 1) }

private val withoutChildren = listOf(
    kept("no list, count 12", "12", null),
    kept("empty list, count 12", "12", "[]"),
    kept("no list, no count", null, null),
    kept("empty list, no count", null, "[]"),
    kept("no list, count null", "null", null),
    kept("list null, count 0", "0", "null"),
    taken("no list, count 0", "0", null),
    taken("empty list, count 0", "0", "[]"),
)

/**
 * `getAlbum`: an answer that does not show that the tracks are whole deletes no saved track. A
 * list of fewer tracks than the album's own count is shown when nothing would be lost by it.
 * The real repository, client and database; synthetic data only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class IncompleteTrackListTest(private val answer: ChildAnswer) : SavedListTest() {

    private val repository by lazy {
        AlbumLibraryRepository(
            albumDao = db.libraryAlbumDao(), songDao = db.librarySongDao(), serverDao = db.serverDao(),
            stateStore = store, policy = SyncPolicy(), coordinator = coordinator,
            synchronizer = AlbumCatalogueSynchronizer(
                albumDao = db.libraryAlbumDao(), serverDao = db.serverDao(), stateStore = store, policy = SyncPolicy(),
                coordinator = coordinator, remoteFactory = provider, tx = tx, folderIdFor = { null }, clock = { clock },
            ),
            listSynchronizer = AlbumListSynchronizer(
                albumDao = db.libraryAlbumDao(), serverDao = db.serverDao(), stateStore = store, policy = SyncPolicy(),
                coordinator = coordinator, remoteFactory = provider, tx = tx, folderIdFor = { null }, clock = { clock },
            ),
            remoteFactory = provider, tx = tx, activeServerId = MutableStateFlow(SERVER), folderIdFor = { null },
            scope = scope, clock = { clock }, userItemStateDao = db.userItemStateDao(),
        )
    }

    private fun song(number: Int) = songJson(number)

    private fun serve(id: String, members: String) = server.on("getAlbum") { okAnswer(""","album":{"id":"$id","name":"$id"$members}""") }

    private fun refresh(id: String = "al") = runBlocking { repository.refreshAlbum(id, force = true) }

    private fun savedTracks(serverId: String = SERVER) =
        column("SELECT id FROM library_song WHERE server_id = ? AND album_id = 'al' ORDER BY id", serverId)

    private fun tracks(count: Int) = (1..count).map { "t%02d".format(it) }

    private fun successOf() = state(SyncResource.ALBUM_DETAIL, "al")

    @Before
    fun save() {
        val held = when (answer.saved) {
            SavedChildren.NONE, SavedChildren.ONE_STARRED_TRACK -> 0
            SavedChildren.TWELVE -> 12
            SavedChildren.THE_FIRST_THREE -> 3
        }
        if (held > 0) {
            serve("al", ""","songCount":$held,"song":${(1..held).joinToString(",", "[", "]") { song(it) }}""")
            assertEquals(SyncOutcome.Success, refresh())
        }
        if (answer.saved == SavedChildren.ONE_STARRED_TRACK) {
            // As the starred sync saves it: a track of an album whose own list was never read.
            val starred = Child(id = "t12", albumId = "al", starred = Date(clock))
            runBlocking { db.librarySongDao().upsertSongs(listOf(starred.toSongEntity(SERVER, "al", clock))) }
            assertEquals(listOf("t12"), savedTracks())
            assertNull(successOf())
        }
        runBlocking {
            db.librarySongDao().replaceAlbumTracks(
                OTHER_SERVER, "al", listOf(Child(id = "t01", albumId = "al").toSongEntity(OTHER_SERVER, "al", clock)),
            )
        }
        waitingLike(songId = "t01")
    }

    @Test
    fun savedTracksGoOnlyWithAnAnswerThatShowsItIsWhole() {
        val rows = rowsOf("library_album", "library_song")
        val likes = rowsOf("favorite")
        val success = successOf()?.lastSuccessAt
        clock += 60_000
        server.forget()
        serve("al", answer.members("songCount", "song", ::song))

        val outcome = refresh()

        assertEquals("$answer: requests", listOf("getAlbum"), server.operations)
        if (answer.accepted) {
            assertEquals("$answer", SyncOutcome.Success, outcome)
            assertEquals("$answer", answer.savedIds ?: tracks(answer.children), savedTracks())
            assertEquals("$answer: success", clock, successOf()!!.lastSuccessAt)
            assertNull("$answer: no error", successOf()!!.lastError)
        } else {
            assertEquals("$answer", SyncOutcome.Failed(RemoteError.Malformed), outcome)
            assertEquals("$answer: no row changed", rows, rowsOf("library_album", "library_song"))
            assertEquals("$answer: the last success time", success, successOf()?.lastSuccessAt)
            assertEquals("$answer: the stored error", RemoteError.Malformed.code, successOf()!!.lastError)
        }
        assertEquals("$answer: the other server", listOf("t01"), savedTracks(OTHER_SERVER))
        assertEquals("$answer: the waiting like", likes, rowsOf("favorite"))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = (
            withoutChildren + listOf(
                kept("3 of 12 over a saved 12", "12", ChildAnswer.ITEMS, 3),
                taken("3 of 12 with nothing saved", "12", ChildAnswer.ITEMS, 3, SavedChildren.NONE),
                taken("3 of 12 over the same 3", "12", ChildAnswer.ITEMS, 3, SavedChildren.THE_FIRST_THREE),
                taken("3 of 12 over one starred track of a list never read", "12", ChildAnswer.ITEMS, 3, SavedChildren.ONE_STARRED_TRACK),
                kept("12 entries naming 3 tracks over a saved 12", "12", twelveEntriesOfThreeTracks),
                taken("3 of 3 over a saved 12", "3", ChildAnswer.ITEMS, 3),
                taken("3 and no count over a saved 12", null, ChildAnswer.ITEMS, 3),
                taken("12 of 12", "12", ChildAnswer.ITEMS, 12),
                kept("no song has an id", "2", """[{"title":"no id"},{"title":"none either"}]"""),
                kept("no song has an id that is not blank", "2", """[{"id":"","title":"empty"},{"id":" ","title":"blank"}]"""),
                // A song with a blank id beside one with an id: merged, and nothing is removed.
                ChildAnswer(
                    "one song of two has an id", SavedChildren.TWELVE, "2", """[{"id":"t01","title":"Track 1"},{"id":"","title":"blank"}]""",
                    children = 2, accepted = true, savedIds = (1..12).map { "t%02d".format(it) },
                ),
            )
            ).map { arrayOf<Any>(it) }
    }
}

/** The real artist repository, and what is saved of an artist's albums. */
abstract class ArtistAlbumsTest : SavedListTest() {

    private val repository by lazy {
        ArtistLibraryRepository(
            artistDao = db.libraryArtistDao(), albumDao = db.libraryAlbumDao(), songDao = db.librarySongDao(),
            serverDao = db.serverDao(), stateStore = store, policy = SyncPolicy(), coordinator = coordinator,
            indexSynchronizer = ArtistIndexSynchronizer(
                artistDao = db.libraryArtistDao(), serverDao = db.serverDao(), stateStore = store, policy = SyncPolicy(),
                coordinator = coordinator, remoteFactory = provider, tx = tx, changes = changes,
                folderIdFor = { null }, clock = { clock },
            ),
            remoteFactory = provider, tx = tx, activeServerId = MutableStateFlow(SERVER), folderIdFor = { null },
            scope = scope, clock = { clock }, userItemStateDao = db.userItemStateDao(),
        )
    }

    protected fun album(number: Int) = """{"id":"a%02d","name":"Album $number","artistId":"ar"}""".format(number)

    protected fun serve(members: String) = server.on("getArtist") { okAnswer(""","artist":{"id":"ar","name":"Artist"$members}""") }

    protected fun refresh(id: String = "ar") = runBlocking { repository.refreshArtist(id, force = true) }

    protected fun savedAlbums(artistId: String = "ar") = listedAlbums(ArtistLibraryRepository.albumsListKey(artistId))

    protected fun successOf() = state(SyncResource.ARTIST_DETAIL, "ar")!!
}

/**
 * `getArtist`: as for the tracks, an answer without albums replaces the saved ones only with a sent
 * count of 0. No rule compares a filled list with its count: servers count different things.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class IncompleteArtistAlbumListTest(private val answer: ChildAnswer) : ArtistAlbumsTest() {

    @Before
    fun save() {
        serve(""","albumCount":3,"album":[${album(1)},${album(2)},${album(3)}]""")
        assertEquals(SyncOutcome.Success, refresh())
        albumListOfAnotherServer(ArtistLibraryRepository.albumsListKey("ar"))
        waitingLike(artistId = "ar")
    }

    @Test
    fun savedAlbumsGoOnlyWithAnAnswerThatShowsItIsWhole() {
        val rows = rowsOf("library_artist", "library_album", "library_album_list_entry")
        val likes = rowsOf("favorite")
        val success = successOf().lastSuccessAt
        clock += 60_000
        server.forget()
        serve(answer.members("albumCount", "album", ::album))

        val outcome = refresh()

        assertEquals("$answer: requests", listOf("getArtist"), server.operations)
        if (answer.accepted) {
            assertEquals("$answer", SyncOutcome.Success, outcome)
            assertEquals("$answer", answer.savedIds ?: (1..answer.children).map { "a%02d".format(it) }, savedAlbums())
            assertEquals("$answer: success", clock, successOf().lastSuccessAt)
            assertNull("$answer: no error", successOf().lastError)
        } else {
            assertEquals("$answer", SyncOutcome.Failed(RemoteError.Malformed), outcome)
            assertEquals("$answer: no row changed", rows, rowsOf("library_artist", "library_album", "library_album_list_entry"))
            assertEquals("$answer: the last success time", success, successOf().lastSuccessAt)
            assertEquals("$answer: the stored error", RemoteError.Malformed.code, successOf().lastError)
        }
        assertEquals("$answer: the other server", listOf("theirs"), listedAlbums(ArtistLibraryRepository.albumsListKey("ar"), OTHER_SERVER))
        assertEquals("$answer: the waiting like", likes, rowsOf("favorite"))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = (
            withoutChildren + listOf(
                taken("1 of 3", "3", ChildAnswer.ITEMS, 1),
                taken("3 with count 2", "2", ChildAnswer.ITEMS, 3),
                kept("no album has an id", "2", """[{"name":"no id"},{"id":" ","name":"blank"}]"""),
                // Not whole: the two albums it does not name stay.
                ChildAnswer(
                    "one album of two has an id", SavedChildren.TWELVE, "2", """[{"id":"a01","name":"Album 1","artistId":"ar"},{"name":"no id"}]""",
                    children = 1, accepted = true, savedIds = listOf("a01", "a02", "a03"),
                ),
            )
            ).map { arrayOf<Any>(it) }
    }
}

/** A server whose `albumCount` is not the number of albums it lists is taken at its list. */
@RunWith(RobolectricTestRunner::class)
class RecordedArtistAlbumCountTest : ArtistAlbumsTest() {

    /** The recorded Ampache 8.4.0 answer: `albumCount` 2 and three albums listed. */
    @Test
    fun theRecordedAmpacheAnswerWhoseCountDiffersFromItsListIsTaken() {
        val body = FixtureLoader.load("ampache-8.4.0/getArtist/lookup.json").response.body.utf8()
        server.on("getArtist") {
            MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
        }

        assertEquals(SyncOutcome.Success, refresh("ar-2"))

        assertEquals(3, savedAlbums("ar-2").size)
    }
}
