package com.gesaracino.cithara.ui.server

import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.subsonic.NotSubsonicAnswerException
import java.net.SocketTimeoutException
import com.gesaracino.cithara.subsonic.SubsonicApiException
import com.gesaracino.cithara.subsonic.auth.SignInMethod
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile

/**
 * A sentence that helps the user fix a failed sign-in: which secret the server expects, or that the address
 * may be incomplete. [ServerStatusFormat.hintText] says it in words. A status has no hint unless the
 * evidence for it is there (see [forRefusedPassword] and [ServerStatus.fromError]).
 */
enum class SignInHint {
    /** LMS wants its API key as the password. */
    LMS_API_KEY,

    /** Ampache wants the "Subsonic Password" of the account (or Legacy sign-in with the account password). */
    AMPACHE_SUBSONIC_PASSWORD,

    /** Nextcloud Music wants the API password generated in its settings. */
    NEXTCLOUD_API_PASSWORD,

    /** The address answered with a web page or a 404 that is not a Subsonic answer: it may be incomplete. */
    ADDRESS_INCOMPLETE;

    companion object {
        /**
         * The rule of `ServerPolicies` that says each server refuses the account password (error 40), and the
         * hint that goes with it. Each rule is confirmed on the live server (LIB-004), so it is active without any
         * opt-in to unconfirmed rules. No server `type` is compared here (ARCH-006): the registry answers.
         */
        private class ForRefusedPassword(val rule: String, val hint: SignInHint, val tokenOnly: Boolean)

        private val FOR_REFUSED_PASSWORD = listOf(
            // LMS refuses anything but its API key in token and in plain-password mode alike.
            ForRefusedPassword(ServerPolicies.LMS_ACCOUNT_PASSWORD_REFUSED, LMS_API_KEY, tokenOnly = false),
            // Ampache: the rule is about a token made with the account password (error 40). Plain `p` sign-in accepts the
            // account password (ampache-8.4.0/ping/quirk-password-method-account-password.json), so an error 40 on the
            // password method means the password itself is wrong, and "use the Subsonic Password" would be wrong advice.
            ForRefusedPassword(ServerPolicies.AMPACHE_ACCOUNT_PASSWORD_REFUSED, AMPACHE_SUBSONIC_PASSWORD, tokenOnly = true),
            // Nextcloud Music answers a token with 41; its error 40 is the account password in plain mode: the hint fits.
            ForRefusedPassword(ServerPolicies.NEXTCLOUD_MUSIC_ACCOUNT_PASSWORD_REFUSED, NEXTCLOUD_API_PASSWORD, tokenOnly = false),
        )

        /**
         * The hint for an error 40 from the server that called itself [serverType] in the failed answer, or null
         * when no rule says that server refuses the account password (Navidrome, Gonic, a server that sent no
         * `type`, an unknown one). The answer's own `type` decides, not the saved server's: the user may have
         * pointed the saved server at another one. Matching ignores case. [method] is the sign-in method of the
         * refused ping, null when not known; a rule that is only about a token gives no hint for the password method.
         */
        @JvmStatic
        @JvmOverloads
        fun forRefusedPassword(serverType: String?, method: SignInMethod? = null): SignInHint? {
            val profile = ServerProfile(type = serverType)
            return FOR_REFUSED_PASSWORD
                .firstOrNull { ServerPolicies.isActive(it.rule, profile) && !(it.tokenOnly && method == SignInMethod.PASSWORD) }
                ?.hint
        }
    }
}

/** What the last check of a server found. */
sealed interface ServerStatus {
    /** The hint that goes with a failed sign-in, when there is one: only [WrongCredentials] and [Failed] carry any. */
    val hint: SignInHint? get() = null

    data object Checking : ServerStatus

    /**
     * The saved server has no password (one added from a settings backup), so nothing was sent to it:
     * tapping it opens the form on the password (see [ServerSignIn]). Not an error.
     */
    data object PasswordNeeded : ServerStatus

    /** The server answered the ping with this user. [detail] is its software and version, when it said. */
    data class Online(val detail: String?) : ServerStatus

    /**
     * The server answered, but refused the user name or password (Subsonic error 40). [hint] says which
     * secret that server expects, when it is one that refuses the account password; null for the others.
     */
    data class WrongCredentials(override val hint: SignInHint? = null) : ServerStatus

