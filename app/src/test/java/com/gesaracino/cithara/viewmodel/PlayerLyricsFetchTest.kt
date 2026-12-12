package com.gesaracino.cithara.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.function.Consumer
import java.util.function.Predicate

/**
 * COR-04/COR-07: the order of the lyrics requests and how they end. The player's view model calls
 * [PlayerLyricsFetch.run], so these cases fail if it stops passing the extension's failure into
 * the fallback.
 */
class PlayerLyricsFetchTest {
    private val answers = mutableListOf<LyricsAnswer>()
    private val lists = mutableListOf<String>()
    private val texts = mutableListOf<String>()
    private var plainAsked = 0

    private fun run(
        extension: Boolean = true,
        hasTitle: Boolean = true,
        primary: Pair<String?, Boolean> = null to false,
        plain: Pair<String?, Boolean> = null to false,
    ) = PlayerLyricsFetch.run<String>(
        extension,
        hasTitle,
        { done -> done.accept(primary.first, primary.second) },
        { done -> plainAsked++; done.accept(plain.first, plain.second) },
        Predicate { !it.isNullOrEmpty() },
        Consumer { lists += it },
        Consumer { texts += it },
        Consumer { answers += it },
    )

    @Test
    fun aFailedExtensionRequestAndAnEmptyFallbackIsAFailure() {
        // The server answered 500 to getLyricsBySongId, getLyrics answered ok and empty.
        run(primary = null to true, plain = null to false)
        assertEquals(listOf(LyricsAnswer.FAILED), answers)
    }

    @Test
    fun aNotSupportedExtensionAnswerAndAnEmptyFallbackIsNoLyrics() {
        // 404/501 is reported as "not failed" by the repository: an answer with nothing.
        run(primary = null to false, plain = null to false)
        assertEquals(listOf(LyricsAnswer.EMPTY), answers)
    }

    @Test
    fun anOkEmptyExtensionAnswerIsNoLyrics() {
        run(primary = "" to false, plain = "" to false)
        assertEquals(listOf(LyricsAnswer.EMPTY), answers)
    }

    @Test
    fun aFallbackWithLyricsIsFoundEvenAfterAFailedExtensionRequest() {
        run(primary = null to true, plain = "la la" to false)
        assertEquals(listOf(LyricsAnswer.FOUND), answers)
        assertEquals(listOf("la la"), texts)
    }

    @Test
    fun aFailedFallbackIsAFailure() {
        run(primary = null to false, plain = null to true)
        assertEquals(listOf(LyricsAnswer.FAILED), answers)
    }

    @Test
    fun structuredLyricsAreFoundAndTheFallbackIsNotAsked() {
        run(primary = "lines" to false)
        assertEquals(listOf(LyricsAnswer.FOUND), answers)
        assertEquals(listOf("lines"), lists)
        assertEquals(0, plainAsked)
    }

    @Test
    fun withoutTheExtensionOnlyTheFallbackIsAsked() {
        run(extension = false, plain = null to false)
        assertEquals(listOf(LyricsAnswer.EMPTY), answers)
        assertEquals(1, plainAsked)
    }

    @Test
    fun aSongWithoutATitleAsksNoFallbackAndEndsByTheExtensionOutcome() {
        run(hasTitle = false, primary = null to true)
        run(hasTitle = false, primary = null to false)
        assertEquals(listOf(LyricsAnswer.FAILED, LyricsAnswer.EMPTY), answers)
        assertTrue(plainAsked == 0)
    }
}
