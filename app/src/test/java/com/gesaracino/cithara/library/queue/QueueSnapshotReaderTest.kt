package com.gesaracino.cithara.library.queue

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Cache
import okhttp3.ExperimentalOkHttpApi
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.nio.file.Files
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalOkHttpApi::class)
class QueueSnapshotReaderTest {
    private val cacheDir = Files.createTempDirectory("queue-read-test").toFile()
    private val cache = Cache(cacheDir, 1024 * 1024)
    private val http = OkHttpClient.Builder().cache(cache).connectTimeout(2, TimeUnit.SECONDS).build()
    private val server = MockWebServer()
    private var running = false
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }
    @After fun cleanup() { if (running) server.shutdown(); cache.close(); cacheDir.deleteRecursively() }
    private fun body(id: String) = """{"subsonic-response":{"status":"ok","playQueue":{"entry":[{"id":"$id"}],"current":"$id","position":10}}}"""

    @Test fun cachedQueueCannotSupplyTheOverwriteComparison() = runBlocking {
        server.start(); running = true
        val client = Subsonic(SubsonicPreferences().apply { serverUrl = server.url("/").toString().trimEnd('/'); username = "synthetic-user" })
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(http).addConverterFactory(GsonConverterFactory.create()).build()
        val reader = QueueSnapshotReader({ client }, { retrofit }, io)
        val url = (client.url + "getPlayQueue").toHttpUrl().newBuilder().apply {
            client.params.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json")
            .addHeader("Cache-Control", "public, max-age=3600").body(body("old")).build())
        http.newCall(Request.Builder().url(url).build()).execute().use { assertTrue(it.isSuccessful); it.body.string() }
        server.takeRequest(5, TimeUnit.SECONDS)
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(body("new")).build())
        assertEquals(QueueRead.Fresh(QueueSnapshot(listOf("new"), "new", 10)), reader.read("a"))
        assertTrue(server.takeRequest(5, TimeUnit.SECONDS)!!.headers["Cache-Control"].orEmpty().contains("no-store"))
        server.shutdown(); running = false
        assertEquals(QueueRead.Unavailable, reader.read("a"))
    }

    @Test fun acceptedEmptyShapesAndMalformedResponsesAreDistinct() {
        assertEquals(QueueRead.Fresh(QueueSnapshot(emptyList(), null, null)), QueueSnapshotReader.parse("""{"subsonic-response":{"status":"ok"}}"""))
        assertEquals(QueueRead.Fresh(QueueSnapshot(emptyList(), null, null)), QueueSnapshotReader.parse("""{"subsonic-response":{"status":"ok","playQueue":[]}}"""))
        assertEquals(QueueRead.Unavailable, QueueSnapshotReader.parse("""{"subsonic-response":{"status":"ok","playQueue":{"entry":[{}]}}}"""))
        assertEquals(QueueRead.Unavailable, QueueSnapshotReader.parse("""{"subsonic-response":{"status":"ok","playQueue":"bad"}}"""))
        assertEquals(QueueRead.Unavailable, QueueSnapshotReader.parse("""{"subsonic-response":{"status":"ok","playQueue":{"current":"song"}}}"""))
        assertEquals(QueueRead.Authentication, QueueSnapshotReader.parse("""{"subsonic-response":{"status":"failed","error":{"code":40}}}"""))
        assertEquals(QueueRead.Refused("SUBSONIC_43"), QueueSnapshotReader.parse("""{"subsonic-response":{"status":"failed","error":{"code":43}}}"""))
        assertEquals(QueueRead.Unavailable, QueueSnapshotReader.parse("""{"subsonic-response":{"status":"failed"}}"""))
    }
}
