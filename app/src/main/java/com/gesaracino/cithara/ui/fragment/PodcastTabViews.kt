package com.gesaracino.cithara.ui.fragment

import android.view.View
import androidx.core.view.isVisible
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentHomeTabPodcastBinding
import com.gesaracino.cithara.ui.section.ListRetry
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.ui.section.SectionViews

/**
 * What the Podcast tab's views show for the states of its two lists. The tab follows the state of its
 * channels: only [SectionState.EMPTY] (the server answered with no channel, or has no podcasts) says
 * "No podcasts yet" in the tab's own empty state, with Hide tab; offline, "Loading…" and "Couldn't update" are
 * the sections' messages, and the Newest podcasts section waits for the channels, so the tab says one thing. With
 * channels shown and no completed episode, Newest podcasts says "No content".
 *
 * With no channel to show and an answer without the list, the tab's empty state says that no list came, with
 * Retry and Hide tab (some servers have no podcasts at all). A list with nothing to show has Retry ([ListRetry]).
 */
object PodcastTabViews {
    @JvmStatic
    @JvmOverloads
    fun apply(
        bind: FragmentHomeTabPodcastBinding,
        channels: SectionState,
        newest: SectionState,
        channelsWithoutList: Boolean = false,
        newestWithoutList: Boolean = false,
    ) {
        val noList = channels == SectionState.NOTICE_ONLY && channelsWithoutList
        val tabState = channels == SectionState.EMPTY || noList
        bind.emptyPodcastLayout.visibility = if (tabState) View.VISIBLE else View.GONE
        bind.titleEmptyDescriptionLabel.setText(if (noList) R.string.podcast_list_missing else R.string.podcast_info_empty_title)
        bind.emptyPodcastRetry.isVisible = noList

        val shownChannels = if (tabState) SectionState.HIDDEN else channels
        SectionViews.apply(
            shownChannels,
            bind.homePodcastChannelsSector, bind.podcastChannelsRecyclerView, bind.podcastChannelsNotice,
        )
        ListRetry.apply(
            shownChannels, bind.podcastChannelsNotice, bind.podcastChannelsRetry, false, R.string.podcast_list_missing,
        )

        val channelsShown = channels == SectionState.DATA ||
            channels == SectionState.DATA_WITH_NOTICE ||
            channels == SectionState.DATA_SAVED_ONLY
        val shownNewest = if (channelsShown) newest else SectionState.HIDDEN
        SectionViews.apply(
            shownNewest,
            bind.homeNewestPodcastsSector, bind.newestPodcastsRecyclerView, bind.newestPodcastsNotice,
        )
        ListRetry.apply(
            shownNewest, bind.newestPodcastsNotice, bind.newestPodcastsRetry, newestWithoutList, R.string.podcast_list_missing,
        )
    }
}
