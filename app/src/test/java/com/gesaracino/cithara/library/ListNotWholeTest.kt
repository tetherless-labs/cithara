@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.artist.ArtistExtrasStore
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.starred.StarredRepository
import com.gesaracino.cithara.library.starred.StarredSynchronizer
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.FavoriteRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The saved lists that a server answer replaces. [ordered]: the order of the list is what the screen shows.
 * [fullSize]: the size the app asks for, which a list that is not whole never passes; null without one.
 */
enum class SavedList(val ordered: Boolean, val fullSize: Int? = null) {
    ALBUM_TRACKS(false),
    ARTIST_ALBUMS(true),
    ALBUM_CATALOGUE(false),
    HOME_NEWEST(true, AlbumListSynchronizer.LIST_SIZE),
    HOME_RECENT(true, AlbumListSynchronizer.LIST_SIZE),
    HOME_FREQUENT(true, AlbumListSynchronizer.LIST_SIZE),
    HOME_NEW_RELEASES(true, AlbumListSynchronizer.LIST_SIZE),
    ARTIST_INDEX(false),
    STARRED_ALBUMS(false),
    STARRED_ARTISTS(false),
    STARRED_SONGS(false),
    TOP_SONGS(true, ArtistExtrasStore.MOST_TOP_SONGS),
}

/** How an entry has no id. */
enum class NoId(val member: String) { MISSING(""), EMPTY_TEXT(""""id":"",""") }

/** Each saved list, read by the app's own code: synchronizers, client and database; synthetic data only. */
abstract class SavedListKinds : SavedListTest() {

    /** The top songs are posted from the client's thread. */
    @get:Rule
    val instantTasks = InstantTaskExecutorRule()

    private val albums by lazy {
        AlbumLibraryRepository(
            albumDao = db.libraryAlbumDao(), songDao = db.librarySongDao(), serverDao = db.serverDao(),
            stateStore = store, policy = SyncPolicy(), coordinator = coordinator,
            synchronizer = catalogue, listSynchronizer = home, remoteFactory = provider, tx = tx,
            activeServerId = MutableStateFlow(SERVER), folderIdFor = { null }, scope = scope, clock = { clock },
            userItemStateDao = db.userItemStateDao(),
        )
    }

    private val catalogue by lazy {
        AlbumCatalogueSynchronizer(
            albumDao = db.libraryAlbumDao(), serverDao = db.serverDao(), stateStore = store, policy = SyncPolicy(),
            coordinator = coordinator, remoteFactory = provider, tx = tx, folderIdFor = { null }, clock = { clock },
        )
    }

    private val home by lazy {
        AlbumListSynchronizer(
            albumDao = db.libraryAlbumDao(), serverDao = db.serverDao(), stateStore = store, policy = SyncPolicy(),
            coordinator = coordinator, remoteFactory = provider, tx = tx, folderIdFor = { null },
            currentYear = { YEAR }, clock = { clock },
        )
    }

    private val index by lazy {
        ArtistIndexSynchronizer(
            artistDao = db.libraryArtistDao(), serverDao = db.serverDao(), stateStore = store, policy = SyncPolicy(),
            coordinator = coordinator, remoteFactory = provider, tx = tx, changes = changes,
            folderIdFor = { null }, clock = { clock },
        )
    }

    private val artists by lazy {
        ArtistLibraryRepository(
            artistDao = db.libraryArtistDao(), albumDao = db.libraryAlbumDao(), songDao = db.librarySongDao(),
            serverDao = db.serverDao(), stateStore = store, policy = SyncPolicy(), coordinator = coordinator,
            indexSynchronizer = index, remoteFactory = provider, tx = tx, activeServerId = MutableStateFlow(SERVER),
            folderIdFor = { null }, scope = scope, clock = { clock }, userItemStateDao = db.userItemStateDao(),
        )
    }

    private val starred by lazy {
        StarredSynchronizer(
            albumDao = db.libraryAlbumDao(), artistDao = db.libraryArtistDao(), songDao = db.librarySongDao(),
            favoriteDao = db.favoriteDao(), serverDao = db.serverDao(), stateStore = store, policy = SyncPolicy(),
            coordinator = coordinator, remoteFactory = provider, tx = tx, clock = { clock },
            currentServer = { SERVER }, changes = changes,
        )
    }

