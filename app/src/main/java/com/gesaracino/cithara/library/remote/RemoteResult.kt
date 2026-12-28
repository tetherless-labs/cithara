package com.gesaracino.cithara.library.remote

import com.gesaracino.cithara.core.network.FailureCause

/** Outcome of a library request: the value, or a classified [RemoteError]. */
sealed interface RemoteResult<out T> {
    data class Success<T>(val value: T) : RemoteResult<T>

    data class Failure(val error: RemoteError) : RemoteResult<Nothing> {
        /** Why no answer came, when [error] is [RemoteError.Network] and it is known. Not part of equality. */
        var noAnswer: FailureCause? = null
            private set

        constructor(error: RemoteError, noAnswer: FailureCause?) : this(error) {
            this.noAnswer = noAnswer
        }
    }
}
