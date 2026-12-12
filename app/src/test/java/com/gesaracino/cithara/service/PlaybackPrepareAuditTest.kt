package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A player that is prepared again by itself keeps the CPU, its wake lock and the Wi-Fi radio busy,
 * so every automatic re-prepare goes through [PlaybackRecovery], which has a budget (BAT-01). The
 * service itself prepares a player in two places only, listed here: a new decision to prepare has
 * to be added to the list, or go through [PlaybackRecovery].
 */
class PlaybackPrepareAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val base = File(root, "src/main/java/com/gesaracino/cithara/service")

    private val prepareCall = Regex("""\.prepare\(\)""")
    private val functionDeclaration = Regex("""\bfun\s+(?:[\w.<>]+\.)?(\w+)\s*\(""")

    /** The functions of BaseMediaService that may call prepare(), and why. */
    private val allowed = listOf(
        // The saved queue of the last session, loaded once at launch.
        "restorePlayerFromQueue",
        // Moving the queue to the player that takes over (phone, Cast, UPnP).
        "setPlayer",
        // Offline, a failed player moves to the next song that plays from the phone (OUX-3.04): one prepare per skip,
        // bounded to one pass over the queue per episode, and only offline.
        "finishOfflineAutoAdvance",
        // The same function, a second time (P3-A-01): the current song is stored on the phone under another address; it is
        // given that address (once per item per episode) and prepared again.
        "finishOfflineAutoAdvance",
    )

    /** The name of the function each `.prepare()` call of [text] is in. */
    private fun preparingFunctions(text: String): List<String> =
        prepareCall.findAll(text).map { call ->
            functionDeclaration.findAll(text.substring(0, call.range.first)).last().groupValues[1]
        }.toList()

    @Test
    fun theServicePreparesAPlayerOnlyWhereListed() {
        val found = preparingFunctions(File(base, "BaseMediaService.kt").readText())
        assertEquals(
            "functions of BaseMediaService.kt that call prepare()",
            allowed.toList().sorted(), found.sorted()
        )
    }

    @Test
    fun theAutomaticReprepareLivesInPlaybackRecovery() {
        val text = File(base, "PlaybackRecovery.kt").readText()
        assertEquals("prepare() calls in PlaybackRecovery.kt", 1, prepareCall.findAll(text).count())
        assertTrue("the service no longer uses PlaybackRecovery", File(base, "BaseMediaService.kt").readText().contains("recovery.onPlayerError("))
    }
}