    private val extras by lazy {
        ArtistExtrasStore(db.libraryArtistExtrasDao(), { SERVER }, true, scope, clock = { clock }, changes = changes)
    }

    protected suspend fun refreshAlbum() = albums.refreshAlbum("al", force = true)

    protected suspend fun syncCatalogue() = catalogue.sync(SERVER, null, true)

    /** One entry as JSON: with the id [id], or without one in the given form. */
    protected fun entry(id: String) = """{"id":"$id","name":"$id","title":"$id","albumId":"al","starred":"2026-01-01T00:00:00Z"}"""

    protected fun unreadable(form: NoId) = """{${form.member}"name":"unreadable","title":"unreadable","albumId":"al","starred":"2026-01-01T00:00:00Z"}"""

    /** Reads [list] with a server that lists [entries]; null when the list has no sync outcome. */
    protected fun read(list: SavedList, entries: List<String>): SyncOutcome? {
        val items = entries.joinToString(",", "[", "]")
        val count = entries.size
        fun serve(operation: String, members: String) = server.on(operation) { okAnswer(members) }
        return runBlocking {
            when (list) {
                SavedList.ALBUM_TRACKS -> {
                    serve("getAlbum", ""","album":{"id":"al","name":"al","songCount":$count,"song":$items}""")
                    albums.refreshAlbum("al", force = true)
                }
                SavedList.ARTIST_ALBUMS -> {
                    serve("getArtist", ""","artist":{"id":"ar","name":"ar","albumCount":$count,"album":$items}""")
                    artists.refreshArtist("ar", force = true)
                }
                SavedList.ALBUM_CATALOGUE -> {
                    server.on("getAlbumList2") { request ->
                        okAnswer(if (request.parameter("offset") == "0") ""","albumList2":{"album":$items}""" else ""","albumList2":{}""")
                    }
                    catalogue.sync(SERVER, null, true)
                }
                SavedList.HOME_NEWEST, SavedList.HOME_RECENT, SavedList.HOME_FREQUENT, SavedList.HOME_NEW_RELEASES -> {
                    serve("getAlbumList2", ""","albumList2":{"album":$items}""")
                    home.sync(SERVER, homeType(list), null, true)
                }
                SavedList.ARTIST_INDEX -> {
                    serve("getArtists", ""","artists":{"index":[{"name":"A","artist":$items}]}""")
                    index.sync(SERVER, null, true)
                }
                SavedList.STARRED_ALBUMS -> readStarred(""""album":$items""")
                SavedList.STARRED_ARTISTS -> readStarred(""""artist":$items""")
                SavedList.STARRED_SONGS -> readStarred(""""song":$items""")
                SavedList.TOP_SONGS -> {
                    serve("getTopSongs", ""","topSongs":{"song":$items}""")
                    saveTopSongs()
                    null
                }
            }
        }
    }

    protected suspend fun readStarred(members: String): SyncOutcome {
        server.on("getStarred2") { okAnswer(""","starred2":{$members}""") }
        return starred.sync(SERVER, true)
    }

    /** As the artist page does it: the repository's reporting read, then the store saves what it answered. */
    private fun saveTopSongs() {
        // The repository reads the signed-in server.
        subsonic.signIn()
        val ended = CountDownLatch(1)
        var failed: Boolean? = null
        // On the JVM the client answers on its own thread.
        val songs = ArtistRepository().getTopSongs(null, "ar", 20) {
            failed = it
            ended.countDown()
        }
        assertTrue("no answer", ended.await(20, TimeUnit.SECONDS))
        assertEquals(false, failed)
        extras.saveTopSongsAsync(SERVER, "ar", songs.value!!)
        runBlocking { scope.coroutineContext.job.children.toList().joinAll() }
    }

    private fun homeType(list: SavedList) = when (list) {
        SavedList.HOME_NEWEST -> "newest"
        SavedList.HOME_RECENT -> "recent"
        SavedList.HOME_FREQUENT -> "frequent"
        else -> AlbumListSynchronizer.NEW_RELEASES
    }

