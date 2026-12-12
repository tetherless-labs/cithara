package com.gesaracino.cithara.ui.fragment

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Source checks for the two play/pause buttons, which live in fragments that need a MediaBrowser and
 * cannot run on the JVM. The rule itself is tested in PlayPauseRuleTest.
 *
 * - The mini player's tap follows its icon: it asks the same rule, never clicks the full player's button.
 * - Media3's PlayerControlView overwrites the icon of any view called `exo_play_pause` on every update,
 *   so the full player's button has an id of its own, and the fragment sets its icon from the rule.
 */
class PlayerPlayPauseButtonsSourceTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val java = File(root, "src/main/java/com/gesaracino/cithara/ui/fragment")
    private val res = File(root, "src/main/res/layout")

    private fun source(name: String) = File(java, name).readText()

    /** The body of a method, from its signature to the closing brace of its block. */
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
    fun theMiniPlayerNoLongerClicksTheFullPlayersButton() {
        val mini = source("PlayerBottomSheetFragment.java")
        assertFalse(mini.contains("exo_play_pause"))
        assertFalse(Regex("""R\.id\.exo_play_pause""").containsMatchIn(mini))
    }

    @Test
    fun theMiniPlayersTapAsksTheRuleAndLanKeepsItsOwnCommands() {
        val method = body(source("PlayerBottomSheetFragment.java"), "private void setHeaderMediaController()")
        val click = method.substring(0, method.indexOf("playerHeaderNextMediaButton"))
        assertTrue(click, click.contains("PlayPauseRule.onTap("))
        assertTrue(click, click.contains("\"pause\""))
        assertTrue(click, click.contains("\"play\""))
    }

    @Test
    fun theMiniPlayersIconComesFromTheRule() {
        val mini = source("PlayerBottomSheetFragment.java")
        assertTrue(mini.contains("PlayPauseRule.showsPause("))
        // Not from isPlaying(): that is false while loading, so the icon said Play for a song being tried.
        val state = body(mini, "private void setPlayingState(boolean isPlaying)")
        assertFalse(state, state.contains("setHeaderPlayPauseChecked(isPlaying)"))
    }

    @Test
    fun theFullPlayersButtonIsNoLongerOneMedia3Drives() {
        for (layout in listOf("view_player_playback_controls.xml")) {
            val xml = File(res, layout).readText()
            assertFalse("$layout still has exo_play_pause", Regex("""android:id="@\+?id/exo_play_pause"""").containsMatchIn(xml))
            assertTrue("$layout has player_play_pause", xml.contains("@+id/player_play_pause"))
        }
        val full = source("PlayerControllerFragment.java")
        assertFalse(full.contains("exo_play_pause"))
        assertTrue(full.contains("R.id.player_play_pause"))
    }

    @Test
    fun theFullPlayersIconAndTapUseTheSameRule() {
        val full = source("PlayerControllerFragment.java")
        assertTrue(full.contains("PlayPauseRule.showsPause("))
        assertTrue(full.contains("PlayPauseRule.onTap("))
    }
}
