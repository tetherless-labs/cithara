package com.gesaracino.cithara.service

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadCursor
import androidx.media3.exoplayer.offline.DownloadIndex
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.dao.DownloadDao
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.DownloadArtwork
import com.gesaracino.cithara.util.DownloadIds
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import com.gesaracino.cithara.model.Download as DownloadRow

/**
 * SCR-18, RT-30: when a download completes, the player-size cover of the song's cover-art id and of
 * its album's is requested (and so kept in Glide's disk cache under the key the player loads by).
 *
 * Through the real classes and a MockWebServer that records the `getCoverArt` requests it receives
 * (id and size only: a request line carries the test credentials and is never printed).
 */
@OptIn(ExperimentalOkHttpApi::class, UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class DownloadArtworkPrefetchTest {
    private class Seen(val id: String?, val size: String?)

    private val mock = MockWebServer()
    private val seen = CopyOnWriteArrayList<Seen>()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = SubsonicClientRule.DEFAULT_SERVER_ID
    private val dao: DownloadDao = mock(DownloadDao::class.java)
    private lateinit var database: MockedStatic<AppDatabase>
    private val realActiveServerSource = DownloadArtwork.activeServerSource
    private val realAlbumCoverSource = DownloadArtwork.albumCoverSource

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl
                if (url != null && url.encodedPath.endsWith("/getCoverArt")) {
                    seen += Seen(url.queryParameter("id"), url.queryParameter("size"))
                }
                return MockResponse.Builder().code(404).build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        Glide.tearDown()
        Preferences.setDataSavingMode(false)
        // ActiveServer's observer is bound to the preferences of the first test's Application: answer for it.
        DownloadArtwork.activeServerSource = { server }
        DownloadArtwork.albumCoverSource = { _, deliver -> deliver(null) }
    }

    @After
    fun tearDown() {
        DownloadArtwork.activeServerSource = realActiveServerSource
        DownloadArtwork.albumCoverSource = realAlbumCoverSource
        Preferences.setDataSavingMode(false)
        Glide.tearDown()
        mock.shutdown()
    }

    /** Waits (pumping the main looper) until the server has seen [count] cover requests. */
    private fun awaitRequests(count: Int) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (seen.size < count && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
    }

    /** Gives a request that was wrongly made the time to arrive. */
    private fun settle() {
        repeat(10) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(50)
        }
    }

    private fun song() = Child("song-1").apply {
        coverArtId = "mf-1"
        albumId = "al-1"
    }

    private val playerSize get() = Preferences.getPlayerImageSize().toString()

    @Test
    fun aCompletedDownloadRequestsThePlayerSizeCoverOfTheSongAndOfItsAlbum() {
        DownloadArtwork.albumCoverSource = { albumId, deliver ->
            assertEquals("al-1", albumId)
            deliver("al-1-cover")
        }

        DownloadArtwork.prefetch(context, server, song())
        awaitRequests(2)

        assertEquals(setOf("mf-1", "al-1-cover"), seen.map { it.id }.toSet())
        assertTrue("player size, not the list or page one", seen.all { it.size == playerSize })
    }

    @Test
    fun anAlbumCoverTheSameAsTheSongsIsRequestedOnce() {
        DownloadArtwork.albumCoverSource = { _, deliver -> deliver("mf-1") }

        DownloadArtwork.prefetch(context, server, song())
        awaitRequests(1)
        settle()

        assertEquals(listOf("mf-1"), seen.map { it.id })
    }

    @Test
    fun aSongWithNoCoverAndNoAlbumAsksNothing() {
        DownloadArtwork.prefetch(context, server, Child("song-2"))
        settle()

        assertEquals(0, seen.size)
    }

    @Test
    fun withDataSavingOnNothingIsRequested() {
        Preferences.setDataSavingMode(true)
        DownloadArtwork.albumCoverSource = { _, deliver -> deliver("al-1-cover") }

        DownloadArtwork.prefetch(context, server, song())
        settle()

        assertEquals("data saving: the covers are only read from the cache", 0, seen.size)
    }

    @Test
    fun aDownloadOfAnotherServerAsksNothing() {
        DownloadArtwork.prefetch(context, "another-server", song())
        settle()

        assertEquals("the covers are asked from the active server", 0, seen.size)
    }

    /** The real path: Media3 says the download completed, the row is read, its covers are requested. */
    @Test
    fun theCompletionOfADownloadRequestsItsCovers() {
        val appDatabase = mock(AppDatabase::class.java)
        whenever(appDatabase.downloadDao()).thenReturn(dao)
        database = mockStatic(AppDatabase::class.java)
        try {
            database.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(appDatabase)
            whenever(dao.getOne(server, "song-1")).thenReturn(DownloadRow(song(), server))
            val cursor = mock(DownloadCursor::class.java)
            whenever(cursor.moveToNext()).thenReturn(false)
            val index = mock(DownloadIndex::class.java)
            whenever(index.getDownloads()).thenReturn(cursor)
            val downloadManager = mock(DownloadManager::class.java)
            whenever(downloadManager.downloadIndex).thenReturn(index)
            DownloaderManager(App.getContext(), mock(DataSource.Factory::class.java), downloadManager)

            val request = DownloadRequest.Builder(DownloadIds.requestId(server, "song-1"), Uri.parse("https://music.example.test/rest/download?id=x")).build()
            DownloaderManager.updateRequestDownload(
                Download(request, Download.STATE_COMPLETED, 0L, 0L, 100L, Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE),
            )
            awaitRequests(1)

            assertEquals("mf-1", seen.first().id)
            assertEquals(playerSize, seen.first().size)
        } finally {
            database.close()
        }
    }
}
