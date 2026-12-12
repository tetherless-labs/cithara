package com.gesaracino.cithara.repository

import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.ui.feedback.QueuedActionText
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The decisions of "read the playlist before adding songs to it", with no Android, Room or network code.
 *
 * With duplicates off, the outbox can drop songs a playlist already holds at queue time only when the phone holds a
 * copy of it. Without a copy the add would be queued whole and the message would say "Added", while the processor
 * later drops the duplicates. So when it is cheap and possible, the repository asks the server for the playlist first.
 */
object AddToPlaylistRead {
    /** How long an add waits for the server's answer before it is queued without a check. */
    const val WAIT_MILLIS = 5_000L

    /**
     * Whether to ask the server first: duplicates are off, the id is a server id (a local one never reaches the
     * server), the outbox has no copy to compare with and a request can go out now (online, signed in).
     */
    @JvmStatic
    fun shouldReadFirst(allowDuplicates: Boolean, playlistId: String, hasBase: Boolean, online: Boolean): Boolean =
        !allowDuplicates && !playlistId.startsWith("local-playlist:") && !hasBase && online

    /** True when a request can go out now: the status the add messages use to say "Added". */
    @JvmStatic
    fun canSendNow(): Boolean = QueuedActionText.currentStatus() == ConnectionStatus.Online

    /**
     * How the read ended. [ANSWER] is only a fresh playlist answer for the same server and change count; anything
     * else that is not "not found" (transport error, non-2xx, a Subsonic error other than 70, another server) is
     * [FAILURE].
     */
    enum class Fetch { ANSWER, TIMEOUT, FAILURE, NOT_FOUND }

    /** What the add does next. */
    enum class Next {
        /** The answer is saved: queue the add, the outbox filters the duplicates. */
        ENQUEUE,
        /** No usable answer: queue the add as before and say it was not checked. */
        ENQUEUE_UNCHECKED,
        /** Error 70: the playlist is gone. Nothing is queued. */
        MISSING,
    }

    /**
     * One decision per add. The first outcome wins: a late answer after the timeout (or a timeout after the answer)
     * gets null, so the add is queued and reported once.
     */
    class Decision {
        private val decided = AtomicBoolean(false)

        fun onFetch(fetch: Fetch): Next? {
            if (!decided.compareAndSet(false, true)) return null
            return when (fetch) {
                Fetch.ANSWER -> Next.ENQUEUE
                Fetch.NOT_FOUND -> Next.MISSING
                Fetch.TIMEOUT, Fetch.FAILURE -> Next.ENQUEUE_UNCHECKED
            }
        }

        fun onTimeout(): Next? = onFetch(Fetch.TIMEOUT)
    }
}
