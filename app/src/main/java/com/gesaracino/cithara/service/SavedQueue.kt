package com.gesaracino.cithara.service

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.repository.SavedQueueRows
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.MappingUtil
import com.gesaracino.cithara.util.Preferences

/**
 * The queue the app saved and where it stopped: the rows of [QueueRepository] and the song it last
 * played with its resume point. The service uses it to fill an empty player at launch and the
 * session callback to resume playback from a headset or car button ([BaseSessionCallback.onPlaybackResumption]),
 * so both give the same queue.
 *
 * Everything the saved queue needs is passed in, so a test needs no database or preferences.
 */
@UnstableApi
class SavedQueueSource(
    /** Whether a user is signed in (credentials stored). */
    val isSignedIn: () -> Boolean,
    /** The saved queue's songs, in order. Reads the database. */
    val storedQueue: () -> List<Child>?,
    /** The song played last, or null. Reads the database. */
    val lastPlayed: () -> Queue?,
    /** Songs to items, dropping those it cannot map. */
    val mapItems: (List<Child>) -> List<MediaItem> = { MappingUtil.mapMediaItems(it) },
    /** Where [Queue] stopped, in ms. */
    val resumePosition: (Queue) -> Long = { MediaManager.resumePosition(it) },
) {
    /**
     * The saved queue with the song and the position to start from (the first song at 0 when the
     * last played one is no longer in it), or null when nothing is saved or nothing maps. Blocks:
     * it reads the database and maps every song, so call it off the main thread.
     */
    fun load(): MediaSession.MediaItemsWithStartPosition? {
        val stored = storedQueue()
        if (stored.isNullOrEmpty()) return null

        val items = mapItems(stored)
        if (items.isEmpty()) return null

        val last = try {
            lastPlayed()
        } catch (_: Exception) {
            null
        }

        var index = 0
        var position = 0L
        if (last != null) {
            // The same occurrence of a song that is in the queue more than once.
            val found = SavedQueueRows.indexOfSaved(items, stored, last)
            if (found >= 0) {
                index = found
                position = resumePosition(last)
            }
        }
        return MediaSession.MediaItemsWithStartPosition(items, index, position)
    }

    companion object {
        /** The saved queue of the app: the database, and credentials in the preferences. */
        fun production(): SavedQueueSource {
            val repository by lazy { QueueRepository() }
            return SavedQueueSource(
                isSignedIn = {
                    Preferences.getPassword() != null ||
                        (Preferences.getToken() != null && Preferences.getSalt() != null)
                },
                storedQueue = { repository.media },
                lastPlayed = { repository.lastPlayedMedia },
            )
        }
    }
}
