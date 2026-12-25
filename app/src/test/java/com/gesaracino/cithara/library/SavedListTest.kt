@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library

import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.remote.SubsonicLibraryApi
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Before
import org.junit.Rule
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** A Subsonic server answered operation by operation, and the record of the requests it got. */
class ScriptedSubsonicServer : Dispatcher() {
    val answers = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    private val received = CopyOnWriteArrayList<RecordedRequest>()

    val requests: List<RecordedRequest> get() = received.toList()
    val operations: List<String> get() = received.map { it.operation() }

    fun on(operation: String, answer: (RecordedRequest) -> MockResponse) {
        answers[operation] = answer
    }

    fun forget() = received.clear()

    override fun dispatch(request: RecordedRequest): MockResponse {
        received += request
        return answers[request.operation()]?.invoke(request) ?: MockResponse.Builder().code(599).build()
    }
}

fun RecordedRequest.operation(): String = requestUrl!!.pathSegments.last().removeSuffix(".view")

fun RecordedRequest.parameter(name: String): String? = requestUrl!!.queryParameter(name)

/** An `ok` answer with [payload] as its further members (`,"name":…`), or none. */
fun okAnswer(payload: String = "", cacheControl: String? = null): MockResponse =
    answer("""{"subsonic-response":{"status":"ok","version":"1.16.1"$payload}}""", cacheControl)

fun errorAnswer(code: Int): MockResponse =
    answer("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"scripted"}}}""")

private fun answer(body: String, cacheControl: String? = null): MockResponse =
    MockResponse.Builder()
        .addHeader("Content-Type", "application/json")
        .apply { if (cacheControl != null) addHeader("Cache-Control", cacheControl) }
        .body(body)
        .build()

fun scanStatusAnswer(scanning: Boolean): MockResponse = okAnswer(""","scanStatus":{"scanning":$scanning,"count":1}""")

fun albumsJson(ids: List<String>): String = ids.joinToString(",", "[", "]") { """{"id":"$it","name":"Album $it","songCount":1}""" }

/**
 * What stands where `albumList2` belongs in an `ok` answer. [emptyList] is true for the forms in
 * which the server says that there is no album; every other form says nothing about the albums.
 */
enum class AlbumListForm(val payload: String, val emptyList: Boolean = false) {
    CONTAINER_MISSING(""),
    CONTAINER_NULL(""","albumList2":null"""),
    CONTAINER_ARRAY(""","albumList2":[]"""),
    CONTAINER_TEXT(""","albumList2":"none""""),
    LIST_NULL(""","albumList2":{"album":null}"""),
    LIST_TEXT(""","albumList2":{"album":"none"}"""),
    ITEMS_WITHOUT_ID(""","albumList2":{"album":[{"name":"no id"},{"name":"none either"}]}"""),
    EMPTY_CONTAINER(""","albumList2":{}""", emptyList = true),
    EMPTY_LIST(""","albumList2":{"album":[]}""", emptyList = true),
}

/** `getAlbumList2` as a server does it: the page at `offset`, and `{}` past the end. */
fun albumPages(ids: List<String>): (RecordedRequest) -> MockResponse = { request ->
    val page = ids.drop(request.parameter("offset")!!.toInt()).take(request.parameter("size")!!.toInt())
    okAnswer(if (page.isEmpty()) ""","albumList2":{}""" else ""","albumList2":{"album":${albumsJson(page)}}""")
}

/**
 * The base of the saved-list tests: Cithara's real client against a [ScriptedSubsonicServer], over
 * a real in-memory database. Nothing between a synchronizer and the wire is faked.
 */
abstract class SavedListTest {
    protected val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = SERVER)

    protected val server = ScriptedSubsonicServer()
    protected lateinit var db: AppDatabase
    protected lateinit var scope: CoroutineScope
    protected lateinit var store: SyncStateStore
    protected lateinit var coordinator: SyncCoordinator
    protected lateinit var changes: ServerChangeCounter
    protected lateinit var tx: RoomTransactionRunner
    protected var clock = 1_000_000L

    private val client by lazy { subsonic.client() }

    protected val provider = object : LibraryRemoteProvider {
        override suspend fun forServer(serverId: String): LibraryRemoteDataSource? =
            if (serverId == SERVER) remote() else null
    }

    protected fun remote() = LibraryRemoteDataSource(SubsonicLibraryApi(client))

    @Before
    fun setUpSavedList() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        mock.dispatcher = server
        db = TestDatabases.inMemory(App.getContext())
        db.serverDao().insert(subsonic.server())
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        store = SyncStateStore(db.librarySyncStateDao()) { clock }
        coordinator = SyncCoordinator(scope)
        changes = ServerChangeCounter(scope)
        tx = RoomTransactionRunner(db)
    }

    @After
    fun tearDownSavedList() {
        scope.cancelAndJoinBlocking()
        db.close()
        mock.shutdown()
    }

    /** Every row of [tables], as text, in a stable order: what a failed answer must leave as it was. */
    protected fun rowsOf(vararg tables: String): Map<String, List<String>> = tables.associateWith { table ->
        db.query("SELECT * FROM $table", null).use { cursor ->
            val rows = mutableListOf<String>()
            while (cursor.moveToNext()) {
                rows += (0 until cursor.columnCount).joinToString("|") { "${cursor.getColumnName(it)}=${cursor.getString(it)}" }
            }
            rows.sorted()
        }
    }

    /** The album ids of the saved list [listKey] of [serverId], in position order. */
    protected fun listedAlbums(listKey: String, serverId: String = SERVER): List<String> =
        column("SELECT album_id FROM library_album_list_entry WHERE server_id = ? AND list_key = ? ORDER BY position", serverId, listKey)

    /** The artist ids of the saved list [listKey] of [serverId], in position order. */
    protected fun listedArtists(listKey: String, serverId: String = SERVER): List<String> =
        column("SELECT artist_id FROM library_artist_list_entry WHERE server_id = ? AND list_key = ? ORDER BY position", serverId, listKey)

    protected fun column(sql: String, vararg arguments: String): List<String> = db.query(sql, arrayOf<Any?>(*arguments)).use { cursor ->
        val values = mutableListOf<String>()
        while (cursor.moveToNext()) values += cursor.getString(0)
        values
    }

    protected fun state(resource: SyncResource, scope: String) = runBlocking { store.get(SyncKey(SERVER, resource, scope)) }

    /** A list of another server with one album under [listKey]. */
    protected fun albumListOfAnotherServer(listKey: String) = runBlocking {
        db.libraryAlbumDao().upsertPageKeepingStars(
            OTHER_SERVER,
            listOf(AlbumID3(id = "theirs", name = "Theirs").toEntity(OTHER_SERVER, clock)),
            listOf(LibraryAlbumListEntryEntity(OTHER_SERVER, listKey, "theirs", 0, 1L)),
        )
    }

    /** A like of this server that is still waiting to be sent. */
    protected fun waitingLike(albumId: String? = null, artistId: String? = null, songId: String? = null) {
        db.favoriteDao().insert(Favorite(timestamp = 42L, songId = songId, albumId = albumId, artistId = artistId, toStar = true, serverId = SERVER))
    }

    companion object {
        const val SERVER = "saved-lists"
        const val OTHER_SERVER = "another-server"
    }
}
