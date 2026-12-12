package com.gesaracino.cithara.subsonic

import com.gesaracino.cithara.subsonic.auth.SignInMethod

/**
 * A Subsonic `failed` answer. The message keeps the form it always had, `code - message`, so a
 * caller that only shows it is unchanged; [code] lets one that needs to tell the errors apart do so.
 *
 * [serverType] is the `type` of the failed answer's envelope (the server software, as it names itself),
 * or null when the answer had none. It is only data: what it means for a server is decided by
 * `ServerPolicies`, never by comparing it elsewhere.
 *
 * [signInMethod] is the sign-in method of the ping that got this answer (token or password), or null when the
 * caller did not say. Only the sign-in path sets it, for the hint of a refused secret.
 */
class SubsonicApiException @JvmOverloads constructor(
    val code: Int?,
    val serverMessage: String?,
    val serverType: String? = null,
    val signInMethod: SignInMethod? = null,
) : Exception("$code - $serverMessage") {

    /** Error 40: wrong username or password. Nothing else says the password is wrong. */
    val isWrongCredentials: Boolean
        get() = code == WRONG_CREDENTIALS

    /**
     * Error 41 (token authentication not supported, for example for LDAP users or Nextcloud Music) or
     * 42 (the sign-in method that was sent is not supported): the server refuses the way of signing
     * in, which says nothing about the password.
     */
    val isMethodRefused: Boolean
        get() = code == TOKEN_NOT_SUPPORTED || code == METHOD_NOT_SUPPORTED

    /** Error 43 (several sign-in methods were sent) or 44 (invalid API key). */
    val isAuthConflict: Boolean
        get() = code == MULTIPLE_METHODS || code == INVALID_API_KEY

    companion object {
        const val WRONG_CREDENTIALS = 40
        const val TOKEN_NOT_SUPPORTED = 41
        const val METHOD_NOT_SUPPORTED = 42
        const val MULTIPLE_METHODS = 43
        const val INVALID_API_KEY = 44
    }
}

/**
 * The sign-in ping reached something that is not a Subsonic server's answer: the host's own page (an
 * HTTP 404 with no Subsonic envelope, the usual answer of a bare host or of a path that is not the
 * server's) or a body that is not JSON (a web page). The address is likely incomplete. It is not
 * a network failure (something answered) and not a Subsonic error (nothing in it is one).
 * The message is the HTTP status as text for a 404, as the callers always had it, and null for a body that
 * could not be read (the reader's own message says nothing a user can use).
 */
class NotSubsonicAnswerException(message: String?) : Exception(message)