    /** The ids saved for [list], in the order of the list where it has one. */
    protected fun saved(list: SavedList): List<String> = when (list) {
        SavedList.ALBUM_TRACKS -> column("SELECT id FROM library_song WHERE server_id = ? AND album_id = 'al' ORDER BY id", SERVER)
        SavedList.ARTIST_ALBUMS -> listedAlbums(ArtistLibraryRepository.albumsListKey("ar"))
        SavedList.ALBUM_CATALOGUE -> listedAlbums(AlbumCatalogueSynchronizer.listKey(SyncScopes.folder(null)))
        SavedList.HOME_NEWEST, SavedList.HOME_RECENT, SavedList.HOME_FREQUENT, SavedList.HOME_NEW_RELEASES ->
            listedAlbums(home.listKeyFor(homeType(list), SyncScopes.folder(null)))
        SavedList.ARTIST_INDEX -> listedArtists(ArtistIndexSynchronizer.listKey(SyncScopes.folder(null)))
        SavedList.STARRED_ALBUMS -> starredIds("library_album")
        SavedList.STARRED_ARTISTS -> starredIds("library_artist")
        SavedList.STARRED_SONGS -> starredIds("library_song")
        SavedList.TOP_SONGS -> runBlocking { extras.readTopSongs(SERVER, "ar").orEmpty().map(Child::id) }
    }

    private fun starredIds(table: String) = column("SELECT id FROM $table WHERE server_id = ? AND starred IS NOT NULL ORDER BY id", SERVER)

    /** The bookkeeping of [list]; the top songs have none. */
    protected fun keyOf(list: SavedList): SyncKey = when (list) {
        SavedList.ALBUM_TRACKS -> SyncKey(SERVER, SyncResource.ALBUM_DETAIL, "al")
        SavedList.ARTIST_ALBUMS -> SyncKey(SERVER, SyncResource.ARTIST_DETAIL, "ar")
        SavedList.ALBUM_CATALOGUE -> SyncKey(SERVER, SyncResource.ALBUM_CATALOGUE, SyncScopes.folder(null))
        SavedList.HOME_NEWEST, SavedList.HOME_RECENT, SavedList.HOME_FREQUENT, SavedList.HOME_NEW_RELEASES ->
            SyncKey(SERVER, SyncResource.ALBUM_LIST, home.listKeyFor(homeType(list), SyncScopes.folder(null)))
        SavedList.ARTIST_INDEX -> SyncKey(SERVER, SyncResource.ARTIST_INDEX, SyncScopes.folder(null))
        SavedList.STARRED_ALBUMS, SavedList.STARRED_ARTISTS, SavedList.STARRED_SONGS -> SyncKey(SERVER, SyncResource.STARRED, SyncScopes.ALL)
        SavedList.TOP_SONGS -> error("no bookkeeping")
    }

    /** When the last successful read of [list] ended, or null for a list without one. */
    protected fun successOf(list: SavedList): Long? =
        if (list == SavedList.TOP_SONGS) null else runBlocking { store.get(keyOf(list)) }?.lastSuccessAt

    protected fun starredSynchronizer() = starred

    /** No row of an entry without an id: none with an empty id anywhere. */
    protected fun assertNoRowWithoutAnId(list: SavedList) {
        for (table in listOf("library_song", "library_album", "library_artist")) {
            assertEquals("$table: rows with an empty id", emptyList<String>(), column("SELECT id FROM $table WHERE trim(id) = ''"))
        }
        assertTrue("$list: an entry with an empty id", saved(list).none { it.isBlank() })
    }

    companion object {
        const val YEAR = 2026
    }
}

