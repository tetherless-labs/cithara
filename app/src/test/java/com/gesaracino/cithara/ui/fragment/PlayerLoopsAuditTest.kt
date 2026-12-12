package com.gesaracino.cithara.ui.fragment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The loops of the two player screens must not outlive them: the mini player's 1 s progress tick stops
 * in onStop, the lyrics are observed once per view, and both use RepeatingTick (never a hand-made,
 * self-reposting Handler, which is how the loops used to multiply).
 */
class PlayerLoopsAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val base = File(root, "src/main/java/com/gesaracino/cithara/ui/fragment")

    private fun source(name: String): String = File(base, name).readText()

    /** The body of a method, from its signature to the closing brace at the same indentation. */
    private fun body(source: String, signature: String): String {
        val start = source.indexOf(signature)
        assertTrue("$signature not found", start >= 0)
        val open = source.indexOf('{', start)
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return source.substring(open, i + 1)
            }
        }
        error("unbalanced braces after $signature")
    }

    @Test
    fun theMiniPlayerStopsItsProgressTickInOnStop() {
        val onStop = body(source("PlayerBottomSheetFragment.java"), "public void onStop()")
        assertTrue(onStop, onStop.contains("progressTick.stop()"))
    }

    @Test
    fun theMiniPlayerAlsoStopsItInOnDestroyView() {
        val onDestroyView = body(source("PlayerBottomSheetFragment.java"), "public void onDestroyView()")
        assertTrue(onDestroyView, onDestroyView.contains("progressTick.stop()"))
    }

    @Test
    fun theLyricsAreObservedOnceAndNotOnResumeOrWhenTheBrowserBinds() {
        val source = source("PlayerLyricsFragment.java")
        assertEquals(1, Regex("""getLiveLyricsList\(\)\.observe\(""").findAll(source).count())
        for (method in listOf("public void onResume()", "private void bindMediaController()", "private void applyPlaybackPolicy()")) {
            assertFalse("$method observes", body(source, method).contains(".observe("))
        }
    }

    @Test
    fun bothLoopsUseRepeatingTickInsteadOfAHandlerOfTheirOwn() {
        val mini = source("PlayerBottomSheetFragment.java")
        val lyrics = source("PlayerLyricsFragment.java")
        assertTrue(mini.contains("new RepeatingTick("))
        assertTrue(lyrics.contains("new RepeatingTick("))
        assertFalse(lyrics.contains("new Handler("))
        for (name in listOf("progressBarHandler", "progressBarRunnable", "syncLyricsHandler", "syncLyricsRunnable")) {
            assertFalse("$name is back", mini.contains(name) || lyrics.contains(name))
        }
    }
}
