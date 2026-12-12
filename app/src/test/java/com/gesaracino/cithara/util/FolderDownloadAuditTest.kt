package com.gesaracino.cithara.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Downloads go through one entry point, whatever the download storage is, so a folder download
 * waits for Wi-Fi, retries and can be cancelled like the others. A new way to start or remove a
 * download elsewhere has to be a decision: change the lists here.
 */
class FolderDownloadAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val base = File(root, "src/main/java/com/gesaracino/cithara")

    private fun sources(): List<File> =
        File(root, "src/main/java").walkTopDown().filter { it.isFile && (it.extension == "java" || it.extension == "kt") }.toList()

    private fun File.path(): String = relativeTo(base).invariantSeparatorsPath

    private fun source(path: String): String = File(base, path).readText()

    private fun filesMatching(pattern: Regex): List<String> =
        sources().filter { pattern.containsMatchIn(it.readText()) }.map { it.path() }.sorted()

    @Test
    fun onlyTheEntryPointStartsADownloadInTheDownloadManager() {
        val startsOne = Regex("""getDownloadTracker\([^)]*\)\s*\.\s*download\(""")

        assertEquals(listOf("util/DownloadUtil.java"), filesMatching(startsOne))
    }

    @Test
    fun nothingStartsADownloadThroughAVariableHoldingTheDownloadManager() {
        val viaVariable = Regex("""\b(?:dm|manager|downloaderManager|downloadTracker)\s*\.\s*download\(""")

        assertEquals(emptyList<String>(), filesMatching(viaVariable))
    }

    @Test
    fun theOldFolderEntryPointIsGone() {
        assertEquals(emptyList<String>(), filesMatching(Regex("""downloadToUserDirectory""")))
        assertFalse(source("util/ExternalAudioWriter.java").contains("Executors"))
        assertFalse(source("util/ExternalAudioWriter.java").contains("PENDING"))
    }

    @Test
    fun everySiteThatStartsDownloadsUsesTheEntryPoint() {
        val sites = listOf(
            "ui/itemmenu/ItemActions.java",
            "ui/fragment/DirectoryFragment.java",
            "ui/fragment/PlayerControllerFragment.java",
            "ui/fragment/bottomsheetdialog/SongBottomSheetDialog.java",
            "ui/fragment/bottomsheetdialog/PlaylistRowBottomSheetDialog.java",
            "ui/queue/PlayerQueueBridge.kt",
            // Liking a song with favourites sync on goes through the one decision (REM-011).
            "util/StarredAutoDownload.kt",
        )
        for (site in sites) {
            // downloadMissing goes through download(), as the two lines below check.
            val text = source(site)
            assertTrue("$site does not call DownloadUtil.download", text.contains("DownloadUtil.download(") || text.contains("DownloadUtil.downloadMissing("))
        }
        // With the server the user asked from, read once: the folder work runs later, maybe after a switch.
        assertTrue(source("util/DownloadUtil.java").contains("download(context, server, missing, playlistId, playlistName)"))
        assertTrue(source("util/DownloadUtil.java").contains("download(appContext, server, missing, playlistId, playlistName)"))
    }

    @Test
    fun onlyTheEntryPointRemovesDownloadsFromTheDownloadManagerOrTheFolder() {
        val removesFromManager = Regex("""getDownloadTracker\([^)]*\)\s*\.\s*remove\(""")
        val removesFromFolder = Regex("""ExternalAudioReader\s*(?:\.|::)\s*delete""")

        assertEquals(listOf("util/DownloadUtil.java"), filesMatching(removesFromManager))
        assertEquals(listOf("util/DownloadUtil.java"), filesMatching(removesFromFolder))
    }

    @Test
    fun likingASongWithFavouritesSyncOnDownloadsItWhateverTheStorageIs() {
        for (file in listOf("viewmodel/SongBottomSheetViewModel.java", "viewmodel/PlayerBottomSheetViewModel.java")) {
            val text = source(file)
            assertFalse("$file still looks at the download folder", text.contains("getDownloadDirectoryUri"))
            // The sheets only say "a star was saved"; the decision and the download are in one place.
            assertTrue(text.contains("StarredAutoDownload.onSongStarred("))
            assertFalse(text.contains("DownloadUtil.download("))
        }
        val decision = source("util/StarredAutoDownload.kt")
        assertTrue(decision.contains("Preferences.isStarredSyncEnabled()"))
        assertTrue(decision.contains("DownloadUtil.downloadMissing("))
        assertFalse(decision.contains("getDownloadDirectoryUri"))
    }

    @Test
    fun theDownloadsScreenMenuOpensSettingsInsteadOfPickingAFolderItself() {
        val fragment = source("ui/fragment/DownloadFragment.java")

        assertTrue(fragment.contains("openDownloadStorageSettings()"))
        assertFalse(fragment.contains("ACTION_OPEN_DOCUMENT_TREE"))
        assertFalse(fragment.contains("setDownloadDirectoryUri"))
        assertFalse(fragment.contains("onActivityResult"))
    }

    @Test
    fun onlyTheStorageDialogFlowAndTheSettingsStoreTheDownloadFolder() {
        val writers = filesMatching(Regex("""setDownloadDirectoryUri\("""))

        assertFalse(writers.contains("ui/fragment/DownloadFragment.java"))
    }

    @Test
    fun theWifiOnlySwitchAlsoUpdatesTheFolderWorksThatWait() {
        val settings = source("ui/fragment/SettingsContainerFragment.java")
        val listener = settings.substring(settings.indexOf("download_wifi_only"))

        // One call holds the manager back or lets it go, and points the waiting folder works at the new setting.
        assertTrue(listener.contains("DownloadGate.refresh("))
        assertTrue(source("util/DownloadGate.kt").contains("FolderDownloads.updateConstraints("))
    }

    @Test
    fun deleteSavedItemsGoesThroughTheDeletionThatCancelsTheFolderWorks() {
        val dialog = source("ui/dialog/DeleteDownloadStorageDialog.java")

        assertTrue(dialog.contains("DownloadDeletion.deleteAll("))
        assertFalse(dialog.contains("removeAll"))
        assertFalse(dialog.contains("listFiles"))
        assertTrue(dialog.contains("ActionFeedback.show("))
        assertTrue(source("util/DownloadDeletion.java").contains("FolderDownloads.cancelAll("))
        assertTrue(source("util/DownloadStorage.kt").contains("DownloadDeletion.deleteAll("))
    }

    @Test
    fun theFolderWorksNeverRunInTheForegroundOrExpedited() {
        for (file in listOf("util/FolderDownloads.kt", "util/FolderDownloadWorker.kt", "util/FolderTransferOutcome.kt")) {
            val text = source(file)
            for (word in listOf("setExpedited", "ForegroundInfo", "setForeground", "OutOfQuotaPolicy")) {
                assertFalse("$file uses $word", text.contains(word))
            }
        }
    }
}
