package com.gesaracino.cithara.glide

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.models.Artist
import com.gesaracino.cithara.subsonic.models.MusicFolder
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.adapter.MusicFolderAdapter
import com.gesaracino.cithara.ui.adapter.MusicIndexAdapter
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * MEDIA-008 (F-16, SUB-MEDIA-003): `getCoverArt` is called only with a coverArt value the server
 * returned, and a list or a page asks for a bounded size while the user has not chosen one.
 *
 * Through the real classes (the adapters, `CustomGlideRequest.Builder`, Glide with the real loader)
 * and a MockWebServer that records the `getCoverArt` requests it receives (id and size only: a
 * request line carries the test credentials and is never printed).
 */
@OptIn(ExperimentalOkHttpApi::class, UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class CoverRequestsTest {
    private class Seen(val id: String?, val size: String?)

    private val mock = MockWebServer()
    private val seen = CopyOnWriteArrayList<Seen>()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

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
    }

    @After
    fun tearDown() {
        Glide.tearDown()
        mock.shutdown()
    }

    /** An image view with a size: Glide starts a request only for a target whose size is known. */
    private fun imageView() = ImageView(context).apply { layout(0, 0, 200, 200) }

    /** A row laid out at a size, so that the request of its image view starts. */
    private fun laidOut(row: android.view.View): android.view.View = row.apply {
        measure(
            android.view.View.MeasureSpec.makeMeasureSpec(600, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(200, android.view.View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, 600, 200)
    }

    private fun chooseSize(key: String, value: String?) {
        App.getInstance().preferences.edit().apply { if (value == null) remove(key) else putString(key, value) }.commit()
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

    /** One request with an id, so that a pass of a "no request" test is not a broken harness. */
    private fun controlRequest() {
        CustomGlideRequest.Builder
            .from(context, "control-id", CustomGlideRequest.ResourceType.Album)
            .build()
            .into(imageView())
        awaitRequests(1)
        assertEquals("Harness check: a cover with an id must reach the server", "control-id", seen.firstOrNull()?.id)
    }

    // ---- no request for rows without a cover id

    @Test
    fun anIndexRowMakesNoCoverRequestAndShowsThePlaceholder() {
        val adapter = MusicIndexAdapter(mock<ClickCallback>()).also {
            it.setItems(listOf(Artist(id = "a1", name = "ABBA"), Artist(id = "a2", name = "Beck")))
        }
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
        laidOut(holder.itemView)

        adapter.onBindViewHolder(holder, 0)
        adapter.onBindViewHolder(holder, 1)
        settle()

        assertEquals("no getCoverArt for an artist name", 0, seen.size)
        assertNotNull("the placeholder of the type is shown", holder.itemView.findViewById<ImageView>(R.id.music_index_cover_image_view).drawable)
        controlRequest()
        assertEquals("only the control request reached the server", 1, seen.size)
    }

    @Test
    fun aMusicFolderRowMakesNoCoverRequestAndShowsThePlaceholder() {
        val adapter = MusicFolderAdapter(mock<ClickCallback>()).also {
            it.setItems(listOf(MusicFolder(id = "1", name = "Music"), MusicFolder(id = "2", name = "Podcasts")))
        }
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
        laidOut(holder.itemView)

        adapter.onBindViewHolder(holder, 0)
        adapter.onBindViewHolder(holder, 1)
        settle()

        assertEquals("no getCoverArt for a folder name", 0, seen.size)
        assertNotNull("the placeholder of the type is shown", holder.itemView.findViewById<ImageView>(R.id.music_folder_cover_image_view).drawable)
        controlRequest()
        assertEquals("only the control request reached the server", 1, seen.size)
    }

    @Test
    fun aNullIdMakesNoRequestWhateverTheUsageAndSize() {
        for (size in listOf(null, "-1", "300", "500")) {
            seen.clear()
            for (key in listOf(Preferences.IMAGE_SIZE_LIST, Preferences.IMAGE_SIZE_PAGE, Preferences.IMAGE_SIZE_PLAYER)) chooseSize(key, size)

            CustomGlideRequest.Builder.from(context, null, CustomGlideRequest.ResourceType.Artist).build().into(imageView())
            CustomGlideRequest.Builder.fromPage(context, null, CustomGlideRequest.ResourceType.Artist).build().into(imageView())
            CustomGlideRequest.Builder.fromPlayer(context, null, CustomGlideRequest.ResourceType.Song).build().into(imageView())
            settle()

            assertEquals("size setting $size", 0, seen.size)
        }
    }

    // ---- the default size

    @Test
    fun aListThumbnailAsks300WhileNoSizeWasChosen() {
        CustomGlideRequest.Builder.from(context, "al-1", CustomGlideRequest.ResourceType.Album).build().into(imageView())
        awaitRequests(1)

        assertEquals("al-1", seen[0].id)
        assertEquals("300", seen[0].size)
    }

    @Test
    fun aPageCoverAsks500WhileNoSizeWasChosen() {
        CustomGlideRequest.Builder.fromPage(context, "al-1", CustomGlideRequest.ResourceType.Album).build().into(imageView())
        awaitRequests(1)

        assertEquals("al-1", seen[0].id)
        assertEquals("500", seen[0].size)
    }

    @Test
    fun aPlayerCoverAsks500WhileNoSizeWasChosen() {
        CustomGlideRequest.Builder.fromPlayer(context, "al-1", CustomGlideRequest.ResourceType.Song).build().into(imageView())
        awaitRequests(1)

        assertEquals("al-1", seen[0].id)
        assertEquals("500", seen[0].size)
    }

    @Test
    fun theDefaultsAreTheDocumentedOnes() {
        assertEquals(300, Preferences.DEFAULT_LIST_IMAGE_SIZE)
        assertEquals(500, Preferences.DEFAULT_PAGE_IMAGE_SIZE)
        assertEquals(500, Preferences.DEFAULT_PLAYER_IMAGE_SIZE)
        assertEquals(300, Preferences.getListImageSize())
        assertEquals(500, Preferences.getPageImageSize())
        assertEquals(500, Preferences.getPlayerImageSize())
    }

    // Each use reads its own setting: a size chosen for one use changes nothing for the others.
    @Test
    fun aListAPageAndThePlayerEachFollowTheirOwnSetting() {
        chooseSize(Preferences.IMAGE_SIZE_LIST, "500")
        chooseSize(Preferences.IMAGE_SIZE_PAGE, "300")
        chooseSize(Preferences.IMAGE_SIZE_PLAYER, "-1")
        CustomGlideRequest.Builder.from(context, "a-list", CustomGlideRequest.ResourceType.Album).build().into(imageView())
        CustomGlideRequest.Builder.fromPage(context, "a-page", CustomGlideRequest.ResourceType.Album).build().into(imageView())
        CustomGlideRequest.Builder.fromPlayer(context, "a-player", CustomGlideRequest.ResourceType.Song).build().into(imageView())
        awaitRequests(3)

        assertEquals("500", seen.single { it.id == "a-list" }.size)
        assertEquals("300", seen.single { it.id == "a-page" }.size)
        assertNull("High asks the original, so no size", seen.single { it.id == "a-player" }.size)
        assertEquals(500, Preferences.getListImageSize())
        assertEquals(300, Preferences.getPageImageSize())
        assertEquals(-1, Preferences.getPlayerImageSize())
    }

    @Test
    fun choosingOneSettingLeavesTheOtherDefaultsAlone() {
        chooseSize(Preferences.IMAGE_SIZE_PLAYER, "300")

        assertEquals(300, Preferences.getListImageSize())
        assertEquals(500, Preferences.getPageImageSize())
        assertEquals(300, Preferences.getPlayerImageSize())

        chooseSize(Preferences.IMAGE_SIZE_LIST, "-1")
        assertEquals(-1, Preferences.getListImageSize())
        assertEquals(500, Preferences.getPageImageSize())
    }

    @Test
    fun theOriginalChoiceKeepsSendingNoSize() {
        chooseSize(Preferences.IMAGE_SIZE_LIST, "-1")
        chooseSize(Preferences.IMAGE_SIZE_PAGE, "-1")
        CustomGlideRequest.Builder.from(context, "list-orig", CustomGlideRequest.ResourceType.Album).build().into(imageView())
        CustomGlideRequest.Builder.fromPage(context, "page-orig", CustomGlideRequest.ResourceType.Album).build().into(imageView())
        awaitRequests(2)

        assertNull(seen.single { it.id == "list-orig" }.size)
        assertNull(seen.single { it.id == "page-orig" }.size)
        assertEquals(-1, Preferences.getListImageSize())
        assertEquals(-1, Preferences.getPageImageSize())
    }

    @Test
    fun aStoredValueThatIsNotANumberCountsAsNotChosen() {
        chooseSize(Preferences.IMAGE_SIZE_LIST, "high")
        chooseSize(Preferences.IMAGE_SIZE_PAGE, "high")
        chooseSize(Preferences.IMAGE_SIZE_PLAYER, "high")

        assertEquals(300, Preferences.getListImageSize())
        assertEquals(500, Preferences.getPageImageSize())
        assertEquals(500, Preferences.getPlayerImageSize())
    }

    @Test
    fun theOldSettingIsNotReadAnyMore() {
        // Only the migration reads it (ImageSizeMigrationTest): a leftover value changes no size.
        chooseSize(Preferences.LEGACY_IMAGE_SIZE, "300")

        assertEquals(300, Preferences.getListImageSize())
        assertEquals(500, Preferences.getPageImageSize())
        assertEquals(500, Preferences.getPlayerImageSize())
    }

    // ---- the cache key keeps its format

    @Test
    fun theCacheKeyKeepsItsFormatWithTheNewSize() {
        val client: Subsonic = App.getSubsonicClientInstance(false)
        val url = CustomGlideRequest.createUrl("al-1", Preferences.DEFAULT_LIST_IMAGE_SIZE)

        assertEquals("cover|srv|al-1|300", CoverArtCacheKey.coverArtCacheKey(url, "srv", client.url))
        assertTrue(CoverArtCacheKey.coverArtCacheKey(CustomGlideRequest.createUrl("al-1", -1), "srv", client.url)!!.endsWith("|orig"))
    }
}
