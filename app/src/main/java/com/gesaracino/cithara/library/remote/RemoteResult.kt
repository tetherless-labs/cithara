package com.gesaracino.cithara.library.remote

/** Outcome of a library request: the value, or a classified [RemoteError]. */
sealed interface RemoteResult<out T> {
    data class Success<T>(val value: T) : RemoteResult<T>

    data class Failure(val error: RemoteError) : RemoteResult<Nothing>
}
