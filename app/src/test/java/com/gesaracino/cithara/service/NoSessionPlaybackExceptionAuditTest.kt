package com.gesaracino.cithara.service

import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

/**
 * COR-27: MediaSession.setPlaybackException puts the session into Media3's custom error state, which removes the
 * player commands from every controller, the app's own MediaBrowser and the hardware keys included. After the
 * offline stop notice nothing could start playback again until the app restarted. The notice goes through the
 * notification text and sendError only.
 */
class NoSessionPlaybackExceptionAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val source = File(root, "src/main/java/com/gesaracino/cithara/service/BaseMediaService.kt").readText()

    @Test
    fun baseMediaServiceNeverSetsASessionPlaybackException() {
        assertFalse(
            "setPlaybackException blocks every controller's commands (custom error state)",
            source.contains("setPlaybackException")
        )
    }
}
