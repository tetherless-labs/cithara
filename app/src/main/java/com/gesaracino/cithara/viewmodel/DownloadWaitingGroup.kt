package com.gesaracino.cithara.viewmodel

import com.gesaracino.cithara.subsonic.models.Child

/**
 * The "Waiting" group of the Downloads screen: the songs queued on the active server that are not
 * downloaded yet. A transient list group like the album groups, not a Home or Library section: it
 * is shown while such rows exist and never otherwise, whether or not anything is downloaded.
 *
 * A song whose download failed stays in the group, says so ("Couldn't download · will retry") and
 * is sent again at the next reconnect or by "Retry failed downloads" (OTH-09). It is still not
 * downloaded: only completed rows are listed as downloads and played from the phone.
 */
object DownloadWaitingGroup {
    /** How many waiting songs the group lists; the rest are counted ("and 12 more"), so it never pushes the downloads off the screen. */
    const val MAX_ROWS = 5

    /**
     * What the group shows: [rows] (at most [MAX_ROWS]), the [total] waiting and how many are not
     * listed. [failed] holds the ids of the failed songs among all the waiting ones, listed or not.
     */
    data class State(val rows: List<Child>, val total: Int, val failed: Set<String> = emptySet()) {
        val visible: Boolean get() = total > 0
        val hidden: Int get() = total - rows.size

        /** Whether any waiting song failed: "Retry failed downloads" shows. */
        val hasFailed: Boolean get() = failed.isNotEmpty()

        /** Whether this listed song failed (and will be retried). */
        fun isFailed(song: Child): Boolean = song.id in failed
    }

    /**
     * The group for these rows (null is none), with [failedIds] the ids of the songs whose download
     * failed. A new list; the one it is given is not changed. The failed songs of the rows come first,
     * so they are not hidden behind "and N more".
     */
    @JvmStatic
    @JvmOverloads
    fun of(waiting: List<Child>?, failedIds: Set<String> = emptySet()): State {
        val all = waiting.orEmpty()
        val failed = all.filter { it.id in failedIds }
        val ordered = if (failed.isEmpty()) all else failed + all.filter { it.id !in failedIds }
        return State(ordered.take(MAX_ROWS), all.size, failed.map { it.id }.toSet())
    }

    /**
     * Whether the whole-screen "nothing downloaded" layout shows: whenever nothing is downloaded.
     * It does not cover the group, which sits above it and stays visible.
     */
    @JvmStatic
    fun emptyScreenVisible(downloaded: List<Child>?): Boolean = downloaded.isNullOrEmpty()
}
