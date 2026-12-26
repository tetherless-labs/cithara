package com.gesaracino.cithara.subsonic

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.network.ConnectivityMonitor
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.OfflineMode
import com.gesaracino.cithara.core.network.Reachability
import com.gesaracino.cithara.core.network.ServerReachability
import com.gesaracino.cithara.glide.CustomGlideRequest
import com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.protocol.WriteTransport
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Cache
import okhttp3.ExperimentalOkHttpApi
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import retrofit2.Response
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * AUTH-010 (record A20, F-23, SUB-AUTH-003, APP-CACHE-001): every API call carries its own salt,
 * and the OkHttp cache key holds no credential, so offline mode serves the same answers as before.
 * Written first, red before the interceptor exists.
 *
 * The user's rule (2026-11-27) gates the change: offline hits must keep working in daily use. So
 * besides A20's open conditions 1 to 8 this class pins what daily use does to the key:
 * - D1 the app is restarted: a new `Subsonic` is built from the stored preferences; offline, the
 *   same call is served from the cache;
 * - D2 a new sign-in writes another token and salt; the entry is still served offline;
 * - D3 a form POST (`WriteTransport`) keeps the stored pair in its body and is never cached;
 * - D4 `ping`, `stream`, `download` and `getCoverArt` keep the stored pair and the full URL as key;
 * - D5 the old entries (credentials in their URL) are evicted once after the update, with no
 *   preference and no backup entry.
 *
 * The real client is the production one (`RetrofitClient` with its interceptors), built through
 * `App.getSubsonicClientInstance(Server)` or the preferences, over a MockWebServer on 127.0.0.1.
 * Connectivity is switched with the Robolectric shadow, so `CacheUtil.isConnected()` changes.
 *
 * Nothing here prints a credential value and no message holds a request line (it carries the
 * query): requests are checked for the shape of their parameters and compared with each other.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class ApiCacheKeyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mock = MockWebServer()

    /** Switches `okhttp3.OkHttpClient` logging off, goes online, empties the cache before and after each case. */
    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        forgetProcessGuard()
        markerFile().delete()
    }

    @After
    fun stopServer() {
        mock.shutdown()
        markerFile().delete()
        forgetProcessGuard()
    }

    // ---- helpers -------------------------------------------------------------------------------

    private fun connectivity(online: Boolean) {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (online) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        assertEquals("the connectivity shadow did not change", online, CacheUtil.isConnected())
    }

    private fun goOffline() = connectivity(false)

    private fun goOnline() = connectivity(true)

    private fun enqueue(type: String) {
        mock.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","type":"$type","albumList2":{"album":[]}}}""")
                .build()
        )
    }

    private fun enqueueFailed() {
        mock.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "application/json")
                .body(
                    """{"subsonic-response":{"status":"failed","version":"1.16.1",""" +
                        """"error":{"code":0,"message":"Generic error"}}}"""
                )
                .build()
        )
    }

    private fun takeRequest(): RecordedRequest {
        val request = mock.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("the client sent no request", request)
        return request!!
    }

    private fun albumList(client: Subsonic, size: Int = 10) =
        client.albumSongListClient.getAlbumList2("newest", size, 0, null, null, null).execute()

    private fun typeOf(response: Response<*>): String? =
        (response.body() as ApiResponse).subsonicResponse.type

    private fun md5(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun server(user: String = SubsonicClientRule.DEFAULT_USER) = subsonic.server().copy(username = user)

    /** Everything the cache holds on disk, as text, with the file it is in. */
    private fun cacheFiles(): Map<String, String> =
        App.getContext().cacheDir.walkTopDown().filter { it.isFile }
            .associate { it.name to String(it.readBytes(), Charsets.ISO_8859_1) }

    private val credentialParameter = Regex("""[?&](t|s|p|apiKey)=""")

    /** A cached file that holds a credential: [secrets], or a `t=`, `s=`, `p=` or `apiKey=` parameter. */
    private fun assertCacheHoldsNoCredential(secrets: List<String>) {
        val files = cacheFiles()
        assertTrue("the cache directory holds no entry: the scan would prove nothing", files.values.any { it.contains("getAlbumList2") })
        for (secret in secrets) {
            assertTrue("a secret is empty", secret.isNotEmpty())
            assertFalse("a cache file holds a secret", files.values.any { it.contains(secret) })
        }
        assertFalse("a cache file holds a credential parameter", files.values.any { credentialParameter.containsMatchIn(it) })
    }

    private fun assertServedFromCache(response: Response<*>, expectedType: String, requestsBefore: Int) {
        assertEquals(200, response.code())
        assertEquals(expectedType, typeOf(response))
        assertNull("the network answered", response.raw().networkResponse)
        assertNotNull("the cache did not answer", response.raw().cacheResponse)
        assertEquals("the mock server saw a request", requestsBefore, mock.requestCount)
    }

    private fun assertNotServed(response: Response<*>, requestsBefore: Int) {
        assertEquals("not the synthetic 504 of only-if-cached", 504, response.code())
        assertNull(response.raw().cacheResponse)
        assertEquals("the mock server saw a request", requestsBefore, mock.requestCount)
    }

    private fun markerFile() = File(App.getContext().noBackupFilesDir, MARKER)

    /** What a new process start does: the process-wide guard of the eviction is clear again; the marker file stays as it is. */
    private fun forgetProcessGuard() {
        CacheUtil::class.java.declaredFields
            .firstOrNull { it.name == GUARD_FIELD }
            ?.apply { isAccessible = true }
            ?.setBoolean(null, false)
    }

    /** What an app of an earlier version left in the cache: an entry whose URL holds the pair. */
    private fun writeOldVersionEntry() {
        HttpCacheOwner.endProcess() // It opens a cache of its own on the app's directory.
        mock.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "application/json")
                .addHeader("Cache-Control", "max-age=3600")
                .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","type":"old"}}""")
                .build()
        )
        val url = mock.url("/rest/getAlbumList2").newBuilder()
            .addQueryParameter("u", "tester")
            .addQueryParameter("t", OLD_TOKEN)
            .addQueryParameter("s", OLD_SALT)
            .addQueryParameter("v", "1.16.1")
            .build()
        val cache = Cache(App.getContext().cacheDir, 10L * 1024 * 1024)
        try {
            OkHttpClient.Builder().cache(cache).build()
                .newCall(Request.Builder().url(url).build()).execute().close()
            takeRequest()
        } finally {
            cache.close()
        }
    }

    private fun oldVersionEntryIsCached(): Boolean {
        HttpCacheOwner.endProcess() // It opens a cache of its own on the app's directory.
        val cache = Cache(App.getContext().cacheDir, 10L * 1024 * 1024)
        try {
            val urls = cache.urls()
            while (urls.hasNext()) if (urls.next().contains(OLD_TOKEN)) return true
            return false
        } finally {
            cache.close()
        }
    }

    @Test
    fun ordinarySharesReadStillUsesTheOfflineCache() {
        val client = subsonic.client()
        enqueue("saved")
        client.sharingClient.getShares().execute()
        takeRequest()
        goOffline()
        val answer = client.sharingClient.getShares().execute()
        assertNotNull("ordinary shares read should use its cached answer", answer.raw().cacheResponse)
    }

    @Test
    fun shareWritesAndReadsAlwaysReachTheServer() {
        val client = subsonic.client()
        for (offline in listOf(false, true)) {
            if (offline) goOffline() else goOnline()
            val calls = listOf(
                { client.sharingClient.updateShare("s1", "Description", null).execute() },
                { client.sharingClient.deleteShare("s1").execute() },
                { client.sharingClient.getSharesFresh().execute() },
            )
            for (call in calls) {
                enqueue("fresh")
                val answer = call()
                assertNotNull("share answer must come from the network", answer.raw().networkResponse)
                assertTrue(takeRequest().headers["Cache-Control"]!!.contains("no-store"))
            }
        }
    }

    // ---- A20 open conditions 1 to 8 ------------------------------------------------------------

    @SpecRequirement("SUB-AUTH-003")
    @Test
    fun condition1_twoOnlineCallsCarryDifferentSaltsAndTokens() {
        val client = subsonic.client()
        val stored = client.params
        enqueue("first")
        enqueue("second")

        albumList(client)
        albumList(client)

        val first = takeRequest().requestUrl!!
        val second = takeRequest().requestUrl!!
        for (url in listOf(first, second)) {
            val salt = url.queryParameter("s").orEmpty()
            assertTrue("s is shorter than six characters", salt.length >= 6)
            assertEquals("t is not md5(password + s)", md5(SubsonicClientRule.DEFAULT_PASSWORD + salt), url.queryParameter("t"))
            assertEquals(SubsonicClientRule.DEFAULT_USER, url.queryParameter("u"))
            assertEquals("json", url.queryParameter("f"))
            assertEquals("Cithara", url.queryParameter("c"))
            assertEquals("the operation's own parameter is lost", "newest", url.queryParameter("type"))
            assertFalse("the stored salt was sent", url.queryParameter("s") == stored["s"])
            assertFalse("the stored token was sent", url.queryParameter("t") == stored["t"])
        }
        assertFalse("the two calls carry the same salt", first.queryParameter("s") == second.queryParameter("s"))
        assertFalse("the two calls carry the same token", first.queryParameter("t") == second.queryParameter("t"))
    }

    @SpecRequirement("APP-CACHE-001")
    @Test
    fun condition2_offlineTheSameCallIsServedFromTheCacheOfOneInstance() {
        val client = subsonic.client()
        enqueue("first")
        assertEquals("first", typeOf(albumList(client)))
        takeRequest()
        val requests = mock.requestCount

        goOffline()
        val offline = albumList(client)

        assertServedFromCache(offline, "first", requests)
    }

    @Test
    fun condition3_offlineAnotherUserOrAnotherParameterIsNotServed() {
        enqueue("first")
        albumList(subsonic.client())
        takeRequest()
        val requests = mock.requestCount
        goOffline()

        assertNotServed(albumList(App.getSubsonicClientInstance(server(user = "someone-else"))), requests)
        assertNotServed(albumList(subsonic.client(), size = 11), requests)
        // And the same call is still there.
        assertServedFromCache(albumList(subsonic.client()), "first", requests)
    }

    @Test
    fun condition4_afterOnlineCallsTheCacheHoldsNoCredential() {
        val client = subsonic.client()
        val stored = client.params
        enqueue("first")
        enqueue("second")
        albumList(client)
        albumList(client, size = 12)
        val urls = listOf(takeRequest().requestUrl!!, takeRequest().requestUrl!!)

        assertCacheHoldsNoCredential(
            listOf(SubsonicClientRule.DEFAULT_PASSWORD, stored["t"].orEmpty(), stored["s"].orEmpty()) +
                urls.flatMap { listOf(it.queryParameter("t").orEmpty(), it.queryParameter("s").orEmpty()) }
        )
    }

    @Test
    fun condition5_legacyModeSendsPAndTheCacheHoldsNoP() {
        val client = subsonic.client(lowSecurity = true)
        val stored = client.params
        assertTrue(stored["p"].orEmpty().isNotEmpty())
        enqueue("first")

        albumList(client)

        val url = takeRequest().requestUrl!!
        assertEquals("the wire request does not carry p as getParams() gives it", stored["p"], url.queryParameter("p"))
        assertNull(url.queryParameter("t"))
        assertNull(url.queryParameter("s"))
        assertCacheHoldsNoCredential(listOf(SubsonicClientRule.DEFAULT_PASSWORD, stored["p"].orEmpty()))

        val requests = mock.requestCount
        goOffline()
        assertServedFromCache(albumList(client), "first", requests)
    }

    @Test
    fun condition6_pingKeepsTheStoredPairAndTheSignInReadBackWorks() {
        val client = subsonic.client()
        val stored = client.params
        enqueue("first")
        enqueue("second")

        val first = client.systemClient.ping().execute()
        client.systemClient.ping().execute()

        for (url in listOf(takeRequest().requestUrl!!, takeRequest().requestUrl!!)) {
            assertEquals(stored["t"], url.queryParameter("t"))
            assertEquals(stored["s"], url.queryParameter("s"))
        }
        // SystemRepository reads p, t and s back from the answered ping.
        assertNotNull(first.raw().request.url.queryParameter("t"))
        assertEquals(stored["t"], first.raw().request.url.queryParameter("t"))
        assertEquals(stored["s"], first.raw().request.url.queryParameter("s"))
    }

    @Test
    fun condition7_theMediaUrlsOfMusicUtilAndCoverArtGiveTheSamePairTwice() {
        val client = subsonic.signIn()
        val stored = client.params

        val streams = List(2) { Uri.parse(MusicUtil.getStreamUri("song-1").toString()) }
        val covers = List(2) { Uri.parse(CustomGlideRequest.createUrl("cover-1", 300)) }

        for (uri in streams + covers) {
            assertEquals(stored["t"], uri.getQueryParameter("t"))
            assertEquals(stored["s"], uri.getQueryParameter("s"))
        }
        assertEquals(streams[0].toString(), streams[1].toString())
        assertEquals(covers[0].toString(), covers[1].toString())
    }

    /**
     * Condition 8, informational and not a gate: a `status: failed` answer with HTTP 200 for a URL
     * that already has a good entry. The test only records what the offline call returns after it.
     */
    @Test
    fun condition8_informational_aFailedAnswerOverAGoodEntry() {
        val client = subsonic.client()
        enqueue("good")
        albumList(client)
        takeRequest()
        enqueueFailed()
        albumList(client)
        takeRequest()
        val requests = mock.requestCount

        goOffline()
        val offline = albumList(client)

        println(
            "AUTH-010 condition 8 (informational): offline after a failed 200 over a good entry -> " +
                "http ${offline.code()}, status ${(offline.body() as? ApiResponse)?.subsonicResponse?.status}, " +
                "from cache ${offline.raw().cacheResponse != null}, requests ${mock.requestCount - requests}"
        )
    }

    // ---- D1 and D2: daily use -------------------------------------------------------------------

    @SpecRequirement("APP-CACHE-001")
    @Test
    fun d1_afterARestartANewInstanceIsServedFromTheCacheOffline() {
        // The app signed in, as LoginFragment does; the first client stores a token and a salt.
        val before = subsonic.signIn()
        enqueue("first")
        assertEquals("first", typeOf(albumList(before)))
        takeRequest()
        val requests = mock.requestCount

        // The same instance, offline before the restart, hits.
        goOffline()
        assertServedFromCache(albumList(before), "first", requests)

        // A restart builds the client again from the stored preferences, with a pair already stored.
        assertNotNull("no pair was stored by the first client", Preferences.getToken())
        HttpCacheOwner.endProcess()
        App.refreshSubsonicClient()
        val after = App.getSubsonicClientInstance(false)
        assertNotSame(before, after)
        // And the other way an instance is made from the stored preferences, for one address.
        val pinned = App.getSubsonicClientInstance("http://127.0.0.1:${mock.port}")
        assertNotSame(after, pinned)

        assertServedFromCache(albumList(after), "first", requests)
        assertServedFromCache(albumList(pinned), "first", requests)
    }

    @SpecRequirement("APP-CACHE-001")
    @Test
    fun d1_aServerBuiltFromTheServerListAfterARestartIsServedFromTheCacheOffline() {
        enqueue("first")
        albumList(App.getSubsonicClientInstance(server()))
        takeRequest()
        val requests = mock.requestCount

        HttpCacheOwner.endProcess()
        goOffline()
        assertServedFromCache(albumList(App.getSubsonicClientInstance(server())), "first", requests)
    }

    @Test
    fun d2_afterANewSignInTheEntryIsStillServedOffline() {
        val before = subsonic.signIn()
        enqueue("first")
        albumList(before)
        takeRequest()
        val requests = mock.requestCount

        // A new sign-in writes another token and salt.
        Preferences.setToken(md5("another sign-in"))
        Preferences.setSalt("another-sign-in-salt")
        App.refreshSubsonicClient()
        val after = App.getSubsonicClientInstance(false)
        assertEquals("another-sign-in-salt", after.params["s"])

        goOffline()
        assertServedFromCache(albumList(after), "first", requests)
    }

    // ---- D3: POST untouched ---------------------------------------------------------------------

    @Test
    fun d3_aFormPostKeepsTheStoredPairInItsBodyAndIsNeverCached() {
        val client = subsonic.client()
        val stored = client.params
        enqueue("created")

        PlaylistClient(client, WriteTransport.formPost())
            .createPlaylist(null, "a010-playlist", arrayListOf("song-1", "song-2")).execute()

        val request = takeRequest()
        assertEquals("POST", request.method)
        val url = request.requestUrl!!
        assertEquals(emptySet<String>() , url.queryParameterNames)
        val body = HttpUrl.Builder().scheme("http").host("localhost").encodedQuery(request.body.snapshot().utf8()).build()
        assertEquals(stored["t"], body.queryParameter("t"))
        assertEquals(stored["s"], body.queryParameter("s"))
        assertEquals("tester", body.queryParameter("u"))
        assertEquals(listOf("song-1", "song-2"), body.queryParameterValues("songId"))

        assertFalse("a POST was stored in the cache", cacheFiles().values.any { it.contains("createPlaylist") })
        // Offline, the POST still goes to the network (it fails there on a real phone), never to the cache.
        goOffline()
        val requests = mock.requestCount
        enqueue("created-again")
        PlaylistClient(client, WriteTransport.formPost())
            .createPlaylist(null, "a010-playlist", arrayListOf("song-1", "song-2")).execute()
        assertEquals(requests + 1, mock.requestCount)
    }

    // ---- D4: media and ping untouched ----------------------------------------------------------

    @Test
    fun d4_streamDownloadAndCoverArtKeepTheStoredPairAndTheFullUrlAsKey() {
        val client = subsonic.client()
        val stored = client.params
        enqueue("stream")
        enqueue("download")
        enqueue("cover")

        client.mediaRetrievalClient.stream("song-1", null, null).execute()
        client.mediaRetrievalClient.download("song-1").execute()
        val retrofit = RetrofitClient(client).retrofit
        val coverUrl = retrofit.baseUrl().newBuilder().addPathSegment("getCoverArt")
            .addQueryParameter("id", "cover-1")
            .apply { stored.forEach { (name, value) -> addQueryParameter(name, value) } }
            .build()
        (retrofit.callFactory() as OkHttpClient).newCall(Request.Builder().url(coverUrl).build()).execute().close()

        for (operation in listOf("stream", "download", "getCoverArt")) {
            val url = takeRequest().requestUrl!!
            assertEquals(operation, url.pathSegments.last())
            assertEquals("$operation: t", stored["t"], url.queryParameter("t"))
            assertEquals("$operation: s", stored["s"], url.queryParameter("s"))
        }
        // The key is the whole URL: the entries are on disk under it, pair included.
        val files = cacheFiles().values
        for (operation in listOf("stream", "download", "getCoverArt")) {
            assertTrue("$operation: no entry holds the stored pair in its key", files.any {
                it.contains("/rest/$operation?") && it.contains("t=${stored["t"]}") && it.contains("s=${stored["s"]}")
            })
        }
    }

    @Test
    fun d4_aPingOfAnotherCredentialIsNeverAnsweredFromTheEntryOfThisOne() {
        val client = subsonic.client()
        enqueue("first")
        client.systemClient.ping().execute()
        takeRequest()
        val requests = mock.requestCount

        goOffline()
        // A live check (no-cache, no-store): no stored entry answers it, of this pair or of another. The mock server
        // still answers without a device network, so each answer is shown to come from it.
        val other = App.getSubsonicClientInstance(server().copy(password = "another-password"))
        for ((type, asking) in listOf("same-pair" to client, "another-pair" to other)) {
            enqueue(type)
            val answer = asking.systemClient.ping().execute()
            assertNull("$type: answered from the cache", answer.raw().cacheResponse)
            assertEquals(type, typeOf(answer))
            takeRequest()
        }
        assertEquals("one request each", requests + 2, mock.requestCount)
    }

    // ---- D5: one-time eviction -----------------------------------------------------------------

    @Test
    fun d5_theFirstClientEvictsTheOldEntriesOnceAndNothingElse() {
        val preferencesBefore = App.getInstance().preferences.all.toMap()
        writeOldVersionEntry()
        assertTrue("the old-version entry was not written", oldVersionEntryIsCached())
        assertFalse(markerFile().exists())

        // First client of the new version (the Retrofit client is built with the service).
        subsonic.client().albumSongListClient
        assertFalse("the old entry is still cached", oldVersionEntryIsCached())
        assertTrue("no marker was written", markerFile().exists())
        assertEquals("the marker is not empty", 0L, markerFile().length())

        // A second client in the same process does not evict again.
        writeOldVersionEntry()
        subsonic.client().albumSongListClient
        assertTrue("a second client of the process evicted again", oldVersionEntryIsCached())

        // A second process start: the guard is clear, the marker is read, nothing is evicted.
        forgetProcessGuard()
        subsonic.client().albumSongListClient
        assertTrue("a new process start evicted again", oldVersionEntryIsCached())

        assertEquals("a preference was added or changed", preferencesBefore, App.getInstance().preferences.all.toMap())
    }

    @Test
    fun d5_manyClientsOfOneProcessEvictOnlyOnce() {
        writeOldVersionEntry()

        val client = subsonic.client()
        client.albumSongListClient
        writeOldVersionEntry()
        client.browsingClient
        client.systemClient
        client.playlistClient
        client.searchingClient
        client.mediaRetrievalClient

        assertTrue("a later client evicted again", oldVersionEntryIsCached())
    }

    // ---- SCR-17 (OUX-4.03): the server is away, the phone is not ----------------------------------

    /**
     * The device is connected (the shadow of [goOnline]) and the real server reachability is set to
     * UNREACHABLE when [away] and to UNKNOWN otherwise (the rule's tear-down puts it back, these
     * tests sign in). An [OfflineMode] over the same reachability confirms that this is the state in
     * which `OfflineMode.current()` is [away] with the device connected, which is what the cache rule
     * stands for (the real one in `NetworkGraph` is not built: it would stay on for the tests after this).
     */
    private fun serverIs(away: Boolean) {
        goOnline()
        val reachability = NetworkGraph.serverReachability
        ServerReachability::class.java.getDeclaredMethod("set", Reachability::class.java)
            .apply { isAccessible = true }
            .invoke(reachability, if (away) Reachability.UNREACHABLE else Reachability.UNKNOWN)
        val connectivity = object : ConnectivityMonitor {
            override val isConnected = MutableStateFlow(true)
        }
        val mode = OfflineMode(connectivity, reachability.state, TestScope(UnconfinedTestDispatcher()).backgroundScope)
        assertEquals(away, mode.current())
        assertTrue("the device must count as connected", CacheUtil.isConnected())
    }

    /** One network-only read per operation of the cache rule, each as the repositories ask for it. */
    private fun storedReads(client: Subsonic): Map<String, () -> Response<*>> = mapOf(
        "getMusicFolders" to { client.browsingClient.getMusicFolders().execute() },
        "getIndexes" to { client.browsingClient.getIndexes("0", null).execute() },
        "getMusicDirectory" to { client.browsingClient.getMusicDirectory("d1").execute() },
        "getShares" to { client.sharingClient.getShares().execute() },
        "getPodcasts" to { client.podcastClient.getPodcasts(false, null).execute() },
        "getNewestPodcasts" to { client.podcastClient.getNewestPodcasts(5).execute() },
        "getSimilarSongs2" to { client.browsingClient.getSimilarSongs2("a1", 10).execute() },
    )

    @Test
    fun scr17_serverAwayDeviceConnected_aNetworkOnlyReadIsAnsweredFromTheCache() {
        val client = subsonic.signIn()
        val reads = storedReads(client)
        // Loaded online, once each.
        for ((name, read) in reads) {
            enqueue(name)
            assertEquals(name, typeOf(read()))
            takeRequest()
        }
        val requests = mock.requestCount

        serverIs(away = true)
        for ((name, read) in reads) {
            assertServedFromCache(read(), name, requests)
        }
        assertEquals(
            "an answer from the cache is not the server answering: it never clears reachability",
            Reachability.UNREACHABLE, NetworkGraph.serverReachability.state.value,
        )
    }

    @Test
    fun scr17_aCachedFolderListWithTheNetworkPresentAndReachabilityUnreachableIsServedAsSavedData() {
        val client = subsonic.signIn()
        enqueue("music-folders")
        assertEquals("music-folders", typeOf(client.browsingClient.getMusicFolders().execute()))
        takeRequest()
        val requests = mock.requestCount

        serverIs(away = true)
        assertServedFromCache(client.browsingClient.getMusicFolders().execute(), "music-folders", requests)
    }

    @Test
    fun scr17_serverAwayAReadWithNothingSavedIsTheSyntheticFailureAndNeverReachesTheServer() {
        val client = subsonic.signIn()
        serverIs(away = true)
        val requests = mock.requestCount
        assertNotServed(client.browsingClient.getMusicFolders().execute(), requests)
        assertEquals(Reachability.UNREACHABLE, NetworkGraph.serverReachability.state.value)
    }

    @Test
    fun scr17_serverAwayProbesWritesPullsAndOtherReadsStillGoToTheNetwork() {
        val client = subsonic.signIn()
        // A saved answer for the plain reads, so that serving it would be possible.
        enqueue("saved-shares")
        client.sharingClient.getShares().execute()
        takeRequest()

        serverIs(away = true)
        val network = mapOf<String, () -> Response<*>>(
            "ping (a probe)" to { client.systemClient.ping(com.gesaracino.cithara.core.network.ProbeProfile.BACKGROUND).execute() },
            "deleteShare (a write)" to { client.sharingClient.deleteShare("s1").execute() },
            "getSharesFresh (an outbox check)" to { client.sharingClient.getSharesFresh().execute() },
            "getPodcastsFresh (an outbox check)" to { client.podcastClient.getPodcastsFresh(false, null).execute() },
            "getSharesForRefresh (a pull)" to { client.sharingClient.getSharesForRefresh().execute() },
            "getPodcastsForRefresh (a pull)" to { client.podcastClient.getPodcastsForRefresh(false, null).execute() },
            "getAlbumList2 (not a network-only read)" to { albumList(client) },
        )
        for ((name, call) in network) {
            enqueue("network")
            val answer = call()
            assertNotNull("$name: the answer must come from the network", answer.raw().networkResponse)
            takeRequest()
        }
    }

    @Test
    fun scr17_serverAwayArtistInfoAndTopSongsHaveRoomCopiesSoTheyGoToTheNetwork() {
        val client = subsonic.signIn()
        val reads = mapOf<String, () -> Response<*>>(
            "getTopSongs" to { client.browsingClient.getTopSongs("Artist", 10).execute() },
            "getArtistInfo2" to { client.browsingClient.getArtistInfo2("a1").execute() },
        )
        // Saved once each while online, so that serving them from the cache would be possible.
        for ((name, read) in reads) {
            enqueue(name)
            assertEquals(name, typeOf(read()))
            takeRequest()
        }

        serverIs(away = true)
        for ((name, read) in reads) {
            enqueue(name)
            val answer = read()
            assertNotNull("$name: the answer must come from the network", answer.raw().networkResponse)
            val sent = takeRequest()
            assertFalse("$name: not sent only-if-cached", sent.headers["Cache-Control"].orEmpty().contains("only-if-cached"))
        }
    }

    @Test
    fun scr17_appOnlineNothingChanges() {
        val client = subsonic.signIn()
        enqueue("first")
        client.sharingClient.getShares().execute()
        takeRequest()

        serverIs(away = false)
        enqueue("second")
        val answer = client.sharingClient.getShares().execute()
        assertNotNull("online, a read goes to the server as before", answer.raw().networkResponse)
        assertEquals("second", typeOf(answer))
        takeRequest()
    }

    @Test
    fun scr17_deviceOfflineStillAnswersEveryReadFromTheCacheAsBefore() {
        val client = subsonic.signIn()
        enqueue("kept")
        albumList(client)
        takeRequest()
        val requests = mock.requestCount
        goOffline()
        assertServedFromCache(albumList(client), "kept", requests)
    }

    private companion object {
        const val MARKER = "okhttp-api-cache-credential-free"
        const val GUARD_FIELD = "legacyEvictionDone"
        const val OLD_TOKEN = "0ld70ken0ld70ken0ld70ken0ld70ken"
        const val OLD_SALT = "0ldsa1t"
    }
}
