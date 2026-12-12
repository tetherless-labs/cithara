package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every way the app's screens put something in place of the queue (songs, a radio station, a podcast
 * episode) goes through MediaManager.replaceQueue, the one place that keeps the replaced queue and
 * announces it, so the "Queue replaced · Undo" bar shows the same for all of them.
 */
class QueueReplacedAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val source = File(root, "src/main/java/com/gesaracino/cithara/service/MediaManager.java").readText()

    /** The body of the first method whose declaration starts with [signature], up to the next method. */
    private fun body(signature: String): String {
        val start = source.indexOf(signature)
        assertTrue("$signature not found in MediaManager", start >= 0)
        val next = Regex("""\n    (public|private|static|@)""").find(source, start + signature.length)
        return if (next == null) source.substring(start) else source.substring(start, next.range.first)
    }

    private fun assertGoesThroughReplaceQueue(signature: String) {
        val method = body(signature)
        assertTrue("$signature does not replace the queue through replaceQueue", method.contains("replaceQueue("))
        assertTrue("$signature replaces the queue by itself", !Regex("""\.setMediaItems?\(""").containsMatchIn(method))
    }

    @Test
    fun startingSongsGoesThroughTheOneReplacement() {
        assertGoesThroughReplaceQueue("public static void startQueue(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, List<Child> media, int startIndex, long startPositionMs)")
        assertGoesThroughReplaceQueue("public static void startQueue(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture, Child media)")
    }

    @Test
    fun startingARadioStationGoesThroughTheOneReplacement() {
        assertGoesThroughReplaceQueue("public static void startRadio(")
    }

    @Test
    fun startingAPodcastEpisodeGoesThroughTheOneReplacement() {
        assertGoesThroughReplaceQueue("public static void startPodcast(")
    }

    @Test
    fun theReplacementKeepsTheQueueBeforeReplacingItAndAnnouncesIt() {
        val helper = body("private static void replaceQueue(")
        val keep = helper.indexOf("QueueSnapshot.decideReplacement(")
        val replace = helper.indexOf(".setMediaItems(")
        val announce = helper.indexOf("notifyQueueReplaced(replaced)")
        assertTrue("replaceQueue decides nothing before replacing", keep >= 0)
        assertTrue("replaceQueue must decide (and keep the snapshot) before replacing", keep in 0 until replace)
        assertTrue("replaceQueue must announce after replacing", announce > replace)
    }

    @Test
    fun onlyTheReplacementKeepsASnapshot() {
        assertEquals("decideReplacement outside replaceQueue", 1,
            Regex("""QueueSnapshot\.decideReplacement\(""").findAll(source).count())
        assertEquals("captureBeforeReplacing called by MediaManager itself", 0,
            Regex("""QueueSnapshot\.captureBeforeReplacing\(""").findAll(source).count())
        assertEquals("notifyQueueReplaced called outside replaceQueue", 1,
            Regex("""notifyQueueReplaced\(replaced\)""").findAll(source).count())
    }
}
