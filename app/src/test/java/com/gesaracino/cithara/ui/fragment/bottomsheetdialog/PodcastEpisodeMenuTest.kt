@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.ui.fragment.bottomsheetdialog

import android.app.Application
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import android.view.View.MeasureSpec
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.R
import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.service.DownloadHarness
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.media.FolderDocumentsProvider
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.ui.adapter.PodcastEpisodeAdapter
import com.gesaracino.cithara.ui.fragment.RealScreenTest
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.DownloadIds
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.ExternalAudioReader
import com.gesaracino.cithara.util.Preferences
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/**
 * BS-000-607: the menu of a podcast episode, on the app's real activity, with the app's storage and with a chosen
 * folder. "Download" saves the episode as a song is saved and "Remove" takes its place; "Remove" deletes the copy. An
 * episode that is on the phone offers "Remove" whatever the server says about its own download.
 */
@OptIn(UnstableApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
class PodcastEpisodeMenuTest(private val storage: String) : RealScreenTest() {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @get:Rule
    val specification = SpecificationRule()

    private val process = DownloadHarness()
    private val audio = ByteArray(4_096) { (it * 31 + 7).toByte() }.also { "ID3".toByteArray().copyInto(it) }
    private val inFolder get() = storage == "chosen folder"
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    private val episode = PodcastEpisode(
        id = "episode-1", streamId = "stream-1", channelId = "channel-1", title = "Episode One", artist = "Host",
        album = "Channel One", duration = 100, suffix = "mp3", contentType = "audio/mpeg", status = "completed",
    )

    private var installTimeBefore: Long? = null

    private fun packageInfo() = shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName)

    @Before
    fun storageAndServer() {
        // The Play edition counts its trial from the install time, which Robolectric leaves at 0, so it would refuse the
        // download: the app is installed now.
        installTimeBefore = packageInfo().firstInstallTime
        packageInfo().firstInstallTime = System.currentTimeMillis()
        // What an earlier test of this process built for its downloads is gone.
        process.processRestart()
        server.otherwise = { operation ->
            if (operation == "download" || operation == "stream") {
                MockResponse.Builder().addHeader("Content-Type", "audio/mpeg").body(Buffer().write(audio)).build()
            } else {
                null
            }
        }
        if (inFolder) {
            WorkManagerTestInitHelper.initializeTestWorkManager(
                context, androidx.work.Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
            )
            FolderDocumentsProvider.folder = temporaryFolder.newFolder("download-folder")
            Robolectric.setupContentProvider(FolderDocumentsProvider::class.java, FolderDocumentsProvider.AUTHORITY)
            Preferences.setDownloadDirectoryUri(
                DocumentsContract.buildTreeDocumentUri(FolderDocumentsProvider.AUTHORITY, FolderDocumentsProvider.ROOT_ID)
                    .toString(),
            )
            ExternalAudioReader.refreshCacheAsync()
        }
        start()
    }

    @After
    fun noCopies() {
        if (inFolder) {
            WorkManager.getInstance(context).cancelAllWork().result.get()
            Preferences.setDownloadDirectoryUri(null)
            ExternalAudioReader.refreshCacheAsync()
        }
        runBlocking(Dispatchers.IO) { LibraryGraph.database.downloadDao().deleteAll() }
        process.processRestart()
        installTimeBefore?.let { packageInfo().firstInstallTime = it }
    }

    @Test
    fun anEpisodeThatTheServerDoesNotHaveReadyOffersNeither() {
        for (status in listOf("new", "downloading", "error", "skipped")) {
            val menu = open(episodeWith(status))
            assertEquals("$status: Download and Remove", false to false, offered(menu))
            close(menu)
        }
    }

    @Test
    fun downloadSavesTheEpisodeAndRemoveTakesItsPlaceAndRemoveDeletesTheCopy() {
        val first = open(episode)
        assertEquals("not on the phone: Download and Remove", true to false, offered(first))

        first.requireView().findViewById<View>(R.id.download_text_view).performClick()
        until("the episode is saved") { saved() }
        val row = rows().single()
        assertEquals("saved under its stream id", "stream-1", row.id)
        assertEquals("as an episode", Constants.MEDIA_TYPE_PODCAST, row.type)
        assertEquals("under its channel", "Channel One", row.album)

        val second = open(episode)
        assertEquals("on the phone: Download and Remove", false to true, offered(second))

        second.requireView().findViewById<View>(R.id.remove_text_view).performClick()
        until("the copy is gone") { rows().isEmpty() && !onThePhone() }

        assertEquals("removed: Download and Remove", true to false, offered(open(episode)))
    }

    @Test
    @KnownDeviation(
        "BS-000-607",
        "(app storage|chosen folder): statuses of an episode on the phone without Remove " +
            "expected:<\\[\\]> but was:<\\[new, downloading, error, skipped\\]>",
    )
    fun anEpisodeOnThePhoneOffersRemoveWhateverTheServerSays() {
        saveTheEpisode()

        val without = NOT_READY.filter { status ->
            val menu = open(episodeWith(status))
            val (download, remove) = offered(menu)
            close(menu)
            assertEquals("$status: Download of an episode on the phone", false, download)
            !remove
        }
        assertEquals("$storage: statuses of an episode on the phone without Remove", emptyList<String>(), without)
    }

    /** The menu is opened from the episode's row, in the list of all episodes. */
    @Test
    @KnownDeviation(
        "BS-000-607",
        "(app storage|chosen folder): statuses of an episode on the phone whose menu cannot be opened " +
            "expected:<\\[\\]> but was:<\\[new, downloading, error, skipped\\]>",
    )
    fun theMenuOfAnEpisodeOnThePhoneOpensFromItsRowWhateverTheServerSays() {
        saveTheEpisode()
        assertEquals("ready on the server: the row opens the menu", true, rowOpensTheMenu(episode))

        val closed = NOT_READY.filterNot { rowOpensTheMenu(episodeWith(it)) }

        assertEquals("$storage: statuses of an episode on the phone whose menu cannot be opened", emptyList<String>(), closed)
    }

    private fun saveTheEpisode() {
        val menu = open(episode)
        menu.requireView().findViewById<View>(R.id.download_text_view).performClick()
        until("the episode is saved") { saved() }
        val again = open(episode)
        assertEquals("on the phone: Download and Remove", false to true, offered(again))
        close(again)
    }

    /** Whether the row of the episode, by its menu button or a long press, asks for the menu. */
    private fun rowOpensTheMenu(of: PodcastEpisode): Boolean {
        var asked = false
        val row = rowOf(of, object : ClickCallback {
            override fun onPodcastEpisodeLongClick(bundle: Bundle) {
                asked = true
            }
        })
        val button = row.findViewById<View>(R.id.podcast_more_button)
        if (button.visibility == View.VISIBLE) button.performClick() else row.performLongClick()
        return asked
    }

    /** The row's play button and a tap on the row both play it. */
    @Test
    @KnownDeviation(
        "BS-000-607",
        "(app storage|chosen folder): statuses of an episode on the phone whose row does not play it " +
            "expected:<\\[\\]> but was:<\\[new, downloading, error, skipped\\]>",
    )
    fun anEpisodeOnThePhonePlaysFromItsRowWhateverTheServerSays() {
        saveTheEpisode()
        assertEquals("ready on the server: the play button and the row play it", BOTH_PLAY, playedFromItsRow(episode))

        val silent = NOT_READY.filter { playedFromItsRow(episodeWith(it)) != BOTH_PLAY }

        assertEquals("$storage: statuses of an episode on the phone whose row does not play it", emptyList<String>(), silent)
    }

    /** What the click callback is asked to play, after the row's play button and after a tap on the row. */
    private fun playedFromItsRow(of: PodcastEpisode): List<String?> {
        val asked = mutableListOf<String?>()
        val row = rowOf(of, object : ClickCallback {
            override fun onPodcastEpisodeClick(bundle: Bundle) {
                @Suppress("DEPRECATION")
                asked += bundle.getParcelable<PodcastEpisode>(Constants.PODCAST_OBJECT)?.streamId
            }
        })
        val button = row.findViewById<View>(R.id.podcast_play_button)
        // A disabled button still answers performClick, which a finger cannot do.
        if (button.isShown(row) && button.isEnabled) button.performClick()
        row.performClick()
        return asked
    }

    private fun View.isShown(row: View): Boolean = generateSequence(this) { if (it === row) null else it.parent as? View }
        .all { it.visibility == View.VISIBLE }

    /** The episode's row in the list of all episodes, as a screen lays it out. */
    private fun rowOf(of: PodcastEpisode, callback: ClickCallback): View {
        val adapter = PodcastEpisodeAdapter(callback)
        adapter.setItems(listOf(of))
        adapter.sort(Constants.PODCAST_FILTER_BY_ALL)
        val list = RecyclerView(activity)
        list.layoutManager = LinearLayoutManager(activity)
        list.adapter = adapter
        list.measure(
            MeasureSpec.makeMeasureSpec(1_080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1_920, MeasureSpec.EXACTLY),
        )
        list.layout(0, 0, 1_080, 1_920)
        return checkNotNull(list.findViewHolderForAdapterPosition(0)) { "no row" }.itemView
    }

    private fun episodeWith(status: String) = PodcastEpisode(
        id = episode.id, streamId = episode.streamId, title = episode.title, artist = episode.artist,
        album = episode.album, status = status,
    )

    private fun open(of: PodcastEpisode): PodcastEpisodeBottomSheetDialog {
        val menu = PodcastEpisodeBottomSheetDialog()
        menu.arguments = Bundle().apply { putParcelable(Constants.PODCAST_OBJECT, of) }
        menu.show(activity.supportFragmentManager, "episode")
        idle()
        return menu
    }

    private fun close(menu: PodcastEpisodeBottomSheetDialog) {
        menu.dismiss()
        idle()
    }

    /** Whether the menu offers Download, and whether it offers Remove. */
    private fun offered(menu: PodcastEpisodeBottomSheetDialog): Pair<Boolean, Boolean> {
        val view = menu.requireView()
        return (view.findViewById<View>(R.id.download_text_view).visibility == View.VISIBLE) to
            (view.findViewById<View>(R.id.remove_text_view).visibility == View.VISIBLE)
    }

    private fun rows() = runBlocking(Dispatchers.IO) { LibraryGraph.database.downloadDao().getEveryRowSync(subsonic.serverId) }

    private fun onThePhone() = if (inFolder) {
        ExternalAudioReader.getUri(episode) != null
    } else {
        DownloadUtil.getDownloadTracker(context).isDownloaded("stream-1")
    }

    private fun saved(): Boolean {
        if (!inFolder) {
            val manager = DownloadUtil.getDownloadManager(context)
            val state = manager.downloadIndex.getDownload(DownloadIds.requestId(subsonic.serverId, "stream-1"))?.state
            if (state != Download.STATE_COMPLETED) return false
        }
        return rows().any { it.downloadState == 1 } && onThePhone()
    }

    /** Runs the main thread and hands the download service's work to its manager, as the service would, until [done]. */
    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (true) {
            idle()
            if (!inFolder) {
                val manager = DownloadUtil.getDownloadManager(context)
                manager.resumeDownloads()
                generateSequence { shadowOf(context).nextStartedService }.forEach { intent ->
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra<DownloadRequest>("download_request")?.let { manager.addDownload(it) }
                    intent.getStringExtra("content_id")?.takeIf { intent.action?.endsWith("REMOVE_DOWNLOAD") == true }
                        ?.let { manager.removeDownload(it) }
                }
                idle()
            }
            if (done()) return
            check(System.nanoTime() < end) { "timed out: $what" }
            Thread.sleep(10)
        }
    }

    companion object {
        /** What the server may say about its own download of an episode, short of "completed". */
        private val NOT_READY = listOf("new", "downloading", "error", "skipped")

        private val BOTH_PLAY = listOf<String?>("stream-1", "stream-1")

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun storages() = listOf(arrayOf("app storage"), arrayOf("chosen folder"))
    }
}
