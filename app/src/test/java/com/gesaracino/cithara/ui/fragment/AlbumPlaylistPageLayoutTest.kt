package com.gesaracino.cithara.ui.fragment

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.components.PageSwipeRefreshLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * The album page and the playlist page, like the artist page: the 64 dp bar with an empty title (the
 * name is the big title under the cover, and the bar shows it only after that has scrolled away), Play
 * filled and Shuffle tonal, the heart 48 dp, 16 dp at the sides. Portrait and landscape. Inflated on
 * the JVM with Robolectric, with the app's own inflater so that a Button is a MaterialButton.
 */
@RunWith(AndroidJUnit4::class)
class AlbumPlaylistPageLayoutTest {
    private val activity: AppCompatActivity by lazy {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        controller.create().get()
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun inflate(layout: Int): View =
        activity.layoutInflater.inflate(layout, FrameLayout(activity), false)

    private fun name(id: Int) = activity.resources.getResourceEntryName(id)

    private fun fill(button: MaterialButton) =
        button.backgroundTintList!!.getColorForState(intArrayOf(android.R.attr.state_enabled), 0)

    private val primary get() = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorPrimary, 0)
    private val secondaryContainer
        get() = MaterialColors.getColor(activity, com.google.android.material.R.attr.colorSecondaryContainer, 0)

    @Test fun theAlbumPageHasANameInTheBodyAndNoneInTheBar() = assertBarTitleEmpty(R.layout.fragment_album_page, R.id.album_name_label)
    @Test fun thePlaylistPageHasANameInTheBodyAndNoneInTheBar() = assertBarTitleEmpty(R.layout.fragment_playlist_page, R.id.playlist_name_label)

    @Test @Config(qualifiers = "w800dp-h360dp-land")
    fun theAlbumPageInLandscapeHasANameInTheBodyAndNoneInTheBar() {
        assertBarTitleEmpty(R.layout.fragment_album_page, R.id.album_name_label)
        assertNotNull("this is the landscape layout", inflate(R.layout.fragment_album_page).findViewById<View>(R.id.album_info_scroll_view))
    }

    @Test @Config(qualifiers = "w800dp-h360dp-land")
    fun thePlaylistPageInLandscapeHasANameInTheBodyAndNoneInTheBar() {
        assertBarTitleEmpty(R.layout.fragment_playlist_page, R.id.playlist_name_label)
        assertNotNull("this is the landscape layout", inflate(R.layout.fragment_playlist_page).findViewById<View>(R.id.playlist_info_scroll_view))
    }

    // ---- pull to refresh

    private fun isInside(view: View, ancestor: View): Boolean {
        var parent = view.parent
        while (parent != null) {
            if (parent === ancestor) return true
            parent = (parent as? View)?.parent
        }
        return false
    }

    /** The pull layout is around everything under the toolbar, and the toolbar stays outside it. */
    private fun assertPullLayout(root: View, refreshId: Int = R.id.album_page_swipe_refresh, vararg inside: Int) {
        val refresh = root.findViewById<View>(refreshId)

        assertTrue("the pull layout is a PageSwipeRefreshLayout", refresh is PageSwipeRefreshLayout)
        assertFalse("the toolbar stays outside, so the spinner comes down from under it",
            isInside(root.findViewById(R.id.anim_toolbar), refresh))
        assertTrue(isInside(root.findViewById(R.id.app_bar_layout), refresh))
        assertTrue(isInside(root.findViewById(R.id.song_recycler_view), refresh))
        for (id in inside) assertTrue("${name(id)} is inside the pull layout", isInside(root.findViewById(id), refresh))
        assertEquals("the pull layout is a direct child of the page", root, refresh.parent)
    }

    private fun assertAlbumPullLayout(root: View) =
        assertPullLayout(root, R.id.album_page_swipe_refresh, R.id.album_tracks_notice_text_view, R.id.album_tracks_empty_layout)

    private fun assertPlaylistPullLayout(root: View) = assertPullLayout(
        root, R.id.playlist_page_swipe_refresh,
        R.id.playlist_info_sector, R.id.playlist_tracks_notice_text_view, R.id.playlist_tracks_empty_layout,
    )

