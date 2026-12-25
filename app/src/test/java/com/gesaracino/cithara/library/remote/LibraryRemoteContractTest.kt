@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.remote

import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.starred.StarredSynchronizer
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.testutil.subsonic.Fixture
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okio.ByteString.Companion.encodeUtf8
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import java.io.File
import java.net.InetAddress
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * TEST-012: the library sync layer (`LibraryRemoteDataSource` and the album catalogue, starred and
 * artist index synchronizers) driven by Cithara's **real** Subsonic client against a MockWebServer
 * that replays fixtures, over an in-memory Room database from `TestDatabases`. Nothing between the
 * synchronizer and the wire is faked: `SubsonicLibraryApi`, Retrofit, the OkHttp interceptors and
 * Gson are the production ones. `LibraryRemoteDataSourceTest` and the synchronizer tests keep
 * covering the same rules with fakes; this class proves them against real answers.
 *
 * ## How fixture folders are picked up
 * The test runs once per fixture folder (`app/src/test/resources/subsonic/<server>-<version>/`,
 * the `loader-test-*` folders aside) that holds at least one answer of `getScanStatus`,
 * `getAlbumList2`, `getArtists` or `getStarred2`. A folder dropped in later, such as the recordings
 * of INTEG-010 to INTEG-014, becomes one more run with no change here. Inside a folder, the
 * **baseline** of an operation is the scenario `ok`, else `example` (the specification examples),
 * else the only scenario the operation has, else the first of `RECORDED_BASELINES` the folder has
 * (a recorded folder names its scenarios after the suite case, not `ok`). A case whose baseline is missing in a folder is
 * skipped for that folder with the reason ("folder X has no baseline fixture for Y").
 *
 * Every other answer a case needs (an error code, a missing wrapper, a change token, a page of a
 * list) is **derived in memory from the folder's own baseline** and marked `source-derived`, so a
 * recording is exercised the same way as a specification example and no fixture file is added.
 * The derivations are `keepEnvelope` (drop the payload), `failed(code)` (a failed answer), and the
 * edits of `scanStatus.lastScan`, `artists.lastModified` and the album list.
 *
 * The data of a case comes from the baseline JSON itself (ids, names, counts, dates), never from
 * numbers written in the test, apart from the paging cases, which repeat the baseline albums up to
 * five or four entries with unique ids.
 *
 * Server ids are passed explicitly: `ActiveServer` stays bound to the first Robolectric test's
 * preferences (see `SubsonicClientRule`), so nothing here reads it.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@RunWith(ParameterizedRobolectricTestRunner::class)
