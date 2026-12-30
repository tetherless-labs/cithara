@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.service

import android.provider.DocumentsContract
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.offline.Download
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.media.FolderDocumentsProvider
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.ExternalAudioReader
import com.gesaracino.cithara.util.FolderDownloads
import com.gesaracino.cithara.util.MappingUtil
import com.gesaracino.cithara.util.Preferences
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * A podcast episode saved on the phone, in the app's storage and in a chosen folder, the way the episode's menu starts
 * it: which operation reaches the server (BS-008-002), and that the copy plays with the server gone, from the channel
 * and from Downloads (BS-000-607).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class EpisodeDownloadTest {
    @get:Rule
    val specification = SpecificationRule()

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val x = DownloadHarness()
    private val host by lazy { x.host("host") }
    private lateinit var workManager: WorkManager

    private val episode = PodcastEpisode(
        id = "episode-1", streamId = "stream-1", channelId = "channel-1", title = "Episode One", artist = "Host",
        album = "Channel One", duration = 100, suffix = "mp3", contentType = "audio/mpeg", status = "completed",
    )

    @Before
    fun setUp() {
        OfflineModeState().establish(online = true)
        x.setUp()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            ApplicationProvider.getApplicationContext(),
            androidx.work.Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        workManager = WorkManager.getInstance(x.context)
        val entry = x.server("S", host.address)
        x.insert(entry)
        x.signIn(entry)
        x.run()
    }

    @After
    fun tearDown() {
        folderThreadSettled()
        workManager.cancelAllWork().result.get()
        x.tearDown()
        ExternalAudioReader.refreshCacheAsync()
        OfflineModeState().establish(online = true)
    }

    @Test
    @KnownDeviation("BS-008-002", "app storage: an episode is asked for with \"download\"")
    fun anEpisodeIsAskedForWithADocumentedOperationForTheAppsStorage() {
        downloadToTheApp()

        assertDocumentedOperation("app storage")
    }

    @Test
    @KnownDeviation("BS-008-002", "chosen folder: an episode is asked for with \"download\"")
    fun anEpisodeIsAskedForWithADocumentedOperationForAChosenFolder() {
        useFolder()
        downloadToTheFolder()

        assertDocumentedOperation("chosen folder")
    }

    @Test
    fun anEpisodeInTheAppsStoragePlaysWithTheServerGone() {
        downloadToTheApp()

        theServerIsGone()

        assertPlays("from its channel", MappingUtil.mapMediaItem(episode))
        assertPlays("from Downloads", MappingUtil.mapMediaItem(savedRow()))
    }

    @Test
    fun anEpisodeInAChosenFolderPlaysWithTheServerGone() {
        useFolder()
        downloadToTheFolder()
        x.until("the folder is read") { ExternalAudioReader.getUri(episode) != null }

        theServerIsGone()

        val fromChannel = MappingUtil.mapMediaItem(episode)
        assertEquals("the file in the folder", "content", fromChannel.localConfiguration!!.uri.scheme)
        assertPlays("from its channel", fromChannel)
        assertPlays("from Downloads", MappingUtil.mapMediaItem(savedRow()))
    }

    /** "Download" in the menu of an episode does this. */
    private fun download() =
        DownloadUtil.download(x.context, listOf(MappingUtil.episodeToChild(episode)!!), null, null)

    private fun downloadToTheApp() {
        download()
        x.until("the row of the episode") { x.rows("S").any { it.id == "stream-1" } }
        x.idle()
        x.awaitState("S", "stream-1", Download.STATE_COMPLETED)
        x.until("saved") { x.rows("S").any { it.id == "stream-1" && it.downloadState == 1 } }
    }

    private fun useFolder() {
        val chosen = temporaryFolder.newFolder("download-folder")
        FolderDocumentsProvider.folder = chosen
        Robolectric.setupContentProvider(FolderDocumentsProvider::class.java, FolderDocumentsProvider.AUTHORITY)
        Preferences.setDownloadDirectoryUri(
            DocumentsContract.buildTreeDocumentUri(FolderDocumentsProvider.AUTHORITY, FolderDocumentsProvider.ROOT_ID)
                .toString(),
        )
        ExternalAudioReader.refreshCacheAsync()
    }

    private fun downloadToTheFolder() {
        download()
        x.until("the folder work to end") {
            workManager.getWorkInfosForUniqueWork(FolderDownloads.uniqueName("S", "stream-1")).get()
                .let { works -> works.isNotEmpty() && works.all { it.state.isFinished } }
        }
        folderThreadSettled()
        x.until("saved") { x.rows("S").any { it.id == "stream-1" && it.downloadState == 1 } }
    }

    private fun folderThreadSettled() {
        val executor = FolderDownloads::class.java.getDeclaredField("executor").apply { isAccessible = true }.get(null)
        (executor as ExecutorService).submit {}.get(20, TimeUnit.SECONDS)
    }

    private fun assertDocumentedOperation(storage: String) {
        val sent = x.seen.filter { it.id == "stream-1" }
        assertEquals("$storage: the episode's stream id is asked for once", 1, sent.size)
        val operation = sent.single().operation
        assertTrue("$storage: an episode is asked for with \"$operation\"", operation == "stream")
    }

    /** The row the Downloads screen lists, under its channel's title, whatever is known of the podcast list. */
    private fun savedRow() = x.rows("S").single().also {
        assertEquals(Constants.MEDIA_TYPE_PODCAST, it.type)
        assertEquals("Channel One", it.album)
    }

    private fun theServerIsGone() {
        host.close()
        OfflineModeState().establish(online = false)
    }

    /** Reads [item] to its end through the player's data source. */
    private fun assertPlays(how: String, item: MediaItem) {
        val source = DownloadUtil.getCacheDataSourceFactory(x.context).createDataSource()
        val out = ByteArrayOutputStream()
        try {
            source.open(DataSpec(item.localConfiguration!!.uri))
            val buffer = ByteArray(8_192)
            while (true) {
                val read = source.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                out.write(buffer, 0, read)
            }
        } finally {
            source.close()
        }
        assertArrayEquals("$how: the saved bytes", x.content("host", "stream-1"), out.toByteArray())
    }
}
