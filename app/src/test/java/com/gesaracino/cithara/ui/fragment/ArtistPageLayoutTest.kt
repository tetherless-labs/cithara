package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.components.PageSwipeRefreshLayout
import com.gesaracino.cithara.ui.section.ArtistAlbumsViews
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.ui.section.SectionViews
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The artist page, top to bottom: the photo, the actions, Top songs, Albums, Appears on, Similar
 * artists, About. Inflated on the JVM with Robolectric.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: the legacy shadows measure every string as 0
class ArtistPageLayoutTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private fun inflate(): View =
        LayoutInflater.from(context).inflate(R.layout.fragment_artist_page, FrameLayout(context), false)

    @Test
    fun theSectionsFollowTheAgreedOrder() {
        val root = inflate()
        val content = root.findViewById<ViewGroup>(R.id.artist_page_content_layout)

        val order = listOf(
            R.id.artist_page_pull_notice,
            R.id.artist_page_pull_retry,
            R.id.artist_page_action_row,
            R.id.artist_page_top_songs_sector,
            R.id.artist_page_all_albums_sectors,
            R.id.artist_page_appears_on_sector,
            R.id.similar_artist_sector,
            R.id.artist_page_bio_sector,
        )
        assertEquals(order.map { name(it) }, (0 until content.childCount).map { name(content.getChildAt(it).id) })
    }

    @Test
    fun everySectionStartsHiddenAndShowsItsStateOnceItHasOne() {
        val root = inflate()

        for (id in listOf(
            R.id.artist_page_top_songs_sector, R.id.artist_page_all_albums_sectors, R.id.artist_page_appears_on_sector,
            R.id.similar_artist_sector, R.id.artist_page_bio_sector,
        )) {
            assertEquals("${name(id)} starts hidden", View.GONE, root.findViewById<View>(id).visibility)
        }
    }

    @Test
    fun theBioToggleButtonIsGoneFromTheActionRow() {
        val root = inflate()

        assertEquals(0, context.resources.getIdentifier("button_toggle_bio", "id", context.packageName))
        val row = root.findViewById<ViewGroup>(R.id.artist_page_action_row)
        val inRow = (0 until row.childCount).map { row.getChildAt(it).id }.filter { it != View.NO_ID }
        assertTrue(
            "Play, Shuffle, Artist mix and the heart, in that order, and no menu button in the row",
            inRow.take(4) == listOf(
                R.id.artist_page_play_button, R.id.artist_page_shuffle_button, R.id.artist_page_mix_button,
                R.id.button_favorite,
            ) && !inRow.contains(R.id.button_more_options),
        )
    }

    @Test
    fun theMenuIsInTheHeaderNextToTheBackArrow() {
        val root = inflate()
        val toolbar = root.findViewById<ViewGroup>(R.id.anim_toolbar)
        val menu = toolbar.findViewById<View>(R.id.button_more_options)

        assertNotNull("the menu button is in the header's toolbar", menu)
        assertEquals(context.getString(R.string.content_description_more_options), menu.contentDescription)
        assertEquals(dp(48), menu.layoutParams.width)
        assertEquals(dp(48), menu.layoutParams.height)
        // Gravity.END resolves to the right edge (5) when the toolbar's own gravity mask is read as a raw value.
        val gravity = (menu.layoutParams as androidx.appcompat.widget.Toolbar.LayoutParams).gravity
        assertTrue("the menu is at the end of the toolbar", gravity and android.view.Gravity.END == android.view.Gravity.END || gravity and android.view.Gravity.RIGHT == android.view.Gravity.RIGHT)
    }

    @Test
    fun thePhotoHasAScrimAtTheTopAndAtTheBottom() {
        val root = inflate()

        assertNotNull(root.findViewById<View>(R.id.artist_scrim_top))
        assertNotNull(root.findViewById<View>(R.id.artist_scrim_bottom))
        assertEquals(android.view.Gravity.TOP, gravity(root.findViewById(R.id.artist_scrim_top)))
        assertEquals(android.view.Gravity.BOTTOM, gravity(root.findViewById(R.id.artist_scrim_bottom)))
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

    @Test
    fun theWholePageIsInsideItsPullLayoutWhichIsTheRoot() {
        val root = inflate()

        assertTrue("the root is the pull layout", root is PageSwipeRefreshLayout)
        assertEquals(R.id.artist_page_swipe_refresh, root.id)
        val coordinator = root.findViewById<View>(R.id.layout)
        assertTrue("the page is a CoordinatorLayout inside it", coordinator is androidx.coordinatorlayout.widget.CoordinatorLayout)
        assertTrue(isInside(coordinator, root))
        // The header with the toolbar and the scrolling content are what the pull layout watches.
        assertTrue(isInside(root.findViewById(R.id.appbar), coordinator))
        assertTrue(isInside(root.findViewById(R.id.fragment_artist_page_nested_scroll_view), coordinator))
        assertTrue(isInside(root.findViewById(R.id.anim_toolbar), root.findViewById(R.id.appbar)))
    }

    @Test
    fun thePullLayoutFillsTheScreenAndTheHeaderStillDrawsUnderTheStatusBar() {
        val root = inflate()
        val coordinator = root.findViewById<View>(R.id.layout)

        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, root.layoutParams.width)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, root.layoutParams.height)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, coordinator.layoutParams.width)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, coordinator.layoutParams.height)
        // No padding or system-window flag was added around the header: the photo goes under the status bar as before.
        assertFalse(root.fitsSystemWindows)
        assertEquals(0, root.paddingTop)
        assertEquals(0, coordinator.paddingTop)
    }

    @Test
    fun theScrollTargetsCanBeSetOnThePullLayout() {
        val root = inflate() as PageSwipeRefreshLayout

        root.setScrollTargets(
            root.findViewById(R.id.appbar),
            root.findViewById(R.id.fragment_artist_page_nested_scroll_view),
        )

        assertEquals(0, root.appBarOffset)
    }

    // ---- Albums: the section rule, with its own title row only where the adapter's titles are not shown

    private fun albumsTitleRow(root: View) = root.findViewById<ViewGroup>(R.id.artist_albums_title_row)
    private fun albumsNotice(root: View) = root.findViewById<TextView>(R.id.artist_albums_notice)

    private fun applyAlbums(root: View, state: SectionState) = ArtistAlbumsViews.apply(
        state, root.findViewById(R.id.artist_page_all_albums_sectors), albumsTitleRow(root),
        root.findViewById(R.id.all_albums_recycler_view), albumsNotice(root),
    )

    @Test
    fun theAlbumsTitleRowShowsInEveryStateButTheDataStates() {
        for (state in SectionState.values().filter { it != SectionState.HIDDEN }) {
            val root = inflate()
            assertEquals("the title row starts hidden", View.GONE, albumsTitleRow(root).visibility)

            applyAlbums(root, state)

            val data = state == SectionState.DATA || state == SectionState.DATA_WITH_NOTICE || state == SectionState.DATA_SAVED_ONLY
            assertEquals("title row in $state", if (data) View.GONE else View.VISIBLE, albumsTitleRow(root).visibility)
            assertEquals("showsOwnTitle in $state", !data, ArtistAlbumsViews.showsOwnTitle(state))
        }
    }

    @Test
    fun theAlbumsTitleRowGoesWhenTheAlbumsComeAndBackWhenTheyDoNot() {
        val root = inflate()

        applyAlbums(root, SectionState.LOADING)
        assertEquals(View.VISIBLE, albumsTitleRow(root).visibility)
        applyAlbums(root, SectionState.DATA)
        assertEquals("never two Albums titles: the adapter's are shown", View.GONE, albumsTitleRow(root).visibility)
        applyAlbums(root, SectionState.DATA_WITH_NOTICE)
        assertEquals(View.GONE, albumsTitleRow(root).visibility)
        applyAlbums(root, SectionState.UNAVAILABLE_OFFLINE)
        assertEquals(View.VISIBLE, albumsTitleRow(root).visibility)
    }

    @Test
    fun theAlbumsNoticeAndTheListFollowSectionViews() {
        for (state in SectionState.values()) {
            val root = inflate()

            applyAlbums(root, state)

            val data = state == SectionState.DATA || state == SectionState.DATA_WITH_NOTICE || state == SectionState.DATA_SAVED_ONLY
            val hidden = state == SectionState.HIDDEN
            val list = root.findViewById<View>(R.id.all_albums_recycler_view)
            assertEquals("section in $state", if (hidden) View.GONE else View.VISIBLE, root.findViewById<View>(R.id.artist_page_all_albums_sectors).visibility)
            // The whole section is gone for HIDDEN, so its content is not touched then.
            if (!hidden) assertEquals("list in $state", if (data) View.VISIBLE else View.GONE, list.visibility)
            val text = noticeText(state)
            assertEquals("notice in $state", if (text == null) View.GONE else View.VISIBLE, albumsNotice(root).visibility)
            if (text != null) assertEquals(text, albumsNotice(root).text.toString())
        }
    }

    @Test
    fun theAlbumsTitleRowIsBuiltLikeTheOtherSectionsAndSitsAboveTheNoticeAndTheList() {
        val root = inflate()
        val sector = root.findViewById<ViewGroup>(R.id.artist_page_all_albums_sectors)
        val row = albumsTitleRow(root)
        val title = row.getChildAt(0) as TextView

        assertEquals("the row is in the Albums section", sector, row.parent)
        assertEquals(sector, albumsNotice(root).parent)
        assertEquals("the title row is first", 0, sector.indexOfChild(row))
        assertEquals("the notice is under it", 1, sector.indexOfChild(albumsNotice(root)))
        assertEquals("the list is last", 2, sector.indexOfChild(root.findViewById(R.id.all_albums_recycler_view)))
        assertEquals(context.getString(R.string.artist_page_title_album_section), title.text.toString())
        // The same row and title as the Top songs section.
        val topSongsRow = root.findViewById<ViewGroup>(R.id.artist_page_top_songs_sector).getChildAt(0) as ViewGroup
        val topSongsTitle = topSongsRow.getChildAt(0) as TextView
        assertEquals(topSongsRow.minimumHeight, row.minimumHeight)
        assertEquals(topSongsRow.paddingStart, row.paddingStart)
        assertEquals(topSongsTitle.textSize, title.textSize, 0.01f)
        assertEquals(topSongsTitle.currentTextColor, title.currentTextColor)
    }

    @Test
    fun theOldAlbumsSentenceIsGone() {
        assertEquals(0, context.resources.getIdentifier("artist_page_albums_unavailable", "string", context.packageName))
        assertEquals(0, context.resources.getIdentifier("artist_albums_unavailable_text_view", "id", context.packageName))
        assertEquals(0, context.resources.getIdentifier("artist_albums_unavailable_title_row", "id", context.packageName))
    }

    // ---- Top songs, More like this and About: the section rule of every screen (SectionViews)

    /** One of the three sections: its views, which are the content and which keep their own rule inside it. */
    private inner class Extra(
        val label: String,
        val sector: Int,
        val notice: Int,
        /** The one view SectionViews shows or hides as the content. */
        val content: Int,
        /** Views inside the content that keep their own visibility rule. */
        val inside: List<Int>,
    ) {
        fun sector(root: View) = root.findViewById<ViewGroup>(sector)
        fun notice(root: View) = root.findViewById<TextView>(notice)
        fun content(root: View) = root.findViewById<View>(content)
        fun apply(root: View, state: SectionState) =
            SectionViews.apply(state, sector(root), content(root), notice(root))
    }

    private val extras = listOf(
        Extra(
            "Top songs", R.id.artist_page_top_songs_sector, R.id.artist_top_songs_unavailable_text_view,
            R.id.artist_top_songs_content,
            listOf(R.id.most_streamed_song_recycler_view, R.id.most_streamed_song_text_view_clickable),
        ),
        Extra(
            "Appears on", R.id.artist_page_appears_on_sector, R.id.artist_appears_on_notice,
            R.id.appears_on_recycler_view, emptyList(),
        ),
        Extra(
            "More like this", R.id.similar_artist_sector, R.id.artist_similar_artists_unavailable_text_view,
            R.id.similar_artists_recycler_view, emptyList(),
        ),
        Extra(
            "About", R.id.artist_page_bio_sector, R.id.artist_bio_unavailable_text_view,
            R.id.artist_bio_content,
            listOf(R.id.bio_text_view, R.id.bio_toggle_text_view, R.id.bio_last_fm_text_view),
        ),
    )

    private fun noticeText(state: SectionState): String? = when (state) {
        SectionState.DATA, SectionState.HIDDEN -> null
        SectionState.DATA_WITH_NOTICE, SectionState.NOTICE_ONLY -> context.getString(R.string.section_update_failed)
        SectionState.DATA_SAVED_ONLY -> context.getString(R.string.section_saved_only)
        SectionState.UNAVAILABLE_OFFLINE -> context.getString(R.string.section_offline_nothing_saved)
        SectionState.EMPTY -> context.getString(R.string.section_empty)
        SectionState.LOADING -> context.getString(R.string.section_loading)
    }

    @Test
    fun eachSectionHasAHiddenNoticeBetweenItsTitleRowAndItsContentWithNoTextOfItsOwn() {
        for (extra in extras) {
            val root = inflate()
            val sector = extra.sector(root)
            val notice = extra.notice(root)

            assertEquals("${extra.label}: the notice starts hidden", View.GONE, notice.visibility)
            assertEquals("${extra.label}: the notice is in the section", sector, notice.parent)
            assertEquals("${extra.label}: the content is in the section", sector, extra.content(root).parent)
            val titleRow = sector.getChildAt(0) as ViewGroup
            assertTrue("${extra.label}: the title row is first", (titleRow.getChildAt(0) as TextView).text.isNotEmpty())
            assertEquals("${extra.label}: the notice is right under the title row", 1, sector.indexOfChild(notice))
            assertEquals("${extra.label}: the content is under the notice", 2, sector.indexOfChild(extra.content(root)))
            assertEquals("${extra.label}: SectionViews fills the text", "", notice.text.toString())
        }
    }

    @Test
    fun theContentOfEachSectionHoldsItsViews() {
        val root = inflate()

        for (extra in extras) {
            val content = extra.content(root)
            for (id in extra.inside) {
                assertTrue("${extra.label}: ${name(id)} is in the content", id == extra.content || isInside(root.findViewById(id), content))
            }
        }
        // The things that keep their own rule start hidden, so a section never flashes them.
        assertEquals(View.GONE, root.findViewById<View>(R.id.most_streamed_song_text_view_clickable).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.bio_toggle_text_view).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.bio_last_fm_text_view).visibility)
    }

    @Test
    fun theNoticesLookLikeThoseOfHomeAndLibrary() {
        // The notices of Home and Library use the SectionNotice style, which SectionViews expects: a
        // centered line, the screen's margins, hidden until a state shows it.
        val reference = TextView(context, null, 0, R.style.SectionNotice)
        val root = inflate()
        val margin = context.resources.getDimensionPixelSize(R.dimen.screen_margin)

        val notices = extras.associate { it.label to it.notice(root) } + ("Albums" to albumsNotice(root))
        for ((label, notice) in notices) {
            val params = notice.layoutParams as ViewGroup.MarginLayoutParams

            assertEquals(label, reference.gravity, notice.gravity)
            assertEquals(label, reference.textAlignment, notice.textAlignment)
            assertEquals(label, reference.paddingStart, notice.paddingStart)
            assertEquals(label, reference.textSize, notice.textSize, 0.01f)
            assertEquals(label, reference.currentTextColor, notice.currentTextColor)
            assertEquals(label, context.resources.getDimensionPixelSize(R.dimen.section_notice_margin_top), params.topMargin)
            assertEquals(label, context.resources.getDimensionPixelSize(R.dimen.section_notice_margin_bottom), params.bottomMargin)
            assertEquals(label, margin, params.marginStart)
            assertEquals(label, margin, params.marginEnd)
            assertEquals(label, View.GONE, notice.visibility)
        }
    }

    @Test
    fun everyStateShowsTheRightViewsAndTheStandardText() {
        for (extra in extras) {
            for (state in SectionState.values()) {
                val root = inflate()

                extra.apply(root, state)

                val hidden = state == SectionState.HIDDEN
                val withData = state == SectionState.DATA || state == SectionState.DATA_WITH_NOTICE || state == SectionState.DATA_SAVED_ONLY
                val text = noticeText(state)
                val label = "${extra.label} in $state"
                assertEquals("$label: the section", if (hidden) View.GONE else View.VISIBLE, extra.sector(root).visibility)
                assertEquals("$label: the title row stays", View.VISIBLE, extra.sector(root).getChildAt(0).visibility)
                // The whole section is gone for HIDDEN, so its content is not touched then.
                if (!hidden) assertEquals("$label: the content", if (withData) View.VISIBLE else View.GONE, extra.content(root).visibility)
                assertEquals("$label: the notice", if (text == null) View.GONE else View.VISIBLE, extra.notice(root).visibility)
                if (text != null) assertEquals("$label: the text", text, extra.notice(root).text.toString())
            }
        }
    }

    @Test
    fun theTextsAreTheStandardOnesOfEveryScreen() {
        assertEquals("Loading…", context.getString(R.string.section_loading))
        assertEquals("You're offline, and nothing is saved on your device yet", context.getString(R.string.section_offline_nothing_saved))
        assertEquals("Couldn't update", context.getString(R.string.section_update_failed))
        assertEquals("No content", context.getString(R.string.section_empty))
        for (name in listOf("artist_page_top_songs_unavailable", "artist_page_similar_artists_unavailable", "artist_page_bio_unavailable")) {
            assertEquals("$name is gone: the sections use the standard texts", 0, context.resources.getIdentifier(name, "string", context.packageName))
        }
    }

    @Test
    fun theNoticeIsAPlaceholderBoxWithoutDataAndALineAboveTheDataWithIt() {
        for (extra in extras) {
            val root = inflate()

            extra.apply(root, SectionState.EMPTY)
            assertNotNull("${extra.label}: a box in place of the content", extra.notice(root).background)

            extra.apply(root, SectionState.DATA_WITH_NOTICE)
            assertEquals("${extra.label}: a plain line above the content", null, extra.notice(root).background)
        }
    }

    @Test
    fun aSectionIsIndependentOfTheOthers() {
        val root = inflate()

        extras.forEach { it.apply(root, SectionState.UNAVAILABLE_OFFLINE) }

        assertEquals("Albums has not been given a state", View.GONE, root.findViewById<View>(R.id.artist_page_all_albums_sectors).visibility)
        assertEquals(View.GONE, albumsNotice(root).visibility)
    }

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theActionsFitA360dpScreen() = assertActionsFit(1f)

    @Test @Config(qualifiers = "w360dp-h640dp")
    fun theActionsFitA360dpScreenAtALargeTextSize() = assertActionsFit(1.5f)

    @Test @Config(qualifiers = "w390dp-h800dp")
    fun theActionsAreOnOneLineAt390dp() = assertOneLine(390)

    @Test @Config(qualifiers = "w427dp-h900dp")
    fun theActionsAreOnOneLineAt427dp() = assertOneLine(427)

    /** The Italian labels are longer: the buttons may wrap, but nothing is clipped and the heart stays on the first line. */
    @Test @Config(qualifiers = "it-w390dp-h800dp")
    fun theActionsFitAt390dpInItalian() = assertActionsFit(1f, 390)

    /** "Riproduci", "Casuale", "Mix artista" and the heart: the Italian labels are short enough for one line on a 411 dp phone. */
    @Test @Config(qualifiers = "it-w411dp-h900dp")
    fun theActionsAreOnOneLineAt411dpInItalian() = assertOneLine(411)

    /** Play, Shuffle, Artist mix and the heart share one line (the same top) at normal text size. */
    private fun assertOneLine(widthDp: Int) {
        RuntimeEnvironment.setFontScale(1f)
        val row = layOutActionRow(dp(widthDp))

        val tops = ACTIONS.associate { name(it) to row.findViewById<View>(it).top }
        assertEquals("the actions are not on one line at $widthDp dp: $tops", 1, tops.values.toSet().size)
    }

    /** Every action is inside the row, at least 48 dp high and 48 dp wide, whatever the text size. */
    private fun assertActionsFit(fontScale: Float, widthDp: Int = 360) {
        RuntimeEnvironment.setFontScale(fontScale)
        val width = dp(widthDp)
        val row = layOutActionRow(width)

        for (id in ACTIONS) {
            val view = row.findViewById<View>(id)
            val where = "${name(id)} at font scale $fontScale"
            assertTrue("$where is ${view.width}x${view.height} px, under 48 dp", view.width >= dp(48) && view.height >= dp(48))
            assertTrue("$where starts outside the row", view.left >= 0)
            assertTrue("$where ends outside the row (${view.right} of $width)", view.right <= width)
        }
        // When the buttons wrap, the heart stays on the first line, at the end of the row.
        val heart = row.findViewById<View>(R.id.button_favorite)
        assertEquals("the heart is not on the first line", row.paddingTop, heart.top)
    }

    private fun layOutActionRow(width: Int): ViewGroup {
        val row = inflate().findViewById<ViewGroup>(R.id.artist_page_action_row)
        row.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        row.layout(0, 0, width, row.measuredHeight)
        return row
    }

    private companion object {
        val ACTIONS = listOf(
            R.id.artist_page_play_button, R.id.artist_page_shuffle_button, R.id.artist_page_mix_button,
            R.id.button_favorite,
        )
    }

    private fun gravity(view: View) = (view.layoutParams as FrameLayout.LayoutParams).gravity

    private fun name(id: Int) = context.resources.getResourceEntryName(id)
}