    /** The server answered, but refuses the way of signing in, not the password (Subsonic error 41 or 42). */
    data object MethodRefused : ServerStatus

    /**
     * The server answered, but the sign-in it got was a conflict or an invalid key (Subsonic error 43
     * or 44); [message] is what it said.
     */
    data class AuthConflict(val message: String?) : ServerStatus

    /** There was no answer: the transport failed. [reason] says how, so the text can name the fix. */
    data class Unreachable(val reason: Reason = Reason.OTHER) : ServerStatus {
        /** How the connection failed, from [FailureCause]. */
        enum class Reason {
            /** The host name did not resolve: the address is probably wrong. */
            HOST_NOT_FOUND,

            /** The host answered that nothing listens on that port (connection refused). */
            REFUSED,

            /** Nothing came back in time (packets dropped, or the server is too slow). */
            TIMEOUT,

            /** No route, a cut connection or another transport failure. */
            OTHER,
        }
    }

    /** The TLS handshake or the certificate check failed (also `https://` against a plain-HTTP server). */
    data object CertificateRefused : ServerStatus

    /** The phone has no network, so nothing was sent and nothing is known about the server. */
    data object DeviceOffline : ServerStatus

    /**
     * The server answered with something else; [message] is what it said. [hint] is
     * [SignInHint.ADDRESS_INCOMPLETE] when the answer was no Subsonic answer at all (a web page, a 404).
     */
    data class Failed(val message: String?, override val hint: SignInHint? = null) : ServerStatus

    companion object {
        /**
         * The ping succeeded. [type] and [version] come from its answer and may be missing. A build
         * number in brackets after the version ("0.64.2 (10114574)" from Navidrome) is left out.
         */
        @JvmStatic
        fun fromSuccess(type: String?, version: String?): ServerStatus {
            val name = type?.trim().orEmpty().replaceFirstChar { it.uppercase() }
            val shortVersion = version?.trim().orEmpty().replace(Regex("""\s*\([^()]*\)$"""), "")
            val detail = listOf(name, shortVersion).filter { it.isNotEmpty() }.joinToString(" ")
            return Online(detail.ifEmpty { null })
        }

        /**
         * The ping failed with [error], which the server answered. [connected] is false when the phone
         * has no network at all: the cache then answers a 504 of its own, which says nothing about
         * the server.
         */
        @JvmStatic
        @JvmOverloads
        fun fromError(error: Exception, connected: Boolean = true): ServerStatus = when {
            !connected -> DeviceOffline
            error is SubsonicApiException && error.isWrongCredentials ->
                WrongCredentials(SignInHint.forRefusedPassword(error.serverType, error.signInMethod))
            error is SubsonicApiException && error.isMethodRefused -> MethodRefused
            error is SubsonicApiException && error.isAuthConflict -> AuthConflict(error.serverMessage)
            error is SubsonicApiException -> Failed(error.serverMessage)
            error is NotSubsonicAnswerException -> Failed(error.message, SignInHint.ADDRESS_INCOMPLETE)
            // A transport failure that came through onError: named by its cause, never by its text.
            FailureCause.rootNetworkCause(error) != null -> fromNetworkFailure(error, connected)
            // The app's own failures: an HTTP code or a short text like "Empty response", never an IO exception's text
            else -> Failed(error.message)
        }

        /**
         * The ping did not reach the server. [connected] is false when the phone has no network: nothing
         * is known about the server then ([DeviceOffline]). Otherwise the [FailureCause] of [error] decides.
         */
        @JvmStatic
        @JvmOverloads
        fun fromNetworkFailure(error: Throwable, connected: Boolean = true): ServerStatus {
            if (!connected) return DeviceOffline
            if (FailureCause.isCallTimeout(error) || FailureCause.rootNetworkCause(error) is SocketTimeoutException) {
                return Unreachable(Unreachable.Reason.TIMEOUT)
            }
            return when (FailureCause.of(error)) {
                FailureCause.HOST_NOT_FOUND -> Unreachable(Unreachable.Reason.HOST_NOT_FOUND)
                FailureCause.CONNECT_REFUSED -> Unreachable(Unreachable.Reason.REFUSED)
                FailureCause.CONNECT_TIMEOUT, FailureCause.NO_ANSWER -> Unreachable(Unreachable.Reason.TIMEOUT)
                FailureCause.TLS -> CertificateRefused
                else -> Unreachable(Unreachable.Reason.OTHER)
            }
        }
    }
}
