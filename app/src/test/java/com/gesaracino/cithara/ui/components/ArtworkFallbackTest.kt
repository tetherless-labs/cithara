package com.gesaracino.cithara.ui.components

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.view.ContextThemeWrapper
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.gesaracino.cithara.R
import com.gesaracino.cithara.glide.CustomGlideRequest
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * SCR-18: the player shows the album's cover when the song's own cover cannot be loaded (offline
 * and never cached, or the server has none for it), through the real request builders and a
 * MockWebServer that serves the album's cover and refuses the song's. Ids are the test's own.
 */
@OptIn(ExperimentalOkHttpApi::class, UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class ArtworkFallbackTest {
    private val mock = MockWebServer()
    private val seen = CopyOnWriteArrayList<String?>()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    /** A small valid PNG, so that the album cover decodes. */
    private val png: ByteArray = run {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl
                if (url == null || !url.encodedPath.endsWith("/getCoverArt")) return MockResponse.Builder().code(404).build()
                val id = url.queryParameter("id")
                seen += id
                return when (id) {
                    ALBUM_COVER -> MockResponse.Builder().code(200).addHeader("Content-Type", "image/png").body(Buffer().write(png)).build()
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        Glide.tearDown()
        Preferences.setDataSavingMode(false)
    }

    @After
    fun tearDown() {
        Preferences.setDataSavingMode(false)
        Glide.tearDown()
        mock.shutdown()
    }

    private class Result {
        @Volatile var drawable: Drawable? = null
        @Volatile var failed = false
    }

    /** Loads the player's cover for a song like the player does, and waits for the answer. */
    private fun load(songCover: String, albumCover: String?, dataSaving: Boolean = false): Result {
        val result = Result()
        val primary = CustomGlideRequest.playerOptions(
            Glide.with(context).load(CustomGlideRequest.createUrl(songCover, Preferences.getPlayerImageSize())), songCover, dataSaving)
        CustomGlideRequest.withAlbumFallback(context, primary, albumCover, dataSaving).into(object : CustomTarget<Drawable>(100, 100) {
            override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
                result.drawable = resource
            }

            override fun onLoadFailed(errorDrawable: Drawable?) {
                // Glide hands over the error drawable of the request that finally failed, if any.
                result.failed = true
            }

            override fun onLoadCleared(placeholder: Drawable?) = Unit
        })
        val deadline = System.nanoTime() + 10_000_000_000L
        while (result.drawable == null && !result.failed && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        return result
    }

    @Test
    fun theSongCoverMissingTheAlbumCoverIsUsed() {
        val result = load(SONG_COVER, ALBUM_COVER)

        assertNotNull("the album's cover loaded in its place", result.drawable)
        assertTrue(!result.failed)
        // The song's own cover was tried first, then the album's.
        assertEquals(listOf(SONG_COVER, ALBUM_COVER), seen.toList())
    }

    /** Offline (here: the cache only, as with data saving): the album's cover that a download kept is the one shown. */
    @Test
    fun theSongCoverNotCachedAndTheAlbumCoverCachedTheAlbumCoverIsUsedWithNoRequest() {
        // Online, a download completed and kept the album's player-size cover.
        CustomGlideRequest.prefetchPlayerCover(context, ALBUM_COVER)
        val deadline = System.nanoTime() + 10_000_000_000L
        while (seen.isEmpty() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        repeat(20) { // the file is written after the answer
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(50)
        }
        assertEquals(listOf(ALBUM_COVER), seen.toList())
        seen.clear()

        val result = load(SONG_COVER, ALBUM_COVER, dataSaving = true)

        assertNotNull("the cached album cover is shown for a song whose own cover is not cached", result.drawable)
        assertEquals("nothing went to the server", 0, seen.size)
    }

    @Test
    fun theSongCoverIsUsedWhenItLoads() {
        val result = load(ALBUM_COVER, "unused-album-cover")

        assertNotNull(result.drawable)
        assertEquals("no fallback needed: only the song's cover was asked", listOf(ALBUM_COVER), seen.toList())
    }

    @Test
    fun withNoAlbumCoverThereIsNoFallbackAndTheLoadFails() {
        val result = load(SONG_COVER, null)

        assertNull(result.drawable)
        assertTrue(result.failed)
        assertEquals(listOf(SONG_COVER), seen.toList())
    }

    @Test
    fun aFallbackEqualToNothingIsNotAnErrorRequest() {
        val request = CustomGlideRequest.withAlbumFallback(
            context,
            CustomGlideRequest.playerOptions(Glide.with(context).load("https://music.example.test/x"), SONG_COVER, false),
            "",
            false,
        )

        assertNotNull(request)
        assertEquals(0, seen.size)
    }

    // ---- the wiring that a request test cannot reach (a Compose pager, a fragment)

    private val base = java.io.File(
        listOf(".", "app").map { java.io.File(it) }.first { java.io.File(it, "src/main/java").isDirectory },
        "src/main/java/com/gesaracino/cithara",
    )

    private fun source(path: String) = java.io.File(base, path).readText()

    @Test
    fun thePlayerPagerAsksForTheSongCoverWithTheAlbumCoverAsTheFallback() {
        val pager = source("ui/components/NowPlayingArtworkPager.kt")

        assertTrue(pager.contains("CustomGlideRequest.withAlbumFallback("))
        assertTrue("the song's album is what the fallback is read for", pager.contains("albumId = song?.albumId"))
    }

    @Test
    fun theArtistBackdropLoadsFromTheArtistsCoverIndependentlyOfTheArtistInformation() {
        val page = source("ui/fragment/ArtistPageFragment.java")
        val info = page.substring(page.indexOf("private void initArtistInfo()"), page.indexOf("private void showBiography"))
        val observer = info.substring(info.indexOf(".observe("))

        assertTrue("the backdrop is started before the information is asked for", info.indexOf("initBackdrop();") in 0 until info.indexOf(".observe("))
        assertTrue("and is not part of what the information observer does", !observer.contains("artistBackdropImageView"))
    }

    private companion object {
        const val SONG_COVER = "mf-song"
        const val ALBUM_COVER = "al-album"
    }
}
