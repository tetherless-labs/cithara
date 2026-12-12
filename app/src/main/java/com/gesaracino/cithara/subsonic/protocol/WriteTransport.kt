package com.gesaracino.cithara.subsonic.protocol

import com.gesaracino.cithara.util.OpenSubsonicExtensionsUtil

/**
 * Chooses how a write that carries a list of ids is sent: as a form POST when the active server
 * declares the OpenSubsonic `formPost` extension (version 1), otherwise as the GET it has always
 * been (PLAYLIST-001, F-07, OS-REQ-001).
 *
 * Why: `createPlaylist`, `updatePlaylist` and `savePlayQueue` repeat one key per song, so about 200
 * songs with 32-character ids make a URL of 8 KB, a common proxy limit. In a form body there is no
 * such limit. The common parameters (`u`, `p` or `t` and `s`, `v`, `c`, `f`) go into the body with
 * the operation's own parameters, so the URL carries none of them and a server or proxy log of
 * request URLs does not hold the credentials (FU-37). Repeated keys keep their order. The
 * operations are never split into several requests: a batched replace of a playlist is not atomic.
 *
 * The choice is asked for on every call, not stored: the active server can change between two
 * calls, and its profile is read from the preferences (cheap). When the profile is unknown, empty
 * or cannot be read, the answer is false, so the request is the GET of today.
 *
 * Callers pick the transport per call with [choose]; the service interface of the operation
 * declares both variants (the same path, `@GET` and `@FormUrlEncoded @POST`).
 *
 * @param declaresFormPost whether the server the request goes to declares `formPost` v1. The default
 * reads the active server's profile. A test passes a fixed answer, because `ActiveServer` stays
 * bound to the first Robolectric test's preferences (FU-19).
 */
class WriteTransport @JvmOverloads constructor(
    private val declaresFormPost: () -> Boolean = OpenSubsonicExtensionsUtil::isFormPostExtensionAvailable,
) {
    /** True when a write is sent as a form POST. Never throws: a failing check means GET. */
    fun usesFormPost(): Boolean = try {
        declaresFormPost()
    } catch (_: RuntimeException) {
        false
    }

    /** Runs [post] when the writes go as a form POST, otherwise [get]. Only the chosen one runs. */
    fun <T> choose(post: () -> T, get: () -> T): T = if (usesFormPost()) post() else get()

    /** The transports a test can fix. */
    companion object {
        /** Always a form POST, as for a server that declares `formPost`. */
        @JvmStatic
        fun formPost(): WriteTransport = WriteTransport { true }

        /** Always the GET, as for a server that does not declare `formPost`. */
        @JvmStatic
        fun get(): WriteTransport = WriteTransport { false }
    }
}
