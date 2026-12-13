package com.gesaracino.cithara.service

import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import com.gesaracino.cithara.util.PlaybackFailureReason
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Collections

/** A song that did not play, as the screens' popup shows it. [id] is unique in the process, increasing. */
data class PlaybackFailureNotice(
    val id: Long,
    val mediaId: String?,
    val reason: PlaybackFailureReason,
    val subsonicCode: Int?,
)

/**
 * The failure of the last play request that the screens tell the person about ("You're offline. Couldn't play this
 * song." with Retry). Process scoped, like `QueueRemapSignals`: the service and the screens
 * share one process.
 *
 * - Writer: the media service, on the main thread. It [report]s when the player gave up (the server did not answer in
 *   time, the app is offline with no copy on the phone, an error that cannot be mended) and [clear]s when playback is
 *   asked for again, when another song becomes current, and when something plays.
 * - Readers: the popup of the screens. A screen shows a notice once: [markShown] returns true only the first time an
 *   id is marked, so a screen recreated by a rotation does not show the same notice again.
 */
object PlaybackFailureNotices {
    private val state = MutableStateFlow<PlaybackFailureNotice?>(null)
    private val counter = java.util.concurrent.atomic.AtomicLong(0L)
    private val shown: MutableSet<Long> = Collections.synchronizedSet(HashSet())

    /** The current notice, null when there is none. */
    val current: StateFlow<PlaybackFailureNotice?> get() = state

    /** [current]'s value, for Java callers. */
    @JvmStatic
    fun currentValue(): PlaybackFailureNotice? = state.value

    /** [current] as LiveData, for Java screens. */
    @JvmStatic
    fun asLiveData(): LiveData<PlaybackFailureNotice?> = state.asLiveData()

    /** Publishes a new notice, replacing the current one. Returns it. */
    @JvmStatic
    fun report(mediaId: String?, reason: PlaybackFailureReason, subsonicCode: Int?): PlaybackFailureNotice {
        val notice = PlaybackFailureNotice(counter.incrementAndGet(), mediaId, reason, subsonicCode)
        state.value = notice
        return notice
    }

    /** Withdraws the current notice (playback was asked for again, another song, something plays). */
    @JvmStatic
    fun clear() {
        state.value = null
    }

    /** True only the first time [id] is marked: the caller shows the notice then, and not again. */
    @JvmStatic
    fun markShown(id: Long): Boolean = shown.add(id)

    /** Back to the start of a process (tests). */
    @JvmStatic
    internal fun resetForTest() {
        state.value = null
        shown.clear()
    }
}
