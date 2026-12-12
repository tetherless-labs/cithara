package com.gesaracino.cithara.subsonic.media

import android.content.Context
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Looper
import android.util.Log
import android.view.ContextThemeWrapper
import android.widget.ImageView
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource as GlideDataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.glide.CustomGlideRequest
import com.gesaracino.cithara.provider.AlbumArtContentProvider
import com.gesaracino.cithara.service.QueuePreloader
import com.gesaracino.cithara.service.SyncBitmapLoader
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.RadioCoverArtDownloader
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * MEDIA-001b (F-31): a stream or cover address carries the credentials of the request (`t` and `s`,
 * or `p`), so no line the app writes to the device log may hold one: not the streaming cache's
 * "Removing partial cache" and "has been fully cached" lines (whose key is the whole stream address,
 * FU-38), not the pre-cache's "Pre-cached" and "Pre-cache aborted" lines, not Glide's "Load failed
 * for [...]" (a WARN, on by default), not the failures of the artwork loader and of the radio cover
 * download that carry a Glide exception (whose message names the model).
 *
 * Through the real classes (`DownloadUtil`'s streaming cache chain, `QueuePreloader`, the app's Glide
 * as `CustomGlideModule` configures it, `SyncBitmapLoader`, `RadioCoverArtDownloader`) and a
 * MockWebServer that records the credentials it receives. Robolectric's `ShadowLog` collects every
 * line the code writes. Credentials are test values; a failing assertion names the tag and the
 * kind of leak, never the line.
 */
