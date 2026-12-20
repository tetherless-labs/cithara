package com.gesaracino.cithara.library.podcast

import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.models.PodcastEpisode

/**
 * The queued podcast changes laid over a list the server (or the cache) answered, as radio overlays its rows: a queued
 * channel or episode removal hides the item, a queued addition shows a channel that is not on the server's list yet.
 * The local intent is applied to every list the screens show, so it holds through refreshes, restarts, reconnections
 * and late answers. A change that was refused overlays nothing (the item shows as the server has it, the refusal is
 * announced and listed in the pending changes); a confirmed or discarded change has no row that overlays.
 * Pure: the answer is never modified.
 */
object PodcastOverlay {
    private fun overlays(action: PendingPodcastAction) =
        action.action != null && action.state != "refused" && action.state != "confirmed"

    private fun live(actions: List<PendingPodcastAction>?) = actions.orEmpty().filter(::overlays)

    @JvmStatic fun channels(channels: List<PodcastChannel>, actions: List<PendingPodcastAction>?): List<PodcastChannel> {
        val pending = live(actions)
        if (pending.isEmpty()) return channels
        val removedChannels = pending.filter { it.action == PodcastOutbox.CHANNEL }.mapNotNull { it.id }.toSet()
        val removedEpisodes = pending.filter { it.action == PodcastOutbox.EPISODE }.mapNotNull { it.id }.toSet()
        val shown = channels.filter { it.id !in removedChannels }.map { channel ->
            val episodes = channel.episodes
            if (episodes == null || episodes.none { it.id in removedEpisodes }) channel
            else copy(channel, episodes.filter { it.id !in removedEpisodes })
        }.toMutableList()
        for (add in pending.filter { it.action == PodcastOutbox.ADD }) {
            val url = add.feedUrl ?: continue
            if (shown.none { it.url == url }) shown += PodcastChannel(url = url, title = url, status = PENDING_STATUS)
        }
        return shown
    }

    @JvmStatic fun episodes(episodes: List<PodcastEpisode>, actions: List<PendingPodcastAction>?): List<PodcastEpisode> {
        val pending = live(actions)
        if (pending.isEmpty()) return episodes
        val removedChannels = pending.filter { it.action == PodcastOutbox.CHANNEL }.mapNotNull { it.id }.toSet()
        val removedEpisodes = pending.filter { it.action == PodcastOutbox.EPISODE }.mapNotNull { it.id }.toSet()
        return episodes.filter { it.id !in removedEpisodes && it.channelId !in removedChannels }
    }

    /** The episodes of one channel page: none when the channel itself is queued for removal. */
    @JvmStatic fun channelEpisodes(channelId: String?, episodes: List<PodcastEpisode>, actions: List<PendingPodcastAction>?): List<PodcastEpisode> {
        if (live(actions).any { it.action == PodcastOutbox.CHANNEL && it.id == channelId }) return emptyList()
        return episodes(episodes, actions)
    }

    private fun copy(channel: PodcastChannel, episodes: List<PodcastEpisode>) = PodcastChannel(
        episodes = episodes, id = channel.id, url = channel.url, title = channel.title, description = channel.description,
        coverArtId = channel.coverArtId, originalImageUrl = channel.originalImageUrl, status = channel.status, errorMessage = channel.errorMessage)

    /** True for the placeholder of a queued addition: it has no server id, so there is no page or menu to open. */
    @JvmStatic fun isPending(channel: PodcastChannel?): Boolean = channel?.status == PENDING_STATUS && channel.id == null

    /**
     * What tapping a channel does: [open] runs for a channel of the server, and nothing runs for a queued addition (its
     * card says it waits to sync; the pending changes list offers Discard). Returns whether [open] ran.
     */
    @JvmStatic fun openIfSettled(channel: PodcastChannel?, open: Runnable): Boolean {
        if (channel == null || isPending(channel)) return false
        open.run()
        return true
    }

    /** The status of a channel that is only a queued addition. */
    const val PENDING_STATUS = "pending"
}
