package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.library.shares.PendingShareEdit
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.repository.PodcastRepository
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.subsonic.models.Share
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.repository.DirectoryRepository
import com.gesaracino.cithara.repository.SharingRepository
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.MusicFolder
import mockwebserver3.SocketPolicy
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import retrofit2.Call
import retrofit2.Response
import java.io.IOException
import java.util.function.Consumer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * A refresh that fails leaves the stored copy of a list that exists only in the HTTP cache. Each list is stored, a
 * refresh through its production caller is answered with a failure, and new clients read it without a device network.
 * The controls: what replaces the copy, what passes untouched, and what the rule does not cover.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class FailedRefreshKeepsStoredListTest {
    private val mock = MockWebServer()

    /** A server of its own for each test: the database, and with it the queued changes, outlives the test. */
    private val serverId = "failed-refresh-${System.nanoTime()}"

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = serverId)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val offlineMode = OfflineModeState()

    @Volatile private var version = "a"

    /** The operation whose answers are [answer] instead of a good one. */
    @Volatile private var failing: String? = null
    @Volatile private var answer: Answer = Answer()

    /** Whether the good answers are compressed. */
    @Volatile private var compressed = false
    private val requests = CopyOnWriteArrayList<String>()

    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    /** `ActiveServer` reads the preferences of the Application of the first test that touched it, in the whole JVM. */
    private val activeServerPreferences: SharedPreferences by lazy {
        val observer = (ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>).value as ServerIdObserver
        ServerIdObserver::class.java.getDeclaredField("prefs").apply { isAccessible = true }.get(observer) as SharedPreferences
    }
    private var activeServerBefore: String? = null
    private var sharingBefore = false

    /** An answer that is not the good one. */
    private class Answer(
        val code: Int = 200,
        val body: String = "",
        val headers: Map<String, String> = emptyMap(),
        val gzip: Boolean = false,
        val cut: Boolean = false,
    )

    private fun envelope(members: String, status: String = "ok") =
        """{"subsonic-response":{"status":"$status","version":"1.16.1"$members}}"""

    private val failures = linkedMapOf(
        "200 failed" to Answer(body = envelope(""","error":{"code":0,"message":"passing fault"}""", "failed")),
        "error 40" to Answer(body = envelope(""","error":{"code":40,"message":"wrong password"}""", "failed")),
        "ok without the list" to Answer(body = envelope("")),
        "404" to Answer(code = 404, body = "not found"),
        "500" to Answer(code = 500, body = "broken"),
    )

    private fun gzip(text: String): Buffer {
        val compressedBody = Buffer()
        GzipSink(compressedBody).buffer().use { it.writeUtf8(text) }
        return compressedBody
    }

    private fun response(answer: Answer): MockResponse {
        val response = MockResponse.Builder().code(answer.code).addHeader("Content-Type", "application/json")
        answer.headers.forEach { (name, value) -> response.addHeader(name, value) }
        if (answer.gzip) response.addHeader("Content-Encoding", "gzip").body(gzip(answer.body)) else response.body(answer.body)
        if (answer.cut) response.socketPolicy(SocketPolicy.DisconnectDuringResponseBody)
        return response.build()
    }

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val operation = url.pathSegments.last()
                requests += operation
                if (url.queryParameter("moved") == null && operation == failing) return response(answer)
                return response(Answer(body = envelope(members(operation)), gzip = compressed))
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        offlineMode.establish(online = true)
        activeServerBefore = activeServerPreferences.getString(Preferences.SERVER_ID, null)
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, serverId).commit()
        sharingBefore = Preferences.isSharingEnabled()
        App.getInstance().preferences.edit().putBoolean("share", true).commit()
        // The refreshes of the podcast lists and the outbox take their client from the saved server entry.
        runBlocking(Dispatchers.IO) { LibraryGraph.database.serverDao().insert(subsonic.server()) }
        owner.registry.currentState = Lifecycle.State.STARTED
    }

    @After
    fun tearDown() {
        owner.registry.currentState = Lifecycle.State.DESTROYED
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, activeServerBefore).commit()
        App.getInstance().preferences.edit().putBoolean("share", sharingBefore).commit()
        offlineMode.restore()
        mock.shutdown()
    }

    private fun members(operation: String): String {
        val v = version
        return when (operation) {
            "getPodcasts" -> ""","podcasts":{"channel":[{"id":"ch1","title":"$v","status":"completed","episode":[{"id":"e-$v","channelId":"ch1","status":"completed"}]}]}"""
            "getNewestPodcasts" -> ""","newestPodcasts":{"episode":[{"id":"e-$v","channelId":"ch1","status":"completed"}]}"""
            "getShares" -> ""","shares":{"share":[{"id":"sh-$v","url":"http://share.example/$v"}]}"""
            "getMusicFolders" -> ""","musicFolders":{"musicFolder":[{"id":"1","name":"$v"}]}"""
            "getAlbumList2" -> ""","albumList2":{}"""
            else -> ""
        }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out: $what $requests" }
            Thread.sleep(10)
        }
    }

    private fun <T> LiveData<T>.watched(): LiveData<T> = apply { observe(owner) { } }

    /** A new process: the cache object ends and the clients are new, so the directory is read again. */
    private fun restart() {
        HttpCacheOwner.endProcess()
        subsonic.signIn()
    }

    private fun goOffline() {
        offlineMode.restore()
        offlineMode.establish(online = false)
    }

    // ---- the screens

    private fun tab(offline: Boolean = false) =
        PodcastViewModel(application, PodcastRepository(), MutableLiveData(offline), 0L, pullEnvironment())

    private fun channelPage(offline: Boolean = false) =
        PodcastChannelPageViewModel(application, PodcastRepository(), MutableLiveData(offline), 0L)
            .apply { podcastChannel = PodcastChannel().apply { id = "ch1" } }

    private fun home(): HomeViewModel {
        Preferences.setHomeSectorList(listOf(HomeSector(Constants.HOME_SECTOR_SHARED, "shares", true, 1),
            HomeSector(Constants.HOME_SECTOR_CONTINUE_LISTENING, "off", false, 2)))
        val snapshot = MutableLiveData(CatalogueState<Playlist>(serverId, emptyList(), false, false, false, null, null))
        return HomeViewModel(application, org.mockito.Mockito.mock(PlaylistRepository::class.java), snapshot, { },
            { _, _, _ -> }, pullEnvironment())
            .apply { confirmShares = java.util.function.BiConsumer { _, _ -> } }
    }

    private fun LiveData<List<PodcastChannel>>.titles() = value?.map { it.title }
    private fun LiveData<List<PodcastEpisode>>.ids() = value?.map { it.id }
    private fun LiveData<List<Share>>.shareIds() = value?.map { it.id }

    // ---- the screens' refreshes

    /**
     * For each of [cases]: list "a" is stored by [open]; [refresh] is answered with the case and reports whether it
     * failed; after a restart without a network [stored] reads what is left.
     */
    private fun whatIsLeft(
        operation: String,
        cases: Map<String, Answer>,
        open: () -> Unit,
        stored: () -> List<String?>?,
        refresh: () -> Boolean,
    ): Map<String, Pair<Boolean, List<String?>?>> = cases.mapValues { (_, case) ->
        offlineMode.restore()
        offlineMode.establish(online = true)
        failing = null
        version = "a"
        restart()
        open()
        version = "b"
        failing = operation
        answer = case
        val failed = refresh()
        failing = null
        restart()
        goOffline()
        val asked = requests.size
        val left = stored()
        assertEquals("the offline read sends nothing", asked, requests.size)
        failed to left
    }

    private fun assertKept(expected: List<String?>, left: Map<String, Pair<Boolean, List<String?>?>>) =
        assertEquals(left.mapValues { true to expected }, left)

    private fun pullTab(model: PodcastViewModel): Boolean {
        var result: PullResult? = null
        model.pull.pullAndReport { result = it }
        await("the pull") { result != null }
        return result != PullResult.DONE
    }

    private fun openTab(): PodcastViewModel = tab().also { model ->
        val channels = model.podcastChannels.watched()
        val newest = model.newestPodcastEpisodes.watched()
        model.loadPodcasts()
        await("the lists") { channels.titles() == listOf("a") && newest.ids() == listOf("e-a") }
    }

    /** The plain read a screen opens with: its list, or null when it has none. */
    private fun <T> readOnce(start: (Consumer<Boolean>) -> LiveData<T>): T? {
        var ended = false
        val live = start { ended = true }.watched()
        await("the stored copy, or none") { ended }
        return live.value
    }

    private fun storedChannels(includeEpisodes: Boolean = false, channelId: String? = null) =
        readOnce { PodcastRepository().getPodcastChannels(includeEpisodes, channelId, it) }

    private fun storedNewest(): List<String?>? =
        readOnce { PodcastRepository().getNewestPodcastEpisodes(20, it) }?.map { it.id }

    @Test
    fun aFailedPodcastPullLeavesTheStoredChannels() {
        lateinit var model: PodcastViewModel
        assertKept(listOf("a"), whatIsLeft("getPodcasts", failures, { model = openTab() }, { storedChannels()?.map { it.title } }) { pullTab(model) })
    }

    @Test
    fun aFailedPodcastPullLeavesTheStoredNewestEpisodes() {
        lateinit var model: PodcastViewModel
        assertKept(listOf("e-a"), whatIsLeft("getNewestPodcasts", failures, { model = openTab() }, ::storedNewest) { pullTab(model) })
    }

    @Test
    fun aFailedRefreshOfAChannelPageLeavesItsStoredEpisodes() {
        lateinit var model: PodcastChannelPageViewModel
        val open = {
            model = channelPage()
            val episodes = model.episodes.watched()
            model.load()
            await("the page") { episodes.ids() == listOf("e-a") }
        }
        val stored = { storedChannels(true, "ch1")?.flatMap { it.episodes.orEmpty() }?.map { it.id } }
        val left = whatIsLeft("getPodcasts", failures, open, stored) {
            val noList = model.answeredWithoutList.watched()
            model.refreshAfterWrite()
            await("the refresh") { noList.value == true }
            true
        }
        assertKept(listOf("e-a"), left)
    }

    private fun openShares(): HomeViewModel = home().also { model ->
        val shares = model.getShares(owner).watched()
        await("the shares") { shares.shareIds() == listOf("sh-a") }
    }

    private fun storedShares(): List<String?>? = readOnce { SharingRepository().getShares(it) }?.map { it.id }

    private fun answeredWithoutList(model: HomeViewModel, read: () -> Unit): Boolean {
        val noList = model.sharesAnsweredWithoutList.watched()
        read()
        await("the read") { noList.value == true }
        return true
    }

    @Test
    fun aFailedPullOfHomeLeavesTheStoredShares() {
        lateinit var model: HomeViewModel
        val left = whatIsLeft("getShares", failures, { model = openShares() }, ::storedShares) {
            var result: PullResult? = null
            model.refreshAll(owner) { result = it }
            await("the pull") { result != null }
            result != PullResult.DONE
        }
        assertKept(listOf("sh-a"), left)
    }

    @Test
    fun aFailedRetryOfTheSharesLeavesTheStoredShares() {
        lateinit var model: HomeViewModel
        val left = whatIsLeft("getShares", failures, { model = openShares() }, ::storedShares) {
            answeredWithoutList(model) { model.retryShares(owner) }
        }
        assertKept(listOf("sh-a"), left)
    }

    @Test
    fun aFailedReadAfterAConfirmedShareEditLeavesTheStoredShares() {
        lateinit var model: HomeViewModel
        val left = whatIsLeft("getShares", failures, { model = openShares() }, ::storedShares) {
            model.setConfirmedShareEdits(listOf(PendingShareEdit("sh-a", "new", null, "confirmed")))
            answeredWithoutList(model) { model.refreshSharesAfterWrite(owner) }
        }
        assertKept(listOf("sh-a"), left)
    }

    /** The read of the Library's pull. */
    private fun folders(fromServer: Boolean): Pair<Boolean, List<String?>?> {
        var failed: Boolean? = null
        val live = DirectoryRepository().getMusicFolders(fromServer) { failed = it }.watched()
        await("the folders") { failed != null }
        return failed!! to live.value?.map(MusicFolder::name)
    }

    /**
     * An `ok` without the list is a failure for the reader of the pull; the stored copy is kept.
     */
    @Test
    fun aFailedPullOfTheMusicFoldersLeavesTheStoredFolders() {
        val left = whatIsLeft("getMusicFolders", failures, { assertEquals(listOf("a"), folders(false).second) },
            { folders(false).second }) { folders(true).first }
        assertEquals(failures.keys.associateWith { true to listOf("a") }, left)
    }

    // ---- through the client: which answers replace the copy, and what reaches the caller

    private fun client() = App.getSubsonicClientInstance(false)

    private fun shares(refresh: Boolean): Response<ApiResponse> =
        client().sharingClient.let { if (refresh) it.sharesForRefresh else it.shares }.execute()

    private fun Response<ApiResponse>.ids(): List<String?>? =
        body()?.subsonicResponse?.shares?.let { shares -> shares.shares.orEmpty().map { it.id } }

    /** Stores list "a", answers [refresh] with [case], and reads the stored answer after a restart without a network. */
    private fun storedShareIdsAfter(case: Answer?, refresh: () -> Unit = { shares(refresh = true) }): List<String?>? {
        offlineMode.restore()
        offlineMode.establish(online = true)
        failing = null
        version = "a"
        restart()
        assertEquals(listOf("sh-a"), shares(refresh = false).ids())
        version = "b"
        if (case != null) {
            failing = "getShares"
            answer = case
        }
        refresh()
        failing = null
        restart()
        goOffline()
        val asked = requests.size
        val left = shares(refresh = false).ids()
        assertEquals("the offline read sends nothing", asked, requests.size)
        return left
    }

    @Test
    fun aGoodAnswerAndAnEmptyListReplaceTheCopy() {
        assertEquals("a good answer", listOf("sh-b"), storedShareIdsAfter(null))
        assertEquals("an empty list", emptyList<String>(),
            storedShareIdsAfter(Answer(body = envelope(""","shares":{}"""))))
        assertEquals("an empty array", emptyList<String>(),
            storedShareIdsAfter(Answer(body = envelope(""","shares":{"share":[]}"""))))
    }

    @Test
    fun aListSentAsNullDoesNotReplaceTheCopy() {
        assertEquals(listOf("sh-a"), storedShareIdsAfter(Answer(body = envelope(""","shares":{"share":null}"""))))
        assertEquals(listOf("sh-a"), storedShareIdsAfter(Answer(body = envelope(""","shares":null"""))))
        // Gonic's rule is about its podcast lists only.
        assertEquals(listOf("sh-a"), storedShareIdsAfter(Answer(body = envelope(""","type":"gonic","shares":{"share":null}"""))))
    }

    @Test
    fun anEpisodeListSentAsNullDoesNotReplaceTheCopyOfAReadWithEpisodes() {
        fun read(includeEpisodes: Boolean, refresh: Boolean) = client().podcastClient.let {
            if (refresh) it.getPodcastsForRefresh(includeEpisodes, null) else it.getPodcasts(includeEpisodes, null)
        }.execute().body()?.subsonicResponse?.podcasts?.channels?.map { channel -> channel.title }
        for ((includeEpisodes, left) in listOf(true to "a", false to "n")) {
            offlineMode.restore()
            offlineMode.establish(online = true)
            failing = null
            version = "a"
            restart()
            read(includeEpisodes, refresh = false)
            failing = "getPodcasts"
            answer = Answer(body = envelope(""","podcasts":{"channel":[{"id":"ch1","title":"n","episode":null}]}"""))
            read(includeEpisodes, refresh = true)
            restart()
            goOffline()
            assertEquals("includeEpisodes=$includeEpisodes", listOf(left), read(includeEpisodes, refresh = false))
        }
    }

    /** The copy of the channel list the HTTP cache holds, read without a network: its titles, or null without a copy. */
    private fun cachedChannels(includeEpisodes: Boolean = false): List<String?>? =
        client().podcastClient.getPodcasts(includeEpisodes, null).execute().body()?.subsonicResponse?.podcasts
            ?.let { it.channels.orEmpty().map { channel -> channel.title } }

    private fun cachedNewest(): List<String?>? {
        val container = client().podcastClient.getNewestPodcasts(20).execute().body()?.subsonicResponse?.newestPodcasts
        return container?.let { it.episodes.orEmpty().map { episode -> episode.id } }
    }

    /** Gonic's recorded answer to a server without podcasts, and the same answer of a server with another name. */
    private fun gonicAndAnother(operation: String, scenario: String): Map<String, Answer> {
        val gonic = FixtureLoader.load("gonic", "0.23.0", operation, scenario).response.body.utf8()
        val another = gonic.replace(""""type":"gonic"""", """"type":"another"""")
        assertNotEquals("the answer names its server", gonic, another)
        return mapOf("gonic" to Answer(body = gonic), "another server" to Answer(body = another))
    }

    /** Gonic sends its empty lists as `null`: the pull succeeds and the copy is empty. Elsewhere `null` is no list. */
    @Test
    fun gonicsEmptyPodcastListsSentAsNullEndThePullAndReplaceTheCopy() {
        lateinit var model: PodcastViewModel
        val channels = whatIsLeft("getPodcasts", gonicAndAnother("getPodcasts", "list"), { model = openTab() }, { cachedChannels() }) {
            pullTab(model)
        }
        val newest = whatIsLeft("getNewestPodcasts", gonicAndAnother("getNewestPodcasts", "count-20"), { model = openTab() }, ::cachedNewest) {
            pullTab(model)
        }

        assertEquals(mapOf("gonic" to (false to emptyList<String?>()), "another server" to (true to listOf("a"))), channels)
        assertEquals(mapOf("gonic" to (false to emptyList<String?>()), "another server" to (true to listOf("e-a"))), newest)
    }

    @Test
    fun gonicsEmptyChannelListSentAsNullReplacesTheCopyOfAReadWithEpisodes() {
        val left = whatIsLeft(
            "getPodcasts", gonicAndAnother("getPodcasts", "media-episodes"),
            { client().podcastClient.getPodcasts(true, null).execute() },
            { cachedChannels(includeEpisodes = true) },
        ) {
            client().podcastClient.getPodcastsForRefresh(true, null).execute()
            false
        }

        assertEquals(mapOf("gonic" to (false to emptyList<String?>()), "another server" to (false to listOf("a"))), left)
    }

    @Test
    fun aCompressedAnswerIsJudgedAsAPlainOne() {
        compressed = true
        assertEquals("good", listOf("sh-b"), storedShareIdsAfter(null))
        assertEquals("failed", listOf("sh-a"),
            storedShareIdsAfter(Answer(body = failures.getValue("200 failed").body, gzip = true)))
    }

    @Test
    fun theCallerGetsTheStatusAndTheBodyOfAnUnusableAnswer() {
        for (gzip in listOf(false, true)) {
            failing = "getShares"
            answer = Answer(code = 404, body = "not found \u00e8\n", gzip = gzip)
            val missing = shares(refresh = true)
            assertEquals(404, missing.code())
            assertEquals("not found \u00e8\n", missing.errorBody()!!.string())

            answer = Answer(body = failures.getValue("error 40").body, gzip = gzip)
            val refused = shares(refresh = true)
            assertEquals(200, refused.code())
            assertEquals(40, refused.body()!!.subsonicResponse.error!!.code)
            assertEquals("no-store", refused.headers()["Cache-Control"])
        }
    }

    /** An answer that is cut off, or is not what it says it is: the call fails as it would have, and the copy stays. */
    @Test
    fun aBrokenAnswerFailsTheCallAndLeavesTheCopy() {
        val good = envelope(""","shares":{"share":[{"id":"sh-b","url":"http://share.example/b"}]}""")
        val broken = mapOf(
            "cut off" to Answer(body = good, cut = true),
            "cut off, compressed" to Answer(body = good, gzip = true, cut = true),
            "not compressed as announced" to Answer(body = good, headers = mapOf("Content-Encoding" to "gzip")),
            "not JSON" to Answer(body = "<html>gateway</html>"),
        )
        for ((name, case) in broken) {
            var failure: Throwable? = null
            val left = storedShareIdsAfter(case) { failure = runCatching { shares(refresh = true) }.exceptionOrNull() }
            assertTrue("$name: $failure", failure is IOException || failure is RuntimeException)
            assertEquals(name, listOf("sh-a"), left)
        }
    }

    @Test
    fun aUsableAnswerKeepsTheServersHeadersAndItsNoStoreIsObeyed() {
        val good = envelope(""","shares":{"share":[{"id":"sh-b","url":"http://share.example/b"}]}""")
        // In this order: a copy that may be kept for a minute would answer the next opening.
        for (directive in listOf("no-store", "public, max-age=60")) {
            var seen: String? = null
            val left = storedShareIdsAfter(Answer(body = good, headers = mapOf("Cache-Control" to directive))) {
                seen = shares(refresh = true).headers()["Cache-Control"]
            }
            assertEquals(directive, seen)
            assertEquals(directive, listOf(if (directive == "no-store") "sh-a" else "sh-b"), left)
        }
    }

    /** The server answers the list's address with a redirect to [location], and [answer] is what is found there. */
    private fun redirect(code: Int, location: String) {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                requests += url.pathSegments.last()
                return when {
                    failing == null -> response(Answer(body = envelope(members("getShares"))))
                    url.queryParameter("moved") != null -> response(answer)
                    else -> response(Answer(code = code, headers = mapOf("Location" to location)))
                }
            }
        }
    }

    private val redirects = listOf(301, 302, 307, 308)

    @Test
    fun aRedirectIsFollowedAndAGoodAnswerBehindItReplacesTheCopy() {
        val good = envelope(""","shares":{"share":[{"id":"sh-b","url":"http://share.example/b"}]}""")
        for (code in redirects) {
            redirect(code, "getShares?moved=1&f=json")
            var shown: List<String?>? = null
            val left = storedShareIdsAfter(Answer(body = good)) { shown = shares(refresh = true).ids() }
            assertEquals("$code shown", listOf("sh-b"), shown)
            assertEquals("$code offline", listOf("sh-b"), left)
        }
    }

    /** The redirect is not kept either: a permanent one would be stored over the list, and be all that is left of it. */
    @Test
    fun aFailedAnswerBehindARedirectKeepsTheCopy() {
        for (code in redirects) for (name in listOf("200 failed", "404")) {
            redirect(code, "getShares?moved=1&f=json")
            assertEquals("$code $name", listOf("sh-a"), storedShareIdsAfter(failures.getValue(name)))
        }
    }

    /** As a sign-in page of a proxy or a captive portal: the answer would be kept under the address of the list. */
    @Test
    fun aRedirectToAnotherPageKeepsTheCopy() {
        for (code in redirects) {
            redirect(code, "login?moved=1")
            val page = Answer(body = "<html>sign in</html>")
            assertEquals("$code", listOf("sh-a"), storedShareIdsAfter(page) { runCatching { shares(refresh = true) } })
        }
    }

    /** The rule concerns refreshes: a plain read gets its answer as the server sent it. */
    @Test
    fun aFailedAnswerToAPlainReadGetsNoCacheControlFromTheApp() {
        failing = "getShares"
        answer = failures.getValue("200 failed")
        val plain = shares(refresh = false)
        assertEquals("the scenario needs the failed answer", "failed", plain.body()!!.subsonicResponse.status)
        assertNull("its answer is not touched", plain.headers()["Cache-Control"])
    }

    @Test
    fun otherRequestsAreNotConcerned() {
        failing = "getAlbumList2"
        answer = failures.getValue("200 failed")
        val pass = client().albumSongListClient.getAlbumList2ForSync("newest", 10, 0, null, null).execute()
        assertNull("a library pass", pass.headers()["Cache-Control"])
        failing = "createShare"
        val write = client().sharingClient.createShare("s1", null, null).execute()
        assertNull("a write", write.headers()["Cache-Control"])
        failing = "getShares"
        val check = client().sharingClient.sharesFresh.execute()
        assertNull("an outbox check", check.headers()["Cache-Control"])
        assertFalse(check.raw().isRedirect)
    }
}