/**
 * A list in which some entries have an id and others do not is not whole: it proves no deletion.
 * The entries it names are updated and added, what is saved stays, and the success is stored as usual.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class ListNotWholeTest(private val list: SavedList, private val form: NoId) : SavedListKinds() {

    @Test
    fun anAnswerWithAnEntryWithoutAnIdRemovesNothing() {
        read(list, listOf("x1", "x2", "x3").map(::entry))
        assertEquals("filled", listOf("x1", "x2", "x3"), saved(list))
        clock += 60_000

        read(list, listOf(entry("x1"), entry("x4"), unreadable(form)))

        val now = saved(list)
        assertTrue("saved items gone: $now", now.containsAll(listOf("x1", "x2", "x3")))
        // What the answer names comes first, in its order; then what was saved and it does not name.
        val expected = listOf("x1", "x4", "x2", "x3")
        assertEquals("$list", if (list.ordered) expected else expected.sorted(), if (list.ordered) now else now.sorted())
        if (list != SavedList.TOP_SONGS) assertEquals("$list: the last success", clock, successOf(list))
        assertNoRowWithoutAnId(list)
    }

    /** A whole list still removes what the server no longer has. */
    @Test
    fun aWholeAnswerAfterwardsReplacesTheList() {
        read(list, listOf("x1", "x2", "x3").map(::entry))
        read(list, listOf(entry("x1"), unreadable(form)))
        clock += 60_000

        read(list, listOf("x1", "x4").map(::entry))

        assertEquals(listOf("x1", "x4"), saved(list))
        if (list != SavedList.TOP_SONGS) assertEquals(clock, successOf(list))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, id {1}")
        fun cases(): List<Array<Any>> = SavedList.entries.flatMap { list -> NoId.entries.map { arrayOf<Any>(list, it) } }
    }
}

/** What else holds for a list that is not whole. */
@RunWith(RobolectricTestRunner::class)
class ListNotWholeRulesTest : SavedListKinds() {

    /** With nothing read before, the pages of an album and an artist show the entries only with a stored success. */
    @Test
    fun aFirstReadOfAnAlbumOrArtistThatIsNotWholeIsShown() {
        for (list in listOf(SavedList.ALBUM_TRACKS, SavedList.ARTIST_ALBUMS)) {
            assertEquals("$list", SyncOutcome.Success, read(list, listOf(entry("x1"), unreadable(NoId.EMPTY_TEXT))))

            assertEquals("$list", listOf("x1"), saved(list))
            assertEquals("$list", clock, successOf(list))
            assertNoRowWithoutAnId(list)
        }
    }

    /** Fewer tracks than the album's count and an entry without an id: merged, so that nothing is lost. */
    @Test
    fun aShortTrackListWithAnEntryWithoutAnIdIsMerged() {
        read(SavedList.ALBUM_TRACKS, listOf("x1", "x2", "x3").map(::entry))

        server.on("getAlbum") {
            okAnswer(""","album":{"id":"al","name":"al","songCount":12,"song":[${entry("x4")},${unreadable(NoId.MISSING)}]}""")
        }
        assertEquals(SyncOutcome.Success, runBlocking { refreshAlbum() })

        assertEquals(listOf("x1", "x2", "x3", "x4"), saved(SavedList.ALBUM_TRACKS))
    }

    @Test
    fun aStarredListThatIsWholeStillLosesWhatIsNoLongerStarred() {
        runBlocking { readStarred(""""album":[${entry("x1")},${entry("x2")}],"artist":[${entry("y1")},${entry("y2")}]""") }

        runBlocking { readStarred(""""album":[${entry("x1")},${unreadable(NoId.MISSING)}],"artist":[${entry("y1")}]""") }

        assertEquals(listOf("x1", "x2"), saved(SavedList.STARRED_ALBUMS))
        assertEquals(listOf("y1"), saved(SavedList.STARRED_ARTISTS))
    }

