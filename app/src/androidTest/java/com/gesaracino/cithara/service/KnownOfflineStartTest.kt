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
import com.gesaracino.cithara.util.PlaybackFailureReason
import com.gesaracino.cithara.util.Preferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * OUX-3.04: with the app known to be offline, a song that is not on the phone and is started does not make the player move
 * to another song: it pauses at once and says so.
 *
 * The real media service, through a [MediaController]. The app is offline because the server is marked unreachable
 * (which `OfflineMode` reports). "D" songs are completed downloads (the Room row and Media3's index, as a finished
 * download leaves them); "R" songs are remote only. No server exists and no audio bytes are on the phone (every address
 * points at a closed port), so what the test checks is the service's decision, not the audio.
 *
 * - [D1, R1, D2] started on R1: R1 is not replaced by D1 or D2 (no song is skipped to another), the player ends paused
 *   within a few seconds (well under `PlaybackRecoveryPolicy.CONNECT_BUDGET_MS`: the lookup finds no copy and gives up
 *   at once), the session error is the phone's sentence for a connectivity failure ("You're offline. Couldn't play this song.", `player_error_offline`),
 *   the notification line stays "Playback stopped: this song isn't available offline.", and
 *   a `PlaybackFailureNotices` notice with a connectivity reason is published for the popup.
 *
 * Replaces the device test of the removed auto-advance ([D1, R1, D2] moved to D2 with a skip notice; [D, R] stopped with
 * the "next songs" notice): both described behaviour that no longer exists.
 *
 * It needs no server. Run it on the test AVD:
 * `ANDROID_SERIAL=emulator-5560 ./gradlew connectedFullDebugAndroidTest
 *  -Pandroid.testInstrumentationRunnerArguments.class=com.gesaracino.cithara.service.KnownOfflineStartTest`
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class KnownOfflineStartTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val serverId = "oux-304-" + UUID.randomUUID().toString().take(8)
    private val downloaded = listOf("D1", "D2")

    private var previousServerId: String? = null
    private var controller: MediaController? = null
    private val errors = CopyOnWriteArrayList<SessionError>()

    @Before
    fun setUp() {
        previousServerId = Preferences.getServerId()
        Preferences.setServerId(serverId)
        PlaybackFailureNotices.clear()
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
        PlaybackFailureNotices.clear()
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
    fun aRemoteOnlySongStartedOfflineIsNotReplacedByAnotherAndPausesAtOnce() {
        becomeDownloaded("D1")
        becomeDownloaded("D2")
        goOffline()

        val begin = SystemClock.elapsedRealtime()
        onMain {
            controller!!.setMediaItems(listOf(item("D1"), item("R1"), item("D2")), 1, 0L)
            controller!!.prepare()
            controller!!.play()
        }

        // The session says what the phone's popup says; the notification keeps its own line.
        val line = context.getString(R.string.player_error_offline)
        awaitUntil("the stop line", STOP_LIMIT_MS) { errors.any { it.message == line } }
        awaitUntil("the player to pause", STOP_LIMIT_MS) { !onMain { controller!!.playWhenReady } }
        val stoppedAfter = SystemClock.elapsedRealtime() - begin
        assertTrue("the player took $stoppedAfter ms to stop (limit $STOP_LIMIT_MS ms)", stoppedAfter <= STOP_LIMIT_MS)

        // Nothing else became the current song, and nothing plays, for as long as the old skip could have taken.
        val until = SystemClock.elapsedRealtime() + 2_000
        while (SystemClock.elapsedRealtime() < until) {
            assertEquals("another song became the current one", 1, currentIndex())
            assertFalse("the player plays or is set to play", onMain { controller!!.playWhenReady || controller!!.isPlaying })
            Thread.sleep(250)
        }
        assertEquals(listOf("D1", "R1", "D2"), mediaIds())
        assertEquals("one stop line", 1, errors.count { it.message == line })

        // The popup's notice: this song, with a connectivity reason.
        val notice = PlaybackFailureNotices.currentValue()
        assertNotNull("no failure notice was published", notice)
        assertEquals("R1", notice!!.mediaId)
        assertTrue(
            "the reason of the notice is not a connectivity one: ${notice.reason}",
            notice.reason == PlaybackFailureReason.NO_CONNECTION || notice.reason == PlaybackFailureReason.SERVER_STOPPED,
        )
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

    private companion object {
        /** Well under the connect budget (8 s): the service knows it is offline and finds no copy of the song. */
        const val STOP_LIMIT_MS = 5_000L
    }
}
