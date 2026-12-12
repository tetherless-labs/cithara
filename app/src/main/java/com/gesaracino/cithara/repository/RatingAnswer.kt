package com.gesaracino.cithara.repository

import androidx.annotation.StringRes
import com.gesaracino.cithara.R
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import retrofit2.Response

/**
 * What the answer to a `setRating` means (SYNC-005), for the song, album and artist repositories
 * and the rating view model: one place that decides whether the server stored the rating.
 *
 * Only a real answer from the server counts. `setRating` is a GET, so while the phone is offline
 * the same URL can be answered from the HTTP cache: an old `ok` with no network response behind it
 * (FU-02). That is not a stored rating, it is "not sent" ([ApiOutcome.CacheOnly]), whatever the
 * cached answer says. Offline with nothing cached is the same outcome through the classifier.
 */
object RatingAnswer {
    /** The outcome of the answer to a `setRating` request. */
    @JvmStatic
    fun outcome(response: Response<ApiResponse>): ApiOutcome {
        val classified = ApiOutcomeClassifier.DEFAULT.classify(response)
        if (classified is ApiOutcome.CacheOnly) return classified
        return if (response.raw().networkResponse == null) ApiOutcome.CacheOnly else classified
    }

    /** The outcome of a `setRating` request that got no answer. */
    @JvmStatic
    fun outcome(error: Throwable): ApiOutcome = ApiOutcomeClassifier.DEFAULT.classify(error)

    /**
     * The text to tell the user when the rating was not stored, or 0 when it was ([outcome] is
     * [ApiOutcome.Ok]). One text for every way of not being stored (the server refused it, an HTTP
     * error, no answer, offline): none of the existing offline or refusal messages is about a
     * rating, and the Rate chip goes back to what it showed before, which says the rest.
     */
    @JvmStatic
    @StringRes
    fun failureMessage(outcome: ApiOutcome): Int =
        if (outcome is ApiOutcome.Ok) 0 else R.string.rating_save_failure
}
