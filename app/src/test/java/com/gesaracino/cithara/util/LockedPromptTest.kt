package com.gesaracino.cithara.util

import com.gesaracino.cithara.BuildConfig
import com.gesaracino.cithara.ui.purchase.PlayPurchaseLauncher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LockedPromptTest {
    @Test
    fun lockedAndAskedByTheAppShowsTheDialog() {
        assertTrue(shouldPromptUnlock(AccessState.Locked, requestedByOwnApp = true))
    }

    @Test
    fun unlockedOrInTrialNeverShowsTheDialog() {
        assertFalse(shouldPromptUnlock(AccessState.Unlocked, requestedByOwnApp = true))
        assertFalse(shouldPromptUnlock(AccessState.Trial(3, 2), requestedByOwnApp = true))
    }

    @Test
    fun aCarOrAnotherAppNeverGetsTheDialogOnThePhone() {
        assertFalse(shouldPromptUnlock(AccessState.Locked, requestedByOwnApp = false))
    }

    @Test
    fun theLauncherIsLoadedOnlyInThePlayEdition() {
        if (BuildConfig.FLAVOR == "play") assertNotNull(PlayPurchaseLauncher.create()) else assertNull(PlayPurchaseLauncher.create())
        assertNull(PlayPurchaseLauncher.load("full", "com.gesaracino.cithara.ui.purchase.PlayBillingPurchaseLauncher"))
        assertNull(PlayPurchaseLauncher.load("libre", "com.gesaracino.cithara.ui.purchase.PlayBillingPurchaseLauncher"))
    }

    /** Every UI download entry asks the gate first; background callers deliberately do not. */
    @Test
    fun everyUiDownloadEntryIsGated() {
        val root = listOf(".", "app").map { java.io.File(it) }.first { java.io.File(it, "src/main/java").isDirectory }
        val ui = java.io.File(root, "src/main/java/com/gesaracino/cithara/ui")
        // Automatic paths, not taps: no unlock dialog on a visit. DownloadUtil refuses silently while locked.
        val automatic = setOf(
            // The page's own download is the automatic sync of a kept playlist.
            "PlaylistPageFragment.java",
        )
        val sources = ui.walkTopDown().filter { it.isFile && (it.extension == "java" || it.extension == "kt") }.toList()
        assertTrue("the scan found the ui sources", sources.size > 50)
        val sitesFound = mutableSetOf<String>()
        for (file in sources) {
            val sites = downloadEntryLines(file.readText())
            if (sites.isEmpty()) continue
            sitesFound += file.name
            if (file.name in automatic) continue
            val ungated = ungatedDownloadEntries(file.readText())
            assertTrue("${file.name} starts a download without LockedPrompt.downloadBlocked() at line(s) $ungated", ungated.isEmpty())
        }
        // The scan sees the entries this fix added, so it cannot pass by finding nothing.
        for (name in listOf("ItemActions.java", "ArtistBottomSheetDialog.java", "HomeTabMusicFragment.java", "StarredSyncDialog.java",
            "StarredAlbumSyncDialog.java", "StarredArtistSyncDialog.java", "PlaylistRowBottomSheetDialog.java", "PlayerQueueBridge.kt")) {
            assertTrue("$name is scanned", name in sitesFound)
        }
        for (name in automatic) assertTrue("the exception $name still has an entry", name in sitesFound)
    }

    @Test
    fun theScanFlagsAnEntryWithoutTheGate() {
        val ungated = "void a() {\n    DownloadUtil.download(ctx, songs, null, null);\n}\n"
        assertEquals(listOf(2), ungatedDownloadEntries(ungated))
        val gated = "void a() {\n    if (LockedPrompt.downloadBlocked()) return;\n    StarredSync.syncSongs(context);\n}\n"
        assertTrue(ungatedDownloadEntries(gated).isEmpty())
        // A mention in a comment is not an entry.
        assertTrue(downloadEntryLines("// DownloadUtil.download(x)\n * ArtistDownload.start(a)\n").isEmpty())
    }

    @Test
    fun theLockedResultIsNotAQueuedCount() {
        assertTrue(DownloadUtil.LOCKED < 0)
        assertNotEquals(0, DownloadUtil.LOCKED)
        assertNotEquals(StarredSyncOutcome.FAILED, DownloadUtil.LOCKED)
    }

    private val entry = Regex("""(DownloadUtil\.download(Missing)?|ArtistDownload\.start|StarredSync\.sync(Songs|Albums|Artists))\(""")

    /** The 1-based lines that start a download: the util entry and the two wrappers the UI uses. */
    private fun downloadEntryLines(text: String): List<Int> = text.lines().mapIndexedNotNull { i, line ->
        val code = line.trim()
        if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) null
        else if (entry.containsMatchIn(code)) i + 1 else null
    }

    /** Entries with no gate on the same line or the 25 lines before (the same click handler or method). */
    private fun ungatedDownloadEntries(text: String): List<Int> {
        val lines = text.lines()
        return downloadEntryLines(text).filter { line ->
            lines.subList(maxOf(0, line - 26), line).none { it.contains("LockedPrompt.downloadBlocked()") }
        }
    }

    @Test
    fun aMissingPlayClassGivesNullInsteadOfCrashing() {
        assertNull(PlayPurchaseLauncher.load("play", "com.gesaracino.cithara.DoesNotExist"))
    }
}
