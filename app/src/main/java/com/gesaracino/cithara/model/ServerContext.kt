package com.gesaracino.cithara.model

/**
 * The server a request is going to, as passed to a
 * [HeaderSource][com.gesaracino.cithara.util.HeaderSource].
 */
data class ServerContext(
    /** Addresses of the server (public, local, in use). Headers are only sent to these origins. */
    val addresses: List<String?>,
    /** The user's raw custom headers text, see [CustomHeaders][com.gesaracino.cithara.util.CustomHeaders]. */
    val customHeaders: String?,
)
