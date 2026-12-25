package com.gesaracino.cithara.subsonic.capability

import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore

/**
 * Every operation whose support [OperationCapabilities] decides, and the one place that builds the evaluator of a
 * server. An operation that is not listed here is never refused, so a feature that asks must be listed.
 */
object ServerOperations {
    const val GET_PODCASTS = "getPodcasts"
    const val GET_NEWEST_PODCASTS = "getNewestPodcasts"
    const val CREATE_PODCAST_CHANNEL = "createPodcastChannel"
    const val DELETE_PODCAST_CHANNEL = "deletePodcastChannel"
    const val DELETE_PODCAST_EPISODE = "deletePodcastEpisode"
    const val DOWNLOAD_PODCAST_EPISODE = "downloadPodcastEpisode"
    const val GET_SHARES = "getShares"
    const val CREATE_SHARE = "createShare"
    const val UPDATE_SHARE = "updateShare"
    const val DELETE_SHARE = "deleteShare"
    const val START_SCAN = "startScan"
    const val GET_SCAN_STATUS = "getScanStatus"

    /** Podcasts, shares, the library scan and internet radio. */
    @JvmField
    val MANAGED: Set<String> = setOf(
        GET_PODCASTS, GET_NEWEST_PODCASTS, CREATE_PODCAST_CHANNEL, DELETE_PODCAST_CHANNEL, DELETE_PODCAST_EPISODE,
        DOWNLOAD_PODCAST_EPISODE, GET_SHARES, CREATE_SHARE, UPDATE_SHARE, DELETE_SHARE, START_SCAN, GET_SCAN_STATUS,
    ) + RadioCapabilities.OPERATIONS

    /** The evaluator for [server], whatever server is active. */
    @JvmStatic
    @JvmOverloads
    fun forServer(server: String, store: ServerProfileStore = ServerProfileStore()): OperationCapabilities =
        OperationCapabilities(store = store, serverId = { server }, managed = MANAGED)

    /** The evaluator for the server that is active when it is asked. */
    @JvmStatic
    @JvmOverloads
    fun forActiveServer(store: ServerProfileStore = ServerProfileStore()): OperationCapabilities =
        OperationCapabilities(store = store, serverId = { ActiveServer.current() }, managed = MANAGED)
}
