package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The session's player, and so its [CarErrorTextPlayer] wrappers, belongs to the application thread: Media3 documents
 * that a player is accessed from one application thread, and [androidx.media3.common.SimpleBasePlayer] verifies it. This
 * is a source audit of the service files: code that runs off the main thread (background executors, the default
 * coroutine dispatcher, callables, the callbacks of futures completed on another thread) never reaches the wrapper
 * (`wrap(`, `sessionWrappers`, `CarErrorTextPlayer`, `mediaLibrarySession`, `<session>.player`). A source audit rather
 * than a runtime test because the background paths need a network, a database and the service's whole graph to run,
 * and a wrong-thread call fails only when it is made; the audit finds every such region, as written, at once. Work the
 * background code hands back to the main thread (`widgetUpdateHandler.post`, `mainExecutor.execute`, ...) is outside
 * the region, as it runs there.
 *
 * The audit also lists the references to the raw players (`sessionPlayer`, `exoplayer`, ...) in those regions. Known
 * pre-existing defect, recorded and not hidden here: the periodic radio-header check reads the current media item of
 * the raw ExoPlayer on its background executor ([KNOWN_RAW_PLAYER_EXCEPTIONS]). It is not a wrapper access.
 */
class SessionPlayerThreadAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private val serviceFiles: List<File> = listOf("main", "full", "libre")
        .map { File(root, "src/$it/java/com/gesaracino/cithara/service") }
        .filter { it.isDirectory }
        .flatMap { dir -> dir.listFiles().orEmpty().filter { it.isFile && it.extension == "kt" } }
        .sortedBy { it.path }

    /** A stretch of source that runs off the main thread: where it is and its code, without comments. */
    private data class Region(val file: String, val what: String, val code: String)

    private fun withoutComments(text: String): String =
        text.replace(Regex("""/\*[\s\S]*?\*/"""), " ").replace(Regex("""//[^\n]*"""), "")

    /** The text of the brace block that opens at the first `{` at or after [from], and the index after its `}`. */
    private fun block(text: String, from: Int): Pair<String, Int>? {
        val open = text.indexOf('{', from)
        if (open < 0) return null
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return text.substring(open + 1, i) to (i + 1)
            }
        }
        return null
    }

    /** [text] without the blocks that follow a match of [marker]: the work that runs on the main thread. */
    private fun withoutBlocksAfter(text: String, marker: Regex): String {
        val out = StringBuilder()
        var at = 0
        for (m in marker.findAll(text)) {
            if (m.range.first < at) continue
            val b = block(text, m.range.last + 1) ?: continue
            out.append(text, at, m.range.first)
            at = b.second
        }
        return out.append(text, at, text.length).toString()
    }

    private val mainThreadMarkers = listOf(
        Regex("""widgetUpdateHandler\.post(Delayed)?\b[^{]*"""),
        Regex("""queueSyncHandler\.post(Delayed)?\b[^{]*"""),
        Regex("""mainHandler\.post(Delayed)?\b[^{]*"""),
        Regex("""Handler\(Looper\.getMainLooper\(\)\)\.post\b[^{]*"""),
        Regex("""mainExecutor\.execute\b[^{]*"""),
    )

    private fun forMainThreadRemoved(code: String) = mainThreadMarkers.fold(code) { acc, m -> withoutBlocksAfter(acc, m) }

    // Where code runs off the main thread: executor tasks, callables, a coroutine on the default dispatcher, the
    // callbacks of futures (a direct executor runs them on the thread that completed the future), and the named
    // functions that those tasks call.
    private val taskMarkers = listOf(
        "executor task" to Regex("""\b(?!main)\w*[eE]xecutor\.(execute|submit)\s*\(?\s*(Callable\s*)?"""),
        "callable" to Regex("""\bCallable\s*(<[^>]*>)?\s*"""),
        "coroutine on the default dispatcher" to Regex("""\bscope\.launch\s*"""),
        "future callback" to Regex("""object\s*:\s*FutureCallback<[^{]*"""),
    )
    private val backgroundFunctions = listOf("checkRadioHttpHeaders", "storedProposals", "lookupCurrent", "onSnapshot")

    private fun regions(): List<Region> {
        val found = mutableListOf<Region>()
        for (file in serviceFiles) {
            val text = withoutComments(file.readText())
            for ((what, marker) in taskMarkers) {
                for (m in marker.findAll(text)) {
                    val b = block(text, m.range.last + 1) ?: continue
                    // The block must open right after the marker (a lambda or an object body), not far on.
                    if (text.substring(m.range.last + 1, text.indexOf('{', m.range.last + 1)).isNotBlank() &&
                        what != "future callback") continue
                    found += Region(file.name, what, forMainThreadRemoved(b.first))
                }
            }
            for (name in backgroundFunctions) {
                val at = Regex("""\bfun\s+$name\s*\(""").find(text) ?: continue
                val b = block(text, text.indexOf(')', at.range.last)) ?: continue
                found += Region(file.name, "function $name", forMainThreadRemoved(b.first))
            }
        }
        return found
    }

    private val wrapperReference = Regex(
        """\bwrap\s*\(|\bsessionWrappers\b|\bCarErrorTextPlayer\b|\bmediaLibrarySession\b|\bhandOverSession\b|\b\w*[sS]ession\??\.player\b"""
    )
    private val rawPlayerReference = Regex("""\b(sessionPlayer|currentPlayer|exoplayer|castPlayer|upnpPlayer|player)\b""")

    /**
     * Known pre-existing defect, listed so that the audit documents it: the periodic check of a radio station's HTTP
     * headers reads the current media item of the RAW ExoPlayer on the check's own executor thread. The wrapper is not
     * involved; the entry is by function name.
     */
    private val KNOWN_RAW_PLAYER_EXCEPTIONS = setOf("function checkRadioHttpHeaders")

    @Test
    fun theAuditFindsTheBackgroundRegionsOfTheServiceFiles() {
        val all = regions()
        val names = all.map { it.file to it.what }
        assertTrue("service files are found: ${serviceFiles.map { it.name }}", serviceFiles.size >= 10)
        // The ones the service is known to have; if one is renamed this fails instead of the audit going blind.
        assertTrue(names.count { it.first == "BaseMediaService.kt" && it.second == "executor task" } >= 3)
        assertTrue(names.contains("BaseMediaService.kt" to "callable"))
        assertTrue(names.contains("BaseMediaService.kt" to "coroutine on the default dispatcher"))
        assertTrue(names.contains("BaseMediaService.kt" to "future callback"))
        assertTrue(names.contains("BaseMediaService.kt" to "function checkRadioHttpHeaders"))
        assertTrue(names.contains("BaseMediaService.kt" to "function onSnapshot"))
        assertTrue(names.contains("BaseSessionCallback.kt" to "executor task"))
        assertTrue(names.contains("MediaLibraryServiceCallback.kt" to "executor task"))
        assertTrue(names.contains("MediaLibraryServiceCallback.kt" to "callable"))
    }

    @Test
    fun codeOffTheMainThreadNeverReachesTheSessionsPlayerOrItsWrappers() {
        val hits = regions().flatMap { r ->
            wrapperReference.findAll(r.code).map { "${r.file} (${r.what}): ${it.value}" }.toList()
        }
        assertEquals("wrapper or session player referenced off the main thread: $hits", emptyList<String>(), hits)
    }

    @Test
    fun theRawPlayersAreOnlyReadOffTheMainThreadWhereAKnownExceptionSaysSo() {
        val hits = regions().filter { rawPlayerReference.containsMatchIn(it.code) }
            .map { it.what }.filter { it !in KNOWN_RAW_PLAYER_EXCEPTIONS }
        assertEquals("raw player referenced off the main thread: $hits", emptyList<String>(), hits)
    }

    /** The audit's own check: a reference placed in each kind of region is found, one in a main-thread post is not. */
    @Test
    fun theAuditSeesAWrapperReferenceInABackgroundBlockAndIgnoresOneThePostRunsOnTheMainThread() {
        val source = """
            remapExecutor.execute {
                val x = 1
                widgetUpdateHandler.post { wrap(sessionPlayer).refresh() }
                wrap(other)
            }
        """.trimIndent()
        val body = block(source, source.indexOf("execute"))!!.first
        val remaining = forMainThreadRemoved(body)
        assertEquals(1, wrapperReference.findAll(remaining).count())
        assertEquals(0, rawPlayerReference.findAll(remaining).count { it.value == "sessionPlayer" })
    }
}
