package com.gesaracino.cithara.subsonic.auth

import com.gesaracino.cithara.diagnostics.ServerErrors
import com.gesaracino.cithara.subsonic.NotSubsonicAnswerException
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicApiException
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.google.gson.JsonParseException
import com.google.gson.stream.MalformedJsonException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.ResponseBody
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** How the user is signed in: the token (`t` and `s`, the default) or the password (`p=enc:<hex>`, "Legacy"; `Server.isLowSecurity`). */
enum class SignInMethod {
    TOKEN,
    PASSWORD;

    companion object {
        /** The method a server row or the preferences say: [lowSecurity] is the password method. */
        @JvmStatic
        fun of(lowSecurity: Boolean): SignInMethod = if (lowSecurity) PASSWORD else TOKEN
    }
}

/** What the sign-in ping of one [SignInMethod] got. Built by the [SignInTransport]. */
sealed interface SignInAnswer {
    /** The server accepted the sign-in. [sent] is what the request carried (see [SentCredentials]). */
    class Accepted(
        val serverType: String?,
        val serverVersion: String?,
        val sent: SentCredentials = SentCredentials(null, null, null),
    ) : SignInAnswer {
        override fun toString(): String = "Accepted"
    }

    /**
     * The sign-in got no good answer. [outcome] is what decides the next step; [error] is the exception
     * the caller's callbacks have always received for this answer (a `SubsonicApiException` for a
     * failed Subsonic answer), kept as it is so that what the user sees does not change.
     */
    class Refused(val outcome: ApiOutcome, val error: Exception) : SignInAnswer {
        override fun toString(): String = "Refused($outcome)"
    }
}

/**
 * `p`, `t` and `s` as read back from the request that was accepted. `p` is the wire form
 * (`enc:<hex>`), never the password, so nobody may store it as one. Not a data class and it
 * prints nothing: a credential must not reach a log through `toString`.
 */
class SentCredentials(val password: String?, val token: String?, val salt: String?) {
    override fun toString(): String = "SentCredentials"
}

/** The result of a sign-in negotiation. */
sealed interface SignInResult {
    /**
     * Signed in with [method]. [changed] is true when that is not the method that was saved for the
     * server, so the caller must save it. [accepted] is the server's answer.
     */
    class Success(val method: SignInMethod, val changed: Boolean, val accepted: SignInAnswer.Accepted) : SignInResult {
        override fun toString(): String = "Success($method, changed=$changed)"
    }

    /**
     * The server refused the token method over a plain-HTTP address. The password was not sent: the user
     * has to agree first. [refusal] is the exception of the refused ping (error 41 or 42).
     */
    class NeedsPasswordConsent(val refusal: Exception) : SignInResult {
        override fun toString(): String = "NeedsPasswordConsent"
    }

    /** Signed in with no method. [outcome] says why; [error] is the exception of the last ping (see [SignInAnswer.Refused]). */
    class Failure(val outcome: ApiOutcome, val error: Exception) : SignInResult {
        override fun toString(): String = "Failure($outcome)"
    }
}

/** Sends the sign-in ping with [method] and calls [onAnswer], once, from any thread. */
fun interface SignInTransport {
    fun ping(method: SignInMethod, onAnswer: (SignInAnswer) -> Unit)
}

/** Receives the one [SignInResult] of a negotiation. */
fun interface SignInListener {
    fun onResult(result: SignInResult)
}

/** For the Java callers: the client that signs in with [method]. */
fun interface SignInClients {
    fun forMethod(method: SignInMethod): Subsonic
}

/** Implemented by a sign-in callback that wants to ask the user before the password goes over plain HTTP. Any other callback gets the refusal as an error. */
interface PasswordConsentListener {
    fun onPasswordConsentNeeded(refusal: Exception)
}

