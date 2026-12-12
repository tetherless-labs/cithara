package com.gesaracino.cithara.viewmodel

import java.util.function.BiConsumer
import java.util.function.Consumer

/**
 * The order of the player's lyrics requests and how they end (F-25, COR-04): the OpenSubsonic
 * extension first when the server has it, then getLyrics when the extension gave nothing to show.
 * The view model supplies the requests and what to do with a found result; this decides the
 * [LyricsAnswer] and passes the extension's failure into the fallback, so an empty fallback after
 * a failed extension request is [LyricsAnswer.FAILED], not "no lyrics".
 */
object PlayerLyricsFetch {
    /** Sends the extension request; `done` gets the list (null when none) and whether the request failed. */
    fun interface Primary<L> {
        fun fetch(done: BiConsumer<L?, Boolean>)
    }

    /** Sends getLyrics; `done` gets the text (null when none) and whether the request failed. */
    fun interface Plain {
        fun fetch(done: BiConsumer<String?, Boolean>)
    }

    @JvmStatic
    fun <L> run(
        extensionAvailable: Boolean,
        hasTitle: Boolean,
        primary: Primary<L>,
        plain: Plain,
        hasStructured: java.util.function.Predicate<L?>,
        onList: Consumer<L>,
        onText: Consumer<String>,
        answered: Consumer<LyricsAnswer>,
    ) {
        if (!extensionAvailable) {
            fallback(false, hasTitle, plain, onText, answered)
            return
        }
        primary.fetch(BiConsumer { list, failed ->
            if (list != null && hasStructured.test(list)) {
                onList.accept(list)
                answered.accept(LyricsAnswer.FOUND)
            } else {
                fallback(failed, hasTitle, plain, onText, answered)
            }
        })
    }

    private fun fallback(
        primaryFailed: Boolean,
        hasTitle: Boolean,
        plain: Plain,
        onText: Consumer<String>,
        answered: Consumer<LyricsAnswer>,
    ) {
        if (!hasTitle) {
            answered.accept(LyricsAnswer.whenFallbackHasNone(primaryFailed))
            return
        }
        plain.fetch(BiConsumer { text, failed ->
            when {
                failed -> answered.accept(LyricsAnswer.FAILED)
                text.isNullOrEmpty() -> answered.accept(LyricsAnswer.whenFallbackHasNone(primaryFailed))
                else -> {
                    onText.accept(text)
                    answered.accept(LyricsAnswer.FOUND)
                }
            }
        })
    }
}
