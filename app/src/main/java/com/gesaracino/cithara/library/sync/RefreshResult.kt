package com.gesaracino.cithara.library.sync

import android.util.Log
import com.gesaracino.cithara.repository.ListAnswer

/** What one user-forced refresh ended with, for the screen to report. */
enum class RefreshResult {
    /** The server was asked and answered. */
    DONE,

    /** Nothing was asked because the app is offline. */
    OFFLINE,

    /**
     * The server answered, but without the list asked for (the podcast and share parts). The section says so itself,
     * and the server is there.
     */
    NO_LIST,

    /** The server was asked and the request failed. */
    FAILED,
    ;

    /**
     * Gathers the results of the [expected] parts of one pull and tells [onDone] the combined one
     * ([combine]) when the last part has reported; parts reported after that are ignored. Create it
     * before starting the parts: a part may report at once. Main thread only.
     */
    class Collector(private val expected: Int, private val onDone: java.util.function.Consumer<RefreshResult>) {
        private val results = ArrayList<RefreshResult>()
        private var told = false

        init {
            if (expected <= 0) finish()
        }

        /**
         * The callback of one part, named [name] for the log. It counts once: a part that reports
         * again (a load that answers a second time) must not stand in for a part that has not
         * reported yet, or the pull would end before the slower parts and miss their failures.
         */
        fun part(name: String): java.util.function.Consumer<RefreshResult> {
            var reported = false
            return java.util.function.Consumer { result ->
                if (reported) return@Consumer
                reported = true
                Log.d(TAG, "pull part $name ended: $result")
                add(result)
            }
        }

        /** One part of the pull ended with [result]. */
        fun add(result: RefreshResult) {
            if (told) return
            results += result
            if (results.size >= expected) finish()
        }

        private fun finish() {
            told = true
            onDone.accept(combine(results))
        }
    }

    /** Constants for [RefreshResult]. */
    companion object {
        /** The skip reason a sync reports while the app is offline. */
        const val OFFLINE_REASON = "offline"

        private const val TAG = "RefreshResult"

        /**
         * `Skipped("offline")` is [OFFLINE]; `Failed` is [FAILED]; everything else is [DONE].
         */
        @JvmStatic
        fun of(outcome: SyncOutcome): RefreshResult = when (outcome) {
            is SyncOutcome.Skipped -> if (outcome.reason == OFFLINE_REASON) OFFLINE else DONE
            is SyncOutcome.Failed -> FAILED
            SyncOutcome.Success -> DONE
        }

        /** The result of a podcast or share part that ended with [answer]. */
        @JvmStatic
        fun of(answer: ListAnswer): RefreshResult = when (answer) {
            ListAnswer.LIST -> DONE
            ListAnswer.NO_LIST -> NO_LIST
            ListAnswer.NONE -> FAILED
        }

        /** Combines the results of one pull's parts: any [FAILED], else any [OFFLINE], else any [NO_LIST], else [DONE]. */
        @JvmStatic
        fun combine(results: Collection<RefreshResult>): RefreshResult = when {
            results.any { it == FAILED } -> FAILED
            results.any { it == OFFLINE } -> OFFLINE
            results.any { it == NO_LIST } -> NO_LIST
            else -> DONE
        }
    }
}
