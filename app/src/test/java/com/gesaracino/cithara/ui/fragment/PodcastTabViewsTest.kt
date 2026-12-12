package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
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
}
