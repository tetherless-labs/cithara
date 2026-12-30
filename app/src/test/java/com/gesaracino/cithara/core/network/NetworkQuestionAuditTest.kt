package com.gesaracino.cithara.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * BS-001-011, "everywhere by the same definition": [NetworkGraph] answers for the network, from the one reading in
 * `ConnectivityMonitor.kt`. This checks in the sources that production code asks Android about the network, or tells
 * WorkManager or Media3 to wait for one, only in the places listed here, each with what it asks. The list records what
 * the code does today; it is not an approval of any entry.
 */
class NetworkQuestionAuditTest {
    private val sources: File = listOf(".", "app").map { File(it, "src") }.first { File(it, "main/java").isDirectory }

    private val known = listOf(
        // Is the network metered?
        "main:service/DownloadProgressState.java: ConnectivityManager, isActiveNetworkMetered",
        // Is the network metered? Is there a network?
        "main:service/QueuePreloader.kt: ConnectivityManager, activeNetwork, isActiveNetworkMetered",
        "main:ui/fragment/HomeTabMusicFragment.java: ConnectivityManager, isActiveNetworkMetered",
        // Which transport?
        "main:util/MusicUtil.java: ConnectivityManager, activeNetwork, getNetworkCapabilities",
        // Work that waits for a network (WorkManager), metered or not.
        "main:library/sync/SyncSchedulePolicy.kt: NetworkType.CONNECTED, NetworkType.UNMETERED",
        "main:library/sync/SyncScheduler.kt: NetworkType.CONNECTED x3",
        "main:util/FolderDownloads.kt: NetworkType.CONNECTED, NetworkType.UNMETERED",
        // Downloads that wait for a network (Media3), and which of the two they wait for.
        "main:service/DownloaderService.java: Requirements.NETWORK, Requirements.NETWORK_UNMETERED",
        "main:util/DownloadRequirements.kt: Requirements.NETWORK, Requirements.NETWORK_UNMETERED x2",
    ).sorted()

    private val questions = listOf(
        Regex("""\bactiveNetwork\b|\bgetActiveNetwork\s*\(""") to "activeNetwork",
        Regex("""\bgetNetworkCapabilities\s*\(""") to "getNetworkCapabilities",
        // With the dot: two screens have their own function of this name.
        Regex("""\.\s*isActiveNetworkMetered\b""") to "isActiveNetworkMetered",
        Regex("""\b(register\w*NetworkCallback|requestNetwork)\s*\(""") to "network callback",
        Regex("""\b(getActiveNetworkInfo|activeNetworkInfo|getNetworkInfo|getAllNetworkInfo|getAllNetworks|allNetworks|getLinkProperties|CONNECTIVITY_ACTION)\b""") to "network info",
        Regex("""\bWifiManager\b""") to "WifiManager",
        Regex("""\bNetworkType\.(CONNECTED|UNMETERED|METERED|NOT_ROAMING|TEMPORARILY_UNMETERED)\b|\bsetRequiredNetworkRequest\b""") to null,
        Regex("""\bRequirements\.NETWORK\w*""") to null,
    )

    /** [text] without imports and comments; a string is kept, also one that holds the start of a comment. */
    private fun code(text: String): String =
        Regex("\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|//[^\\n]*|/\\*[\\s\\S]*?\\*/")
            .replace(text) { if (it.value.startsWith("/")) " " else it.value }
            .lines().filterNot { it.trimStart().startsWith("import ") }.joinToString("\n")

    /** What [text] asks about the network, each question with how often; empty when it asks nothing. */
    private fun asked(text: String): String {
        val code = code(text)
        val found = questions.flatMap { (pattern, name) -> pattern.findAll(code).map { name ?: it.value }.toList() }
            .toMutableList()
        // Whatever else is asked of the system's service goes through this type, once per file in the list.
        if (Regex("""\bConnectivityManager\b|\bCONNECTIVITY_SERVICE\b""").containsMatchIn(code)) found += "ConnectivityManager"
        return found.groupingBy { it }.eachCount().toSortedMap()
            .map { (name, times) -> if (times == 1) name else "$name x$times" }.joinToString(", ")
    }

    @Test
    fun productionCodeAsksAboutTheNetworkOnlyInTheKnownPlaces() {
        val files = sources.listFiles().orEmpty()
            .filter { set -> set.isDirectory && !set.name.startsWith("test") && !set.name.endsWith("Test") && set.name != "sharedTest" }
            .flatMap { set -> set.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.map { set.name to it } }
        assertTrue("the sources are found", files.size > 300)

        val found = files.mapNotNull { (set, file) ->
            val questions = asked(file.readText())
            if (questions.isEmpty()) null else "$set:${file.invariantSeparatorsPath.substringAfter("/com/gesaracino/cithara/")}: $questions"
        }
        val definition = "main:core/network/ConnectivityMonitor.kt:"
        assertTrue("the one reading is found", found.any { it.startsWith(definition) && "activeNetwork" in it })

        assertEquals(
            "Production code asks about the network in other places than this test knows. Ask NetworkGraph instead: " +
                "offlineMode for \"are we online?\", networkSnapshot or connectivitySnapshot() for the network, its " +
                "transport and whether it is metered",
            known.joinToString("\n"),
            found.filterNot { it.startsWith(definition) }.sorted().joinToString("\n"),
        )
    }

    /** The scan itself: a new question is found, also after a text that looks like the start of a comment. */
    @Test
    fun theScanReadsCodeAndNotComments() {
        val sample = """
            import android.net.ConnectivityManager
            /** Uses activeNetworkInfo no longer. */
            val type = "audio/*"
            val online = manager.activeNetwork != null // not getNetworkCapabilities(it)
            val end = "*/"
        """.trimIndent()
        assertEquals("activeNetwork", asked(sample))
    }
}
