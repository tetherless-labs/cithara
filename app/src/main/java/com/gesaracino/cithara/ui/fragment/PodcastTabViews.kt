package com.gesaracino.cithara.ui.fragment

import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentHomeTabPodcastBinding
import com.gesaracino.cithara.ui.section.ListRetry
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.ui.section.SectionViews
import com.gesaracino.cithara.viewmodel.PullState

/**
 * What the Podcast tab's views show for the states of its two lists. The tab follows the state of its
 * channels: only [SectionState.EMPTY] (the server answered with no channel, or has no podcasts) says
 * "No podcasts yet" in the tab's own empty state, with Hide tab; offline, "Loading…" and "Couldn't update" are
 * the sections' messages, and the Newest podcasts section waits for the channels, so the tab says one thing. With
 * channels shown and no completed episode, Newest podcasts says "No content".
 *
 * While a pull runs, a list with nothing to show says nothing and offers nothing: the spinner is the sign. After three
 * seconds it says that the server is taking longer.
 *
 * With no channel to show and an answer without the list, the tab's empty state says that no list came, with
 * Retry and Hide tab (some servers have no podcasts at all). A list with nothing to show has Retry ([ListRetry]),
 * also offline once a load or a pull failed, and then says what happened.
 */
object PodcastTabViews {
    /** @return true when the tab says what happened, with Retry: it has no channel to show and a pull failed */
    @JvmStatic
    @JvmOverloads
    fun apply(
        bind: FragmentHomeTabPodcastBinding,
        channels: SectionState,
        newest: SectionState,
        channelsWithoutList: Boolean = false,
        newestWithoutList: Boolean = false,
        channelsFailed: Boolean = false,
        newestFailed: Boolean = false,
        pull: PullState = PullState(),
    ): Boolean {
        // While a pull runs the answer before it says nothing: the pull's own sentences do.
        val noList = channels == SectionState.NOTICE_ONLY && channelsWithoutList && !pull.running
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
        afterFailure(shownChannels, channelsFailed, pull, false, bind.podcastChannelsNotice, bind.podcastChannelsRetry)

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
        afterFailure(shownNewest, newestFailed, pull, newestWithoutList, bind.newestPodcastsNotice, bind.newestPodcastsRetry)
        return pull.problem != null && (bind.emptyPodcastRetry.isVisible || bind.podcastChannelsRetry.isVisible)
    }

    /** A list with nothing to show: while a pull runs, one sign; after a failure Retry, also offline, and what happened. */
    private fun afterFailure(
        state: SectionState,
        failed: Boolean,
        pull: PullState,
        withoutList: Boolean,
        message: TextView,
        retry: View,
    ) {
        val nothing = state == SectionState.LOADING || state == SectionState.NOTICE_ONLY ||
            state == SectionState.UNAVAILABLE_OFFLINE
        if (pull.running && nothing) {
            retry.isVisible = false
            message.isVisible = pull.slow
            if (pull.slow) message.setText(R.string.pull_slow_title)
            return
        }
        val told = pull.problem.emptyStateText
        if (state == SectionState.UNAVAILABLE_OFFLINE && (failed || told != 0)) retry.isVisible = true
        if (retry.isVisible && told != 0 && !withoutList) message.setText(told)
    }
}