    @Test fun thePlaylistPageIsInsideItsPullLayoutUnderTheToolbar() {
        val root = inflate(R.layout.fragment_playlist_page)

        assertPlaylistPullLayout(root)
        // Portrait: the app bar collapses with the songs in one CoordinatorLayout.
        assertNull(root.findViewById<View>(R.id.playlist_info_scroll_view))
        val coordinator = root.findViewById<View>(R.id.app_bar_layout).parent
        assertTrue(coordinator is androidx.coordinatorlayout.widget.CoordinatorLayout)
        // The songs are in a pane (a line over them, the spinner, the songs, the message) that scrolls under the app bar.
        val pane = root.findViewById<View>(R.id.playlist_tracks_pane)
        assertEquals(coordinator, pane.parent)
        assertEquals(pane, root.findViewById<View>(R.id.song_recycler_view).parent)
    }

    @Test @Config(qualifiers = "w800dp-h360dp-land")
    fun thePlaylistPageInLandscapeIsInsideItsPullLayoutUnderTheToolbar() {
        val root = inflate(R.layout.fragment_playlist_page)

        assertPlaylistPullLayout(root)
        // Landscape: the info pane and the songs side by side, and the app bar inside the info pane.
        val scroll = root.findViewById<View>(R.id.playlist_info_scroll_view)
        assertNotNull("this is the landscape layout", scroll)
        assertTrue(isInside(root.findViewById(R.id.app_bar_layout), scroll))
        assertTrue(isInside(root.findViewById(R.id.song_recycler_view), root.findViewById(R.id.playlist_page_swipe_refresh)))
        assertFalse("the songs are not in the info pane", isInside(root.findViewById(R.id.song_recycler_view), scroll))
        assertFalse("the songs pane is not in the info pane", isInside(root.findViewById(R.id.playlist_tracks_pane), scroll))
        assertEquals(root.findViewById<View>(R.id.playlist_tracks_pane), root.findViewById<View>(R.id.song_recycler_view).parent)
    }

    @Test fun theScrollTargetsOfThePlaylistPageCanBeSetInPortrait() {
        val root = inflate(R.layout.fragment_playlist_page)
        val refresh = root.findViewById<PageSwipeRefreshLayout>(R.id.playlist_page_swipe_refresh)

        // As PlaylistPageFragment does: the landscape-only pane is null here.
        refresh.setScrollTargets(
            root.findViewById(R.id.app_bar_layout), root.findViewById(R.id.song_recycler_view),
            root.findViewById(R.id.playlist_info_scroll_view),
        )

        assertEquals(0, refresh.appBarOffset)
    }

    @Test @Config(qualifiers = "w800dp-h360dp-land")
    fun theScrollTargetsOfThePlaylistPageCanBeSetInLandscape() {
        val root = inflate(R.layout.fragment_playlist_page)
        val refresh = root.findViewById<PageSwipeRefreshLayout>(R.id.playlist_page_swipe_refresh)

        refresh.setScrollTargets(
            root.findViewById(R.id.app_bar_layout), root.findViewById(R.id.song_recycler_view),
            root.findViewById(R.id.playlist_info_scroll_view),
        )

        assertEquals(0, refresh.appBarOffset)
    }

    @Test fun theAlbumPageIsInsideItsPullLayoutUnderTheToolbar() {
        val root = inflate(R.layout.fragment_album_page)

        assertAlbumPullLayout(root)
        // Portrait: the app bar collapses with the tracks in one CoordinatorLayout.
        assertNull(root.findViewById<View>(R.id.album_info_scroll_view))
        val coordinator = root.findViewById<View>(R.id.app_bar_layout).parent
        assertTrue(coordinator is androidx.coordinatorlayout.widget.CoordinatorLayout)
        // The tracks are in a pane (a line over them, the tracks, the message) that scrolls under the app bar.
        val pane = root.findViewById<View>(R.id.album_tracks_pane)
        assertEquals(coordinator, pane.parent)
        assertEquals(pane, root.findViewById<View>(R.id.song_recycler_view).parent)
    }

