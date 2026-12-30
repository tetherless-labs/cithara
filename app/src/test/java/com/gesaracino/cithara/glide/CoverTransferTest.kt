@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.glide

import android.content.Context
import android.graphics.Bitmap
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.gesaracino.cithara.R
import com.gesaracino.cithara.provider.AlbumArtContentProvider
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.net.InetAddress
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * BS-011-009: a cover whose transfer breaks off, is later than the client's limit, or is redirected to an error answer.
 * Each is loaded as a screen loads it and as another program asks for it (the cover provider), through the app's Glide
 * loader and disk cache against a local server: the load fails (the screen then shows its placeholder), nothing is kept,
 * and the next load asks the server again. Real image decoders, so a picture that arrived in part is really decoded.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverTransferTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    /** How to answer a request, by its `id`; the picture for any other. */
    private val answers = ConcurrentHashMap<String, () -> MockResponse>()
    private val asked = ConcurrentHashMap<String, AtomicInteger>()
    private lateinit var picture: ByteArray

    @Before
    fun setUp() {
        picture = picture()
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val id = request.requestUrl?.queryParameter("id").orEmpty()
                asked.computeIfAbsent(id) { AtomicInteger() }.incrementAndGet()
                return answers[id]?.invoke() ?: image().build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        Glide.tearDown()
    }

    @After
    fun tearDown() {
        Glide.tearDown()
        mock.shutdown()
    }

    @Test
    fun aGoodCoverIsShownAndKept() {
        // The control of the other tests: the same loads succeed, and the check of the disk cache sees what is kept.
        for (way in WAYS) {
            val before = emptyDiskCache()
            if (way == "screen") {
                assertTrue("on a screen", onScreen("good-screen"))
            } else {
                assertArrayEquals("for another program", picture, fromProvider("good-provider"))
            }
            assertTrue("$way: the disk cache holds the cover", (keptFiles() - before).any { it.readBytes().contentEquals(picture) })
        }
    }

    @Test
    fun aCoverThatBreaksOffIsNotKept() {
        neverKept("broken") { image().socketPolicy(SocketPolicy.DisconnectDuringResponseBody).build() }
    }

    @Test
    fun aCoverThatDoesNotStartWithinTheLimitIsNotKept() {
        // The app's limit for a cover is 2.5 s of silence.
        neverKept("late") { image().headersDelay(4, TimeUnit.SECONDS).build() }
    }

    @Test
    fun aCoverThatStopsHalfwayForLongerThanTheLimitIsNotKept() {
        neverKept("stalled") { image().throttleBody(picture.size / 2L, 4, TimeUnit.SECONDS).build() }
    }

    @Test
    fun aCoverRedirectedToASubsonicErrorIsNotKept() {
        for (way in WAYS) {
            answers["$way-error-moved"] = {
                MockResponse.Builder().code(200).addHeader("Content-Type", "image/png").body(ERROR_XML).build()
            }
        }
        neverKept("error") { way -> moved("$way-error-moved") }
    }

    @Test
    fun aCoverRedirectedToAMissingPageIsNotKept() {
        for (way in WAYS) {
            answers["$way-missing-moved"] = {
                MockResponse.Builder().code(404).addHeader("Content-Type", "text/plain").body("not found").build()
            }
        }
        neverKept("missing") { way -> moved("$way-missing-moved") }
    }

    private fun neverKept(case: String, broken: (way: String) -> MockResponse) {
        for (way in WAYS) {
            val id = "$way-$case"
            val load: () -> Boolean = {
                if (way == "screen") onScreen(id) else fromProvider(id)?.contentEquals(picture) == true
            }
            answers[id] = { broken(way) }
            val before = emptyDiskCache()
            assertFalse("$way: the load fails, so the placeholder is shown", load())
            assertTrue("$way: the server was asked", requests(id) > 0)
            assertEquals("$way: nothing is kept under the cover's name", emptySet<File>(), keptFiles() - before)

            answers.remove(id)
            val askedBefore = requests(id)
            assertTrue("$way: the next load shows the cover", load())
            assertEquals("$way: the next load asks the server again", askedBefore + 1, requests(id))
        }
    }

    /**
     * A new Glide with an empty disk cache, after what the last one still had to write: a screen's load writes its
     * picture after it has shown it.
     */
    private fun emptyDiskCache(): Set<File> {
        Glide.tearDown()
        return keptFiles()
    }

    private fun moved(to: String) = MockResponse.Builder().code(302).addHeader("Location", "getCoverArt?id=$to").build()

    private fun image() =
        MockResponse.Builder().code(200).addHeader("Content-Type", "image/png").body(Buffer().write(picture))

    private fun requests(id: String) = asked[id]?.get() ?: 0

    /** Noise, so that the file is large enough to arrive in parts. */
    private fun picture(): ByteArray {
        val random = java.util.Random(1)
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(IntArray(64 * 64) { random.nextInt() or (0xFF shl 24) }, 0, 64, 0, 0, 64, 64)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** The request of a screen, as `CustomGlideRequest` builds it; true when it has a picture to show. */
    private fun onScreen(id: String): Boolean {
        val target = CustomGlideRequest.Builder.from(context, id, CustomGlideRequest.ResourceType.Album).build().submit()
        return offTheMainThread {
            try {
                target.get(30, TimeUnit.SECONDS)
                true
            } catch (e: ExecutionException) {
                false
            }
        }
    }

    /** What a car or a notification reads from the cover provider; null when it refuses. */
    private fun fromProvider(id: String): ByteArray? = offTheMainThread {
        try {
            context.contentResolver.openFileDescriptor(AlbumArtContentProvider.contentUri(id), "r")?.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { it.readBytes() }
            }
        } catch (e: FileNotFoundException) {
            null
        }
    }

    /** Glide's futures and the provider refuse to block the main thread, which the test thread is. */
    private fun <T> offTheMainThread(work: () -> T): T {
        val executor = Executors.newSingleThreadExecutor()
        try {
            return executor.submit(Callable { work() }).get(60, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
    }

    /** The entries of Glide's disk cache (`CustomGlideModule`). */
    private fun keptFiles(): Set<File> = File(context.cacheDir, "cache")
        .listFiles { file -> file.isFile && !file.name.startsWith("journal") }?.toSet().orEmpty()

    private companion object {
        val WAYS = listOf("screen", "provider")

        const val ERROR_XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<subsonic-response xmlns=\"http://subsonic.org/restapi\" status=\"failed\" version=\"1.16.1\">" +
            "<error code=\"70\" message=\"The requested data was not found.\"/></subsonic-response>"
    }
}
