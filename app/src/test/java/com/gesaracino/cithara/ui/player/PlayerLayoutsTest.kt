package com.gesaracino.cithara.ui.player

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.google.android.material.bottomsheet.BottomSheetDragHandleView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The four layouts of the full-screen player (portrait, landscape and the two tablet shapes) carry the
 * same components: the drag handle, the speed and format chips, the chips of the song's actions, the
 * controls and the Up next / Timer bar. None keeps the overflow button, the info button, the buttons
 * over the cover or the lyrics icon of the bottom bar. Runs on the JVM with Robolectric.
 */
@RunWith(AndroidJUnit4::class)
class PlayerLayoutsTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun controller(): View =
        LayoutInflater.from(context).inflate(R.layout.inner_fragment_player_controller_layout, null)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    // The shape of each variant, as Robolectric qualifiers: they pick the layout folder.
    @Test @Config(qualifiers = "port") fun portrait() = assertCommonComponents(playSizeDp = 72)
    @Test @Config(qualifiers = "land") fun landscape() = assertCommonComponents(playSizeDp = 64, columnLayout = true)
    @Test @Config(qualifiers = "sw600dp-w800dp-h1280dp-port") fun tabletPortrait() = assertCommonComponents(playSizeDp = 88)
    @Test @Config(qualifiers = "sw600dp-w1280dp-h800dp-land") fun tabletLandscape() = assertCommonComponents(playSizeDp = 80, columnLayout = true)

    private fun assertCommonComponents(playSizeDp: Int, columnLayout: Boolean = false) {
        val root = controller()

        // The layout of the variant was the one picked: land and tablet-land have a right-hand column.
        assertEquals(columnLayout, root.findViewById<View>(R.id.player_land_column) != null)
        assertEquals(dp(playSizeDp), context.resources.getDimensionPixelSize(R.dimen.player_play_size))
        assertEquals(dp(playSizeDp), root.findViewById<View>(R.id.player_play_pause).layoutParams.width)
        // Not Media3's id: PlayerControlView would overwrite the icon of that button (PlayPauseRule sets it).
        assertNull(root.findViewById<View>(R.id.exo_play_pause))

        // Removed: overflow, info button, the buttons over the cover, the lyrics icon of the bar.
        for (name in listOf(
            "player_overflow_button", "player_info_track", "now_playing_tap_button",
            "now_playing_song_cover_button_group", "inner_button_top_left", "inner_button_top_right",
            "inner_button_bottom_left", "inner_button_bottom_right", "player_open_lyrics_button",
            "player_media_bitrate", "player_sleep_timer_label",
        )) {
            assertEquals("$name is gone", 0, context.resources.getIdentifier(name, "id", context.packageName))
        }
        assertNull(root.findViewById<View>(R.id.button_favorite))

        // The handle, with a label for accessibility.
        val handle = root.findViewById<BottomSheetDragHandleView>(R.id.player_drag_handle)
        assertNotNull(handle)
        assertEquals("Drag to close", handle.contentDescription.toString())

        // Speed and format chips, next to each other in the same row.
        val speed = root.findViewById<Chip>(R.id.player_playback_speed_button)
        val format = root.findViewById<Chip>(R.id.player_media_extension)
        assertNotNull(speed)
        assertNotNull(format)
        assertTrue(format.isClickable)
        assertEquals(speed.parent, format.parent)

        // The actions, as chips. The equalizer and the LAN device wait for their conditions.
        // In the order of use: Like, Rate, Lyrics, Add to playlist, Download, Instant mix, then the two that wait.
        val always = linkedMapOf(
            R.id.player_chip_like to "Like",
            R.id.player_chip_rate to "Rate",
            R.id.player_chip_lyrics to "Lyrics",
            R.id.player_chip_add_to_playlist to "Add to playlist",
            R.id.player_chip_download to "Download",
            R.id.player_chip_instant_mix to "Instant mix",
        )
        for ((id, label) in always) {
            val chip = root.findViewById<Chip>(id)
            assertEquals(label, chip.text.toString())
            assertEquals(View.VISIBLE, chip.visibility)
            assertTrue(chip.isClickable)
        }
        val row = root.findViewById<ViewGroup>(R.id.player_action_chips)
        assertEquals(
            always.keys.toList() + listOf(R.id.player_chip_equalizer, R.id.player_chip_lan),
            (0 until row.childCount).map { row.getChildAt(it).id },
        )
        assertEquals(View.GONE, root.findViewById<Chip>(R.id.player_chip_equalizer).visibility)
        assertEquals(View.GONE, root.findViewById<Chip>(R.id.player_chip_lan).visibility)
        assertTrue(root.findViewById<Chip>(R.id.player_chip_like).isCheckable)

        // Title and artist keep their rating under them. The album link lives in the artist line
        // (the old song/album/artist id chips are gone from the app).
        for (id in listOf(R.id.player_media_title_label, R.id.player_artist_name_label, R.id.rating_container, R.id.song_rating_bar)) {
            assertNotNull(root.findViewById<View>(id))
        }

        // Progress and the controls, with rewind, fast-forward and skip silence.
        for (id in listOf(R.id.exo_position, R.id.exo_progress, R.id.exo_duration, R.id.exo_shuffle, R.id.exo_prev, R.id.player_play_pause, R.id.exo_next, R.id.exo_repeat_toggle, R.id.exo_rew, R.id.exo_ffwd, R.id.player_skip_silence_toggle_button)) {
            assertNotNull(root.findViewById<View>(id))
        }
        for (id in listOf(R.id.exo_shuffle, R.id.exo_repeat_toggle, R.id.player_skip_silence_toggle_button)) {
            val view = root.findViewById<View>(id)
            assertTrue(view.layoutParams.width >= dp(48) && view.layoutParams.height >= dp(48))
            assertNotNull(view.contentDescription)
        }
        assertTrue(root.findViewById<ImageButton>(R.id.exo_prev).layoutParams.width >= dp(48))

        // The bar: two text tabs with an icon each.
        assertNotNull(root.findViewById<View>(R.id.player_quick_action_view))
        val queue = root.findViewById<MaterialButton>(R.id.player_open_queue_button)
        val timer = root.findViewById<MaterialButton>(R.id.player_sleep_timer_button)
        assertEquals("Up next", queue.text.toString())
        assertEquals("Timer", timer.text.toString())
        assertNotNull(queue.icon)
        assertNotNull(timer.icon)
        assertTrue(queue.layoutParams.height >= dp(48) && timer.layoutParams.height >= dp(48))

        // The cover is a single page, and it is the only thing there.
        assertNotNull(root.findViewById<View>(R.id.player_media_cover_view_pager))
        assertFalse(root.findViewById<View>(R.id.player_media_cover_view_pager).isClickable)
    }

    @Test
    fun theCoverCarriesNothingOverIt() {
        val cover = LayoutInflater.from(context).inflate(R.layout.inner_fragment_player_cover, null)

        assertNotNull(cover.findViewById<View>(R.id.now_playing_artwork_pager))
        assertEquals(
            "the artwork is the only child",
            1,
            (cover as android.view.ViewGroup).childCount,
        )
    }

    @Test
    fun theLyricsSheetHasAHandleASongHeaderAndAHomeForTheLyrics() {
        val sheet = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_player_lyrics, null)

        assertEquals("Drag to close", sheet.findViewById<BottomSheetDragHandleView>(R.id.player_lyrics_drag_handle).contentDescription.toString())
        for (id in listOf(R.id.player_lyrics_cover, R.id.player_lyrics_title, R.id.player_lyrics_artist, R.id.player_lyrics_container)) {
            assertNotNull(sheet.findViewById<View>(id))
        }
    }

    @Test
    fun theLyricsStillCarryTheirDownloadAndSyncButtons() {
        val lyrics = LayoutInflater.from(context).inflate(R.layout.inner_fragment_player_lyrics, null)

        for (id in listOf(R.id.now_playing_song_lyrics_text_view, R.id.download_lyrics_button, R.id.sync_lyrics_tap_button)) {
            assertNotNull(lyrics.findViewById<View>(id))
        }
        assertNotNull(lyrics.findViewById<View>(R.id.sync_lyrics_tap_button).contentDescription)
    }

    @Test
    fun timeBarTakesNoColorsFromTheLayout() {
        // DefaultTimeBar reads its colors as plain integers; a theme color that resolves to a color
        // state list (dark theme, dynamic colors) crashed the player. They are set in code instead.
        val xml = java.io.File("src/main/res/layout/view_player_progress.xml").readText()
        val timeBar = xml.substringAfter("<androidx.media3.ui.DefaultTimeBar").substringBefore("/>")
        for (attribute in listOf("played_color", "scrubber_color", "buffered_color", "unplayed_color", "ad_marker_color", "played_ad_marker_color")) {
            assertTrue("$attribute must not be set in the layout", !timeBar.contains(attribute))
        }
    }
}
