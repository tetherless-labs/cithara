package com.gesaracino.cithara.repository

import com.gesaracino.cithara.core.network.FailureCause
import com.google.gson.stream.MalformedJsonException
import java.io.IOException
import java.util.function.Consumer

/** How a podcast or share list load ended. */
enum class ListAnswer {
    /** The server's list, an empty one included (also a server whose documentation says it has none: nothing is sent). */
    LIST,

    /** The server answered, but without a usable list: an error, or an answer the list is missing from. */
    NO_LIST,

    /** No answer of the server: no connection, only the HTTP cache, or the library in use changed meanwhile. */
    NONE,
}

/**
 * Why a load ended with [ListAnswer.NONE], as far as the load knows; or, for [NotAsked], that a [ListAnswer.LIST] needed
 * no request.
 */
sealed interface NoListReason {
    companion object {
        /**
         * Why a call that ended in [failure] gave no list: what the converter could not read is an answer of the
         * server, as the library's own passes take it; an I/O failure is no answer.
         */
        @JvmStatic
        fun of(failure: Throwable): NoListReason =
            if (failure !is IOException || failure is MalformedJsonException) Unreadable else NoAnswer(FailureCause.of(failure))
    }

    /** The request got no answer. */
    data class NoAnswer(val cause: FailureCause) : NoListReason

    /** Only the HTTP cache answered. */
    data object CacheOnly : NoListReason

    /** The server answered with something that could not be read. */
    data object Unreadable : NoListReason

    /** The server or the library in use changed meanwhile. */
    data object Void : NoListReason

    /** The server answered that it no longer has the item (error 70). */
    data object Gone : NoListReason

    /** Nothing was sent: the list came from the phone, or the server is documented not to have it. */
    data object NotAsked : NoListReason
}

/**
 * The outcome listener of a podcast or share list load for a caller that has to tell [ListAnswer.NO_LIST] from
 * [ListAnswer.NONE], or of [NoListReason.NotAsked]. A load takes it as its `Consumer<Boolean>` (true: no list was delivered), so a caller that does
 * not care passes a plain consumer. [why], when given, hears the reason of a [ListAnswer.NONE] just before
 * [listener], if the load knows it.
 */
class ListOutcome @JvmOverloads constructor(
    private val why: Consumer<NoListReason>? = null,
    private val listener: Consumer<ListAnswer>,
) : Consumer<Boolean> {
    override fun accept(failed: Boolean) = listener.accept(if (failed) ListAnswer.NONE else ListAnswer.LIST)

    companion object {
        /** Tells [onOutcome], if there is one, how a load ended. */
        @JvmStatic
        @JvmOverloads
        fun report(onOutcome: Consumer<Boolean>?, answer: ListAnswer, reason: NoListReason? = null) {
            when (onOutcome) {
                null -> Unit
                is ListOutcome -> {
                    if (reason != null && (answer == ListAnswer.NONE || reason == NoListReason.NotAsked)) onOutcome.why?.accept(reason)
                    onOutcome.listener.accept(answer)
                }
                else -> onOutcome.accept(answer != ListAnswer.LIST)
            }
        }
    }
}