    @Test @Config(qualifiers = "w800dp-h360dp-land")
    fun theAlbumPageInLandscapeIsInsideItsPullLayoutUnderTheToolbar() {
        val root = inflate(R.layout.fragment_album_page)

        assertAlbumPullLayout(root)
        // Landscape: the info pane and the tracks side by side, and the app bar inside the info pane.
        val scroll = root.findViewById<View>(R.id.album_info_scroll_view)
        assertNotNull("this is the landscape layout", scroll)
        assertTrue(isInside(root.findViewById(R.id.app_bar_layout), scroll))
        val pane = root.findViewById<View>(R.id.album_tracks_pane)
        assertEquals(scroll.parent, pane.parent)
        assertEquals(pane, root.findViewById<View>(R.id.song_recycler_view).parent)
        assertFalse("the tracks are not in the info pane", isInside(pane, scroll))
    }

    @Test fun theScrollTargetsOfTheAlbumPageCanBeSetInPortrait() {
        val root = inflate(R.layout.fragment_album_page)
        val refresh = root.findViewById<PageSwipeRefreshLayout>(R.id.album_page_swipe_refresh)

        // As AlbumPageFragment does: the landscape-only pane is looked up by id and is null here.
        refresh.setScrollTargets(
            root.findViewById(R.id.app_bar_layout), root.findViewById(R.id.song_recycler_view),
            root.findViewById(R.id.album_info_scroll_view),
        )

        assertEquals(0, refresh.appBarOffset)
    }

    private fun assertBarTitleEmpty(layout: Int, nameId: Int) {
        val root = inflate(layout)
        val bar = root.findViewById<MaterialToolbar>(R.id.anim_toolbar)

        assertTrue("the bar's title is empty at the start", bar.title.isNullOrEmpty())
        assertEquals("the bar is the 64 dp one of the other pages", dp(64), bar.layoutParams.height)
        assertEquals("the big title is 28 sp", 28f, textSizeSp(root.findViewById(nameId)), 0.01f)
    }

    @Test fun theAlbumPageHasPlayFilledShuffleTonalAndAHeart() = assertActions(
        R.layout.fragment_album_page, R.id.album_page_play_button, R.id.album_page_shuffle_button, R.id.button_favorite,
    )

    @Test @Config(qualifiers = "w800dp-h360dp-land")
    fun theAlbumPageInLandscapeHasPlayFilledShuffleTonalAndAHeart() = assertActions(
        R.layout.fragment_album_page, R.id.album_page_play_button, R.id.album_page_shuffle_button, R.id.button_favorite,
    )

    @Test fun thePlaylistPageHasPlayFilledAndShuffleTonal() = assertActions(
        R.layout.fragment_playlist_page, R.id.playlist_page_play_button, R.id.playlist_page_shuffle_button, null,
    )

    @Test @Config(qualifiers = "w800dp-h360dp-land")
    fun thePlaylistPageInLandscapeHasPlayFilledAndShuffleTonal() = assertActions(
        R.layout.fragment_playlist_page, R.id.playlist_page_play_button, R.id.playlist_page_shuffle_button, null,
    )

    private fun assertActions(layout: Int, playId: Int, shuffleId: Int, heartId: Int?) {
        val root = inflate(layout)
        val play = root.findViewById<View>(playId)
        val shuffle = root.findViewById<View>(shuffleId)

        assertTrue("Play is a MaterialButton", play is MaterialButton)
        assertTrue("Shuffle is a MaterialButton", shuffle is MaterialButton)
        assertEquals("Play is filled", primary, fill(play as MaterialButton))
        assertEquals("Shuffle is tonal", secondaryContainer, fill(shuffle as MaterialButton))
        assertTrue("Play is at least 48 dp high", play.minHeight >= dp(48))
        assertTrue("Shuffle is at least 48 dp high", shuffle.minHeight >= dp(48))

        if (heartId != null) {
            val heart = root.findViewById<View>(heartId)
            assertTrue("the heart is at least 48 dp", heart.layoutParams.width >= dp(48) && heart.layoutParams.height >= dp(48))
            assertTrue("the heart is labelled", !heart.contentDescription.isNullOrEmpty())
        }
    }

    @Test fun theAlbumPageKeepsItsHeaderAffordances() {
        val root = inflate(R.layout.fragment_album_page)

        for (id in listOf(
            R.id.album_cover_image_view, R.id.album_other_info_button, R.id.album_artist_label,
            R.id.album_release_year_label, R.id.album_detail_view, R.id.album_notes_textview,
            R.id.album_genres_textview, R.id.album_song_count_duration_textview, R.id.album_release_years_textview,
            R.id.album_tracks_notice_text_view, R.id.album_tracks_message_text_view, R.id.album_tracks_empty_layout, R.id.song_recycler_view,
        )) assertNotNull("${name(id)} is still there", root.findViewById<View>(id))
        assertEquals(activity.getString(R.string.album_page_details_button), root.findViewById<View>(R.id.album_other_info_button).contentDescription)
    }

