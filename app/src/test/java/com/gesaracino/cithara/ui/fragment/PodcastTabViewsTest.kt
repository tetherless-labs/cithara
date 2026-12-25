package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentHomeTabPodcastBinding
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * COR-10: the Podcast tab's views on the real layout, through the code `HomeTabPodcastFragment.showPodcasts`
 * calls (the fragment itself needs MainActivity). The view model's side (channels exist and no episode is
 * completed gives EMPTY for Newest) is covered by PodcastViewModelTest.
 */
@RunWith(AndroidJUnit4::class)
class PodcastTabViewsTest {
    private val context: Context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.AppTheme)

    private fun bind() = FragmentHomeTabPodcastBinding.inflate(LayoutInflater.from(context), FrameLayout(context), false)

    @Test
    fun newestPodcastsSaysNoContentWhenThereAreChannelsAndNoCompletedEpisode() {
        val bind = bind()

        PodcastTabViews.apply(bind, SectionState.DATA, SectionState.EMPTY)

        assertEquals(View.VISIBLE, bind.homeNewestPodcastsSector.visibility)
        assertEquals("No content", bind.newestPodcastsNotice.text.toString())
        assertEquals(View.GONE, bind.newestPodcastsRecyclerView.visibility)
        assertEquals(View.GONE, bind.emptyPodcastLayout.visibility)
    }

    @Test
    fun newestPodcastsShowsItsEpisodesWhenThereAreSome() {
        val bind = bind()

        PodcastTabViews.apply(bind, SectionState.DATA, SectionState.DATA)

        assertEquals(View.VISIBLE, bind.newestPodcastsRecyclerView.visibility)
    }

    @Test
    fun noChannelsShowsTheTabsOwnEmptyStateAndHidesBothSections() {
        val bind = bind()

        PodcastTabViews.apply(bind, SectionState.EMPTY, SectionState.EMPTY)

        assertEquals(View.VISIBLE, bind.emptyPodcastLayout.visibility)
        assertEquals(View.GONE, bind.homePodcastChannelsSector.visibility)
        assertEquals(View.GONE, bind.homeNewestPodcastsSector.visibility)
    }

    @Test
    fun newestPodcastsWaitsForTheChannels() {
        val bind = bind()

        PodcastTabViews.apply(bind, SectionState.UNAVAILABLE_OFFLINE, SectionState.EMPTY)

        assertEquals(View.GONE, bind.emptyPodcastLayout.visibility)
        assertEquals(View.GONE, bind.homeNewestPodcastsSector.visibility)
    }

    private fun shown(view: TextView): String? = view.text.toString().takeIf { view.visibility == View.VISIBLE }

    @Test
    fun anAnswerWithoutAListSaysSoWithRetryAndHideTab() {
        val bind = bind()

        PodcastTabViews.apply(bind, SectionState.NOTICE_ONLY, SectionState.NOTICE_ONLY, true, true)

        assertEquals(View.VISIBLE, bind.emptyPodcastLayout.visibility)
        assertEquals("The server didn't send a podcast list.", shown(bind.titleEmptyDescriptionLabel))
        assertEquals(View.VISIBLE, bind.emptyPodcastRetry.visibility)
        assertEquals(View.VISIBLE, bind.hideSectionButton.visibility)
        assertEquals(View.GONE, bind.homePodcastChannelsSector.visibility)
        assertEquals(View.GONE, bind.homeNewestPodcastsSector.visibility)
    }

    @Test
    fun aRealEmptyListKeepsItsTextWithoutRetryAlsoAfterTheOtherMessage() {
        val bind = bind()
        PodcastTabViews.apply(bind, SectionState.NOTICE_ONLY, SectionState.EMPTY, true, false)

        PodcastTabViews.apply(bind, SectionState.EMPTY, SectionState.EMPTY, false, false)

        assertEquals("No podcasts yet", shown(bind.titleEmptyDescriptionLabel))
        assertEquals(View.VISIBLE, bind.hideSectionButton.visibility)
        assertEquals(View.GONE, bind.emptyPodcastRetry.visibility)
    }

    @Test
    fun withoutAnAnswerTheSectionSaysCouldntUpdateWithRetryAndNoHideTab() {
        val bind = bind()

        PodcastTabViews.apply(bind, SectionState.NOTICE_ONLY, SectionState.NOTICE_ONLY, false, false)

        assertEquals(View.GONE, bind.emptyPodcastLayout.visibility)
        assertEquals("Couldn't update", shown(bind.podcastChannelsNotice))
        assertEquals(View.VISIBLE, bind.podcastChannelsRetry.visibility)
    }

    @Test
    fun offlineKeepsItsTextWithoutRetry() {
        val bind = bind()

        PodcastTabViews.apply(bind, SectionState.UNAVAILABLE_OFFLINE, SectionState.UNAVAILABLE_OFFLINE, true, true)

        assertEquals("You're offline, and nothing is saved on your device yet", shown(bind.podcastChannelsNotice))
        assertEquals(View.GONE, bind.podcastChannelsRetry.visibility)
        assertEquals(View.GONE, bind.emptyPodcastLayout.visibility)
    }

    @Test
    fun channelsOnScreenStayWithTodaysLine() {
        val bind = bind()

        PodcastTabViews.apply(bind, SectionState.DATA_WITH_NOTICE, SectionState.DATA_WITH_NOTICE, true, true)

        assertEquals("Couldn't update", shown(bind.podcastChannelsNotice))
        assertEquals(View.VISIBLE, bind.podcastChannelsRecyclerView.visibility)
        assertEquals(View.VISIBLE, bind.newestPodcastsRecyclerView.visibility)
        assertEquals(View.GONE, bind.podcastChannelsRetry.visibility)
        assertEquals(View.GONE, bind.newestPodcastsRetry.visibility)
        assertEquals(View.GONE, bind.emptyPodcastLayout.visibility)
    }

    @Test
    fun theNewestEpisodesWithNothingToShowUnderTheChannelsHaveTheirOwnRetryAndNoHideTab() {
        val bind = bind()

        PodcastTabViews.apply(bind, SectionState.DATA, SectionState.NOTICE_ONLY, false, true)

        assertEquals("The server didn't send a podcast list.", shown(bind.newestPodcastsNotice))
        assertEquals(View.VISIBLE, bind.newestPodcastsRetry.visibility)
        assertEquals(View.GONE, bind.emptyPodcastLayout.visibility)

        PodcastTabViews.apply(bind, SectionState.DATA, SectionState.NOTICE_ONLY, false, false)

        assertEquals("Couldn't update", shown(bind.newestPodcastsNotice))
        assertEquals(View.VISIBLE, bind.newestPodcastsRetry.visibility)
    }
}
