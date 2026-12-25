package com.gesaracino.cithara.repository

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
 * The outcome listener of a podcast or share list load for a caller that has to tell [ListAnswer.NO_LIST] from
 * [ListAnswer.NONE]. A load takes it as its `Consumer<Boolean>` (true: no list was delivered), so a caller that does
 * not care passes a plain consumer.
 */
class ListOutcome(private val listener: Consumer<ListAnswer>) : Consumer<Boolean> {
    override fun accept(failed: Boolean) = listener.accept(if (failed) ListAnswer.NONE else ListAnswer.LIST)

    companion object {
        /** Tells [onOutcome], if there is one, how a load ended. */
        @JvmStatic
        fun report(onOutcome: Consumer<Boolean>?, answer: ListAnswer) {
            when (onOutcome) {
                null -> Unit
                is ListOutcome -> onOutcome.listener.accept(answer)
                else -> onOutcome.accept(answer != ListAnswer.LIST)
            }
        }
    }
}