    /**
     * Each starred list in turn is not whole: it takes no heart of its kind away, the hearts of the two whole
     * lists follow the answer, and a tap that still waits stays.
     */
    @Test
    fun theHeartsFollowOnlyTheStarredListsThatAreWhole() {
        val kinds = FavoriteRegistry.Kind.entries
        fun read(id: String, notWhole: FavoriteRegistry.Kind?) {
            val members = kinds.joinToString(",") { kind ->
                val rest = if (kind == notWhole) ",${unreadable(NoId.MISSING)}" else ""
                """"${kind.name.lowercase()}":[${entry(id)}$rest]"""
            }
            clock += 60_000
            runBlocking { readStarred(members) }
            shadowOf(Looper.getMainLooper()).idle()
            runBlocking { scope.coroutineContext.job.children.toList().joinAll() }
        }
        try {
            for (notWhole in kinds) {
                FavoriteRegistry.clear()
                // An accepted tap that a whole answer names becomes the value of an earlier answer.
                kinds.forEach { FavoriteRegistry.accept(FavoriteRegistry.set(it, "earlier", true)) }
                read("earlier", null)
                kinds.forEach {
                    FavoriteRegistry.accept(FavoriteRegistry.set(it, "tapped", true))
                    FavoriteRegistry.set(it, "waiting", true)
                }

                // The answer names none of the three.
                read("other", notWhole)

                for (kind in kinds) {
                    val kept = kind == notWhole
                    for (id in listOf("earlier", "tapped")) {
                        // The fallback is the opposite of what is expected, so that only the registry answers.
                        assertEquals("$notWhole not whole, $kind $id", kept, FavoriteRegistry.resolveStale(kind, id, !kept))
                    }
                    assertTrue("$notWhole not whole, $kind waiting", FavoriteRegistry.resolveStale(kind, "waiting", false))
                }
            }
        } finally {
            FavoriteRegistry.clear()
        }
    }

    /** First read, only songs starred and one without an id: the empty albums and artists are known to be empty. */
    @Test
    fun theStarredListsAreSettledAfterAFirstReadThatIsNotWhole() {
        runBlocking { readStarred(""""song":[${entry("x1")},${unreadable(NoId.MISSING)}]""") }

        val repository = StarredRepository(
            db.libraryAlbumDao(), db.libraryArtistDao(), db.librarySongDao(), db.serverDao(), store, coordinator,
            starredSynchronizer(), MutableStateFlow(SERVER), { remote() }, true, scope,
        )
        runBlocking {
            assertTrue("albums", repository.observeStarredAlbumsState().first().settled)
            assertTrue("artists", repository.observeStarredArtistsState().first().settled)
        }
    }

    /** An error of an earlier read is over once a list was read, whole or not. */
    @Test
    fun anEarlierErrorIsGoneAfterAnAnswerThatIsNotWhole() {
        for (list in SavedList.entries.filter { it != SavedList.TOP_SONGS }) {
            read(list, listOf("x1", "x2").map(::entry))
            runBlocking { store.markFailure(keyOf(list), RemoteError.Malformed) }
            clock += 60_000

            read(list, listOf(entry("x1"), unreadable(NoId.MISSING)))

            assertNull("$list", runBlocking { store.get(keyOf(list)) }!!.lastError)
        }
    }

    /** A saved entry leaves a Home list or the top songs only when the full size is reached. */
    @Test
    fun aListOfTheFullSizeGivesUpItsLastPlaces() {
        for (list in SavedList.entries) {
            val size = list.fullSize ?: continue
            val full = (1..size).map { "x$it" }
            read(list, full.map(::entry))

            read(list, listOf(entry("new"), unreadable(NoId.EMPTY_TEXT)))

            assertEquals("$list", listOf("new") + full.dropLast(1), saved(list))
        }
    }

    /** One page of the catalogue with an entry without an id is enough: the pass sweeps nothing. */
    @Test
    fun aCataloguePassWithOnePageThatIsNotWholeSweepsNothing() {
        read(SavedList.ALBUM_CATALOGUE, listOf("x1", "x2", "x3").map(::entry))
        clock += 60_000
        server.on("getAlbumList2") { request ->
            val page = when (request.parameter("offset")) {
                "0" -> "[${entry("x1")},${unreadable(NoId.MISSING)}]"
                "2" -> "[${entry("x4")}]"
                else -> "[]"
            }
            okAnswer(""","albumList2":{"album":$page}""")
        }

        assertEquals(SyncOutcome.Success, runBlocking { syncCatalogue() })

        assertEquals(listOf("x1", "x2", "x3", "x4"), saved(SavedList.ALBUM_CATALOGUE).sorted())
    }
}
