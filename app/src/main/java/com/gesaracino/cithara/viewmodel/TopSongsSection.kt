package com.gesaracino.cithara.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.switchMap
import com.gesaracino.cithara.model.Chronology
import java.util.concurrent.TimeUnit

/**
 * Home's "Your top songs", read from the play history of the device.
 *
 * - **One query at a time.** [items] follows the chosen period and the active server through
 *   `switchMap`, so a new pick replaces the query that was running instead of adding a second one
 *   (an old query that kept emitting could overwrite the list of the period now shown).
 * - **No upper bound.** The query only has a `since` time, so a play saved while Home is open is
 *   inside it and Room delivers the new list by itself.
 * - **The window moves** on [reload] (the view is made again) and [refresh] (pull to refresh), so
 *   "7 days ago" does not stay at the moment Home was first shown.
 * - **The period** is kept here, not in the fragment: the chip and the list always show the same
 *   period, also when the view is made again.
 *
 * @param source the query: the songs played on [server] since the time, most played first
 * @param server the active server id when the window is computed
 * @param now the clock
 */
class TopSongsSection @JvmOverloads constructor(
    private val source: (server: String, since: Long) -> LiveData<List<Chronology>>,
    private val server: () -> String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val periodLive = MutableLiveData(PERIOD_WEEK)
    private val query = MutableLiveData(Query(server(), since(now(), PERIOD_WEEK)))

    /** The chosen period: [PERIOD_WEEK], [PERIOD_MONTH] or [PERIOD_YEAR]. */
    val period: LiveData<Int> = periodLive

    /** The songs of the period, most played first, at most 20; null until the first answer. */
    val items: LiveData<List<Chronology>> = query.switchMap { source(it.server, it.since) }

    /** Where the window starts at the moment: what the query was last made with. */
    val since: Long get() = query.value!!.since

    /** The menu's choice. Replaces the running query, whether or not the period changed. */
    fun setPeriod(period: Int) {
        periodLive.value = period
        reload()
    }

    /** Takes the active server and the window of the chosen period again, as of now. */
    fun reload() {
        query.value = Query(server(), since(now(), periodLive.value ?: PERIOD_WEEK))
    }

    /** The pull to refresh: the window moves on. The history is on the device, so nothing is asked of the server. */
    fun refresh() {
        reload()
    }

    private data class Query(val server: String, val since: Long)

    companion object {
        const val PERIOD_WEEK = 0
        const val PERIOD_MONTH = 1
        const val PERIOD_YEAR = 2

        /**
         * The start of the window of a period: 7, 30 or 365 days before [now], counted in
         * milliseconds. It does not depend on the calendar, so the locale's week numbering and the
         * turn of the year change nothing. An unknown period is the week.
         */
        @JvmStatic
        fun since(now: Long, period: Int): Long {
            val days = when (period) {
                PERIOD_MONTH -> 30L
                PERIOD_YEAR -> 365L
                else -> 7L
            }
            return now - TimeUnit.DAYS.toMillis(days)
        }
    }
}
