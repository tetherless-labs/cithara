package com.gesaracino.cithara.service

import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download as MediaDownload
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.WritableDownloadIndex
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.util.DownloadIds
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * OUX-3.02: a song downloaded after it was queued gets the address of its copy on the phone before it becomes the
 * current item, with no network.
 *
 * The real media service, through a [MediaController]: queue [A, B, C] with stream addresses, then B becomes a
 * completed download (the Room row and Media3's index, as a finished download leaves them) while the app goes offline
 * (the server is marked unreachable, which `OfflineMode` reports). The service's re-map then replaces B's address with
 * the download address, and only B's. The queue is not prepared and the server does not exist (the addresses point at a
 * closed port), so nothing plays: that B then plays from the download cache is the device check of the task, not
 * this test's (it needs the audio bytes in the download cache).
 *
 * Opt-out of the e2e suite: it needs no server. Run it on the test AVD:
 * `ANDROID_SERIAL=emulator-5560 ./gradlew connectedFullDebugAndroidTest
 *  -Pandroid.testInstrumentationRunnerArguments.class=com.gesaracino.cithara.service.DownloadedQueueItemOfflineTest`
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class DownloadedQueueItemOfflineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val serverId = "oux-302-" + UUID.randomUUID().toString().take(8)
    private val downloadUri = "http://127.0.0.1:9/rest/download?id=B&oux=302"

    private var previousServerId: String? = null
    private var controller: MediaController? = null

    @Before
    fun setUp() {
        previousServerId = Preferences.getServerId()
        Preferences.setServerId(serverId)
        val token = SessionToken(context, ComponentName(context, MediaService::class.java))
        controller = MediaController.Builder(context, token)
            .setApplicationLooper(Looper.getMainLooper())
            .buildAsync()
            .get(15, TimeUnit.SECONDS)
        onMain { controller!!.clearMediaItems() }
    }

    @After
    fun tearDown() {
        NetworkGraph.serverReachability.recordReachable()
        runCatching { (DownloadUtil.getDownloadManager(context).downloadIndex as WritableDownloadIndex).removeDownload(DownloadIds.requestId(serverId, "B")) }
        runCatching { AppDatabase.getInstance().downloadDao().delete(serverId, "B") }
        onMain {
            controller?.clearMediaItems()
            controller?.release()
        }
        Preferences.setServerId(previousServerId)
    }

    @Test
    fun aSongDownloadedAfterItWasQueuedGetsItsDownloadAddressWhenTheAppGoesOffline() {
        queueAbc()
        becomeDownloaded("B")

        NetworkGraph.serverReachability.recordUnreachable()
        assertTrue("Harness check: the app must be offline", NetworkGraph.offlineMode.current())

        awaitAddress(1, downloadUri)
        assertUntouched()
    }

    @Test
    fun aSongDownloadedAfterItWasQueuedGetsItsDownloadAddressWhenItsDownloadCompletes() {
        queueAbc()
        becomeDownloaded("B")

        // What DownloaderManager.updateRequestDownload does once the row says completed.
        QueueRemapSignals.downloadCompleted(serverId)

        awaitAddress(1, downloadUri)
        assertUntouched()
    }

    /**
     * P3-A-01: the current song is a completed download queued with its stream address and is asked to play offline.
     * Its stream fails (nothing listens), and the service gives it the address of its copy and prepares it again,
     * instead of parking the player; the queue's position is kept and the player still wants to play. (Whether the
     * copy then plays needs its audio bytes: the device check.)
     */
    @Test
    fun aDownloadedCurrentSongThatFailsOfflineGetsItsDownloadAddress() {
        onMain { controller!!.setMediaItems(listOf(item("A"), item("B"), item("C")), 1, 0L) }
        awaitUntil("the queue of three") { addresses().size == 3 }
        becomeDownloaded("B")
        NetworkGraph.serverReachability.recordUnreachable()
        assertTrue("Harness check: the app must be offline", NetworkGraph.offlineMode.current())

        onMain {
            controller!!.prepare()
            controller!!.play()
        }

        awaitAddress(1, downloadUri)
        assertEquals(1, onMain { controller!!.currentMediaItemIndex })
        assertTrue("the player must still want to play", onMain { controller!!.playWhenReady })
    }

    private fun streamAddress(id: String) = "http://127.0.0.1:9/rest/stream?id=$id&maxBitRate=0&format=raw&oux=302"

    private fun item(id: String): MediaItem {
        val extras = Bundle().apply {
            putString("id", id)
            putString("title", "Song $id")
            putString("artist", "Artist")
            putString("album", "Album")
        }
        val uri = Uri.parse(streamAddress(id))
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Song $id").setExtras(extras).build())
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).setExtras(extras).build())
            .setUri(uri)
            .setMimeType(MimeTypes.BASE_TYPE_AUDIO)
            .build()
    }

    private fun queueAbc() {
        onMain { controller!!.setMediaItems(listOf(item("A"), item("B"), item("C")), 0, 0L) }
        awaitUntil("the queue of three") { addresses() == listOf(streamAddress("A"), streamAddress("B"), streamAddress("C")) }
    }

    /** The row and Media3's index of a finished download of [id] on the test server. */
    private fun becomeDownloaded(id: String) {
        val row = Download(id, null, null, 1, downloadUri, serverId).apply {
            title = "Song $id"
            artist = "Artist"
            album = "Album"
        }
        AppDatabase.getInstance().downloadDao().insert(row)
        val now = System.currentTimeMillis()
        val request = DownloadRequest.Builder(DownloadIds.requestId(serverId, id), Uri.parse(downloadUri)).build()
        val completed = MediaDownload(request, MediaDownload.STATE_COMPLETED, now, now, 1000L, MediaDownload.STOP_REASON_NONE, MediaDownload.FAILURE_REASON_NONE)
        (DownloadUtil.getDownloadManager(context).downloadIndex as WritableDownloadIndex).putDownload(completed)
    }

    private fun addresses(): List<String?> = onMain {
        (0 until controller!!.mediaItemCount).map { controller!!.getMediaItemAt(it).requestMetadata.mediaUri?.toString() }
    }

    private fun awaitAddress(index: Int, expected: String) =
        awaitUntil("item $index with its download address") { addresses().getOrNull(index) == expected }

    /** Only B was replaced: A is still the current item with its address, C keeps its own. */
    private fun assertUntouched() {
        val now = addresses()
        assertEquals(streamAddress("A"), now[0])
        assertEquals(streamAddress("C"), now[2])
        assertEquals(0, onMain { controller!!.currentMediaItemIndex })
    }

    private fun awaitUntil(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError("Timed out waiting for $what; addresses: ${addresses().map { it?.substringAfter("rest/")?.substringBefore('&') }}")
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }
}