    @Test fun theAlbumPageTextsAreOnTheScaleWithSixteenDpSides() {
        val root = inflate(R.layout.fragment_album_page)

        assertEquals(16f, textSizeSp(root.findViewById(R.id.album_artist_label)), 0.01f)
        assertEquals(14f, textSizeSp(root.findViewById(R.id.album_release_year_label)), 0.01f)
        assertEquals(14f, textSizeSp(root.findViewById(R.id.album_notes_textview)), 0.01f)
        for (id in listOf(R.id.album_artist_label, R.id.album_release_year_label, R.id.album_notes_textview)) {
            val lp = root.findViewById<View>(id).layoutParams as ViewGroup.MarginLayoutParams
            assertEquals("${name(id)} starts 16 dp from the side", dp(16), lp.marginStart)
            assertEquals("${name(id)} ends 16 dp from the side", dp(16), lp.marginEnd)
        }
        val row = root.findViewById<View>(R.id.album_page_button_layout)
        assertEquals(dp(16), row.paddingStart)
        assertEquals(dp(16), row.paddingEnd)
    }

    @Test fun thePlaylistPageTextsAreOnTheScaleWithSixteenDpSides() {
        val root = inflate(R.layout.fragment_playlist_page)

        assertEquals(14f, textSizeSp(root.findViewById(R.id.playlist_song_count_label)), 0.01f)
        assertEquals(14f, textSizeSp(root.findViewById(R.id.playlist_duration_label)), 0.01f)
        for (id in listOf(R.id.playlist_name_label, R.id.playlist_song_count_label, R.id.playlist_duration_label)) {
            val lp = root.findViewById<View>(id).layoutParams as ViewGroup.MarginLayoutParams
            assertEquals("${name(id)} starts 16 dp from the side", dp(16), lp.marginStart)
            assertEquals("${name(id)} ends 16 dp from the side", dp(16), lp.marginEnd)
        }
        val row = root.findViewById<View>(R.id.playlist_page_button_layout)
        assertEquals(dp(16), row.paddingStart)
        assertEquals(dp(16), row.paddingEnd)
    }

    @Test fun theOldDividersAndTheDeadBioLabelAreGone() {
        // (the podcast channel page, which is not part of this, still has them)
        for (layout in listOf(R.layout.fragment_album_page, R.layout.fragment_playlist_page)) {
            val root = inflate(layout)
            for (entry in listOf("upper_button_divider", "bottom_button_divider", "album_bio_label")) {
                val id = activity.resources.getIdentifier(entry, "id", activity.packageName)
                if (id != 0) assertEquals("$entry is gone from ${name(layout)}", null, root.findViewById<View>(id))
            }
        }
    }

    /** A track row: the title is Text.Body (16 sp), the second line Text.Secondary (14 sp). */
    @Test fun aTrackRowHasABodyTitleAndASecondaryLine() {
        val row = inflate(R.layout.item_horizontal_track)

        assertEquals(16f, textSizeSp(row.findViewById(R.id.search_result_song_title_text_view)), 0.01f)
        assertEquals(14f, textSizeSp(row.findViewById(R.id.search_result_song_subtitle_text_view)), 0.01f)
    }

    /** The disc header is a section header: the shared row, with the section title style (22 sp). */
    @Test fun theDiscHeaderIsASectionHeader() {
        val row = inflate(R.layout.item_horizontal_track)
        val header = row.findViewById<ViewGroup>(R.id.different_disk_divider_sector)

        assertEquals(22f, textSizeSp(row.findViewById(R.id.disc_title_text_view)), 0.01f)
        assertEquals(dp(16), header.paddingStart)
        assertEquals(dp(48), header.minimumHeight)
        assertNotNull(row.findViewById<View>(R.id.different_disk_divider))
    }

    private fun textSizeSp(view: View) =
        (view as TextView).textSize / activity.resources.displayMetrics.scaledDensity
}