/**
 * Signs in with the token method and, when the server refuses it, with the password method.
 *
 * | The ping with the first method | Next |
 * |---|---|
 * | accepted | `Success(first method)`, one ping |
 * | error 41 or 42 on the token method, address is HTTPS | one more ping with the password method: accepted gives `Success(PASSWORD, changed)`, any other answer gives `Failure` with that answer |
 * | error 41 or 42 on the token method, address is not HTTPS | `NeedsPasswordConsent`, nothing more is sent |
 * | error 41 or 42 on the password method | `Failure(MethodRefused)` |
 * | error 40 (wrong user name or password) | `Failure(WrongCredentials)`: never retried, another method cannot fix a wrong password |
 * | no answer, or anything else | `Failure`: never retried |
 *
 * At most two pings. The password method is only tried by itself (`startWith = PASSWORD`) when the
 * caller has the user's agreement. Pure: no Android type, no log; it never sees a password or a request.
 */
class SignInNegotiator(private val transport: SignInTransport) {

    /**
     * [saved] is the method saved for the server (it decides [SignInResult.Success.changed]), [secure]
     * whether the address is HTTPS ([isSecure]). [startWith] is the first method to try: [saved] normally,
     * [SignInMethod.PASSWORD] once the user agreed to send the password. [onResult] is called once, from any thread.
     * A transport that throws when starting the first ping throws from here; from the second ping, it is a `Failure`.
     */
    @JvmOverloads
    fun negotiate(
        saved: SignInMethod,
        secure: Boolean,
        startWith: SignInMethod = saved,
        onResult: SignInListener,
    ) {
        ping(startWith) { first ->
            when {
                first is SignInAnswer.Accepted -> onResult.onResult(SignInResult.Success(startWith, startWith != saved, first))
                first is SignInAnswer.Refused && startWith == SignInMethod.TOKEN && first.outcome is ApiOutcome.MethodRefused ->
                    if (secure) {
                        retryWithPassword(saved, onResult)
                    } else {
                        onResult.onResult(SignInResult.NeedsPasswordConsent(first.error))
                    }
                first is SignInAnswer.Refused -> onResult.onResult(SignInResult.Failure(first.outcome, first.error))
            }
        }
    }

    private fun retryWithPassword(saved: SignInMethod, onResult: SignInListener) {
        val delivered = AtomicBoolean(false)
        try {
            ping(SignInMethod.PASSWORD) { second ->
                delivered.set(true)
                when (second) {
                    is SignInAnswer.Accepted ->
                        onResult.onResult(SignInResult.Success(SignInMethod.PASSWORD, SignInMethod.PASSWORD != saved, second))
                    is SignInAnswer.Refused -> onResult.onResult(SignInResult.Failure(second.outcome, second.error))
                }
            }
        } catch (e: RuntimeException) {
            // Only a ping that did not start is a failure of its own: an exception of the caller's own result handler is not ours.
            if (delivered.get()) throw e
            onResult.onResult(SignInResult.Failure(ApiOutcome.Malformed, e))
        }
    }

    // An answer counts once: a transport that answers twice cannot make a second result.
    private fun ping(method: SignInMethod, onAnswer: (SignInAnswer) -> Unit) {
        val answered = AtomicBoolean(false)
        transport.ping(method) { answer -> if (answered.compareAndSet(false, true)) onAnswer(answer) }
    }

    companion object {
        /** Whether [address] (with or without `/rest/`) is an HTTPS address. An address that cannot be read is not secure. */
        @JvmStatic
        fun isSecure(address: String?): Boolean = address?.toHttpUrlOrNull()?.isHttps == true
    }
}

/**
 * The production transport: the sign-in `ping` of the Retrofit client of each method ([clients]), turned
 * into a [SignInAnswer]. What the callers' callbacks have always got is kept: a `SubsonicApiException` for a
 * failed Subsonic answer, `Exception("Unknown server error")` for a failed one with no error, the HTTP code as
 * text when there is no body, and for an exception the message only. Every `IOException` is a [ApiOutcome.Network]
 * (a timeout, a refused or cut connection, TLS); the rest is read by [classifier].
 *
 * Two answers say the address is not a Subsonic server's, and carry a [NotSubsonicAnswerException] (outcome as the
 * classifier reads it, [ApiOutcome.Malformed] for the body): an HTTP 404 whose body holds no Subsonic envelope
 * (the host's own page: a bare host, or a path that is not the server's), and a 2xx body that is not JSON (a web
 * page; Gson says so with a `MalformedJsonException`, which is an `IOException` but is no network failure: the
 * server answered). An answer that holds a Subsonic envelope (a JSON error with status 404 included) never does,
 * nor does any other HTTP status (a 5xx or 401/403 page says that the server or a proxy is there and refuses, not
 * that the address is wrong).
 */
