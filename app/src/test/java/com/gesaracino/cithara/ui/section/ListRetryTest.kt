package com.gesaracino.cithara.ui.section

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentHomeTabMusicBinding
import com.gesaracino.cithara.databinding.FragmentPodcastChannelCatalogueBinding
import com.gesaracino.cithara.databinding.FragmentPodcastChannelPageBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Shares section, the podcast channel catalogue and the channel page on their real layouts, through the same two
 * calls their screens make: what each state says, and where Retry is (the Podcast tab is PodcastTabViewsTest's).
 */
@RunWith(AndroidJUnit4::class)
class ListRetryTest {
    private val context: Context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.AppTheme)
    private val inflater = LayoutInflater.from(context)

    /** One state of a list, what it says when there is nothing to show, and whether Retry is offered. */
    private data class Case(val state: SectionState, val noList: Boolean, val says: String?, val retry: Boolean)

    private fun cases(missing: String, empty: String) = listOf(
        Case(SectionState.NOTICE_ONLY, true, missing, true),
        Case(SectionState.NOTICE_ONLY, false, "Couldn't update", true),
        // Content on screen keeps today's line, whatever the last answer was.
        Case(SectionState.DATA_WITH_NOTICE, true, "Couldn't update", false),
        Case(SectionState.DATA, false, null, false),
        Case(SectionState.UNAVAILABLE_OFFLINE, true, "You're offline, and nothing is saved on your device yet", false),
        Case(SectionState.EMPTY, false, empty, false),
        Case(SectionState.LOADING, true, "Loading…", false),
    )

    private fun shown(view: TextView): String? = view.text.toString().takeIf { view.visibility == View.VISIBLE }

    private fun assertLargeEnough(retry: View) {
        retry.measure(
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        assertTrue("Retry is ${retry.measuredHeight}px high", retry.measuredHeight >= 48 * context.resources.displayMetrics.density)
        assertEquals("Retry", (retry as TextView).text.toString())
    }

    @Test
    fun theSharesSectionOnHome() {
        val bind = FragmentHomeTabMusicBinding.inflate(inflater, FrameLayout(context), false)

        for (case in cases("The server didn't send a list of shares.", "No content")) {
            SectionViews.apply(case.state, bind.sharesSector, bind.sharesRecyclerView, bind.sharesNotice)
            ListRetry.apply(case.state, bind.sharesNotice, bind.sharesRetry, case.noList, R.string.share_list_missing)

            assertEquals(case.toString(), case.says, shown(bind.sharesNotice))
            assertEquals(case.toString(), case.retry, bind.sharesRetry.visibility == View.VISIBLE)
            val content = case.state == SectionState.DATA || case.state == SectionState.DATA_WITH_NOTICE
            assertEquals(case.toString(), content, bind.sharesRecyclerView.visibility == View.VISIBLE)
        }
        assertLargeEnough(bind.sharesRetry)
    }

    /** The control: a section of another list says what it did, and has no Retry. */
    @Test
    fun anotherSectionIsAsBefore() {
        val bind = FragmentHomeTabMusicBinding.inflate(inflater, FrameLayout(context), false)

        SectionViews.apply(
            SectionState.NOTICE_ONLY, bind.homeRecentlyAddedAlbumsSector, bind.recentlyAddedAlbumsRecyclerView,
            bind.recentlyAddedAlbumsNotice,
        )

        assertEquals("Couldn't update", shown(bind.recentlyAddedAlbumsNotice))
        val sector = bind.homeRecentlyAddedAlbumsSector
        val texts = (0 until sector.childCount).map { sector.getChildAt(it) }
            .filter { it.visibility == View.VISIBLE }.filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(texts.toString(), "Retry" !in texts)
    }

    @Test
    fun thePodcastChannelCatalogue() {
        val bind = FragmentPodcastChannelCatalogueBinding.inflate(inflater, FrameLayout(context), false)
        val retry = bind.podcastChannelCatalogueRetryButton

        for (case in cases("The server didn't send a podcast list.", "No podcasts yet")) {
            ScreenViews.apply(
                case.state, bind.podcastChannelCatalogueRecyclerView, bind.podcastChannelCatalogueEmptyLayout,
                bind.podcastChannelCatalogueMessageTextView, bind.podcastChannelCatalogueNoticeTextView,
                R.string.podcast_info_empty_title,
            )
            ListRetry.apply(case.state, bind.podcastChannelCatalogueMessageTextView, retry, case.noList, R.string.podcast_list_missing)

            val says = shown(bind.podcastChannelCatalogueNoticeTextView)
                ?: shown(bind.podcastChannelCatalogueMessageTextView).takeIf { bind.podcastChannelCatalogueEmptyLayout.visibility == View.VISIBLE }
            assertEquals(case.toString(), case.says, says)
            assertEquals(case.toString(), case.retry, retry.visibility == View.VISIBLE)
        }
        assertLargeEnough(retry)
    }

    @Test
    fun thePodcastChannelPage() {
        val bind = FragmentPodcastChannelPageBinding.inflate(inflater, FrameLayout(context), false)
        val retry = bind.podcastEpisodesRetryButton

        for (case in cases("The server didn't send a list of episodes.", "No episodes available")) {
            ScreenViews.apply(
                case.state, bind.podcastEpisodesRecyclerView, bind.podcastEpisodesEmptyLayout,
                bind.podcastEpisodesMessageTextView, bind.podcastEpisodesNoticeTextView,
                R.string.podcast_channel_page_title_no_episode_available,
            )
            ListRetry.apply(case.state, bind.podcastEpisodesMessageTextView, retry, case.noList, R.string.podcast_episode_list_missing)

            val says = shown(bind.podcastEpisodesNoticeTextView)
                ?: shown(bind.podcastEpisodesMessageTextView).takeIf { bind.podcastEpisodesEmptyLayout.visibility == View.VISIBLE }
            assertEquals(case.toString(), case.says, says)
            assertEquals(case.toString(), case.retry, retry.visibility == View.VISIBLE)
        }
        assertLargeEnough(retry)
    }

    @Test
    fun aTapAsksAndTalkBackHearsWhichList() {
        val bind = FragmentHomeTabMusicBinding.inflate(inflater, FrameLayout(context), false)
        var taps = 0

        ListRetry.onTap(bind.sharesRetry, R.string.home_title_shares) { taps++ }
        bind.sharesRetry.performClick()

        assertEquals(1, taps)
        assertEquals("Retry: Shares", bind.sharesRetry.contentDescription.toString())
    }
}
