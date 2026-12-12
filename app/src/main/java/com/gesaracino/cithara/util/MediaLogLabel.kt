package com.gesaracino.cithara.util

import android.net.Uri

/**
 * What the device log may say about a stream, a cover or a failure while loading one.
 *
 * A stream or cover address carries the credentials of the request (`t` and `s`, or `p`), so it
 * does not go to the log (nor does the download cache's key, which is the address). The log
 * names the song by its `id` parameter, and a failure by the class names of its causes: the message
 * of a network or Glide exception can hold the address.
 */
object MediaLogLabel {
    private const val MAX_CAUSES = 6

    /** The song or cover id of a Subsonic media [uri], or a neutral label when there is none. */
    @JvmStatic
    fun of(uri: Uri?): String {
        val id = try {
            uri?.getQueryParameter("id")
        } catch (_: UnsupportedOperationException) {
            null // an opaque URI has no query parameters
        }
        return if (id.isNullOrEmpty()) "a stream" else "id=$id"
    }

    /** The class names of [failure] and its causes ("A -> B"); never a message. */
    @JvmStatic
    fun failure(failure: Throwable?): String {
        if (failure == null) return "unknown failure"
        return generateSequence(failure) { it.cause }.take(MAX_CAUSES).joinToString(" -> ") { it.javaClass.simpleName }
    }
}
