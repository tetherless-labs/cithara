package com.gesaracino.cithara.service

import androidx.media3.common.Player
import java.util.concurrent.CopyOnWriteArraySet

/**
 * One queue item whose address would change if it were mapped now: [oldUri] is what the player has, [newUri] what the
 * mapping gives, and [storedOnPhone] says the song is a completed download or a folder file (see `OfflinePlayability`).
 */
data class RemapProposal(
    val index: Int,
    val mediaId: String,
    val oldUri: String?,
    val newUri: String?,
    val storedOnPhone: Boolean,
)

/**
 * Which items of the live queue are replaced when a song became playable from the phone (a download completed, the
 * device or the server went offline) (OUX-3.02). Pure, so the rules are tested without a player.
 *
 * - Only items whose resolution changes are touched: a stored song whose address differs from the one it is queued
 *   with. An item that already resolves as it should, and a song that is not stored on the phone, is left alone
 *   (replacing an item costs a media source, and a whole long queue is never rebuilt on each event).
 * - The current item is never replaced while it plays (the replacement would cut the sound): only when it is not
 *   playing and the player is idle or in error ([currentMayChange]).
 */
object QueueRemapPlan {
    /** Whether the current item may be replaced now: the player is not playing and is idle or failed. */
    @JvmStatic
    fun currentMayChange(isPlaying: Boolean, playbackState: Int, hasError: Boolean): Boolean =
        !isPlaying && (hasError || playbackState == Player.STATE_IDLE)

    /** The proposals to apply, in queue order. */
    @JvmStatic
    fun select(proposals: List<RemapProposal>, currentIndex: Int, currentMayChange: Boolean): List<RemapProposal> =
        proposals
            .filter { it.storedOnPhone && it.newUri != null && it.newUri != it.oldUri }
            .filter { it.index != currentIndex || currentMayChange }
            .sortedBy { it.index }
}

/**
 * The events that make a queued song playable from the phone, from the parts of the process that know them to the
 * media service. Process scoped: the service registers while it lives.
 */
object QueueRemapSignals {
    fun interface Listener {
        /** A download of [serverId] completed (its row says so). Called on a background thread. */
        fun onDownloadCompleted(serverId: String)
    }

    private val listeners = CopyOnWriteArraySet<Listener>()

    fun register(listener: Listener) {
        listeners.add(listener)
    }

    fun unregister(listener: Listener) {
        listeners.remove(listener)
    }

    @JvmStatic
    fun downloadCompleted(serverId: String) {
        listeners.forEach { it.onDownloadCompleted(serverId) }
    }

    // Kept apart from [Listener], which stays one method.
    private val credentialListeners = CopyOnWriteArraySet<Runnable>()

    fun registerCredentials(listener: Runnable) {
        credentialListeners.add(listener)
    }

    fun unregisterCredentials(listener: Runnable) {
        credentialListeners.remove(listener)
    }

    /**
     * The session's sign-in data changed. With no session left (the server in use now names another account or library)
     * the playback ends. Else its password or token pair was replaced, so the stream addresses already queued carry the
     * old pair. Nothing happens when no service is listening.
     */
    @JvmStatic
    fun credentialsChanged() {
        credentialListeners.forEach { it.run() }
    }
}

/** Gives a queued stream address the session's new credentials. Pure, so it is tested without a player. */
object QueueCredentials {
    /**
     * [uri] with the credentials of [params], or null when it must stay as it is: it is not the `stream` address of the
     * signed-in server ([baseUrl] ends in `/rest/`; an internet radio or a podcast is also http and must never be
     * given the server's password), or nothing would change.
     */
    @JvmStatic
    fun refreshed(uri: String?, baseUrl: String, params: Map<String, String?>): String? {
        if (uri == null || !uri.startsWith(baseUrl + "stream")) return null
        val fresh = com.gesaracino.cithara.subsonic.media.MediaUrlFactory.withCredentials(uri, params)
        return if (fresh == uri) null else fresh
    }
}
