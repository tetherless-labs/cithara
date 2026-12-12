package com.gesaracino.cithara.ui.fragment

import android.view.View
import com.gesaracino.cithara.databinding.FragmentHomeTabPodcastBinding
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.ui.section.SectionViews

/**
 * What the Podcast tab's views show for the states of its two lists. The tab follows the state of its
 * channels: only [SectionState.EMPTY] (the server answered with no channel, or has no podcasts) shows
 * the tab's own empty state with Hide tab; offline, "Loading…" and "Couldn't update" are the sections'
 * messages, and the Newest podcasts section waits for the channels, so the tab says one thing. With
 * channels shown and no completed episode, Newest podcasts says "No content".
 */
object PodcastTabViews {
    @JvmStatic
    fun apply(bind: FragmentHomeTabPodcastBinding, channels: SectionState, newest: SectionState) {
        val noPodcasts = channels == SectionState.EMPTY
        bind.emptyPodcastLayout.visibility = if (noPodcasts) View.VISIBLE else View.GONE
        SectionViews.apply(
            if (noPodcasts) SectionState.HIDDEN else channels,
            bind.homePodcastChannelsSector, bind.podcastChannelsRecyclerView, bind.podcastChannelsNotice,
        )
        val channelsShown = channels == SectionState.DATA ||
            channels == SectionState.DATA_WITH_NOTICE ||
            channels == SectionState.DATA_SAVED_ONLY
        SectionViews.apply(
            if (channelsShown) newest else SectionState.HIDDEN,
            bind.homeNewestPodcastsSector, bind.newestPodcastsRecyclerView, bind.newestPodcastsNotice,
        )
    }
}
