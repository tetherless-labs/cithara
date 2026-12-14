package com.gesaracino.cithara.service

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import com.gesaracino.cithara.subsonic.models.Child

/**
 * Where the copy of a queued item on the phone is looked up (REQ-010). A podcast episode is queued under its episode id
 * (media id and extras `id`), with its stream id in the extras `streamId`; its download is a song download keyed by the
 * stream id. An item built from a download row (the Downloads screen) already carries the stream id as its id.
 */
object EpisodeStorage {
    private const val PODCAST = "podcast"
    private const val PODCAST_EPISODE = "podcastepisode"

    @JvmStatic
    fun isPodcastType(type: String?): Boolean = type == PODCAST || type == PODCAST_EPISODE

    /** The id the item's copy on the phone is stored under. Anything that is not an episode: extras `id`, else media id. */
    @JvmStatic
    fun storageId(type: String?, streamId: String?, extrasId: String?, mediaId: String?): String? {
        if (isPodcastType(type) && !streamId.isNullOrBlank()) return streamId
        return extrasId ?: mediaId
    }

    /** What the lookups decided about an item: whether it plays with no server and the address of its stored copy. */
    class Decision(val playable: Boolean, val newUri: String?)

    /**
     * Pure form of the decision of `lookupCurrent`. [storedUri] is the address of the item's copy on the phone (a
     * completed download or a folder file) or null; [playableOffline] says the item can play with no server (a stored
     * copy, or the streaming cache holds it). Both run only when needed.
     */
    fun decide(
        isRadio: Boolean,
        oldUri: String?,
        scheme: String?,
        serverKnown: Boolean,
        withPlayable: Boolean,
        storedUri: () -> String?,
        playableOffline: () -> Boolean,
    ): Decision {
        if (isRadio) return Decision(false, null)
        if (scheme == "file" || scheme == "content") return Decision(true, null)
        if (!serverKnown) return Decision(false, null)
        val newUri = storedUri()?.takeIf { it != oldUri }
        return Decision(withPlayable && (newUri != null || playableOffline()), newUri)
    }

    /**
     * [old] with the address [uri] of its copy on the phone: media id and metadata unchanged. The extras string `uri`
     * (what the track info reads to tell a downloaded file) moves to the new address in a copy of each extras bundle;
     * the old item's bundles are not touched.
     */
    fun readdress(old: MediaItem, uri: Uri): MediaItem {
        val metadata = old.mediaMetadata.buildUpon()
        old.mediaMetadata.extras?.let { metadata.setExtras(withUri(it, uri)) }
        val request = old.requestMetadata.buildUpon().setMediaUri(uri)
        old.requestMetadata.extras?.let { request.setExtras(withUri(it, uri)) }
        return old.buildUpon()
            .setUri(uri)
            .setMediaMetadata(metadata.build())
            .setRequestMetadata(request.build())
            .build()
    }

    private fun withUri(extras: Bundle, uri: Uri): Bundle = Bundle(extras).apply { putString("uri", uri.toString()) }
}