@OptIn(ExperimentalOkHttpApi::class, UnstableApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real decoding: the legacy shadow turns any bytes into a bitmap
class MediaAddressDeviceLogTest {
    private val mock = MockWebServer()

    /** What the server received as credentials: values of `t`, `s` and `p`. */
    private val secrets = CopyOnWriteArraySet<String>()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private val context: Context get() = App.getContext()

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl
                for (name in listOf("t", "s", "p")) url?.queryParameter(name)?.let { secrets += it }
                return when (url?.queryParameter("id")) {
                    // Known length: the streaming cache keeps it and reports it fully cached.
                    "song-ok" -> MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg").body(Buffer().write(AUDIO)).build()
                    // Unknown length (chunked): closing before the end leaves a partial resource.
                    "song-chunked" -> MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg").chunkedBody(String(AUDIO, Charsets.ISO_8859_1), 8).build()
                    // Arrives, but is no image: Glide's decode fails, and its exception names the request's key.
                    "cover-garbage" -> MockResponse.Builder().code(200).addHeader("Content-Type", "image/png").body("this is not an image").build()
                    else -> MockResponse.Builder().code(404).body("not found").build()
                }
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        resetDownloadUtil()
        Glide.tearDown()
        ShadowLog.clear()
    }

    @After
    fun tearDown() {
        resetDownloadUtil()
        Glide.tearDown()
        mock.shutdown()
    }

    // --- the streaming cache ---

    @Test
    fun streamingCache_logsNothingOfTheAddressWhenAStreamIsFullyCached() {
        val factory = DownloadUtil.getCacheDataSourceFactory(context)
        val source = factory.createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(MusicUtil.getStreamUri("song-ok")).build())
            val buffer = ByteArray(1024)
            while (source.read(buffer, 0, buffer.size) != C.RESULT_END_OF_INPUT) { /* to the end */ }
        } finally {
            source.close()
        }

        assertLogged("StreamingCacheDataSource", "the fully cached line")
        assertNothingLeaked("the streaming cache, fully cached")
    }

    @Test
    fun streamingCache_logsNothingOfTheAddressWhenAPartialResourceIsRemoved() {
        val source: DataSource = DownloadUtil.getCacheDataSourceFactory(context).createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(MusicUtil.getStreamUri("song-chunked")).build())
        } finally {
            source.close()
        }

        assertLogged("StreamingCacheDataSource", "the partial cache removal line")
        assertNothingLeaked("the streaming cache, partial resource")
    }

    // --- the pre-cache ---

    @Test
    fun preCache_logsNothingOfTheAddressWhenATrackIsCached() {
        cacheTrack(MusicUtil.getStreamUri("song-ok"))

        assertLogged("QueuePreloader", "the pre-cached line")
        assertNothingLeaked("the pre-cache, success")
    }

    @Test
    fun preCache_logsNothingOfTheAddressWhenItAborts() {
        cacheTrack(MusicUtil.getStreamUri("song-missing"))

        assertLogged("QueuePreloader", "the pre-cache aborted line")
        assertNothingLeaked("the pre-cache, abort")
    }

    private fun cacheTrack(uri: Uri) {
        // cacheTrack is private: it is what the preloader's executor runs for each upcoming track.
        val generation = QueuePreloader::class.java.getDeclaredField("generation").apply { isAccessible = true }
            .get(QueuePreloader) as java.util.concurrent.atomic.AtomicInteger
        QueuePreloader::class.java
            .getDeclaredMethod("cacheTrack", Context::class.java, Uri::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(QueuePreloader, context, uri, generation.get())
    }

    // --- Glide ---

    @Test
    fun glide_doesNotLogAFailedCoverLoadWithItsAddress() {
        val failed = AtomicBoolean(false)
        val view = ImageView(ContextThemeWrapper(context, R.style.AppTheme)).apply { layout(0, 0, 200, 200) }
        CustomGlideRequest.Builder.from(context, "cover-missing", CustomGlideRequest.ResourceType.Album)
            .build()
            .listener(object : RequestListener<Drawable> {
                override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                    failed.set(true)
                    return false
                }

                override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: GlideDataSource, isFirstResource: Boolean) = false
            })
            .into(view)
        awaitUntil("the cover load to fail") { failed.get() }
        // Glide logs after the listeners and before the next request: let the request finish.
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("Harness check: the cover address must have reached the server", secrets.isNotEmpty())
        assertNoGlideLoadFailedLine()
        assertNothingLeaked("Glide, failed cover load")
    }

    // --- failures that carry a Glide exception (its message names the model) ---

    @Test
    fun artworkLoader_failureCarriesNeitherTheAddressNorGlidesMessage() {
        // A refused cover (404), and a cover Glide fetches but cannot decode: the exception of the
        // second one names the request's key, which holds the cover address.
        for (id in listOf("cover-missing", "cover-garbage")) {
            val failure = awaitFailure(SyncBitmapLoader(context).loadBitmap(AlbumArtContentProvider.contentUri(id)))

            assertTrue("Harness check: the cover address must have reached the server", secrets.isNotEmpty())
            assertNoSecrets("the artwork loader's failure ($id)", chainText(failure))
        }
        assertNothingLeaked("the artwork loader")
    }

    @Test
    fun radioCoverDownload_logsNothingOfTheAddress() {
        RadioCoverArtDownloader.downloadCoverArt("station-1", "cover-missing")
        awaitUntil("the radio cover download to log its failure") {
            ShadowLog.getLogs().any { it.tag == "RadioCoverArtDownloader" }
        }

        assertTrue("Harness check: the cover address must have reached the server", secrets.isNotEmpty())
        assertNothingLeaked("the radio cover download")
    }

    // --- helpers ---

    private fun assertLogged(tag: String, what: String) {
        assertTrue("Harness check: $what must be logged under $tag", ShadowLog.getLogs().any { it.tag == tag })
    }

    private fun assertNoGlideLoadFailedLine() {
        val lines = ShadowLog.getLogs().filter { it.tag == "Glide" && it.msg.orEmpty().startsWith("Load failed for") }
        assertEquals("Glide must not log a failed load (it names the cover address): ${lines.size} line(s) logged at level ${lines.map { it.type }}", 0, lines.size)
    }

    private fun assertNothingLeaked(sink: String) {
        assertTrue("Harness check: the server must have received credentials", secrets.isNotEmpty())
        val leaks = ShadowLog.getLogs().mapNotNull { item ->
            val kinds = leakKinds(item.msg.orEmpty() + "\n" + (item.throwable?.let { chainText(it) } ?: ""))
            if (kinds.isEmpty()) null else "${item.tag}: ${kinds.joinToString()}"
        }
        assertTrue("$sink: the device log holds ${leaks.size} line(s) with a stream or cover address: $leaks", leaks.isEmpty())
    }

    private fun assertNoSecrets(sink: String, text: String) {
        val kinds = leakKinds(text)
        assertTrue("$sink: it holds ${kinds.joinToString()}", kinds.isEmpty())
    }

    /** What in [text] belongs to the address: a credential value, or the server's host and port. */
    private fun leakKinds(text: String): List<String> = buildList {
        if (secrets.any { text.contains(it) }) add("a credential")
        if (text.contains("127.0.0.1:${mock.port}")) add("the server address")
        if (text.contains("/rest/")) add("a request path")
    }

    /** The message and the cause chain of [failure], the way a log prints it. */
    private fun chainText(failure: Throwable): String = Log.getStackTraceString(failure)

    private fun awaitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        assertTrue("Timed out waiting for $what", condition())
    }

    private fun awaitFailure(future: java.util.concurrent.Future<*>): Throwable {
        awaitUntil("the artwork load to end") { future.isDone }
        return try {
            future.get(1, TimeUnit.SECONDS)
            throw AssertionError("Harness check: the artwork load was meant to fail")
        } catch (e: ExecutionException) {
            e.cause ?: e
        } catch (e: TimeoutException) {
            throw AssertionError("The artwork load did not end")
        }
    }

    private fun downloadUtilField(name: String) = DownloadUtil::class.java.getDeclaredField(name).apply { isAccessible = true }

    /** DownloadUtil keeps its caches in statics, and Robolectric gives every test a new app folder: release them. */
    private fun resetDownloadUtil() {
        (downloadUtilField("downloadManager").get(null) as DownloadManager?)?.let { runCatching { it.release() } }
        (downloadUtilField("streamingCache").get(null) as SimpleCache?)?.let { runCatching { it.release() } }
        (downloadUtilField("downloadCache").get(null) as androidx.media3.datasource.cache.Cache?)?.let { runCatching { it.release() } }
        (downloadUtilField("databaseProvider").get(null) as StandaloneDatabaseProvider?)?.let { runCatching { it.close() } }
        for (name in listOf(
            "dataSourceFactory", "httpDataSourceFactory", "databaseProvider", "streamingCacheDirectory", "downloadDirectory",
            "downloadCache", "streamingCache", "downloadManager", "downloaderManager", "downloadNotificationHelper",
        )) {
            downloadUtilField(name).set(null, null)
        }
    }

    private companion object {
        val AUDIO = ByteArray(64) { (it * 7).toByte() }
    }
}