class RetrofitSignInTransport @JvmOverloads constructor(
    private val clients: SignInClients,
    private val classifier: ApiOutcomeClassifier = ApiOutcomeClassifier.DEFAULT,
) : SignInTransport {

    override fun ping(method: SignInMethod, onAnswer: (SignInAnswer) -> Unit) {
        clients.forMethod(method).systemClient.ping().enqueue(object : Callback<ApiResponse> {
            override fun onResponse(call: Call<ApiResponse>, response: Response<ApiResponse>) {
                onAnswer(answerOf(response, method))
            }

            override fun onFailure(call: Call<ApiResponse>, t: Throwable) {
                // Something answered with a body that is no JSON (a web page): not a network failure, and the
                // reader's message says nothing to the user.
                if (t is MalformedJsonException || t is JsonParseException) {
                    onAnswer(SignInAnswer.Refused(ApiOutcome.Malformed, NotSubsonicAnswerException(null)))
                    return
                }
                // The message is kept as it was: it feeds the callbacks, and nothing here logs it.
                val outcome = if (t is IOException) ApiOutcome.Network(t) else ApiOutcome.Malformed
                // The original is the cause, so FailureCause can tell a wrong host from a refusal or a TLS failure.
                // Its message is never shown (the screens map the cause).
                onAnswer(SignInAnswer.Refused(outcome, Exception(t.message, t)))
            }
        })
    }

    // [method] is the one this ping was sent with; a failed Subsonic answer carries it (see SubsonicApiException.signInMethod).
    internal fun answerOf(response: Response<ApiResponse>, method: SignInMethod? = null): SignInAnswer {
        val outcome = classifier.classify(response)
        val body = response.body() ?: return SignInAnswer.Refused(outcome, errorOfNoBody(response))
        val answer = body.subsonicResponse
        return when (answer.status) {
            ResponseStatus.FAILED -> {
                val error = answer.error
                SignInAnswer.Refused(
                    outcome,
                    if (error != null) SubsonicApiException(error.code, error.message, answer.type, method) else Exception("Unknown server error"),
                )
            }
            ResponseStatus.OK -> {
                val url = response.raw().request.url
                SignInAnswer.Accepted(
                    answer.type,
                    answer.serverVersion,
                    SentCredentials(url.queryParameter("p"), url.queryParameter("t"), url.queryParameter("s")),
                )
            }
            else -> SignInAnswer.Refused(outcome, Exception("Empty response"))
        }
    }

    // No body: the HTTP code as text, as always; a 404 that holds no Subsonic envelope is the host's own page.
    private fun errorOfNoBody(response: Response<ApiResponse>): Exception {
        val code = response.code().toString()
        return if (response.code() == 404 && !holdsSubsonicEnvelope(response.errorBody())) NotSubsonicAnswerException(code)
        else Exception(code)
    }

    // The start of the error body, without consuming it, holds a Subsonic answer (JSON or XML, failed or not).
    private fun holdsSubsonicEnvelope(body: ResponseBody?): Boolean {
        if (body == null) return false
        val head = try {
            val source = body.source().peek()
            val buffer = ByteArray(HEAD)
            var size = 0
            while (size < HEAD) {
                val read = source.read(buffer, size, HEAD - size)
                if (read < 0) break
                size += read
            }
            String(buffer, 0, size, Charsets.UTF_8)
        } catch (e: IOException) {
            return false
        }
        return "subsonic-response" in head || ServerErrors.parseFailure(head) != null
    }

    private companion object {
        const val HEAD = 2048
    }
}
