package com.gesaracino.cithara.subsonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import com.gesaracino.cithara.testutil.subsonic.CachedList
import com.gesaracino.cithara.testutil.subsonic.CachedListDispatcher
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.testutil.subsonic.isDeviceOnline
import mockwebserver3.MockWebServer
import okhttp3.Cache
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * One `Cache` object for each directory, shared by every API client of the process: OkHttp requires that one object alone
 * uses a cache directory. It gets the one-time eviction before any client has it.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class HttpCacheOwnershipTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val folders = TemporaryFolder()

    @Volatile private var version = "a"

    @Before
    fun startServer() {
        mock.dispatcher = CachedListDispatcher { version }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        forgetEvictionGuard()
        marker().delete()
    }

    @After
    fun stopServer() {
        mock.shutdown()
        marker().delete()
        forgetEvictionGuard()
    }

    /** The cache of the HTTP client that the production code builds for [server]. */
    private fun cacheOfAClientOf(server: Subsonic): Cache =
        (RetrofitClient(server).retrofit.callFactory() as OkHttpClient).cache!!

    private fun marker() = File(App.getContext().noBackupFilesDir, "okhttp-api-cache-credential-free")

    /** What a new process has: the eviction has not run in it yet. */
    private fun forgetEvictionGuard() {
        CacheUtil::class.java.getDeclaredField("legacyEvictionDone").apply { isAccessible = true }.setBoolean(null, false)
    }

    @Test
    fun manyClientsOfSeveralServersFirstUsedAtOnceShareOneCacheObject() {
        val servers = List(3) { subsonic.client() }
        val uses = servers.flatMap { server -> CachedList.values().map { server to it } }
        val threads = Executors.newFixedThreadPool(uses.size)
        try {
            val together = CyclicBarrier(uses.size)
            val caches = uses.map { (server, list) ->
                threads.submit<Cache> {
                    together.await(10, TimeUnit.SECONDS)
                    assertEquals("a", list.read(server)) // The first use of this endpoint's client.
                    cacheOfAClientOf(server)
                }
            }.map { it.get(30, TimeUnit.SECONDS) }

            caches.forEach { assertSame(caches.first(), it) }
            assertEquals(1, RetrofitClient.openCaches.size)
            // The clients inside the endpoint clients use that object too: it has counted every one of their requests.
            assertEquals(uses.size, caches.first().requestCount())
        } finally {
            threads.shutdownNow()
        }
    }

    /**
     * The eviction is held back by its own lock while two threads build the first two clients, so the two overlap for
     * certain: neither gets a cache before the eviction has run, and both get the same one. The second starts only when
     * the first waits in the eviction, so that nothing but the first can make it wait.
     */
    @Test
    fun aSecondClientBuiltWhileTheFirstPreparesTheCacheWaitsAndGetsTheSameOne() {
        val server = subsonic.client()
        cacheOfAClientOf(server) // Loads the classes, so that no thread below waits for that.
        HttpCacheOwner.endProcess()
        val caches = arrayOfNulls<Cache>(2)
        val threads = List(2) { index -> Thread { caches[index] = cacheOfAClientOf(server) } }

        synchronized(CacheUtil::class.java) {
            threads.forEach {
                it.start()
                it.awaitItsClientOrALock()
            }
            assertEquals("a client had a cache before its eviction ran", listOf(null, null), caches.toList())
        }
        threads.forEach { it.join(TimeUnit.SECONDS.toMillis(10)) }

        assertSame(caches[0]!!, caches[1]!!)
    }

    /** Until this thread has its client, or waits for a lock in the creation of the cache. */
    private fun Thread.awaitItsClientOrALock() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (state != Thread.State.TERMINATED &&
            !(state == Thread.State.BLOCKED && stackTrace.any { it.methodName.startsWith("cacheOf") })
        ) {
            check(System.nanoTime() < deadline) { "the thread did not get that far: $state" }
            Thread.yield()
        }
    }

    @Test
    fun eachDirectoryHasItsOwnCacheObjectHoweverItIsNamed() {
        val one = folders.newFolder("one")
        val other = folders.newFolder("other")

        val cacheOfOne = RetrofitClient.cacheOf(one, SIZE)
        val cacheOfOther = RetrofitClient.cacheOf(other, SIZE)

        assertNotSame(cacheOfOne, cacheOfOther)
        assertSame(cacheOfOne, RetrofitClient.cacheOf(one, SIZE))
        assertSame(cacheOfOther, RetrofitClient.cacheOf(other, SIZE))
        // The same directory by another name.
        assertSame(cacheOfOne, RetrofitClient.cacheOf(File(other, "../one"), SIZE))
        assertEquals(one.canonicalFile, cacheOfOne.directory)
    }

    @Test
    fun theApiCacheIsTheAppsCacheDirectoryOfTenMegabytes() {
        val cache = cacheOfAClientOf(subsonic.client())

        assertEquals(App.getContext().cacheDir.canonicalFile, cache.directory)
        assertEquals(SIZE, cache.maxSize())
    }

    @Test
    fun theOneTimeEvictionRunsBeforeTheFirstClientHasTheCacheAndOnlyWhenDue() {
        // What an earlier process left, and no marker: the eviction is due.
        assertEquals("a", CachedList.SHARES.read(subsonic.client()))
        HttpCacheOwner.endProcess()
        forgetEvictionGuard()
        assertTrue(marker().delete())

        // The first client of the process: the old entry is gone before it can read it.
        isDeviceOnline(false)
        assertNull(CachedList.SHARES.stored(subsonic.client()))
        assertTrue("no marker was written", marker().exists())

        // What is stored from then on stays, whatever client is built next.
        isDeviceOnline(true)
        assertEquals("a", CachedList.SHARES.read(subsonic.client()))
        isDeviceOnline(false)
        repeat(3) { assertEquals("a", CachedList.SHARES.stored(subsonic.client())) }

        // Once in a process: not again, also without a marker.
        HttpCacheOwner.endProcess()
        assertTrue(marker().delete())
        assertEquals("a", CachedList.SHARES.stored(subsonic.client()))

        // A new process with the marker: not due.
        HttpCacheOwner.endProcess()
        forgetEvictionGuard()
        assertTrue(marker().createNewFile())
        assertEquals("a", CachedList.SHARES.stored(subsonic.client()))
    }

    private companion object {
        const val SIZE = 10L * 1024 * 1024
    }
}
