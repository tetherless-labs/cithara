package com.gesaracino.cithara.repository

import com.gesaracino.cithara.subsonic.base.ApiResponse
import retrofit2.Response

/**
 * How a legacy action that has no outbox ended (share creation, Scan library, "Load queue"), so
 * that the screen can tell the four apart: the server did it, the server answered with nothing, the
 * server does not have the operation, or the request did not get a usable answer.
 *
 * [FAILED] covers offline too: the screen words it from the offline state at that moment, as
 * `RefreshFeedback.failed` does, instead of the repository guessing.
 */
enum class ActionResult { DONE, EMPTY, NOT_SUPPORTED, FAILED }

object ActionResults {
    /**
     * The outcome of one call, on the rules of `LoadOutcome`: a transport failure, a non-2xx
     * answer, no Subsonic envelope or `status != ok` is [ActionResult.FAILED], except that an
     * answer that says the operation does not exist (HTTP 501, a 404 with no envelope) is
     * [ActionResult.NOT_SUPPORTED]. A good answer is [ActionResult.DONE], or [ActionResult.EMPTY]
     * when [empty] says it carried nothing.
     */
    @JvmStatic
    @JvmOverloads
    fun of(response: Response<ApiResponse>?, failure: Throwable?, empty: Boolean = false): ActionResult = when {
        LoadOutcome.isNotSupported(response, failure) -> ActionResult.NOT_SUPPORTED
        LoadOutcome.isFailure(response, failure) -> ActionResult.FAILED
        empty -> ActionResult.EMPTY
        else -> ActionResult.DONE
    }
}
