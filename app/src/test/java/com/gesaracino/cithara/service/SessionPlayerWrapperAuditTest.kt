package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The media session holds a [CarErrorTextPlayer] around the player. A service check such as
 * `player === exoplayer` or `is UpnpPlayer` on the session's player would then be false for ever (the network-change
 * retry would stop), so the service reads its player through `sessionPlayer` (the unwrapped one) and only ever
 * assigns `mediaLibrarySession.player`.
 */
class SessionPlayerWrapperAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val services = listOf(
        "src/main/java/com/gesaracino/cithara/service/BaseMediaService.kt",
        "src/full/java/com/gesaracino/cithara/service/MediaService.kt",
        "src/libre/java/com/gesaracino/cithara/service/MediaService.kt",
    ).map { File(root, it) }.filter { it.exists() }

    private val sessionPlayerRead = Regex("""mediaLibrarySession\.player\b(?!\s*=[^=])""")

    @Test
    fun theServiceNeverReadsTheSessionsPlayer() {
        assertTrue("the service files are found", services.size >= 2)
        for (file in services) {
            val reads = file.readLines().withIndex().filter { sessionPlayerRead.containsMatchIn(it.value) }
            assertEquals("${file.name} reads mediaLibrarySession.player at ${reads.map { it.index + 1 }}", 0, reads.size)
        }
    }

    @Test
    fun theSessionIsGivenTheWrapperWhereverItIsGivenAPlayer() {
        val source = services.first().readText()
        assertTrue(source.contains("MediaLibrarySession.Builder(this, wrap(player), callback)"))
        // The swap goes through handOverSession (refresh both wrappers, then give the session the new one), and the
        // callback's listener moves through the wrappers, as it was added through the session's player.
        assertTrue(source.contains("handOverSession(\n            mediaLibrarySession, oldPlayer?.let(::wrap), wrap(newPlayer),"))
        assertTrue(source.contains("handlePlayerChanged(from, to)"))
        assertTrue(!source.contains("mediaLibrarySession.player ="))
        val handOver = File(root, "src/main/java/com/gesaracino/cithara/service/CarErrorTextPlayer.kt").readText()
        val refreshed = handOver.indexOf("newWrapper.refresh()")
        assertTrue(refreshed in 0 until handOver.indexOf("session.player = newWrapper"))
        assertTrue(handOver.indexOf("session.player = newWrapper") < handOver.indexOf("moveListeners(oldWrapper, newWrapper)"))
    }

    @Test
    fun theNetworkChangePathReadsTheUnwrappedPlayer() {
        val source = services.first().readText()
        assertTrue(
            Regex("""val player = sessionPlayer\s+if \(player === exoplayer\) recovery\.onNetworkChanged\(player\)""")
                .containsMatchIn(source)
        )
        assertTrue(source.contains("player !== sessionPlayer"))
    }

    /**
     * The ExoPlayer's and the Cast player's wrappers live as long as their players (the Cast player is created once and
     * reused); only a UPnP player's wrapper is dropped, right after each release of that player.
     */
    @Test
    fun onlyAReleasedUpnpPlayersWrapperLeavesTheMap() {
        val source = services.first().readText()
        assertTrue(!source.contains("if (oldPlayer != null && oldPlayer !== exoplayer) sessionWrappers.remove(oldPlayer)"))
        assertEquals(1, Regex("""sessionWrappers\.remove\(""").findAll(source).count())
        assertTrue(source.contains("private fun releaseUpnpPlayer(player: UpnpPlayer) {\n        player.release()\n        sessionWrappers.remove(player)"))
        // every release of a UPnP player goes through it
        assertEquals(1, Regex("""\bplayer\.release\(\)""").findAll(source).count())
        assertTrue(!Regex("""upnpPlayer\?\.release\(\)|previous\?\.release\(\)""").containsMatchIn(source))
    }

    /** A wrapper's release() releases the player it wraps: the service never calls it on a wrapper. */
    @Test
    fun nothingReleasesAWrapper() {
        val files = root.resolve("src").walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }
            .filter { "/test/" !in it.path && "/androidTest/" !in it.path }.toList()
        for (file in files) {
            val text = file.readText()
            assertTrue(
                "${file.name} releases a wrapper",
                !Regex("""wrap\([^)]*\)\s*\.release\(\)|sessionWrappers[^\n]*\.release\(\)|CarErrorTextPlayer\([^)]*\)\s*\.release\(\)""")
                    .containsMatchIn(text),
            )
        }
        val service = services.first().readText()
        // the wrapper is only ever handed to the session or read for refresh() / the listener move
        assertTrue(!Regex("""(oldWrapper|newWrapper|wrapper)\??\.release\(""").containsMatchIn(service))
        assertTrue(!Regex("""val \w+ = wrap\(""").containsMatchIn(service) || !service.contains("wrap(player).release()"))
    }

    /** The service's error handling listens on the raw player, so it receives the original exception. */
    @Test
    fun theServiceErrorListenerIsOnTheRawPlayer() {
        val source = services.first().readText()
        assertTrue(source.contains("player.addListener(object : Player.Listener {\n            override fun onPlayerError(error: PlaybackException) {"))
        assertTrue(source.contains("if (player === exoplayer) {\n                    onPhonePlayerError(player, error)"))
        assertTrue(!source.contains("CarErrorTextPlayer(") || source.contains("sessionWrappers.getOrPut(player) { CarErrorTextPlayer(player, ::genericFailureText, ::failureText) }"))
    }
}
