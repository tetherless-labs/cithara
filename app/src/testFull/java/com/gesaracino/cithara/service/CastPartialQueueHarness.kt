package com.gesaracino.cithara.service

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.model.Queue
import org.json.JSONArray
import org.mockito.Mockito

/**
 * [CastAccountHarness] for a receiver that describes only a part of its queue, after the app or its playback service
 * was made again and so no longer holds what it sent.
 */
@UnstableApi
abstract class CastPartialQueueHarness : CastAccountHarness() {
    protected val b = song("B", 210)
    protected val c = song("C", 220)

    /** The saved queue of the phone, for the server in use. */
    protected fun savedQueue(vararg ids: String) = io {
        LibraryGraph.database.queueDao().replaceQueue(server, ids.mapIndexed { i, id -> Queue(id, i, 0, 0, null, server) })
    }

    protected fun savedRows(of: String = server) = io { LibraryGraph.database.queueDao().getAllSimple(of) }

    protected fun ids(player: Player) = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }

    /** The items this app sends a receiver for [songs], with [at] the current one. */
    protected fun sentItems(songs: List<MediaItem>, at: Int = 0): JSONArray {
        phone.setMediaItems(songs, at, 0); idle()
        val one = startSession()
        val items = JSONArray(loadedItems().toString())
        one.end()
        return items
    }

    /** The process ends and starts again: nothing sent to the receiver is remembered, and the phone's player is empty. */
    protected fun newProcess() {
        controllers.last().destroy()
        drain()
        startApp()
        forget()
        queueSavesSent.clear()
    }

    /** The receiver plays [items] at [index], started by an earlier run of the app, and describes a part of them. */
    protected fun rejoins(items: JSONArray, index: Int, seconds: Int, described: IntRange = index - 1..index + 1): Link {
        newProcess()
        return resume().also { it.describes(items, index, seconds, described) }
    }

    /** As [items], with no description: another installation's, or an earlier version's. */
    protected fun unverified(items: JSONArray): JSONArray {
        val copy = JSONArray(items.toString())
        for (i in 0 until copy.length()) copy.getJSONObject(i).getJSONObject("media").getJSONObject("customData").remove("cithara")
        return copy
    }

    /** The playback service alone is made again while the Cast session stays connected. */
    protected fun newServiceOnTheSameSession(link: Link) {
        Mockito.`when`(castContext.sessionManager.currentCastSession).thenReturn(link.session)
        controllers.last().destroy()
        drain()
        startApp()
        forget()
        queueSavesSent.clear()
    }

    /** A receiver's queue as the player that is left shows it: null is an entry it has no description of. */
    protected class Receiver(private val songs: List<MediaItem?>, private val current: Int) : SimpleBasePlayer(Looper.getMainLooper()) {
        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAll(Player.COMMAND_STOP, Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_METADATA).build())
            .setPlaylist(songs.mapIndexed { i, song -> MediaItemData.Builder(i).setMediaItem(song ?: MediaItem.EMPTY).build() })
            .setCurrentMediaItemIndex(current)
            .setContentPositionMs(90_000)
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .build()

        override fun handleStop() = com.google.common.util.concurrent.Futures.immediateVoidFuture()
    }
}
