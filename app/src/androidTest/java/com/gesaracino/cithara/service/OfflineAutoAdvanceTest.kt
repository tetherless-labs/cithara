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
import androidx.media3.session.SessionError
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.util.DownloadIds
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * OUX-3.04: offline, a song that cannot play is passed over, and when nothing playable is left the player pauses once
 * and says so.
 *
 * The real media service, through a [MediaController]. The app is offline because the server is marked unreachable
 * (which `OfflineMode` reports). "D" songs are completed downloads (the Room row and Media3's index, as a finished
 * download leaves them); "R" songs are remote only. No server exists and no audio bytes are on the phone (every address
 * points at a closed port), so a "D" song counts as playable offline but cannot really sound: what the test checks is
 * the service's decision, not the audio.
 *
 * - [D1, R1, D2] starting on R1: R1 fails, the player moves to D2 and the controller gets one skip notice.
 * - [D, R] starting on D: D fails to load (no bytes), the next song cannot play offline, so the player pauses once and
 *   the controller gets the one "Playback stopped" error.
 *
 * "A downloaded song plays to its end" needs real audio in the download cache, so it is a device check of the task, not
 * asserted here. The two-second skip is not asserted either: ExoPlayer retries a failed load a few times before it
 * raises the error, so the wait depends on the load policy; the test allows 15 s.
 *
 * It needs no server. Run it on the test AVD:
 * `ANDROID_SERIAL=emulator-5560 ./gradlew connectedFullDebugAndroidTest
 *  -Pandroid.testInstrumentationRunnerArguments.class=com.gesaracino.cithara.service.OfflineAutoAdvanceTest`
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class OfflineAutoAdvanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val serverId = "oux-304-" + UUID.randomUUID().toString().take(8)
    private val downloaded = listOf("D", "D1", "D2")

    private var previousServerId: String? = null
    private var controller: MediaController? = null
    private val errors = CopyOnWriteArrayList<SessionError>()

    @Before
    fun setUp() {
        previousServerId = Preferences.getServerId()
        Preferences.setServerId(serverId)
        val token = SessionToken(context, ComponentName(context, MediaService::class.java))
        controller = MediaController.Builder(context, token)
            .setApplicationLooper(Looper.getMainLooper())
            .setListener(object : MediaController.Listener {
                override fun onError(controller: MediaController, sessionError: SessionError) {
                    errors.add(sessionError)
                }
            })
            .buildAsync()
            .get(15, TimeUnit.SECONDS)
        onMain {
            controller!!.pause()
            controller!!.clearMediaItems()
        }
    }

    @After
    fun tearDown() {
        NetworkGraph.serverReachability.recordReachable()
        for (id in downloaded) {
            runCatching { (DownloadUtil.getDownloadManager(context).downloadIndex as WritableDownloadIndex).removeDownload(DownloadIds.requestId(serverId, id)) }
            runCatching { AppDatabase.getInstance().downloadDao().delete(serverId, id) }
        }
        onMain {
            controller?.pause()
            controller?.clearMediaItems()
            controller?.release()
        }
        Preferences.setServerId(previousServerId)
    }

    @Test
    fun anUnplayableSongIsPassedOverToTheNextPlayableOneWithOneNotice() {
        becomeDownloaded("D1")
        becomeDownloaded("D2")
        goOffline()

        onMain {
            controller!!.setMediaItems(listOf(item("D1"), item("R1"), item("D2")), 1, 0L)
            controller!!.prepare()
            controller!!.play()
        }

        awaitUntil("D2 to become the current item") { currentIndex() == 2 }
        val skipNotice = context.resources.getQuantityString(R.plurals.playback_skipped_offline, 1, 1)
        awaitUntil("the skip notice") { errors.any { it.message == skipNotice } }
        Thread.sleep(1_000) // a second notice, if one were sent, arrives about now
        assertEquals("one skip notice", 1, errors.count { it.message == skipNotice })
        assertEquals(listOf("D1", "R1", "D2"), mediaIds())
    }

    @Test
    fun whenNothingPlayableIsLeftPlaybackPausesOnceWithTheOfflineReason() {
        becomeDownloaded("D")
        goOffline()

        onMain {
            controller!!.setMediaItems(listOf(item("D"), item("R")), 0, 0L)
            controller!!.prepare()
            controller!!.play()
        }

        val stopped = context.getString(R.string.playback_stopped_offline)
        awaitUntil("the stop notice") { errors.any { it.message == stopped } }
        awaitUntil("the player to pause") { !onMain { controller!!.playWhenReady } }
        Thread.sleep(1_000)
        assertEquals("one stop notice", 1, errors.count { it.message == stopped })
        assertFalse("the player stays paused", onMain { controller!!.playWhenReady })
        assertEquals(listOf("D", "R"), mediaIds())
    }

    private fun goOffline() {
        NetworkGraph.serverReachability.recordUnreachable()
        assertTrue("Harness check: the app must be offline", NetworkGraph.offlineMode.current())
    }

    private fun downloadAddress(id: String) = "http://127.0.0.1:9/rest/download?id=$id&oux=304"

    private fun item(id: String): MediaItem {
        val extras = Bundle().apply {
            putString("id", id)
            putString("title", "Song $id")
            putString("artist", "Artist")
            putString("album", "Album")
        }
        val uri = Uri.parse("http://127.0.0.1:9/rest/stream?id=$id&maxBitRate=0&format=raw&oux=304")
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Song $id").setExtras(extras).build())
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).setExtras(extras).build())
            .setUri(uri)
            .setMimeType(MimeTypes.BASE_TYPE_AUDIO)
            .build()
    }

    /** The row and Media3's index of a finished download of [id] on the test server. */
    private fun becomeDownloaded(id: String) {
        val row = Download(id, null, null, 1, downloadAddress(id), serverId).apply {
            title = "Song $id"
            artist = "Artist"
            album = "Album"
        }
        AppDatabase.getInstance().downloadDao().insert(row)
        val now = System.currentTimeMillis()
        val request = DownloadRequest.Builder(DownloadIds.requestId(serverId, id), Uri.parse(downloadAddress(id))).build()
        val completed = MediaDownload(request, MediaDownload.STATE_COMPLETED, now, now, 1000L, MediaDownload.STOP_REASON_NONE, MediaDownload.FAILURE_REASON_NONE)
        (DownloadUtil.getDownloadManager(context).downloadIndex as WritableDownloadIndex).putDownload(completed)
    }

    private fun currentIndex(): Int = onMain { controller!!.currentMediaItemIndex }

    private fun mediaIds(): List<String> = onMain {
        (0 until controller!!.mediaItemCount).map { controller!!.getMediaItemAt(it).mediaId }
    }

    private fun awaitUntil(what: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError("Timed out waiting for $what; current=${currentIndex()}, errors=${errors.map { it.message }}")
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }
}
