package com.gesaracino.cithara.subsonic

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.testutil.subsonic.CachedList
import com.gesaracino.cithara.testutil.subsonic.CachedListDispatcher
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.testutil.subsonic.isDeviceOnline
import com.gesaracino.cithara.ui.server.SignedInSession
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Response
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * One cache object for every client does not mix servers or accounts: an entry is kept under the address and the user
 * name it was asked with. Also what happens to that one object and its directory over the life of the app.
 *
 * The mark of each list names the server, the account and the version that answered, as `p-tester-a`.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class HttpCacheIsolationTest {
    private val first = MockWebServer()
    private val second = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(first)

    @Volatile private var version = "a"

    /** When set, an answer is not sent before it opens. */
    @Volatile private var hold: CountDownLatch? = null
    private val held = CountDownLatch(1)

    private val serverId = "http-cache-isolation-${System.nanoTime()}"

    private fun answers(server: String) = object : CachedListDispatcher({ request ->
        "$server-${request.requestUrl!!.queryParameter("u")}-$version"
    }) {
        override fun dispatch(request: RecordedRequest): MockResponse {
            // The mark is taken when the request arrives; the answer may leave later.
            val answer = super.dispatch(request)
            hold?.let {
                held.countDown()
                check(it.await(10, TimeUnit.SECONDS)) { "the held answer was not released" }
            }
            return answer
        }
    }

    @Before
    fun startServers() {
        first.dispatcher = answers("p")
        second.dispatcher = answers("q")
        first.start(InetAddress.getByName("127.0.0.1"), 0)
        second.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServers() {
        hold?.countDown()
        first.shutdown()
        second.shutdown()
    }

    private fun onFirst(user: String = "tester") = subsonic.server().copy(username = user)

    private fun onSecond(user: String = "tester") = onFirst(user).copy(address = "http://127.0.0.1:${second.port}")

    private fun client(server: Server) = subsonic.client(server)

    private fun session() = App.getSubsonicClientInstance(false)

    /** Signs in to [server] as the sign-in form does; the rule puts the preferences back. */
    private fun signIn(server: Server) {
        Preferences.setServerId(server.serverId)
        Preferences.setServer(server.address)
        Preferences.setUser(server.username)
        Preferences.setPassword(server.password)
        Preferences.setLowSecurity(server.isLowSecurity)
        App.refreshSubsonicClient()
    }

    private fun requests() = first.requestCount + second.requestCount

    private fun storeAll(client: Subsonic, mark: String) =
        CachedList.values().forEach { assertEquals(mark, it.read(client)) }

    /** Without a network, [client] reads [mark] from every list; null: nothing is stored for it. */
    private fun assertStored(mark: String?, client: Subsonic) =
        CachedList.values().forEach { assertEquals(it.operation, mark, it.stored(client)) }

    // ---- who reads what

    @Test
    fun eachOfTwoServersReadsItsOwnLists() {
        storeAll(client(onFirst()), "p-tester-a")
        storeAll(client(onSecond()), "q-tester-a")

        HttpCacheOwner.endProcess()
        isDeviceOnline(false)
        val asked = requests()
        assertStored("p-tester-a", client(onFirst()))
        assertStored("q-tester-a", client(onSecond()))
        assertEquals("no request", asked, requests())
    }

    @Test
    fun eachOfTwoAccountsOfOneServerReadsItsOwnListsAndAThirdReadsNone() {
        storeAll(client(onFirst()), "p-tester-a")
        storeAll(client(onFirst("other")), "p-other-a")

        isDeviceOnline(false)
        val asked = requests()
        assertStored("p-tester-a", client(onFirst()))
        assertStored("p-other-a", client(onFirst("other")))
        assertStored(null, client(onFirst("third")))
        assertEquals("no request", asked, requests())
    }

    @Test
    fun aSwitchOfServerShowsTheListsOfTheServerSwitchedTo() {
        subsonic.signIn()
        storeAll(session(), "p-tester-a")

        signIn(onSecond())
        isDeviceOnline(false)
        assertStored(null, session())
        isDeviceOnline(true)
        storeAll(session(), "q-tester-a")
        isDeviceOnline(false)
        assertStored("q-tester-a", session())

        signIn(onFirst())
        assertStored("p-tester-a", session())
    }

    @Test
    fun afterSigningOutOnlyTheSameAccountReadsItsLists() {
        subsonic.signIn()
        storeAll(session(), "p-tester-a")

        SignedInSession.end(ApplicationProvider.getApplicationContext())
        isDeviceOnline(false)
        signIn(onFirst("other"))
        assertStored(null, session())

        signIn(onFirst())
        assertStored("p-tester-a", session())
    }

    /** As it is: no edit or deletion empties the HTTP cache. The entries stay under the old address and user name. */
    @Test
    fun anEditedOrDeletedServerShowsNobodyElseItsStoredLists() {
        val dao = LibraryGraph.database.serverDao()
        fun io(action: () -> Unit) = runBlocking(Dispatchers.IO) { action() }
        fun saved() = client(runBlocking(Dispatchers.IO) { dao.getById(serverId) })
        fun edit(server: Server) = io { ServerRepository.UpdateThreadSafe(dao, server, null, false, true).run() }
        // The production deletion also cancels the server's folder downloads.
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext(),
            Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val original = onFirst().copy(serverId = serverId)
        io { dao.insertNew(original) }
        storeAll(saved(), "p-tester-a")
        isDeviceOnline(false)

        edit(onSecond().copy(serverId = serverId))
        assertStored(null, saved())

        edit(onFirst("other").copy(serverId = serverId))
        assertStored(null, saved())

        io { ServerRepository.DeleteThreadSafe(dao, onFirst("other").copy(serverId = serverId)).run() }
        assertStored(null, client(onSecond()))
        assertStored(null, client(onFirst("other")))
        // What the deleted entry left is answered to the account it was stored for, and to no other.
        assertStored("p-tester-a", client(original))
    }

    // ---- an answer that arrives late

    /** The read of a client whose answer is held until [change] has happened. */
    private fun answeredAfter(client: Subsonic, change: () -> Unit) {
        hold = CountDownLatch(1)
        val thread = Executors.newSingleThreadExecutor()
        try {
            val answer = thread.submit<String?> { CachedList.SHARES.read(client) }
            assertTrue("the request did not arrive", held.await(10, TimeUnit.SECONDS))
            val release = hold!!
            hold = null
            change()
            release.countDown()
            assertEquals("p-tester-a", answer.get(10, TimeUnit.SECONDS))
        } finally {
            thread.shutdownNow()
        }
    }

    @Test
    fun anAnswerThatArrivesAfterASwitchOfServerIsNotShownForTheOtherServer() {
        subsonic.signIn()
        answeredAfter(session()) {
            signIn(onSecond())
            assertEquals("q-tester-a", CachedList.SHARES.read(session()))
        }

        isDeviceOnline(false)
        assertEquals("q-tester-a", CachedList.SHARES.stored(session()))
        signIn(onFirst())
        assertEquals("p-tester-a", CachedList.SHARES.stored(session()))
    }

    @Test
    fun anAnswerThatArrivesAfterAChangeOfAccountIsNotShownToTheOtherAccount() {
        subsonic.signIn()
        answeredAfter(session()) { signIn(onFirst("other")) }

        isDeviceOnline(false)
        assertNull(CachedList.SHARES.stored(session()))
        signIn(onFirst())
        assertEquals("p-tester-a", CachedList.SHARES.stored(session()))
    }

    // ---- the one object over time

    private fun cacheOfAClient() = (RetrofitClient(client(onFirst())).retrofit.callFactory() as OkHttpClient).cache!!

    @Test
    fun aHundredClientsCreatedAndDroppedLeaveOneCache() {
        val cache = cacheOfAClient()
        repeat(100) {
            val list = CachedList.values()[it % CachedList.values().size]
            assertEquals("p-tester-a", list.read(client(onFirst())))
        }

        assertEquals(1, RetrofitClient.openCaches.size)
        assertSame(cache, cacheOfAClient())
        assertEquals(100, cache.requestCount())
    }

    @Test
    fun afterEveryEntryIsEvictedTheSameClientsStoreAgain() {
        val client = client(onFirst())
        storeAll(client, "p-tester-a")

        cacheOfAClient().evictAll()
        isDeviceOnline(false)
        assertStored(null, client)

        isDeviceOnline(true)
        storeAll(client, "p-tester-a")
        HttpCacheOwner.endProcess()
        isDeviceOnline(false)
        assertStored("p-tester-a", client(onFirst()))
    }

    @Test
    fun aClosedCacheIsOpenedAnewWithWhatWasStored() {
        val before = cacheOfAClient()
        storeAll(client(onFirst()), "p-tester-a")

        HttpCacheOwner.endProcess()
        assertTrue(before.isClosed)
        val after = cacheOfAClient()

        assertNotSame(before, after)
        isDeviceOnline(false)
        assertStored("p-tester-a", client(onFirst()))
    }

    /** The API cache shares its folder with other caches: nothing it does may take what is not its own. */
    @Test
    fun whatOtherCachesKeepInTheSameFolderSurvivesEvictionClosingAndReopening() {
        val directory = App.getContext().cacheDir
        val others = listOf(File(directory, "export.txt"), File(directory, "streaming_cache/0/span.exo"),
            File(directory, "image_manager_disk_cache/cover.0"), File(directory, "image_manager_disk_cache/journal"))
        others.forEach {
            it.parentFile!!.mkdirs()
            it.writeText("kept ${it.name}")
        }
        fun assertKept() = others.forEach { assertArrayEquals(it.path, "kept ${it.name}".toByteArray(), it.readBytes()) }

        val client = client(onFirst())
        storeAll(client, "p-tester-a")
        assertKept()
        cacheOfAClient().evictAll()
        assertKept()
        storeAll(client, "p-tester-a")
        HttpCacheOwner.endProcess()
        assertKept()
        assertStored("p-tester-a", client(onFirst()).also { isDeviceOnline(false) })
        assertKept()
    }

    /**
     * Two clients ask for one address and both get their answer's headers before either has read the body, in each order
     * of reading. Only one of the two answers can be written; the stored list is one of them, complete.
     */
    @Test
    fun twoClientsThatStoreOneAddressAtOnceLeaveACompleteList() {
        for (firstReadsFirst in listOf(true, false)) {
            val server = onFirst()
            fun open(): okhttp3.Response {
                val client = client(server)
                return RetrofitClient(client).retrofit.callFactory()
                    .newCall(CachedList.SHARES.call(client, refresh = true).request()).execute()
            }
            version = "b"
            val one = open()
            version = "c"
            val two = open()
            val bodies = (if (firstReadsFirst) listOf(one, two) else listOf(two, one)).map { it.body.string() }
            assertEquals("each got its own answer", 2, bodies.toSet().size)

            HttpCacheOwner.endProcess()
            isDeviceOnline(false)
            val stored = CachedList.SHARES.stored(client(server))
            assertTrue("$stored", stored == "p-tester-b" || stored == "p-tester-c")
            isDeviceOnline(true)
        }
    }

    /** The system or the user can empty the cache folder while the app runs: no crash and no failed request. */
    @Test
    fun emptyingTheFolderWhileTheCacheIsOpenFailsNoRequest() {
        val client = client(onFirst())
        storeAll(client, "p-tester-a")

        App.getContext().cacheDir.listFiles()!!.forEach { assertTrue(it.deleteRecursively()) }

        for (refresh in listOf(false, true, false)) {
            CachedList.values().forEach {
                val answer: Response<ApiResponse> = it.call(client, refresh).execute()
                assertEquals(it.operation, "p-tester-a", it.markOf(answer))
            }
        }
        HttpCacheOwner.endProcess()
        storeAll(client(onFirst()), "p-tester-a")
    }

    /**
     * A limit, not a wish. The open cache goes on writing to the journal that was deleted with the folder, so what any
     * client stores afterwards is read in this process and not by the next one, which starts a new journal. A change
     * that keeps those lists may change this test.
     */
    @Test
    fun whatIsStoredAfterTheFolderWasEmptiedIsNotFoundByTheNextProcess() {
        val client = client(onFirst())
        storeAll(client, "p-tester-a")

        App.getContext().cacheDir.listFiles()!!.forEach { assertTrue(it.deleteRecursively()) }
        version = "b"
        storeAll(client, "p-tester-b")
        version = "c"
        storeAll(client(onFirst()), "p-tester-c") // Also by a client built after the folder was emptied.
        isDeviceOnline(false)
        assertStored("p-tester-c", client(onFirst()))

        HttpCacheOwner.endProcess()
        assertStored(null, client(onFirst()))

        isDeviceOnline(true)
        storeAll(client(onFirst()), "p-tester-c")
        HttpCacheOwner.endProcess()
        isDeviceOnline(false)
        assertStored("p-tester-c", client(onFirst()))
    }
}
