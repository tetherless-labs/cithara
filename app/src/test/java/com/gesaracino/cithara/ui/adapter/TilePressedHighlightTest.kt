package com.gesaracino.cithara.ui.adapter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Every tile whose whole item is clickable shows the standard pressed highlight (AOS-13): a ripple
 * from the theme, which also shows the focused state. The tiles are found from the adapters
 * (`itemView.setOnClickListener`), so a new tile without a highlight fails here. The layouts are
 * inflated on the JVM with Robolectric.
 */
@RunWith(AndroidJUnit4::class)
class TilePressedHighlightTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private val adapterDir =
        File(System.getProperty("user.dir"), "src/main/java/com/gesaracino/cithara/ui/adapter")

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    /**
     * Where the highlight is when it is not on the item's root: inside the card of the genre and
     * year tiles (the card clips it to its rounded corners) and on a view of its own in the layouts
     * whose root holds more than the tile (the space under a catalogue tile, the heading over a
     * download).
     */
    private val highlightViews = mapOf(
        "item_library_genre" to R.id.card_view,
        "item_library_catalogue_genre" to R.id.card_view,
        "item_home_year" to R.id.card_view,
        "item_library_catalogue_album" to R.id.tile_highlight,
        "item_library_catalogue_artist" to R.id.tile_highlight,
        "item_horizontal_download" to R.id.tile_highlight,
    )

    /** The tiles that have a menu button of their own, with that button. */
    private val moreButtons = mapOf(
        "item_library_album" to R.id.album_card_more_button,
        "item_library_artist" to R.id.artist_card_more_button,
        "item_home_discover_song" to R.id.discover_song_more_button,
        "item_home_similar_track" to R.id.track_card_more_button,
        "item_album_carousel" to R.id.album_card_more_button,
        "item_artist_carousel" to R.id.artist_card_more_button,
        "item_library_similar_artist" to R.id.artist_card_more_button,
        "item_library_artist_page_or_similar_album" to R.id.album_card_more_button,
        "item_home_catalogue_podcast_channel" to R.id.podcast_channel_card_more_button,
        "item_library_catalogue_album" to R.id.album_card_more_button,
        "item_library_catalogue_artist" to R.id.artist_card_more_button,
        "item_horizontal_download" to R.id.downloaded_item_more_button,
        "item_library_music_folder" to R.id.music_folder_more_button,
        "item_horizontal_album" to R.id.album_more_button,
        "item_horizontal_artist" to R.id.artist_more_button,
        "item_horizontal_playlist" to R.id.playlist_more_button,
        "item_horizontal_share" to R.id.share_button,
        "item_horizontal_track" to R.id.search_result_song_more_button,
    )

    private fun layoutName(binding: String) =
        binding.removeSuffix("Binding").replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()

    /** The layouts of the adapters that make the whole item clickable. */
    private fun clickableLayouts(): List<String> {
        val binding = Regex("""\bItem[A-Za-z0-9]+Binding\b""")
        return adapterDir.listFiles()!!
            .filter { it.extension == "java" || it.extension == "kt" }
            .map { it.readText() }
            .filter { "itemView.setOnClickListener" in it }
            .map { layoutName(binding.find(it)!!.value) }
            .distinct()
            .sorted()
    }

    private fun inflate(name: String): View {
        val id = context.resources.getIdentifier(name, "layout", context.packageName)
        assertTrue("layout $name exists", id != 0)
        return LayoutInflater.from(context).inflate(id, null)
    }

    private fun highlightView(root: View, name: String): View {
        val id = highlightViews[name] ?: return root
        return root.findViewById<View>(id).also { assertNotNull("$name has its highlight view", it) }
    }

    /** The ripple of the view's foreground or background, also when an inset drawable wraps it. */
    private fun ripple(view: View): RippleDrawable? =
        listOf(view.foreground, view.background)
            .map { if (it is InsetDrawable) it.drawable else it }
            .firstOrNull { it is RippleDrawable } as RippleDrawable?

    private fun isPressed(drawable: Drawable) =
        drawable.state.contains(android.R.attr.state_pressed)

    /** Measures and places the item the way a 360 dp wide list would. */
    private fun layOut(root: View) {
        root.measure(
            MeasureSpec.makeMeasureSpec(dp(360), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dp(800), MeasureSpec.AT_MOST),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun touch(root: View, action: Int, x: Int, y: Int) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x.toFloat(), y.toFloat(), 0)
        root.dispatchTouchEvent(event)
        event.recycle()
    }

    @Test
    fun theAdaptersAreFoundAndTheKnownTilesAreAmongThem() {
        val layouts = clickableLayouts()
        assertTrue("found ${layouts.size} clickable layouts", layouts.size >= 25)
        for (known in listOf(
            "item_library_album", "item_library_artist", "item_home_discover_song", "item_home_similar_track",
            "item_home_continue_listening", "item_library_genre", "item_home_year", "item_library_music_folder",
            "item_horizontal_album", "item_horizontal_track", "item_horizontal_download",
        )) {
            assertTrue("$known is clickable", known in layouts)
        }
    }

    @Test
    fun everyClickableTileHasARippleOnTheViewThatCarriesItsHighlight() {
        for (name in clickableLayouts()) {
            val view = highlightView(inflate(name), name)
            assertNotNull("$name has no pressed highlight (a ripple on its foreground or background)", ripple(view))
        }
    }

    @Test
    fun theHighlightIsTheBoundedThemeRippleAndNotAFixedColour() {
        for (name in clickableLayouts()) {
            val ripple = ripple(highlightView(inflate(name), name))!!
            assertNotNull("$name's highlight is clipped by a mask (bounded)", ripple.findDrawableByLayerId(android.R.id.mask))
        }
    }

    @Test
    fun pressingTheItemPressesTheHighlight() {
        for (name in clickableLayouts()) {
            val root = inflate(name)
            root.setOnClickListener { }
            val drawable = ripple(highlightView(root, name))!!
            assertFalse("$name is not pressed at first", isPressed(drawable))
            root.isPressed = true
            assertTrue("$name's highlight follows the item's pressed state", isPressed(drawable))
            root.isPressed = false
            assertFalse("$name's highlight is released with the item", isPressed(drawable))
        }
    }

    @Test
    fun aHighlightViewOfItsOwnTakesTheItemsStateAndIsNotClickable() {
        for ((name, id) in highlightViews) {
            if (id != R.id.tile_highlight) continue
            val view = highlightView(inflate(name), name)
            assertFalse("$name's highlight view must not be clickable", view.isClickable)
            assertFalse("$name's highlight view must not be long-clickable", view.isLongClickable)
            assertTrue("$name's highlight view takes the item's state", view.isDuplicateParentStateEnabled)
        }
    }

    @Test
    fun theMenuButtonsKeepTheirOwnBorderlessRipple() {
        for ((name, id) in moreButtons) {
            val button = inflate(name).findViewById<View>(id)
            assertNotNull("$name has its button", button)
            val ripple = ripple(button)
            assertNotNull("$name's button keeps its ripple", ripple)
            assertNull("$name's button ripple is borderless", ripple!!.findDrawableByLayerId(android.R.id.mask))
        }
    }

    @Test
    fun touchingTheMenuButtonHighlightsOnlyTheButtonAndTouchingTheCoverHighlightsTheTile() {
        for ((name, id) in moreButtons) {
            val root = inflate(name)
            root.setOnClickListener { }
            val button = root.findViewById<View>(id)
            button.setOnClickListener { }
            layOut(root)
            val tile = ripple(highlightView(root, name))!!

            touch(root, MotionEvent.ACTION_DOWN, (button.left + button.right) / 2, (button.top + button.bottom) / 2)
            assertTrue("$name: the button is pressed", button.isPressed)
            assertFalse("$name: the tile is not pressed by the button", root.isPressed)
            assertFalse("$name: the tile's highlight stays still", isPressed(tile))
            touch(root, MotionEvent.ACTION_CANCEL, 0, 0)

            touch(root, MotionEvent.ACTION_DOWN, dp(4), dp(4))
            assertTrue("$name: the tile is pressed", root.isPressed)
            assertFalse("$name: the button is not pressed with the tile", button.isPressed)
            assertTrue("$name: the tile's highlight is pressed", isPressed(tile))
            touch(root, MotionEvent.ACTION_CANCEL, 0, 0)
            assertFalse("$name: the tile is released", root.isPressed)
        }
    }

    @Test
    fun theRippleDoesNotRunOverTheSpaceBesideATileThatHasPaddingForIt() {
        for (name in listOf(
            "item_library_album", "item_library_artist", "item_home_discover_song", "item_home_similar_track",
            "item_home_continue_listening", "item_album_carousel", "item_library_similar_artist",
            "item_library_artist_page_or_similar_album",
        )) {
            val root = inflate(name)
            assertEquals("$name has its 8 dp of space on the right", dp(8), root.paddingRight)
            val foreground = root.foreground
            assertTrue("$name's foreground is an inset around the ripple", foreground is InsetDrawable)
            // The root's padding is the space between two tiles: the highlight stays inside the tile.
            layOut(root)
            root.draw(Canvas(Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)))
            val inner = (foreground as InsetDrawable).drawable!!.bounds
            assertEquals(
                "$name's highlight stops where the space between tiles starts",
                root.width - root.paddingRight, inner.right,
            )
            assertEquals("$name's highlight starts at the tile's left edge", 0, inner.left)
            assertEquals("$name's highlight covers the tile's height", root.height, inner.height())
        }
    }
}
