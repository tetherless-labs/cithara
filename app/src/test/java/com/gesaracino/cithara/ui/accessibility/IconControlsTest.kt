package com.gesaracino.cithara.ui.accessibility

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Every icon-only control has a name for screen readers and a touch area of at least 48 x 48 dp.
 * The layouts are inflated on the JVM with Robolectric and each control is measured the way its
 * parent would measure it, so a padding or a minimum size counts, not only the layout size.
 */
@RunWith(AndroidJUnit4::class)
class IconControlsTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun inflate(layout: Int): View = LayoutInflater.from(context).inflate(layout, null)

    /** The size the control gets from its own layout parameters, as its parent would ask for it. */
    private fun size(view: View): Pair<Int, Int> {
        val params = view.layoutParams
        fun spec(dimension: Int) =
            if (dimension >= 0) MeasureSpec.makeMeasureSpec(dimension, MeasureSpec.EXACTLY)
            else MeasureSpec.makeMeasureSpec(dp(400), MeasureSpec.AT_MOST)
        view.measure(spec(params.width), spec(params.height))
        return view.measuredWidth to view.measuredHeight
    }

    private fun assertControl(root: View, id: Int, name: Int?, where: String) {
        val view = root.findViewById<View>(id)
        val control = "$where ${context.resources.getResourceEntryName(id)}"
        assertNotNull("$control exists", view)
        val label = view.contentDescription?.toString()
        assertTrue("$control has a name", !label.isNullOrBlank())
        if (name != null) assertEquals("$control name", context.getString(name), label)
        val (width, height) = size(view)
        assertTrue("$control is ${width}x$height px, under 48 dp wide", width >= dp(48))
        assertTrue("$control is ${width}x$height px, under 48 dp high", height >= dp(48))
    }

    private fun assertControls(layout: Int, where: String, vararg controls: Pair<Int, Int?>) {
        val root = inflate(layout)
        for ((id, name) in controls) assertControl(root, id, name, where)
    }

    @Test
    fun theMiniPlayerButtons() = assertControls(
        R.layout.player_header_bottom_sheet, "mini player",
        R.id.player_header_bookmark_media_button to R.string.player_queue_load_queue,
        R.id.player_header_rewind_media_button to R.string.player_control_rewind,
        R.id.player_header_button to R.string.player_control_play,
        R.id.player_header_next_media_button to R.string.player_control_next,
        R.id.player_header_fast_forward_media_button to R.string.player_control_fast_forward,
        R.id.player_header_remote_button to null,
    )

    @Test
    fun theHeartInTheItemMenus() {
        for (layout in listOf(
            R.layout.bottom_sheet_song_dialog, R.layout.bottom_sheet_album_dialog,
            R.layout.bottom_sheet_artist_dialog, R.layout.bottom_sheet_playlist_dialog,
        )) {
            assertControls(layout, "item menu", R.id.button_favorite to R.string.favorite_icon_description)
        }
    }

    @Test @Config(qualifiers = "port")
    fun theAlbumPagePortrait() = assertAlbumPage()

    @Test @Config(qualifiers = "land")
    fun theAlbumPageLandscape() = assertAlbumPage()

    private fun assertAlbumPage() = assertControls(
        R.layout.fragment_album_page, "album page",
        R.id.button_favorite to R.string.favorite_icon_description,
        R.id.album_other_info_button to R.string.album_page_details_button,
    )

    @Test
    fun theArtistPageButtons() = assertControls(
        R.layout.fragment_artist_page, "artist page",
        R.id.button_favorite to R.string.favorite_icon_description,
        R.id.button_more_options to R.string.content_description_more_options,
    )

    @Test
    fun theMoreButtonOfEveryRow() {
        val more = R.string.content_description_more_options
        assertControls(R.layout.item_horizontal_track, "song row", R.id.search_result_song_more_button to more)
        assertControls(R.layout.item_horizontal_album, "album row", R.id.album_more_button to more)
        assertControls(R.layout.item_horizontal_artist, "artist row", R.id.artist_more_button to more)
        assertControls(R.layout.item_horizontal_playlist, "playlist row", R.id.playlist_more_button to more)
        assertControls(R.layout.item_horizontal_share, "share row", R.id.share_button to more)
        assertControls(R.layout.item_horizontal_download, "download row", R.id.downloaded_item_more_button to more)
        assertControls(R.layout.item_horizontal_podcast_channel, "podcast channel row", R.id.podcast_channel_more_button to more)
        assertControls(R.layout.item_home_internet_radio_station, "radio row", R.id.internet_radio_station_more_button to more)
        assertControls(
            R.layout.item_home_podcast_episode, "podcast episode row",
            R.id.podcast_more_button to more,
            R.id.podcast_play_button to R.string.player_control_play,
            R.id.podcast_download_request_button to R.string.podcast_bottom_sheet_download,
        )
    }

    /** Cards and rows that open their item menu from a long press have a visible "More options" as well. */
    @Test
    fun theMoreButtonOfEveryCard() {
        val more = R.string.content_description_more_options
        assertControls(R.layout.item_library_album, "album card", R.id.album_card_more_button to more)
        assertControls(R.layout.item_library_artist_page_or_similar_album, "artist page album card", R.id.album_card_more_button to more)
        assertControls(R.layout.item_album_carousel, "album carousel card", R.id.album_card_more_button to more)
        assertControls(R.layout.item_library_catalogue_album, "album catalogue card", R.id.album_card_more_button to more)
        assertControls(R.layout.item_library_artist, "artist card", R.id.artist_card_more_button to more)
        assertControls(R.layout.item_artist_carousel, "artist carousel card", R.id.artist_card_more_button to more)
        assertControls(R.layout.item_library_catalogue_artist, "artist catalogue card", R.id.artist_card_more_button to more)
        assertControls(R.layout.item_library_similar_artist, "similar artist card", R.id.artist_card_more_button to more)
        assertControls(R.layout.item_home_discover_song, "discovery card", R.id.discover_song_more_button to more)
        assertControls(R.layout.item_home_similar_track, "made for you card", R.id.track_card_more_button to more)
        assertControls(R.layout.item_home_catalogue_podcast_channel, "podcast channel card", R.id.podcast_channel_card_more_button to more)
    }

    @Test
    fun theMoreButtonStaysBesideTheTitleAndTheTitleStillEndsWithDots() {
        // (layout, title, button): the title ends where the button starts, so it shrinks and is cut with an ellipsis.
        val cards = listOf(
            Triple(R.layout.item_library_album, R.id.album_name_label, R.id.album_card_more_button),
            Triple(R.layout.item_library_artist_page_or_similar_album, R.id.album_name_label, R.id.album_card_more_button),
            Triple(R.layout.item_album_carousel, R.id.album_name_label, R.id.album_card_more_button),
            Triple(R.layout.item_library_catalogue_album, R.id.album_name_label, R.id.album_card_more_button),
            Triple(R.layout.item_library_artist, R.id.artist_name_label, R.id.artist_card_more_button),
            Triple(R.layout.item_artist_carousel, R.id.artist_name_label, R.id.artist_card_more_button),
            Triple(R.layout.item_library_catalogue_artist, R.id.artist_name_label, R.id.artist_card_more_button),
            Triple(R.layout.item_library_similar_artist, R.id.artist_name_label, R.id.artist_card_more_button),
            Triple(R.layout.item_home_discover_song, R.id.title_discover_song_label, R.id.discover_song_more_button),
            Triple(R.layout.item_home_similar_track, R.id.title_track_label, R.id.track_card_more_button),
            Triple(R.layout.item_home_catalogue_podcast_channel, R.id.podcast_channel_title_label, R.id.podcast_channel_card_more_button),
        )
        for ((layout, title, button) in cards) {
            val root = inflate(layout) as androidx.constraintlayout.widget.ConstraintLayout
            val name = context.resources.getResourceEntryName(layout)
            val titleView = root.findViewById<android.widget.TextView>(title)
            val params = titleView.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            assertEquals("$name title ends at the more button", button, params.endToStart)
            assertEquals("$name title is cut with an ellipsis", android.text.TextUtils.TruncateAt.END, titleView.ellipsize)
        }
    }

    @Test
    fun theButtonsOfTheLibraryRows() {
        val play = R.string.player_control_play
        val open = R.string.content_description_open
        assertControls(R.layout.item_library_music_index, "index row", R.id.music_index_play_button to play, R.id.music_index_more_button to open)
        assertControls(R.layout.item_library_music_directory, "directory row", R.id.music_directory_play_button to play, R.id.music_directory_more_button to open)
        assertControls(R.layout.item_library_music_folder, "folder row", R.id.music_folder_more_button to open)
    }

    @Test
    fun theDeleteButtonOfASearchSuggestion() = assertControls(
        R.layout.item_search_suggestion, "search suggestion",
        R.id.search_suggestion_delete_icon to R.string.search_suggestion_delete_description,
    )

    @Test
    fun theIconButtonsOfTheEditorsAndTheListHeaders() {
        assertControls(R.layout.dialog_playlist_editor, "playlist editor", R.id.playlist_share_button to R.string.content_description_share)
        assertControls(R.layout.dialog_radio_editor, "radio editor", R.id.search_directory_button to null)
        val filter = R.string.content_description_filter
        // The sort buttons of the list pages carry their order as text ("Name"), so they are not
        // icon-only any more: ListPageLayoutTest checks that they are labelled.
        assertControls(R.layout.fragment_genre_catalogue, "genre catalogue", R.id.filter_genres_text_view_clickable to filter)
        assertControls(R.layout.fragment_filter, "genre filter", R.id.finish_filtering_text_view_clickable to R.string.content_description_done)
        assertControls(R.layout.fragment_podcast_channel_page, "podcast channel", R.id.podcast_episodes_filter_image_view to filter)
        assertControls(
            R.layout.fragment_song_list_page, "song list",
            R.id.song_list_shuffle_image_view to R.string.content_description_shuffle_button,
        )
    }

    @Test
    fun theMiniPlayerTitleKeepsItsRoom() {
        // The title ends at a barrier over the controls that are shown, so a hidden control gives its room back.
        val root = inflate(R.layout.player_header_bottom_sheet) as ViewGroup
        assertNotNull(root.findViewById<View>(R.id.player_header_title_barrier))
    }
}
