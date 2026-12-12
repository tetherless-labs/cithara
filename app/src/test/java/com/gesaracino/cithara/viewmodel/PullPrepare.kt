package com.gesaracino.cithara.viewmodel

import java.util.function.BiConsumer
import java.util.function.Consumer

/** The step before a pull (`ManualRefresh.prepareThen`) as the page view-model tests use it. */
object PullPrepare {
    /** The app is online: the pull goes on at once, and no background probe is waited for. */
    @JvmField
    val online: BiConsumer<Consumer<Boolean>, Runnable> = BiConsumer { done, _ -> done.accept(true) }

    /**
     * A step the test drives: it answers every pull with [answer] at once (online by default), or,
     * when [answer] is null, keeps the answers in [ready] for the test to give. The `onBackOnline`
     * of each pull goes to [backOnline].
     */
    class Controlled(var answer: Boolean? = true) : BiConsumer<Consumer<Boolean>, Runnable> {
        val ready = mutableListOf<Consumer<Boolean>>()
        val backOnline = mutableListOf<Runnable>()

        override fun accept(done: Consumer<Boolean>, back: Runnable) {
            backOnline += back
            val now = answer
            if (now == null) ready += done else done.accept(now)
        }
    }
}
