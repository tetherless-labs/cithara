package com.gesaracino.cithara.subsonic.media

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSystemClock
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * FU-38: what the player's data-source chain (`DownloadUtil.getCacheDataSourceFactory`), the
 * pre-cache's writer (`getStreamingCacheWriterFactory`) and the download cache leave in the real
 * caches and find there again, against a MockWebServer that is shut down before the second read:
 * what is read then can only come from a cache.
 *
 * The chain is the real one (Robolectric, the real caches in the test's app folder, the real HTTP
 * chain with the media guard), as in [MediaErrorAnswerTest]. The cache keys carry the test
 * credentials, so no message prints one.
 */
@OptIn(ExperimentalOkHttpApi::class, UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class StreamingCacheChainTest {
    private val mock = MockWebServer()
    private var mockUp = false
    private val offlineMode = OfflineModeState()

    // The answers to give, by the item's `id` parameter, in order. An id with none left gets a 599.
    private val answers = ConcurrentHashMap<String, ConcurrentLinkedQueue<MockResponse>>()
    private val served = ConcurrentHashMap<String, AtomicInteger>()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private val context: Context get() = App.getContext()
    private val server: String get() = Preferences.getServerId().orEmpty()

    @Before
    fun setUp() {
        // The network and reachability of the process are stated here, not inherited from an earlier class.
        offlineMode.establish(online = true)
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val id = request.requestUrl?.queryParameter("id").orEmpty()
                served.computeIfAbsent(id) { AtomicInteger() }.incrementAndGet()
                return answers[id]?.poll() ?: MockResponse.Builder().code(599).body("no answer prepared").build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        mockUp = true
        subsonic.signIn()
        resetDownloadUtil()
        Glide.tearDown()
        // On Wi-Fi, as MediaUrlCharacterisationTest does: the transport memo of MusicUtil outlives a test, so it is primed.
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val wifi = ShadowNetworkCapabilities.newInstance().also { caps ->
            shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        }
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, wifi)
        MusicUtil.primeActiveTransport(NetworkCapabilities.TRANSPORT_WIFI)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        assertTrue("Harness check: the test starts with a network", manager.activeNetwork != null)
        assertEquals("Harness check: the test starts on Wi-Fi", NetworkCapabilities.TRANSPORT_WIFI, MusicUtil.getActiveTransport())
    }

    @After
    fun tearDown() {
        offlineMode.restore()
        NetworkGraph.serverReachability.recordReachable()
        resetDownloadUtil()
        Glide.tearDown()
        serverDown()
    }

    // --- the player's chain ---

    @Test
    fun aSongThePlayerReadsIsFoundAgainWithTheServerDown() {
        serve("played", audioAnswer())
        val uri = streamUri("played")
        val first = readAll(DownloadUtil.getCacheDataSourceFactory(context), uri)
        assertTrue("Harness check: the song must play through the chain (${first.failure})", first.failure == null && first.bytes.contentEquals(AUDIO))
        assertEquals("the server was asked once", 1, requestsFor("played"))
        // The entry is the song's, not the address: no credential in the key, and the key is the formula.
        assertEquals(setOf("$server|played|0|raw|"), streamingCache().keys.toSet())

        serverDown()
        val second = readAll(DownloadUtil.getCacheDataSourceFactory(context), uri)

        assertTrue("the second play failed with the server down (${second.failure})", second.failure == null)
        assertArrayEquals("the second play did not get the song from the cache", AUDIO, second.bytes)
    }

    @Test
    fun aNewSignInStillFindsTheCachedSong() {
        serve("signed", audioAnswer())
        val before = streamUri("signed")
        val first = readAll(DownloadUtil.getCacheDataSourceFactory(context), before)
        assertTrue("Harness check: the song must play through the chain (${first.failure})", first.failure == null)

        // A new sign-in: new token and salt, so another address for the same song.
        val after = withNewCredentials(before)
        assertNotEquals("Harness check: the address must have changed with the sign-in", before.toString(), after.toString())
        serverDown()
        val again = readAll(DownloadUtil.getCacheDataSourceFactory(context), after)

        assertTrue("the song was not found after a new sign-in (${again.failure})", again.failure == null)
        assertArrayEquals(AUDIO, again.bytes)
        assertEquals("a second entry was made for the same song", 1, streamingCache().keys.size)
    }

    @Test
    fun aSongTheFixedPreCacheWroteIsPlayedFromTheCacheWithTheServerDown() {
        serve("precached", audioAnswer())
        val uri = streamUri("precached")
        val writerSource = DownloadUtil.getStreamingCacheWriterFactory(context).createDataSource()
        CacheWriter(writerSource, DataSpec.Builder().setUri(uri).build(), null, null).cache()
        assertEquals(setOf("$server|precached|0|raw|"), streamingCache().keys.toSet())
        assertEquals("the pre-cache asked the server once", 1, requestsFor("precached"))

        serverDown()
        val played = readAll(DownloadUtil.getCacheDataSourceFactory(context), uri)

        assertTrue("the pre-cached song was not played from the cache (${played.failure})", played.failure == null)
        assertArrayEquals(AUDIO, played.bytes)
        assertEquals("the player made an entry of its own", 1, streamingCache().keys.size)
    }

    @Test
    fun aSongThePlayerCachedIsAlreadyThereForThePreCache() {
        serve("shared", audioAnswer())
        val uri = streamUri("shared")
        val played = readAll(DownloadUtil.getCacheDataSourceFactory(context), uri)
        assertTrue("Harness check: the song must play (${played.failure})", played.failure == null)

        // The pre-cache writer, with the server down, needs no byte from it: the whole song is there under its key.
        serverDown()
        CacheWriter(DownloadUtil.getStreamingCacheWriterFactory(context).createDataSource(), DataSpec.Builder().setUri(uri).build(), null, null).cache()

        assertEquals(1, requestsFor("shared"))
        assertEquals(1, streamingCache().keys.size)
    }

    // --- downloads ---

    @Test
    fun aDownloadedSongIsStillReadFromTheDownloadCacheUnderItsAddress() {
        serve("downloaded", audioAnswer())
        val address = MusicUtil.getDownloadUri("downloaded", null)
        // As the download manager stores it: the download cache, keyed by the address (Media3's default key).
        val writer = CacheDataSource.Factory()
            .setCache(downloadCache())
            .setUpstreamDataSourceFactory(DefaultHttpDataSource.Factory())
            .createDataSource()
        CacheWriter(writer, DataSpec.Builder().setUri(address).build(), null, null).cache()
        assertEquals(setOf(address.toString()), downloadCache().keys.toSet())

        serverDown()
        val played = readAll(DownloadUtil.getCacheDataSourceFactory(context), address)

        assertTrue("the downloaded song was not read with the server down (${played.failure})", played.failure == null)
        assertArrayEquals(AUDIO, played.bytes)
        assertTrue("a downloaded song was copied into the streaming cache", streamingCache().keys.isEmpty())
        assertEquals("the download cache changed", setOf(address.toString()), downloadCache().keys.toSet())
    }

    @Test
    fun aDownloadedSongIsStillReadFromTheDownloadCacheWithTheStreamingCacheOff() {
        serve("downloaded-off", audioAnswer())
        val address = MusicUtil.getDownloadUri("downloaded-off", null)
        val writer = CacheDataSource.Factory()
            .setCache(downloadCache())
            .setUpstreamDataSourceFactory(DefaultHttpDataSource.Factory())
            .createDataSource()
        CacheWriter(writer, DataSpec.Builder().setUri(address).build(), null, null).cache()

        serverDown()
        val played = readAll(DownloadUtil.getUpstreamDataSourceFactory(context), address)

        assertTrue("the downloaded song was not read with the server down (${played.failure})", played.failure == null)
        assertArrayEquals(AUDIO, played.bytes)
    }

    // --- the media guard ---

    @Test
    fun anErrorAnswerSentInPlaceOfAudioIsStillNotCachedNorPlayed() {
        val uri = streamUri("error-answer")
        serve("error-answer", MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg").body(ERROR_XML).build())

        val first = readAll(DownloadUtil.getCacheDataSourceFactory(context), uri)

        assertTrue("the error answer was played as audio", first.failure != null)
        assertTrue("the error answer was cached", streamingCache().keys.sumOf { cachedBytes(streamingCache(), it) } == 0L)
        // The next play asks the server again.
        serve("error-answer", audioAnswer())
        val second = readAll(DownloadUtil.getCacheDataSourceFactory(context), uri)
        assertEquals(2, requestsFor("error-answer"))
        assertArrayEquals(AUDIO, second.bytes)
    }

    // --- offline: a song cached on another quality ---

    @Test
    fun withNoNetworkASongCachedUnderAnotherQualityIsFound() {
        // Cached while on Wi-Fi, which is set to a 128 kbps opus.
        wifiQuality("opus", "128")
        serve("quality", audioAnswer())
        val onWifi = readAll(DownloadUtil.getCacheDataSourceFactory(context), streamUri("quality"))
        assertTrue("Harness check: the song must play (${onWifi.failure})", onWifi.failure == null)
        assertEquals(setOf("$server|quality|128|opus|"), streamingCache().keys.toSet())

        // Then no network at all: the app asks for the untranscoded file, which was never cached.
        serverDown()
        goOffline()
        val offlineUri = streamUri("quality")
        assertEquals("Harness check: with no network the app asks for the raw file", "raw", offlineUri.getQueryParameter("format"))
        val offline = readAll(DownloadUtil.getCacheDataSourceFactory(context), offlineUri)

        assertTrue("the cached song was not found with no network (${offline.failure})", offline.failure == null)
        assertArrayEquals(AUDIO, offline.bytes)
        assertEquals("the offline play made an entry", 1, streamingCache().keys.size)
    }

    @Test
    fun withANetworkButTheServerUnreachableASongCachedUnderAnotherQualityIsFound() {
        // OUX-3.02: cached on Wi-Fi at 128 kbps opus; the device keeps its network but the server is marked unreachable.
        wifiQuality("opus", "128")
        serve("unreachable", audioAnswer())
        val onWifi = readAll(DownloadUtil.getCacheDataSourceFactory(context), streamUri("unreachable"))
        assertTrue("Harness check: the song must play (${onWifi.failure})", onWifi.failure == null)

        // Back to the default quality (raw), never cached: the exact key misses.
        wifiQuality("raw", "0")
        serverDown()
        markServerUnreachable()
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        assertTrue("Harness check: the device still has a network", manager.activeNetwork != null)
        val uri = streamUri("unreachable")
        assertEquals("Harness check: the address asks for the raw file", "raw", uri.getQueryParameter("format"))
        val offline = readAll(DownloadUtil.getCacheDataSourceFactory(context), uri)

        assertTrue("the cached song was not found with the server unreachable (${offline.failure})", offline.failure == null)
        assertArrayEquals(AUDIO, offline.bytes)
    }

    @Test
    fun withANetworkAndTheServerReachableAnotherQualityIsStillNotSubstituted() {
        wifiQuality("opus", "128")
        serve("reachable", audioAnswer())
        assertTrue(readAll(DownloadUtil.getCacheDataSourceFactory(context), streamUri("reachable")).failure == null)

        wifiQuality("raw", "0")
        serverDown()
        NetworkGraph.serverReachability.recordReachable()
        val offline = readAll(DownloadUtil.getCacheDataSourceFactory(context), streamUri("reachable"))

        assertTrue("another quality was substituted while the server is reachable", offline.failure != null)
    }

    @Test
    fun withNetworkAnotherQualityIsNeverSubstituted() {
        wifiQuality("opus", "128")
        serve("online", audioAnswer())
        assertTrue(readAll(DownloadUtil.getCacheDataSourceFactory(context), streamUri("online")).failure == null)

        // Back to the default quality, still on a network: the song asked for is the raw one, and the server is asked.
        wifiQuality("raw", "0")
        val rawAnswer = ByteArray(2048) { (it * 13 + 5).toByte() }
        serve("online", MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg").body(Buffer().write(rawAnswer)).build())
        val raw = readAll(DownloadUtil.getCacheDataSourceFactory(context), streamUri("online"))

        assertArrayEquals("the raw file was not fetched", rawAnswer, raw.bytes)
        assertEquals(setOf("$server|online|128|opus|", "$server|online|0|raw|"), streamingCache().keys.toSet())
    }

    @Test
    fun withNoNetworkTheExactQualityWinsOverAnother() {
        wifiQuality("opus", "128")
        serve("both", audioAnswer())
        assertTrue(readAll(DownloadUtil.getCacheDataSourceFactory(context), streamUri("both")).failure == null)
        wifiQuality("raw", "0")
        val rawAnswer = ByteArray(2048) { (it * 13 + 5).toByte() }
        serve("both", MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg").body(Buffer().write(rawAnswer)).build())
        assertTrue(readAll(DownloadUtil.getCacheDataSourceFactory(context), streamUri("both")).failure == null)

        serverDown()
        goOffline()
        val offline = readAll(DownloadUtil.getCacheDataSourceFactory(context), streamUri("both"))

        assertArrayEquals("the exact quality (raw) was not the one played", rawAnswer, offline.bytes)
    }

    @Test
    fun withNoNetworkASongThatIsOnlyPartlyCachedIsNotMistakenForACompleteOne() {
        wifiQuality("opus", "128")
        // A prefix only: the cache knows the bytes it holds but not the whole length of the song.
        val cache = streamingCache()
        val key = "$server|partial|128|opus|"
        val span = cache.startReadWrite(key, 0, C.LENGTH_UNSET.toLong())
        val file = cache.startFile(key, 0, 100)
        file.writeBytes(AUDIO.copyOf(100))
        cache.commitFile(file, 100)
        cache.releaseHoleSpan(span)

        serverDown()
        goOffline()
        val offline = readAll(DownloadUtil.getCacheDataSourceFactory(context), streamUri("partial"))

        assertTrue("a partial entry was played to its end as if it were the song", offline.failure != null)
    }

    // --- helpers ---

    private class Observed(val bytes: ByteArray, val failure: String?)

    /** Opens the source for the whole file and reads it to the end, as the player's loader does. */
    private fun readAll(factory: DataSource.Factory, uri: Uri): Observed {
        val source = factory.createDataSource()
        val spec = DataSpec.Builder().setUri(uri).setFlags(DataSpec.FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN).build()
        val out = ByteArrayOutputStream()
        return try {
            source.open(spec)
            val buffer = ByteArray(8192)
            while (true) {
                val read = source.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                out.write(buffer, 0, read)
            }
            Observed(out.toByteArray(), null)
        } catch (e: IOException) {
            Observed(ByteArray(0), e.javaClass.simpleName)
        } finally {
            source.close()
        }
    }

    /** The transcoding setting of Wi-Fi, the network the tests are on. */
    private fun wifiQuality(format: String, bitrate: String) {
        App.getInstance().preferences.edit()
            .putString("audio_transcode_format_wifi", format)
            .putString("max_bitrate_wifi", bitrate)
            .commit()
    }

    private fun streamUri(id: String): Uri {
        // The transport memo of MusicUtil lasts a second: let it expire so that the network of the moment is read.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        return MusicUtil.getStreamUri(id)
    }

    /** Airplane mode: no active network at all. */
    private fun goOffline() {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(manager).setActiveNetworkInfo(null)
        assertEquals("Harness check: the active network must be gone", null, manager.activeNetwork)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
    }

    /** The same address with another token and salt, as a new sign-in gives. */
    private fun withNewCredentials(uri: Uri): Uri {
        val builder = uri.buildUpon().clearQuery()
        for (name in uri.queryParameterNames) {
            val value = when (name) {
                "t" -> "f".repeat(32)
                "s" -> "anothersalt"
                "p" -> "enc:6e6577"
                else -> uri.getQueryParameter(name)
            }
            builder.appendQueryParameter(name, value)
        }
        return builder.build()
    }

    /** The server is marked unreachable while the device keeps its network: the app is offline (OfflineMode). */
    private fun markServerUnreachable() {
        NetworkGraph.serverReachability.recordUnreachable()
        assertTrue("Harness check: the app must be offline", NetworkGraph.offlineMode.current())
    }

    private fun serverDown() {
        if (mockUp) {
            mockUp = false
            mock.shutdown()
        }
    }

    private fun serve(id: String, response: MockResponse) {
        answers.computeIfAbsent(id) { ConcurrentLinkedQueue() }.add(response)
    }

    private fun requestsFor(id: String): Int = served[id]?.get() ?: 0

    private fun audioAnswer(): MockResponse =
        MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg").body(Buffer().write(AUDIO)).build()

    private fun streamingCache(): SimpleCache = DownloadUtil.getStreamingCacheForPreload(context) as SimpleCache

    private fun cachedBytes(cache: Cache, key: String): Long = cache.getCachedSpans(key).sumOf { it.length }

    private fun downloadUtilField(name: String) = DownloadUtil::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun downloadCache(): Cache {
        DownloadUtil.getDownloadManager(context) // creates the download cache
        return downloadUtilField("downloadCache").get(null) as Cache
    }

    /** DownloadUtil keeps its caches in statics, and Robolectric gives every test a new app folder: release them between tests. */
    private fun resetDownloadUtil() {
        (downloadUtilField("downloadManager").get(null) as DownloadManager?)?.let { runCatching { it.release() } }
        (downloadUtilField("streamingCache").get(null) as SimpleCache?)?.let { runCatching { it.release() } }
        (downloadUtilField("downloadCache").get(null) as Cache?)?.let { runCatching { it.release() } }
        (downloadUtilField("databaseProvider").get(null) as StandaloneDatabaseProvider?)?.let { runCatching { it.close() } }
        for (name in listOf(
            "dataSourceFactory", "httpDataSourceFactory", "databaseProvider", "streamingCacheDirectory", "downloadDirectory",
            "downloadCache", "streamingCache", "downloadManager", "downloaderManager", "downloadNotificationHelper",
        )) {
            downloadUtilField(name).set(null, null)
        }
    }

    private companion object {
        const val ERROR_XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<subsonic-response xmlns=\"http://subsonic.org/restapi\" status=\"failed\" version=\"1.16.1\">" +
            "<error code=\"70\" message=\"The requested data was not found.\"/></subsonic-response>"

        /** Not decodable audio, and not text: the data sources and caches do not look inside. */
        val AUDIO = ByteArray(4096) { (it * 31 + 7).toByte() }
    }
}
