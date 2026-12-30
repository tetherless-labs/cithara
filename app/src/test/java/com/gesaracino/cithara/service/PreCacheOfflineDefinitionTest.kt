@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)
@file:OptIn(UnstableApi::class)

package com.gesaracino.cithara.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.testutil.network.AppClientHarness
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.StreamingCacheKeyFactory
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import mockwebserver3.MockResponse
import mockwebserver3.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * BS-001-011, "everywhere by the same definition": the pre-cache of the next songs keeps what it has cached of a song
 * when the app is offline at the time the download of it breaks.
 */
@RunWith(AndroidJUnit4::class)
class PreCacheOfflineDefinitionTest {
    @get:Rule(order = 0)
    val specification = SpecificationRule()

    @get:Rule(order = 1)
    val app = AppClientHarness()

    private val context: Context get() = App.getContext()
    private val manager get() = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var lostNetwork: NetworkInfo? = null

    /** How often the cache got a part of the song. */
    private val added = AtomicInteger()

    @Before
    fun setUp() {
        resetDownloadUtil()
        App.getInstance().preferences.edit()
            .putString("precache_tracks_count", "1")
            .putString("streaming_cache_size", "256")
            .putBoolean("precache_wifi_only", false)
            .commit()
    }

    @After
    fun tearDown() {
        QueuePreloader.cancel()
        awaitPreCache()
        lostNetwork?.let { shadowOf(manager).setActiveNetworkInfo(it) }
        App.getInstance().preferences.edit()
            .remove("precache_tracks_count").remove("streaming_cache_size").remove("precache_wifi_only")
            .commit()
        resetDownloadUtil()
    }

    @Test
    fun theStartOfASongIsKeptWhenThePhoneLosesItsNetwork() {
        val kept = preCacheThatBreaks {
            lostNetwork = manager.activeNetworkInfo
            shadowOf(manager).setActiveNetworkInfo(null)
            assertNull(NetworkGraph.connectivitySnapshot())
        }

        assertTrue("the cached start of the song is kept", kept)
    }

    @Test
    @KnownDeviation("BS-001-011", "the pre-cache removed the cached start of the next song as if the app were online")
    fun theStartOfASongIsKeptWhenTheServerIsNotReachable() {
        // Another request has just found that no connection can be made.
        val kept = preCacheThatBreaks { NetworkGraph.serverReachability.recordUnreachable(FailureCause.CONNECT_REFUSED) }

        assertTrue("the app counts as offline", app.isOffline)
        assertTrue("the app is offline, and the pre-cache removed the cached start of the next song as if the app were online", kept)
    }

    /**
     * Pre-caches the next song from a server that breaks off halfway, after [beforeTheBreak]. Gives whether the part that
     * had arrived is still in the streaming cache afterwards.
     */
    private fun preCacheThatBreaks(beforeTheBreak: () -> Unit): Boolean {
        val requests = AtomicInteger()
        app.answer = {
            requests.incrementAndGet()
            beforeTheBreak()
            // In chunks: the length of the song stays unknown, and the client sees that the answer broke off.
            MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg")
                .chunkedBody(Buffer().write(ByteArray(256 * 1024) { 7 }), 1024)
                .socketPolicy(SocketPolicy.DisconnectDuringResponseBody)
                .build()
        }
        val next = Uri.parse("${app.address}/rest/stream?id=next")
        val cache = DownloadUtil.getStreamingCacheForPreload(context)
        val key = StreamingCacheKeyFactory().buildCacheKey(DataSpec.Builder().setUri(next).build())
        cache.addListener(
            key,
            object : Cache.Listener {
                override fun onSpanAdded(cache: Cache, span: CacheSpan) {
                    added.incrementAndGet()
                }

                override fun onSpanRemoved(cache: Cache, span: CacheSpan) = Unit
                override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) = Unit
            },
        )

        QueuePreloader.preload(context, Queue(listOf(song("current", Uri.parse("${app.address}/rest/stream?id=current")), song("next", next))))
        awaitPreCache()

        assertEquals("the next song was asked for", 1, requests.get())
        assertTrue("part of the song had reached the cache", added.get() > 0)
        return cache.getCachedSpans(key).isNotEmpty()
    }

    private fun song(id: String, uri: Uri) = MediaItem.Builder().setMediaId(id).setUri(uri).build()

    /** A player that only has a queue, at its first song. */
    private class Queue(private val items: List<MediaItem>) : SimpleBasePlayer(Looper.getMainLooper()) {
        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(items.map { MediaItemData.Builder(it.mediaId).setMediaItem(it).build() })
            .setCurrentMediaItemIndex(0)
            .build()

        override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()
    }

    /** The pre-cache works on one thread of its own: a task queued behind it runs when it has ended. */
    private fun awaitPreCache() {
        val executor = QueuePreloader::class.java.getDeclaredField("executor").apply { isAccessible = true }
            .get(null) as ExecutorService
        executor.submit {}.get(30, TimeUnit.SECONDS)
    }

    private fun downloadUtilField(name: String) = DownloadUtil::class.java.getDeclaredField(name).apply { isAccessible = true }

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
}
