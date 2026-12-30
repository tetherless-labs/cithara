package com.gesaracino.cithara.subsonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.StoredRead
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.testutil.subsonic.isDeviceOnline
import com.gesaracino.cithara.util.StreamingCacheStorage
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress

/**
 * The folder of the HTTP cache beside the app's other files: what a damaged index may cost, what the one-time eviction
 * takes, and what happens when the system or the user empties the app's cache while the app runs.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class HttpCacheFolderTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val specification = SpecificationRule()

    @Volatile private var version = "a"

    private val context get() = App.getContext()

    @Before
    fun startServer() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                StoredRead.response(request.requestUrl!!.pathSegments.last(), version)
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        // As on a phone that has run this version before: the one-time eviction is done.
        marker().createNewFile()
    }

    @After
    fun stopServer() {
        mock.shutdown()
        marker().delete()
        forgetEvictionGuard()
    }

    private fun marker() = File(context.noBackupFilesDir, "okhttp-api-cache-credential-free")

    private fun forgetEvictionGuard() {
        CacheUtil::class.java.getDeclaredField("legacyEvictionDone").apply { isAccessible = true }.setBoolean(null, false)
    }

    private fun cacheFolder(client: Subsonic): File =
        (RetrofitClient(client).retrofit.callFactory() as OkHttpClient).cache!!.directory

    /** Where the app keeps its covers: `InternalCacheDiskCacheFactory(context, "cache", ...)` in `CustomGlideModule`. */
    private fun covers() = File(context.cacheDir, "cache")

    /** Where the shared server log is written. */
    private fun exports() = File(context.cacheDir, "server_log")

    /** Where the app keeps the cached music. */
    private fun cachedMusic() = File(
        StreamingCacheStorage.directory(context.getExternalFilesDirs(null), context.filesDir, StreamingCacheStorage.INTERNAL),
        StreamingCacheStorage.CONTENT_DIRECTORY,
    )

    private fun otherFiles(): Map<String, File> = mapOf(
        "a cover" to File(covers(), "cover.0"),
        "an export" to File(exports(), "server-log.txt"),
        "cached music" to File(cachedMusic(), "0/span.exo"),
    )

    private fun writeOtherFiles() = otherFiles().forEach { (name, file) ->
        file.parentFile!!.mkdirs()
        file.writeText(name)
    }

    private fun lostFiles() = otherFiles().filter { (name, file) -> !file.isFile || file.readText() != name }.keys

    private fun storeAll(client: Subsonic, mark: String) =
        StoredRead.ALL.forEach { assertEquals(it.operation, mark, it.read(client)) }

    /** Ends the process, damages the index of the HTTP cache and starts to use the app again. */
    private fun startWithADamagedIndex() {
        val client = subsonic.client()
        val index = File(cacheFolder(client), "journal")
        storeAll(client, "a")
        HttpCacheOwner.endProcess()
        assertTrue("the HTTP cache wrote no index", index.isFile)
        index.writeText("damaged")

        version = "b"
        storeAll(subsonic.client(), "b")
    }

    // ---- a damaged index

    @Test
    @KnownDeviation("BS-000-115", "a damaged index cost files that are not stored lists")
    fun aDamagedIndexCostsNothingButStoredLists() {
        writeOtherFiles()
        assertEquals("the files were not written", emptySet<String>(), lostFiles())

        startWithADamagedIndex()

        assertEquals("a damaged index cost files that are not stored lists", emptySet<String>(), lostFiles())
    }

    @Test
    @KnownDeviation("BS-000-115", "the HTTP cache shares its folder")
    fun theHttpCacheHasAFolderThatItSharesWithNothing() {
        val own = cacheFolder(subsonic.client()).canonicalFile
        val others = mapOf("covers" to covers(), "exports" to exports(), "cached music" to cachedMusic())
            .mapValues { it.value.canonicalFile }

        val shared = others.filterValues { it.startsWith(own) || own.startsWith(it) }.keys

        assertEquals("the HTTP cache shares its folder", emptySet<String>(), shared)
    }

    /** What holds today: the app goes on, the lists are stored again, and what is outside the folder stays. */
    @Test
    fun afterADamagedIndexListsAreStoredAgainAndCachedMusicStays() {
        writeOtherFiles()
        val download = File(context.filesDir, "download.mp3").apply { writeText("download") }

        startWithADamagedIndex()

        HttpCacheOwner.endProcess()
        isDeviceOnline(false)
        val next = subsonic.client()
        StoredRead.ALL.forEach { assertEquals(it.operation, "b", it.stored(next)) }
        assertTrue("cached music was lost", "cached music" !in lostFiles())
        assertEquals("download", download.readText())
    }

    @Test
    fun theOneTimeEvictionTakesNothingButStoredAnswers() {
        val shares = StoredRead.of("getShares")
        assertEquals("a", shares.read(subsonic.client()))
        HttpCacheOwner.endProcess()
        writeOtherFiles()
        // The first start of a version that has not run the eviction yet.
        forgetEvictionGuard()
        assertTrue(marker().delete())

        val client = subsonic.client()
        cacheFolder(client)

        assertTrue("the eviction did not run", marker().isFile)
        assertEquals("the eviction took files that are not stored answers", emptySet<String>(), lostFiles())
        isDeviceOnline(false)
        assertNull("the stored answer was not evicted", shares.stored(client))
    }

    // ---- the folder emptied while the app runs

    private fun emptyTheCacheFolder() {
        context.cacheDir.listFiles()!!.forEach { assertTrue(it.deleteRecursively()) }
    }

    @Test
    fun afterTheFolderIsEmptiedTheAppGoesOnAndTheNextVisitIsStoredAgain() {
        val client = subsonic.client()
        storeAll(client, "a")

        emptyTheCacheFolder()

        // No request fails: openings and pulls, by the clients the app has and by new ones.
        version = "b"
        storeAll(client, "b")
        StoredRead.ALL.filter { it.pull != null }.forEach { assertEquals(it.operation, "b", it.pulled(client)) }
        storeAll(subsonic.client(), "b")

        // At the next start without a network a list may be missing; an emptied one does not come back.
        HttpCacheOwner.endProcess()
        isDeviceOnline(false)
        val next = subsonic.client()
        StoredRead.ALL.forEach {
            val shown = it.stored(next)
            assertTrue("${it.operation} shows the list from before the folder was emptied", shown == null || shown == "b")
        }

        // The next online visit stores it again.
        isDeviceOnline(true)
        version = "c"
        storeAll(next, "c")
        HttpCacheOwner.endProcess()
        isDeviceOnline(false)
        val later = subsonic.client()
        StoredRead.ALL.forEach { assertEquals(it.operation, "c", it.stored(later)) }
    }

    @Test
    fun anAnswerUnderWayWhileTheFolderIsEmptiedArrivesComplete() {
        val client = subsonic.client()
        val shares = StoredRead.of("getShares")
        storeAll(client, "a")
        version = "b"

        val answer = (RetrofitClient(client).retrofit.callFactory() as OkHttpClient)
            .newCall(shares.call(client).request()).execute()
        emptyTheCacheFolder()

        assertEquals(shares.answer("b"), answer.use { it.body.string() })
        assertEquals("b", shares.read(client))
    }
}
