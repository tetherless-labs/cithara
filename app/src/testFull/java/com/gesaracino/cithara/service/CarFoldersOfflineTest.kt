package com.gesaracino.cithara.service

import android.app.PendingIntent
import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.Reachability
import com.gesaracino.cithara.core.network.ServerReachability
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.repository.AutomotiveRepository
import com.gesaracino.cithara.repository.DirectoryRepository
import com.gesaracino.cithara.repository.RoomCarSavedLibrary
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.testutil.subsonic.isDeviceOnline
import com.gesaracino.cithara.util.ConstantsAA
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Folders in the car, offline: a level opened before is answered by the phone's HTTP cache with no request, each song
 * marked as on the phone or not; a level that was never opened, is too old or may not be kept is the row that says why.
 * The car's callback, the production repository and client with the cache on disk, a server that counts requests.
 */
@kotlin.OptIn(ExperimentalOkHttpApi::class)
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class CarFoldersOfflineTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val mock = MockWebServer()

    /** Downloads of a server of its own for each test: the database outlives the test. */
    private val serverId = "car-folders-${System.nanoTime()}"

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = serverId)

    /** The phone's read posts to LiveData from the thread that completed the request. */
    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    /** Headers the server adds to its answers. */
    @Volatile private var headers = emptyMap<String, String>()
    private val executor = Executors.newSingleThreadExecutor()

    private val repository by lazy {
        AutomotiveRepository(
            null,
            RoomCarSavedLibrary(activeServer = { serverId }, folderIdFor = { null }),
        ) { !CacheUtil.isConnected() }
    }

    private val callback by lazy {
        MediaLibrarySessionCallback(
            context, mock(), repository,
            CarBrowseInputs(
                isSignedIn = { true },
                isDeviceConnected = { CacheUtil.isConnected() },
                serverName = { "Home server" },
                openAppIntent = { mock<PendingIntent>() },
                executor = executor,
                isServerUnreachable = { NetworkGraph.serverReachability.state.value == Reachability.UNREACHABLE },
            ),
        )
    }

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val answer = MockResponse.Builder().addHeader("Content-Type", "application/json").body(
                    """{"subsonic-response":{"status":"ok","version":"1.16.1",""" +
                        members(url.pathSegments.last(), url.queryParameter("id")) + "}}",
                )
                headers.forEach { (name, value) -> answer.addHeader(name, value) }
                return answer.build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        runBlocking(Dispatchers.IO) {
            listOf("s-root", "s1").forEach { id ->
                LibraryGraph.database.downloadDao()
                    .insert(Download(Child(id), serverId).apply { downloadState = 1 })
            }
        }
    }

    @After
    fun tearDown() {
        mock.shutdown()
        repository.deleteMetadata()
        executor.shutdown()
    }

    private fun song(id: String) = """{"id":"$id","title":"$id","isDir":false,"type":"music"}"""

    private fun members(operation: String, id: String?) = when (operation) {
        "getMusicFolders" -> """"musicFolders":{"musicFolder":[{"id":"1","name":"Music"}]}"""
        "getIndexes" -> """"indexes":{"index":[{"name":"A","artist":[{"id":"ar1","name":"Ada"}]}],""" +
            """"child":[${song("s-root")}]}"""
        "getMusicDirectory" -> """"directory":{"id":"$id","name":"$id","child":[""" +
            """{"id":"d2","title":"d2","isDir":true},${song("s1")},${song("s2")}]}"""
        else -> error("not a folder read: $operation")
    }

    private fun <T> await(future: ListenableFuture<T>): T {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!future.isDone) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out waiting for the car's answer" }
            Thread.sleep(10)
        }
        return future.get()
    }

    private fun browse(id: String): LibraryResult<ImmutableList<MediaItem>> =
        await(callback.onGetChildren(mock<MediaLibraryService.MediaLibrarySession>(), mock<MediaSession.ControllerInfo>(), id, 0, Int.MAX_VALUE, null))

    /** The rows of a list: their ids and, for a song, whether it is on the phone. */
    private fun rows(id: String): List<Pair<String, Long?>> {
        val answer = browse(id)
        assertEquals("$id: a list, not an error", LibraryResult.RESULT_SUCCESS, answer.resultCode)
        return answer.value!!.map { row ->
            row.mediaId to row.mediaMetadata.extras
                ?.takeIf { it.containsKey(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS) }
                ?.getLong(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS)
        }
    }

    private val onPhone = MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED
    private val notOnPhone = MediaConstants.EXTRAS_VALUE_STATUS_NOT_DOWNLOADED

    private val folderList = ConstantsAA.FOLDER_ID
    private val folder = ConstantsAA.FOLDER_ID + "1"
    private val artist = ConstantsAA.INDEX_ID + "ar1"
    private val subfolder = ConstantsAA.DIRECTORY_ID + "d2"

    private val expected = mapOf(
        folderList to listOf(folder to null),
        folder to listOf(artist to null, "s-root" to onPhone),
        artist to listOf(subfolder to null, "s1" to onPhone, "s2" to notOnPhone),
        subfolder to listOf(subfolder to null, "s1" to onPhone, "s2" to notOnPhone),
    )

    /** Offline both ways: the phone without a network, then the network there and the server marked as not reachable. */
    private fun bothOffline(check: (why: String) -> Unit) {
        isDeviceOnline(false)
        check(context.getString(R.string.offline_sheet_network_title))
        isDeviceOnline(true)
        ServerReachability::class.java.getDeclaredMethod("set", Reachability::class.java)
            .apply { isAccessible = true }
            .invoke(NetworkGraph.serverReachability, Reachability.UNREACHABLE)
        check(context.getString(R.string.offline_sheet_server_title, "Home server"))
    }

    /** The row is the Downloads section, under the heading that says why. */
    private fun assertMessageRow(id: String, why: String) {
        val answer = browse(id)
        assertEquals(id, LibraryResult.RESULT_SUCCESS, answer.resultCode)
        val row = answer.value!!.single()
        assertEquals(id, ConstantsAA.DOWNLOADED_ID, row.mediaId)
        assertEquals(id, why, row.mediaMetadata.extras!!.getString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE))
    }

    @Test
    fun foldersOpenedInTheCarAreShownOfflineWithoutARequest() {
        expected.forEach { (id, list) -> assertEquals("$id online", list, rows(id)) }
        val asked = mock.requestCount

        HttpCacheOwner.endProcess()
        subsonic.signIn()
        bothOffline {
            expected.forEach { (id, list) -> assertEquals(id, list, rows(id)) }
        }
        assertEquals("no request", asked, mock.requestCount)
    }

    @Test
    fun aFolderOpenedOnThePhoneIsShownInTheCarOffline() {
        var failed: Boolean? = null
        DirectoryRepository().getMusicDirectory("ar1") { failed = it }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (failed == null) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out: the phone's read" }
            Thread.sleep(10)
        }
        assertEquals(false, failed)
        val asked = mock.requestCount

        bothOffline { assertEquals(expected.getValue(artist), rows(artist)) }
        assertEquals("no request", asked, mock.requestCount)
    }

    @Test
    fun aFolderNeverOpenedIsTheRowThatSaysWhy() {
        rows(artist)
        val asked = mock.requestCount

        bothOffline { why ->
            listOf(folderList, folder, subfolder).forEach { assertMessageRow(it, why) }
        }
        assertEquals("no request", asked, mock.requestCount)
    }

    /** As Nextcloud Music answers every read. */
    @Test
    fun aFolderTheServerDoesNotAllowToKeepIsTheRowThatSaysWhy() {
        headers = mapOf("Cache-Control" to "no-cache, no-store, must-revalidate")
        expected.forEach { (id, list) -> assertEquals("$id online", list, rows(id)) }
        val asked = mock.requestCount

        bothOffline { why -> expected.keys.forEach { assertMessageRow(it, why) } }
        assertEquals("no request", asked, mock.requestCount)
    }

    private fun sentDaysAgo(days: Long): Map<String, String> {
        val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("GMT")
        return mapOf("Date" to format.format(Date(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days))))
    }

    /** Stored answers are used for 30 days; the server's date makes these two older without waiting. */
    @Test
    fun aFolderThatIsTooOldIsTheRowThatSaysWhy() {
        headers = sentDaysAgo(29)
        rows(artist)
        headers = sentDaysAgo(31)
        rows(folder)
        val asked = mock.requestCount

        bothOffline { why ->
            assertEquals("29 days old", expected.getValue(artist), rows(artist))
            assertMessageRow(folder, why)
        }
        assertEquals("no request", asked, mock.requestCount)
    }
}