class LibraryRemoteContractTest(private val folder: String) {

    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = SERVER_ID)

    private val fixtures = FixtureDispatcher()
    private val pager = PagedAnswers(fixtures)
    private val registered = HashSet<String>()
    private var taken = 0
    private var clock = START

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var store: SyncStateStore
    private val client: Subsonic by lazy { subsonic.client() }

    private enum class Op(val operation: String, val payloadKey: String) {
        SCAN("getScanStatus", "scanStatus"),
        ALBUMS("getAlbumList2", "albumList2"),
        ARTISTS("getArtists", "artists"),
        STARRED("getStarred2", "starred2"),
    }

    /** Serves the page of `getAlbumList2` that belongs to the requested `offset`, and everything else from [inner]. */
    private class PagedAnswers(private val inner: FixtureDispatcher) : Dispatcher() {
        val scenarioByOffset = ConcurrentHashMap<Int, String>()

        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.requestUrl
            if (url?.pathSegments?.lastOrNull()?.removeSuffix(".view") == Op.ALBUMS.operation && scenarioByOffset.isNotEmpty()) {
                val scenario = url.queryParameter("offset")?.toIntOrNull()?.let(scenarioByOffset::get)
                    ?: return MockResponse.Builder().code(409).body("No page is prepared for this offset.").build()
                inner.select(Op.ALBUMS.operation, scenario)
            }
            return inner.dispatch(request)
        }
    }

    // ---------------------------------------------------------------------------------- set up

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        mock.dispatcher = pager
        db = TestDatabases.inMemory(App.getContext())
        db.serverDao().insert(subsonic.server())
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        store = SyncStateStore(db.librarySyncStateDao()) { clock }
    }

    @After
    fun tearDown() {
        scope.cancelAndJoinBlocking()
        db.close()
        mock.shutdown()
    }

    private val provider = object : LibraryRemoteProvider {
        override suspend fun forServer(serverId: String): LibraryRemoteDataSource? =
            if (serverId == SERVER_ID) dataSource() else null
    }

    private fun dataSource() = LibraryRemoteDataSource(SubsonicLibraryApi(client))

    private fun albumSync(pageSize: Int = 500) = AlbumCatalogueSynchronizer(
        albumDao = db.libraryAlbumDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = SyncCoordinator(scope),
        remoteFactory = provider,
        tx = RoomTransactionRunner(db),
        folderIdFor = { null },
        clock = { clock },
        pageSize = pageSize,
    )

    private fun artistSync() = ArtistIndexSynchronizer(
        artistDao = db.libraryArtistDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = SyncCoordinator(scope),
        remoteFactory = provider,
        tx = RoomTransactionRunner(db),
        changes = ServerChangeCounter(),
        folderIdFor = { null },
        clock = { clock },
    )

    private fun starredSync() = StarredSynchronizer(
        albumDao = db.libraryAlbumDao(),
        artistDao = db.libraryArtistDao(),
        songDao = db.librarySongDao(),
        favoriteDao = db.favoriteDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = SyncCoordinator(scope),
        remoteFactory = provider,
        tx = RoomTransactionRunner(db),
        clock = { clock },
    )

    // ------------------------------------------------------------------------------- fixtures

    private fun baselineName(operation: String): String? {
        val names = scenariosOf(folder, operation)
        return when {
            "ok" in names -> "ok"
            "example" in names -> "example"
            names.size == 1 -> names.single()
            // A recorded folder names its scenarios after the suite case that made them (INTEG-010 to INTEG-014):
            // the first of these that the folder has is the plain request of the operation.
            else -> RECORDED_BASELINES[operation].orEmpty().firstOrNull { it in names }
        }
    }

    /** The baseline fixture of [op] in this folder, or the case is skipped for the folder. */
    private fun need(op: Op): Fixture {
        val name = baselineName(op.operation)
        assumeTrue("folder $folder has no baseline fixture for ${op.operation}", name != null)
        return FixtureLoader.load("$folder/${op.operation}/$name.json")
    }

    /** Registers [fixture] (once) and serves it for its operation from now on. */
    private fun serve(fixture: Fixture): Fixture {
        register(fixture)
        fixtures.select(fixture.metadata.operation, fixture.metadata.scenario)
        if (fixture.metadata.operation == Op.ALBUMS.operation) pageAlbums(fixture)
        return fixture
    }

    /**
     * A list with albums is a catalogue of one page: itself at offset 0 and an empty list past its
     * end. Any other answer is the same at every offset.
     */
    private fun pageAlbums(list: Fixture) {
        pager.scenarioByOffset.clear()
        val albums = runCatching { albumsOf(list) }.getOrDefault(emptyList())
        if (albums.isEmpty()) return
        val end = emptyAlbumListFor(list).also(::register)
        pager.scenarioByOffset[0] = list.metadata.scenario
        pager.scenarioByOffset[albums.size] = end.metadata.scenario
    }

    private fun register(fixture: Fixture) {
        if (registered.add(fixture.id)) fixtures.add(fixture)
    }

    private fun payload(fixture: Fixture): JsonObject =
        JsonParser.parseString(fixture.response.body.utf8()).asJsonObject.getAsJsonObject("subsonic-response")

    /** A copy of [base] under a new scenario name, its `subsonic-response` edited by [edit]. */
    private fun derive(
        base: Fixture,
        scenario: String,
        expected: String,
        status: Int = base.response.status,
        edit: JsonObject.() -> Unit = {},
    ): Fixture {
        val root = JsonParser.parseString(base.response.body.utf8()).asJsonObject.deepCopy()
        root.getAsJsonObject("subsonic-response").edit()
        return withBody(base, scenario, expected, status, root.toString())
    }

    private fun withBody(base: Fixture, scenario: String, expected: String, status: Int, body: String): Fixture =
        base.copy(
            metadata = base.metadata.copy(
                scenario = scenario,
                expected = expected,
                source = Fixture.Source.SOURCE_DERIVED,
                specRef = "${base.metadata.specRef}; derived in memory by LibraryRemoteContractTest",
            ),
            response = base.response.copy(status = status, body = body.encodeUtf8(), binary = null),
        )

    private fun JsonObject.keepEnvelope() {
        keySet().toList().filter { it !in ENVELOPE_KEYS }.forEach { remove(it) }
    }

    private fun JsonObject.failed(code: Int?) {
        keepEnvelope()
        addProperty("status", "failed")
        if (code != null) {
            add("error", JsonObject().apply { addProperty("code", code); addProperty("message", "derived test answer") })
        }
    }

    private fun failedAnswer(base: Fixture, code: Int?, scenario: String = "error-${code ?: "none"}") =
        derive(base, scenario, "A failed answer with error code ${code ?: "none"}.") { failed(code) }

    private fun noWrapperAnswer(base: Fixture, scenario: String = "no-wrapper") =
        derive(base, scenario, "An ok answer that lacks the payload wrapper.") { keepEnvelope() }

    /** An answer of `getAlbumList2` built from [base] of any operation, so that a folder without one has it too. */
    private fun albumListFor(base: Fixture, scenario: String, expected: String, edit: JsonObject.() -> Unit): Fixture {
        val derived = derive(base, scenario, expected, edit = edit)
        return derived.copy(metadata = derived.metadata.copy(operation = Op.ALBUMS.operation))
    }

    private fun emptyAlbumListFor(base: Fixture) =
        albumListFor(base, "no-album", "albumList2 is an empty object.") { keepEnvelope(); add("albumList2", JsonObject()) }

    private fun albumListError70For(base: Fixture) =
        albumListFor(base, "album-list-70", "A failed album list with error code 70.") { failed(70) }

    private fun scanAnswer(base: Fixture, scenario: String, scanning: Boolean, lastScan: String?) =
        derive(base, scenario, "An idle or running scan with lastScan=$lastScan.") {
            val status = getAsJsonObject("scanStatus")
            status.addProperty("scanning", scanning)
            if (lastScan != null) status.addProperty("lastScan", lastScan) else status.remove("lastScan")
        }

    private fun albumsOf(fixture: Fixture): List<JsonObject> =
        payload(fixture).getAsJsonObject("albumList2")?.getAsJsonArray("album")?.map { it.asJsonObject }.orEmpty()

    private fun albumListAnswer(base: Fixture, scenario: String, items: List<JsonObject>) =
        derive(base, scenario, "${items.size} albums of the list.") {
            keepEnvelope()
            add(
                "albumList2",
                JsonObject().apply { if (items.isNotEmpty()) add("album", JsonArray().also { array -> items.forEach { array.add(it) } }) },
            )
        }

    /** [total] albums: the baseline albums in order, repeated with unique ids when the baseline has fewer. */
    private fun catalogueOf(base: Fixture, total: Int): List<JsonObject> {
        val source = albumsOf(base)
        assumeTrue("folder $folder: the baseline getAlbumList2 answer has no album to repeat", source.isNotEmpty())
        return List(total) { i ->
            source[i % source.size].deepCopy().also {
                if (i >= source.size) it.addProperty("id", "p$i-${it.get("id").asString}")
            }
        }
    }

    /**
     * Prepares one answer per page of [items] (cut at [pageSize]) and the empty page past them,
     * named `<prefix>-<offset>`, and routes each `offset` to its page. Returns the offsets the pass
     * is expected to ask for.
     */
    private fun serveCatalogue(base: Fixture, items: List<JsonObject>, pageSize: Int, prefix: String): List<Int> {
        pager.scenarioByOffset.clear()
        val offsets = mutableListOf<Int>()
        var offset = 0
        while (true) {
            val page = items.drop(offset).take(pageSize)
            val fixture = albumListAnswer(base, "$prefix-$offset", page)
            register(fixture)
            pager.scenarioByOffset[offset] = fixture.metadata.scenario
            offsets += offset
            if (page.isEmpty()) break
            offset += page.size
        }
        return offsets
    }

    private fun artistsOf(fixture: Fixture): List<JsonObject> =
        payload(fixture).getAsJsonObject("artists")?.getAsJsonArray("index").orEmpty()
            .flatMap { it.asJsonObject.getAsJsonArray("artist").orEmpty().map { artist -> artist.asJsonObject } }
            .filter { it.has("id") }

    /** The baseline `getArtists` answer with `lastModified` set, and only its first [keep] artists when given. */
    private fun artistsAnswer(base: Fixture, scenario: String, lastModified: Long?, keep: Int? = null) =
        derive(base, scenario, "An artist index with lastModified=$lastModified and ${keep ?: "all"} artists.") {
            val artists = getAsJsonObject("artists")
            if (lastModified != null) artists.addProperty("lastModified", lastModified) else artists.remove("lastModified")
            if (keep != null) {
                var left = keep
                for (group in artists.getAsJsonArray("index").orEmpty()) {
                    val trimmed = JsonArray()
                    for (artist in group.asJsonObject.getAsJsonArray("artist").orEmpty()) {
                        if (left > 0) {
                            trimmed.add(artist)
                            left--
                        }
                    }
                    group.asJsonObject.add("artist", trimmed)
                }
            }
        }

    // --------------------------------------------------------------------------------- requests

    private fun newRequests(): List<RecordedRequest> {
        val requests = mutableListOf<RecordedRequest>()
        while (taken < mock.requestCount) {
            requests += mock.takeRequest(5, TimeUnit.SECONDS) ?: throw AssertionError("a request the server received is missing")
            taken++
        }
        return requests
    }

    private fun RecordedRequest.operation(): String = requestUrl!!.pathSegments.last().removeSuffix(".view")

    private fun List<RecordedRequest>.operations(): List<String> = map { it.operation() }

    private fun List<RecordedRequest>.of(op: Op): List<RecordedRequest> = filter { it.operation() == op.operation }

    private fun RequestAssertions.signedWithTestCredentials() = apply {
        method("GET")
        parameter("c", "Cithara")
        parameter("f", "json")
        tokenCredentials(subsonic.user, subsonic.password)
    }

    // ---------------------------------------------------------------------------- state of the database

    private val albumKey = SyncKey(SERVER_ID, SyncResource.ALBUM_CATALOGUE, "all")
    private val artistKey = SyncKey(SERVER_ID, SyncResource.ARTIST_INDEX, "all")
    private val starredKey = StarredSynchronizer.key(SERVER_ID)

    private suspend fun catalogueIds(): List<String> =
        db.libraryAlbumDao().observeList(SERVER_ID, AlbumCatalogueSynchronizer.listKey("all")).first().map { it.id }

    private suspend fun indexIds(): List<String> =
        db.libraryArtistDao().observeList(SERVER_ID, ArtistIndexSynchronizer.listKey("all")).first().map { it.id }

    private fun rows(table: String): Int =
        db.query("SELECT COUNT(*) FROM $table WHERE server_id = ?", arrayOf<Any?>(SERVER_ID)).use {
            it.moveToFirst()
            it.getInt(0)
        }

    private fun advanceBeyondTheTtl() {
        clock += THIRTEEN_HOURS
    }

    private fun JsonObject.text(name: String): String? = get(name)?.takeUnless { it.isJsonNull }?.asString

    private fun JsonObject.number(name: String): Int? = get(name)?.takeUnless { it.isJsonNull }?.asInt

    private fun epoch(text: String): Long = OffsetDateTime.parse(text).toInstant().toEpochMilli()

    private fun JsonArray?.orEmpty(): JsonArray = this ?: JsonArray()

    private fun assertSuccess(expected: SyncOutcome, actual: SyncOutcome, what: String) =
        assertEquals("$what in folder $folder", expected, actual)

    // ================================================================ album catalogue

    @Test
    @SpecRequirement("SUB-LIST-001", "SUB-BROWSE-003", "SUB-RESP-002")
    fun fullCataloguePassStoresTheAlbumsOfTheListExample() = runBlocking<Unit> {
        val list = serve(need(Op.ALBUMS))
        val scanBase = baselineName(Op.SCAN.operation)?.let { serve(need(Op.SCAN)) }
        val token = scanBase?.let { payload(it).getAsJsonObject("scanStatus").text("lastScan") }
        val expected = albumsOf(list)
        val pageSize = expected.size + 1 // the server answers fewer than asked
        val offsets = if (expected.isEmpty()) listOf("0") else listOf("0", "${expected.size}")
        // A scan that runs and names no token (the specification's example): the pass sweeps nothing
        // and is no success.
        val scanRuns = token == null &&
            scanBase?.let { payload(it).getAsJsonObject("scanStatus").get("scanning").asBoolean } == true

        val outcome = albumSync(pageSize).sync(SERVER_ID, force = false)

        assertSuccess(if (scanRuns) SyncOutcome.Skipped("scan-in-progress") else SyncOutcome.Success, outcome, "the pass")
        assertEquals(expected.map { it.text("id") }, catalogueIds())
        val dao = db.libraryAlbumDao()
        for (json in expected) {
            val row = dao.getAlbum(SERVER_ID, json.text("id")!!)
            assertNotNull("album ${json.text("id")} is stored", row)
            assertEquals(json.text("name"), row!!.name)
            assertEquals(json.text("artist"), row.artist)
            assertEquals(json.text("artistId"), row.artistId)
            assertEquals(json.text("coverArt"), row.coverArtId)
            assertEquals(json.number("songCount") ?: 0, row.songCount)
            assertEquals(json.number("duration") ?: 0, row.duration)
            assertEquals(json.number("year") ?: 0, row.year)
            assertEquals(json.text("genre"), row.genre)
            json.text("created")?.let { assertEquals(epoch(it), row.created) }
        }
        assertEquals(expected.size, db.libraryAlbumDao().countEntries(SERVER_ID, AlbumCatalogueSynchronizer.listKey("all")))
        val state = store.get(albumKey)!!
        val success = if (scanRuns) null else clock
        assertEquals(success, state.lastSuccessAt)
        assertEquals(success, state.lastFullPassAt)
        assertEquals(1L, state.generation)
        assertNull(state.lastError)
        assertEquals(token, state.changeToken)

        val requests = newRequests()
        val expectedOperations = listOf(Op.SCAN.operation) + offsets.map { Op.ALBUMS.operation } +
            if (token != null) listOf(Op.SCAN.operation) else emptyList()
        assertEquals(expectedOperations, requests.operations())
        assertEquals(offsets, requests.of(Op.ALBUMS).map { it.requestUrl!!.queryParameter("offset") })
        val listRequest = requests.of(Op.ALBUMS).first()
        RequestAssertions.of(listRequest)
            .operation(Op.ALBUMS.operation)
            .onlyParameters("u", "v", "c", "f", "t", "s", "type", "size", "offset")
            .parameter("type", "alphabeticalByName")
            .parameter("size", pageSize.toString())
            .parameter("offset", "0")
            .signedWithTestCredentials()
        assertEquals(if (scanBase == null) listOf(Op.SCAN.operation) else emptyList<String>(), fixtures.unmatched)
    }

    @Test
    @SpecRequirement("SUB-LIST-001", "SUB-RESP-003")
    fun pagingReadsSeveralPagesUpToTheEmptyPageAfterAShorterOne() = runBlocking<Unit> {
        val base = need(Op.ALBUMS)
        val catalogue = catalogueOf(base, 5)
        val expectedOffsets = serveCatalogue(base, catalogue, pageSize = 2, prefix = "pass")

        val outcome = albumSync(pageSize = 2).sync(SERVER_ID, force = false)

        assertSuccess(SyncOutcome.Success, outcome, "the pass")
        assertEquals(listOf(0, 2, 4, 5), expectedOffsets)
        val pages = newRequests().of(Op.ALBUMS)
        assertEquals(expectedOffsets, pages.map { it.requestUrl!!.queryParameter("offset")!!.toInt() })
        pages.forEach { RequestAssertions.of(it).parameter("size", "2").parameter("type", "alphabeticalByName") }
        assertEquals(catalogue.map { it.text("id") }, catalogueIds())
        assertEquals(5, rows("library_album"))
        assertEquals(1L, store.get(albumKey)!!.generation)
        assertEquals(clock, store.get(albumKey)!!.lastFullPassAt)
    }

    @Test
    @SpecRequirement("SUB-LIST-001", "SUB-RESP-003")
    fun aFullLastPageIsFollowedByARequestThatAnswersAnEmptyList() = runBlocking<Unit> {
        val base = need(Op.ALBUMS)
        val catalogue = catalogueOf(base, 4)
        val expectedOffsets = serveCatalogue(base, catalogue, pageSize = 2, prefix = "pass")

        val outcome = albumSync(pageSize = 2).sync(SERVER_ID, force = false)

        assertSuccess(SyncOutcome.Success, outcome, "the pass")
        assertEquals(listOf(0, 2, 4), expectedOffsets)
        assertEquals(expectedOffsets, newRequests().of(Op.ALBUMS).map { it.requestUrl!!.queryParameter("offset")!!.toInt() })
        assertEquals(catalogue.map { it.text("id") }, catalogueIds())
        // The last answer is the empty page of offset 4: `"albumList2":{}`, as Navidrome sends past the end.
        assertEquals("${base.metadata.server}-${base.metadata.serverVersion}/getAlbumList2/pass-4", fixtures.served.last())
        assertTrue(payload(albumListAnswer(base, "pass-4", catalogue.drop(4))).getAsJsonObject("albumList2").keySet().isEmpty())
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun anOkAnswerWithoutTheListFailsThePassAndKeepsTheCatalogue() = runBlocking<Unit> {
        val base = need(Op.ALBUMS)
        serve(base)
        albumSync(pageSize = albumsOf(base).size + 1).sync(SERVER_ID, force = true)
        assertEquals(albumsOf(base).map { it.text("id") }, catalogueIds())
        val firstPassAt = clock
        advanceBeyondTheTtl()
        serve(noWrapperAnswer(base))

        val outcome = albumSync().sync(SERVER_ID, force = false)

        assertSuccess(SyncOutcome.Failed(RemoteError.Malformed), outcome, "the pass over an answer without albumList2")
        assertEquals(albumsOf(base).map { it.text("id") }, catalogueIds())
        assertEquals("MALFORMED", store.get(albumKey)!!.lastError)
        assertEquals(firstPassAt, store.get(albumKey)!!.lastSuccessAt)
    }

    @Test
    @SpecRequirement("SUB-BROWSE-003", "SUB-RESP-003")
    fun anUnchangedChangeTokenSkipsTheCataloguePass() = runBlocking<Unit> {
        val list = need(Op.ALBUMS)
        val scan = need(Op.SCAN)
        val first = albumsOf(list).size + 1
        serve(scanAnswer(scan, "token-1", scanning = false, lastScan = TOKEN_1))
        serve(list)
        assertSuccess(SyncOutcome.Success, albumSync(first).sync(SERVER_ID, force = false), "the first pass")
        val firstPassAt = clock
        val stored = catalogueIds()
        assertEquals(TOKEN_1, store.get(albumKey)!!.changeToken)
        assertEquals(listOf(Op.SCAN.operation, Op.ALBUMS.operation, Op.ALBUMS.operation, Op.SCAN.operation), newRequests().operations())

        // The list now answers something else, but the server says nothing changed: it is not asked.
        serve(albumListAnswer(list, "other-albums", albumsOf(list).take(1)))
        advanceBeyondTheTtl()
        val outcome = albumSync(first).sync(SERVER_ID, force = false)

        assertSuccess(SyncOutcome.Success, outcome, "the pass with the same token")
        assertEquals(listOf(Op.SCAN.operation), newRequests().operations())
        assertEquals(stored, catalogueIds())
        val state = store.get(albumKey)!!
        assertEquals(TOKEN_1, state.changeToken)
        assertEquals(firstPassAt, state.lastFullPassAt)
        assertEquals(clock, state.lastSuccessAt)
    }

    @Test
    @SpecRequirement("SUB-BROWSE-003")
    fun aNewChangeTokenRunsAFullPassAndStoresTheToken() = runBlocking<Unit> {
        val list = need(Op.ALBUMS)
        val scan = need(Op.SCAN)
        assumeTrue("folder $folder: the baseline list has fewer than two albums", albumsOf(list).size >= 2)
        val size = albumsOf(list).size + 1
        serve(scanAnswer(scan, "token-1", scanning = false, lastScan = TOKEN_1))
        serve(list)
        albumSync(size).sync(SERVER_ID, force = false)
        newRequests()

        serve(scanAnswer(scan, "token-2", scanning = false, lastScan = TOKEN_2))
        serve(albumListAnswer(list, "first-album-only", albumsOf(list).take(1)))
        advanceBeyondTheTtl()
        val outcome = albumSync(size).sync(SERVER_ID, force = false)

        assertSuccess(SyncOutcome.Success, outcome, "the pass with a new token")
        assertEquals(listOf(Op.SCAN.operation, Op.ALBUMS.operation, Op.ALBUMS.operation, Op.SCAN.operation), newRequests().operations())
        assertEquals(listOf(albumsOf(list).first().text("id")), catalogueIds())
        val state = store.get(albumKey)!!
        assertEquals(TOKEN_2, state.changeToken)
        assertEquals(clock, state.lastFullPassAt)
    }

    @Test
    @SpecRequirement("SUB-BROWSE-003", "SUB-ERR-001")
    fun aScanStatusThatFailsOtherThanForSignInDoesNotStopThePass() = runBlocking<Unit> {
        val list = need(Op.ALBUMS)
        val scan = need(Op.SCAN)
        serve(list)
        val size = albumsOf(list).size + 1
        val answers = listOf(failedAnswer(scan, 50), failedAnswer(scan, 70), noWrapperAnswer(scan))
        for (answer in answers) {
            serve(answer)
            val outcome = albumSync(size).sync(SERVER_ID, force = true)

            assertSuccess(SyncOutcome.Success, outcome, "the pass over scan answer ${answer.metadata.scenario}")
            assertEquals(albumsOf(list).map { it.text("id") }, catalogueIds())
            assertNull(store.get(albumKey)!!.changeToken)
            assertEquals(listOf(Op.SCAN.operation, Op.ALBUMS.operation, Op.ALBUMS.operation), newRequests().operations())
            advanceBeyondTheTtl()
        }
    }

    @Test
    @SpecRequirement("SUB-ERR-001", "OS-AUTH-002")
    fun aSignInErrorOnTheScanStatusEndsThePassBeforeTheList() = runBlocking<Unit> {
        val list = need(Op.ALBUMS)
        val scan = need(Op.SCAN)
        serve(list)
        for (code in listOf(40, 41, 42, 44)) {
            serve(failedAnswer(scan, code))
            val outcome = albumSync().sync(SERVER_ID, force = true)

            assertSuccess(SyncOutcome.Failed(RemoteError.Subsonic(code)), outcome, "the pass over error $code")
            assertEquals(listOf(Op.SCAN.operation), newRequests().operations())
            assertEquals("AUTH", store.get(albumKey)!!.lastError)
            assertNotNull("the attempt is recorded", store.get(albumKey)!!.lastAttemptAt)
            advanceBeyondTheTtl()
        }
        assertEquals(0, rows("library_album"))
    }

    @Test
    @SpecRequirement("SUB-ERR-001", "SUB-RESP-001")
    fun aFailedFirstPageKeepsTheCatalogueAndStoresOnlyTheClassifiedCode() = runBlocking<Unit> {
        val list = need(Op.ALBUMS)
        serve(list)
        val size = albumsOf(list).size + 1
        albumSync(size).sync(SERVER_ID, force = true)
        val stored = catalogueIds()
        val cases = listOf(
            Triple(failedAnswer(list, 50), RemoteError.Subsonic(50), "SUBSONIC_50"),
            Triple(failedAnswer(list, 70), RemoteError.Subsonic(70), "SUBSONIC_70"),
            Triple(failedAnswer(list, 40), RemoteError.Subsonic(40), "AUTH"),
            Triple(failedAnswer(list, null, "error-without-code"), RemoteError.Subsonic(null), "SUBSONIC_UNKNOWN"),
            Triple(withBody(list, "http-500", "HTTP 500.", 500, ""), RemoteError.Http(500), "HTTP_500"),
            Triple(withBody(list, "not-json", "Text instead of JSON.", 200, "<html>not json</html>"), RemoteError.Malformed, "MALFORMED"),
        )
        for ((answer, error, code) in cases) {
            advanceBeyondTheTtl()
            serve(answer)
            val outcome = albumSync(size).sync(SERVER_ID, force = false)

            assertSuccess(SyncOutcome.Failed(error), outcome, "the pass over ${answer.metadata.scenario}")
            assertEquals(code, store.get(albumKey)!!.lastError)
            assertEquals("the catalogue is kept (${answer.metadata.scenario})", stored, catalogueIds())
        }
    }

    @Test
    @SpecRequirement("SUB-ERR-001", "SUB-LIST-001")
    fun aPageThatFailsInTheMiddleOfAPassDeletesNothing() = runBlocking<Unit> {
        val base = need(Op.ALBUMS)
        val catalogue = catalogueOf(base, 5)
        serveCatalogue(base, catalogue, pageSize = 2, prefix = "good")
        assertSuccess(SyncOutcome.Success, albumSync(pageSize = 2).sync(SERVER_ID, force = false), "the first pass")
        newRequests()
        val stored = catalogueIds()

        // The same list, but the second page is refused with error 50 (the pass has written page one).
        val shorter = catalogue.take(1) + catalogue.drop(2)
        serveCatalogue(base, shorter, pageSize = 2, prefix = "next")
        val refused = failedAnswer(base, 50, "page-2-error-50").also { register(it) }
        pager.scenarioByOffset[2] = refused.metadata.scenario
        advanceBeyondTheTtl()
        val outcome = albumSync(pageSize = 2).sync(SERVER_ID, force = false)

        assertSuccess(SyncOutcome.Failed(RemoteError.Subsonic(50)), outcome, "the pass with a refused page")
        assertEquals(listOf(0, 2), newRequests().of(Op.ALBUMS).map { it.requestUrl!!.queryParameter("offset")!!.toInt() })
        assertEquals("SUBSONIC_50", store.get(albumKey)!!.lastError)
        assertEquals("nothing is deleted before the last page", stored, catalogueIds())
        assertEquals(5, rows("library_album"))
    }

    // ===================================================================== starred

    @Test
    @SpecRequirement("SUB-ANNOT-001", "SUB-RESP-002")
    fun starredItemsOfTheStarredExampleAreApplied() = runBlocking<Unit> {
        val base = serve(need(Op.STARRED))
        val body = payload(base).getAsJsonObject("starred2")
        val artists = body.getAsJsonArray("artist").orEmpty().map { it.asJsonObject }
        val albums = body.getAsJsonArray("album").orEmpty().map { it.asJsonObject }
        val songs = body.getAsJsonArray("song").orEmpty().map { it.asJsonObject }

        val outcome = starredSync().sync(SERVER_ID, force = false)

        assertSuccess(SyncOutcome.Success, outcome, "the starred pass")
        fun stars(items: List<JsonObject>) = items.filter { it.has("starred") }.associate { it.text("id")!! to epoch(it.text("starred")!!) }
        assertEquals(stars(artists), db.libraryArtistDao().observeStarred(SERVER_ID).first().associate { it.id to it.starred })
        assertEquals(stars(albums), db.libraryAlbumDao().observeStarred(SERVER_ID).first().associate { it.id to it.starred })
        assertEquals(stars(songs), db.librarySongDao().observeStarred(SERVER_ID).first().associate { it.song.id to it.song.starred })
        assertEquals(artists.size, rows("library_artist"))
        assertEquals(albums.size, rows("library_album"))
        assertEquals(songs.size, rows("library_song"))
        val state = store.get(starredKey)!!
        assertEquals(clock, state.lastSuccessAt)
        assertNull(state.lastError)
        val request = newRequests().single()
        RequestAssertions.of(request)
            .operation(Op.STARRED.operation)
            .onlyParameters("u", "v", "c", "f", "t", "s")
            .signedWithTestCredentials()
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "SUB-ANNOT-001")
    fun anEmptyStarredAnswerIsACompletePassThatClearsTheStars() = runBlocking<Unit> {
        val base = serve(need(Op.STARRED))
        starredSync().sync(SERVER_ID, force = true)
        val albumsBefore = db.libraryAlbumDao().observeStarred(SERVER_ID).first()
        val artistsBefore = db.libraryArtistDao().observeStarred(SERVER_ID).first()
        assertTrue("the baseline starred something", albumsBefore.isNotEmpty() || artistsBefore.isNotEmpty())

        serve(derive(base, "nothing-starred", "Navidrome's empty starred2 object.") { keepEnvelope(); add("starred2", JsonObject()) })
        clock += TimeUnit.HOURS.toMillis(2)
        val outcome = starredSync().sync(SERVER_ID, force = false)

        assertSuccess(SyncOutcome.Success, outcome, "the pass over an empty starred2")
        assertEquals(emptyList<Any>(), db.libraryAlbumDao().observeStarred(SERVER_ID).first())
        assertEquals(emptyList<Any>(), db.libraryArtistDao().observeStarred(SERVER_ID).first())
        assertEquals(emptyList<Any>(), db.librarySongDao().observeStarred(SERVER_ID).first())
        assertEquals(clock, store.get(starredKey)!!.lastSuccessAt)
    }

    @Test
    @SpecRequirement("SUB-ERR-001", "SUB-RESP-001")
    fun aStarredAnswerThatFailsKeepsTheStarsAndStoresTheCode() = runBlocking<Unit> {
        val base = serve(need(Op.STARRED))
        starredSync().sync(SERVER_ID, force = true)
        val before = db.libraryArtistDao().observeStarred(SERVER_ID).first()
        val albumsBefore = db.libraryAlbumDao().observeStarred(SERVER_ID).first()
        val cases = listOf(
            failedAnswer(base, 50) to "SUBSONIC_50",
            noWrapperAnswer(base) to "MALFORMED",
            failedAnswer(base, 44) to "AUTH",
        )
        for ((answer, code) in cases) {
            serve(answer)
            clock += TimeUnit.HOURS.toMillis(2)
            val outcome = starredSync().sync(SERVER_ID, force = false)

            assertTrue("${answer.metadata.scenario} fails", outcome is SyncOutcome.Failed)
            assertEquals(code, store.get(starredKey)!!.lastError)
            assertEquals(before, db.libraryArtistDao().observeStarred(SERVER_ID).first())
            assertEquals(albumsBefore, db.libraryAlbumDao().observeStarred(SERVER_ID).first())
        }
    }

    // ================================================================== artist index

    @Test
    @SpecRequirement("SUB-BROWSE-001", "SUB-RESP-002")
    fun artistIndexOfTheArtistsExampleIsStoredInServerOrder() = runBlocking<Unit> {
        val base = serve(need(Op.ARTISTS))
        val expected = artistsOf(base)

        val outcome = artistSync().sync(SERVER_ID, force = false)

        assertSuccess(SyncOutcome.Success, outcome, "the index pass")
        assertEquals(expected.map { it.text("id") }, indexIds())
        for (json in expected) {
            val row = db.libraryArtistDao().getArtist(SERVER_ID, json.text("id")!!)!!
            assertEquals(json.text("name"), row.name)
            assertEquals(json.text("coverArt"), row.coverArtId)
            assertEquals(json.number("albumCount") ?: 0, row.albumCount)
        }
        assertEquals(expected.size, db.libraryArtistDao().countEntries(SERVER_ID, ArtistIndexSynchronizer.listKey("all")))
        val state = store.get(artistKey)!!
        assertEquals(clock, state.lastFullPassAt)
        assertNull(state.lastError)
        assertEquals(payload(base).getAsJsonObject("artists").get("lastModified")?.asLong?.toString(), state.changeToken)
        val request = newRequests().single()
        RequestAssertions.of(request)
            .operation(Op.ARTISTS.operation)
            .onlyParameters("u", "v", "c", "f", "t", "s")
            .signedWithTestCredentials()
    }

    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun anUnchangedIndexTokenWritesNothingAndANewOneRewritesTheIndex() = runBlocking<Unit> {
        val base = need(Op.ARTISTS)
        assumeTrue("folder $folder: the baseline index has fewer than two artists", artistsOf(base).size >= 2)
        serve(artistsAnswer(base, "token-1", TOKEN_NUMBER_1))
        artistSync().sync(SERVER_ID, force = false)
        val all = indexIds()
        val firstPassAt = clock
        assertEquals(TOKEN_NUMBER_1.toString(), store.get(artistKey)!!.changeToken)
        newRequests()

        // Same token, different content: the index is asked for, and nothing is written.
        serve(artistsAnswer(base, "token-1-fewer", TOKEN_NUMBER_1, keep = 1))
        advanceBeyondTheTtl()
        assertSuccess(SyncOutcome.Success, artistSync().sync(SERVER_ID, force = false), "the pass with the same token")
        assertEquals(listOf(Op.ARTISTS.operation), newRequests().operations())
        assertEquals(all, indexIds())
        assertEquals(firstPassAt, store.get(artistKey)!!.lastFullPassAt)
        assertEquals(clock, store.get(artistKey)!!.lastSuccessAt)

        // A new token: the whole index is rewritten and the artists that are gone are swept.
        serve(artistsAnswer(base, "token-2", TOKEN_NUMBER_2, keep = 1))
        advanceBeyondTheTtl()
        assertSuccess(SyncOutcome.Success, artistSync().sync(SERVER_ID, force = false), "the pass with a new token")
        assertEquals(all.take(1), indexIds())
        assertEquals(1, rows("library_artist"))
        assertEquals(TOKEN_NUMBER_2.toString(), store.get(artistKey)!!.changeToken)
        assertEquals(clock, store.get(artistKey)!!.lastFullPassAt)
    }

    @Test
    @SpecRequirement("SUB-ERR-001", "SUB-RESP-003")
    fun error70OnGetArtistsWithAnEmptyAlbumListSweepsTheCache() = runBlocking<Unit> {
        val base = need(Op.ARTISTS)
        assumeTrue("folder $folder: the baseline index has no artist", artistsOf(base).isNotEmpty())
        serve(base)
        artistSync().sync(SERVER_ID, force = true)
        assertEquals(artistsOf(base).map { it.text("id") }, indexIds())

        serve(failedAnswer(base, 70))
        serve(emptyAlbumListFor(base))
        advanceBeyondTheTtl()
        val outcome = artistSync().sync(SERVER_ID, force = false)

        assertSuccess(SyncOutcome.Success, outcome, "the pass over error 70")
        assertEquals(emptyList<String>(), indexIds())
        assertEquals(0, rows("library_artist"))
        val state = store.get(artistKey)!!
        assertNull(state.lastError)
        assertNull(state.changeToken)
        assertEquals(clock, state.lastSuccessAt)
    }

    @Test
    @SpecRequirement("SUB-ERR-001", "SUB-RESP-001")
    fun aFailedIndexAnswerKeepsTheCachedIndexAndStoresOnlyTheClassifiedCode() = runBlocking<Unit> {
        val base = need(Op.ARTISTS)
        serve(base)
        artistSync().sync(SERVER_ID, force = true)
        val stored = indexIds()
        val cases = listOf(
            Triple(failedAnswer(base, 50), RemoteError.Subsonic(50), "SUBSONIC_50"),
            Triple(failedAnswer(base, 40), RemoteError.Subsonic(40), "AUTH"),
            Triple(noWrapperAnswer(base), RemoteError.Malformed, "MALFORMED"),
            Triple(withBody(base, "http-503", "HTTP 503.", 503, ""), RemoteError.Http(503), "HTTP_503"),
        )
        for ((answer, error, code) in cases) {
            advanceBeyondTheTtl()
            serve(answer)
            val outcome = artistSync().sync(SERVER_ID, force = false)

            assertSuccess(SyncOutcome.Failed(error), outcome, "the pass over ${answer.metadata.scenario}")
            assertEquals(code, store.get(artistKey)!!.lastError)
            assertEquals("the index is kept (${answer.metadata.scenario})", stored, indexIds())
            assertNotNull("the attempt is recorded", store.get(artistKey)!!.lastAttemptAt)
        }
    }

    // ============================================================= remote data source

    @Test
    @SpecRequirement("SUB-BROWSE-001", "SUB-BROWSE-003", "SUB-LIST-001", "SUB-RESP-002")
    fun theDataSourceReadsTheExampleAnswersWithTheRealClient() = runBlocking<Unit> {
        val source = dataSource()
        var exercised = 0

        baselineName(Op.ALBUMS.operation)?.let {
            val base = serve(need(Op.ALBUMS))
            val result = source.getAlbumListPage("alphabeticalByName", albumsOf(base).size + 1, 0, null)
            assertEquals(albumsOf(base).map { json -> json.text("id") }, (result as RemoteResult.Success).value.map { album -> album.id })
            exercised++
        }
        baselineName(Op.ARTISTS.operation)?.let {
            val base = serve(need(Op.ARTISTS))
            val result = source.getArtistIndex(null) as RemoteResult.Success
            assertEquals(artistsOf(base).map { json -> json.text("id") }, result.value.artists.map { artist -> artist.id })
            assertEquals(payload(base).getAsJsonObject("artists").get("lastModified")?.asLong, result.value.lastModified)
            exercised++
        }
        baselineName(Op.SCAN.operation)?.let {
            val base = serve(need(Op.SCAN))
            val json = payload(base).getAsJsonObject("scanStatus")
            val status = (source.getScanStatus() as RemoteResult.Success).value
            assertEquals(json.get("scanning").asBoolean, status.isScanning)
            assertEquals(json.get("count")?.asLong, status.count)
            assertEquals(json.text("lastScan"), status.lastScan)
            exercised++
        }
        baselineName(Op.STARRED.operation)?.let {
            val base = serve(need(Op.STARRED))
            val json = payload(base).getAsJsonObject("starred2")
            val starred = (source.getStarred2() as RemoteResult.Success).value
            assertEquals(json.getAsJsonArray("artist").orEmpty().map { e -> e.asJsonObject.text("id") }, starred.artists!!.map { a -> a.id })
            assertEquals(json.getAsJsonArray("album").orEmpty().map { e -> e.asJsonObject.text("id") }, starred.albums!!.map { a -> a.id })
            assertEquals(json.getAsJsonArray("song").orEmpty().map { e -> e.asJsonObject.text("id") }, starred.songs!!.map { s -> s.id })
            exercised++
        }
        assumeTrue("folder $folder has no baseline fixture for any library operation", exercised > 0)
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-BROWSE-001", "SUB-LIST-001")
    fun theLibraryCallsSendTheirParametersAndOmitTheUnsetOnes() = runBlocking<Unit> {
        val source = dataSource()
        var exercised = 0
        val base = listOf("u", "v", "c", "f", "t", "s")

        baselineName(Op.ALBUMS.operation)?.let {
            serve(need(Op.ALBUMS))
            source.getAlbumListPage("newest", 20, 40, "folder-1")
            RequestAssertions.of(newRequests().single())
                .operation(Op.ALBUMS.operation)
                .onlyParameters(*base.toTypedArray(), "type", "size", "offset", "musicFolderId")
                .parameter("type", "newest").parameter("size", "20").parameter("offset", "40").parameter("musicFolderId", "folder-1")
                .signedWithTestCredentials()
            source.getAlbumListPage("newest", 20, 0, null)
            RequestAssertions.of(newRequests().single()).lacksParameters("musicFolderId").parameter("offset", "0")
            exercised++
        }
        baselineName(Op.ARTISTS.operation)?.let {
            serve(need(Op.ARTISTS))
            source.getArtistIndex("folder-1")
            RequestAssertions.of(newRequests().single())
                .operation(Op.ARTISTS.operation)
                .onlyParameters(*base.toTypedArray(), "musicFolderId")
                .parameter("musicFolderId", "folder-1")
                .signedWithTestCredentials()
            source.getArtistIndex(null)
            RequestAssertions.of(newRequests().single()).lacksParameters("musicFolderId")
            exercised++
        }
        baselineName(Op.SCAN.operation)?.let {
            serve(need(Op.SCAN))
            source.getScanStatus()
            RequestAssertions.of(newRequests().single()).operation(Op.SCAN.operation).onlyParameters(*base.toTypedArray()).signedWithTestCredentials()
            exercised++
        }
        assumeTrue("folder $folder has no baseline fixture for any library operation", exercised > 0)
    }

    /** Runs [check] for every library operation the folder has a baseline for; skips when it has none. */
    private fun forEachOperation(check: suspend (Op, Fixture) -> Unit) = runBlocking<Unit> {
        var exercised = 0
        for (op in Op.entries) {
            if (baselineName(op.operation) == null) continue
            check(op, need(op))
            exercised++
        }
        assumeTrue("folder $folder has no baseline fixture for any library operation", exercised > 0)
    }

    private suspend fun call(op: Op): RemoteResult<*> {
        val source = dataSource()
        return when (op) {
            Op.SCAN -> source.getScanStatus()
            Op.ALBUMS -> source.getAlbumListPage("alphabeticalByName", 500, 0, null)
            Op.ARTISTS -> source.getArtistIndex(null)
            Op.STARRED -> source.getStarred2()
        }
    }

    private fun failureOf(result: RemoteResult<*>): RemoteError {
        assertTrue("expected a failure but got $result", result is RemoteResult.Failure)
        return (result as RemoteResult.Failure).error
    }

    @Test
    @SpecRequirement("SUB-ERR-001", "SUB-RESP-001")
    fun error50IsItsOwnCodeAndNotASignInFailureOnEveryOperation() = forEachOperation { op, base ->
        serve(failedAnswer(base, 50))

        val error = failureOf(call(op))

        assertEquals("${op.operation} in folder $folder", RemoteError.Subsonic(50), error)
        assertEquals("SUBSONIC_50", error.code)
        assertFalse(error.retryable)
    }

    @Test
    @SpecRequirement("SUB-ERR-001", "OS-AUTH-002")
    fun theSignInCodes40To42And44AreAuthOnEveryOperation() = forEachOperation { op, base ->
        for (code in listOf(40, 41, 42, 44)) {
            serve(failedAnswer(base, code))

            val error = failureOf(call(op))

            assertEquals("${op.operation} error $code in folder $folder", RemoteError.Subsonic(code), error)
            assertEquals("AUTH", error.code)
            assertFalse(error.retryable)
        }
    }

    @Test
    @SpecRequirement("SUB-ERR-001", "SUB-RESP-003")
    fun error70IsAFailureEverywhereAndAnEmptyIndexOnGetArtistsOnlyWithAnEmptyAlbumList() = forEachOperation { op, base ->
        serve(failedAnswer(base, 70))
        if (op == Op.ARTISTS) serve(albumListError70For(base))

        val result = call(op)

        assertEquals("${op.operation} in folder $folder", RemoteError.Subsonic(70), failureOf(result))
        assertEquals("SUBSONIC_70", (failureOf(result)).code)
        if (op == Op.ARTISTS) {
            serve(emptyAlbumListFor(base))
            assertEquals(RemoteResult.Success(ArtistIndex(emptyList(), null, emptinessInferred = true)), call(op))
        }
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "SUB-RESP-002", "SUB-RESP-001")
    fun anOkAnswerWithoutItsWrapperIsMalformedOnEveryOperation() = forEachOperation { op, base ->
        serve(noWrapperAnswer(base))

        val result = call(op)

        assertEquals("${op.operation} wrapper missing in folder $folder", RemoteError.Malformed, failureOf(result))
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "SUB-RESP-002")
    fun emptyListsAreValidAnswers() = runBlocking<Unit> {
        val source = dataSource()
        var exercised = 0
        baselineName(Op.ALBUMS.operation)?.let {
            serve(derive(need(Op.ALBUMS), "empty-list", "albumList2 is an empty object.") { keepEnvelope(); add("albumList2", JsonObject()) })
            assertEquals(RemoteResult.Success(emptyList<Any>()), source.getAlbumListPage("alphabeticalByName", 500, 0, null))
            exercised++
        }
        baselineName(Op.ARTISTS.operation)?.let {
            val base = need(Op.ARTISTS)
            serve(derive(base, "no-index", "artists holds no index.") {
                getAsJsonObject("artists").remove("index")
                getAsJsonObject("artists").addProperty("lastModified", TOKEN_NUMBER_1)
            })
            assertEquals(RemoteResult.Success(ArtistIndex(emptyList(), TOKEN_NUMBER_1)), source.getArtistIndex(null))
            exercised++
        }
        baselineName(Op.STARRED.operation)?.let {
            serve(derive(need(Op.STARRED), "empty-starred", "starred2 is an empty object.") { keepEnvelope(); add("starred2", JsonObject()) })
            val starred = (source.getStarred2() as RemoteResult.Success).value
            assertEquals(emptyList<Any>(), starred.albums)
            assertEquals(emptyList<Any>(), starred.artists)
            assertEquals(emptyList<Any>(), starred.songs)
            exercised++
        }
        assumeTrue("folder $folder has no baseline fixture for any library operation", exercised > 0)
    }

    @Test
    @SpecRequirement("SUB-ERR-001", "SUB-RESP-001")
    fun httpStatusesAndBodiesThatAreNotJsonAreClassifiedOnEveryOperation() = forEachOperation { op, base ->
        val cases = listOf(
            withBody(base, "http-500", "HTTP 500.", 500, "") to RemoteError.Http(500),
            withBody(base, "http-429", "HTTP 429.", 429, "") to RemoteError.Http(429),
            withBody(base, "http-404", "HTTP 404.", 404, "") to RemoteError.Http(404),
            withBody(base, "not-json", "Text instead of JSON.", 200, "<html>not json</html>") to RemoteError.Malformed,
            failedAnswer(base, null, "error-without-code") to RemoteError.Subsonic(null),
        )
        for ((answer, expected) in cases) {
            serve(answer)

            val error = failureOf(call(op))

            assertEquals("${op.operation} ${answer.metadata.scenario} in folder $folder", expected, error)
        }
        assertEquals("HTTP_500", RemoteError.Http(500).code)
        assertTrue(RemoteError.Http(500).retryable && RemoteError.Http(429).retryable)
        assertFalse(RemoteError.Http(404).retryable)
        assertEquals("SUBSONIC_UNKNOWN", RemoteError.Subsonic(null).code)
    }

    companion object {
        private const val SERVER_ID = "contract-server"
        private const val REQUIRED_FOLDER = "spec-dfbfccf"
        private const val START = 1_700_000_000_000L
        private val THIRTEEN_HOURS = TimeUnit.HOURS.toMillis(13)
        private const val TOKEN_1 = "2026-11-20T10:00:00Z"
        private const val TOKEN_2 = "2026-11-21T10:00:00Z"
        private const val TOKEN_NUMBER_1 = 1_700_000_000_000L
        private const val TOKEN_NUMBER_2 = 1_700_000_100_000L
        private val ENVELOPE_KEYS = setOf("status", "version", "type", "serverVersion", "openSubsonic")
        private val LIBRARY_OPERATIONS = listOf("getScanStatus", "getAlbumList2", "getArtists", "getStarred2")

        /** Recorded scenarios (common integration suites) that are the plain request of each operation, by preference. */
        private val RECORDED_BASELINES = mapOf(
            "getScanStatus" to listOf("idle"),
            "getAlbumList2" to listOf("catalogue-page-500"),
            "getArtists" to listOf("index"),
            "getStarred2" to listOf("copy", "read-back"),
        )

        /** `subsonic/` on the test classpath, as directories (the resources of the unit-test variant). */
        private fun roots(): List<File> =
            LibraryRemoteContractTest::class.java.classLoader!!.getResources(FixtureLoader.ROOT).toList()
                .filter { it.protocol == "file" }
                .map { File(it.toURI()) }

        /** The scenario names (file names without `.json`) of [operation] in [folder]. */
        private fun scenariosOf(folder: String, operation: String): List<String> =
            roots().flatMap { root ->
                File(root, "$folder/$operation").listFiles { file -> file.isFile && file.name.endsWith(".json") }
                    ?.map { it.name.removeSuffix(".json") }.orEmpty()
            }.distinct().sorted()

        /**
         * One run per fixture folder that has an answer of a library operation. `loader-test-*`
         * folders belong to `FixtureLoaderTest` and are skipped.
         */
        @JvmStatic
        @Parameters(name = "{0}")
        fun folders(): List<Array<Any>> {
            val names = roots().flatMap { root -> root.listFiles { file -> file.isDirectory }.orEmpty().toList() }
                .map { it.name }
                .filter { !it.startsWith("loader-test-") }
                .filter { name -> LIBRARY_OPERATIONS.any { scenariosOf(name, it).isNotEmpty() } }
                .distinct()
                .sorted()
            // An empty list would make the runner run zero tests without a failure: a silent skip.
            check(names.isNotEmpty()) {
                "No fixture folder with a library answer was found on the test classpath " +
                    "(directory resources under '${FixtureLoader.ROOT}/'); the class would run no test."
            }
            check(REQUIRED_FOLDER in names) {
                "The specification examples folder '$REQUIRED_FOLDER' is not among the fixture folders " +
                    "that hold a library answer (found: ${names.joinToString()}); it must always be covered."
            }
            return names.map { arrayOf<Any>(it) }
        }
    }
}
