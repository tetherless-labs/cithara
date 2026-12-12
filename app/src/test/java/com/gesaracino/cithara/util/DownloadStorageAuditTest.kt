package com.gesaracino.cithara.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Download storage has two choices, the app's own storage and a folder; the SD card choice (stored
 * as 1) is gone. Nothing reads or writes that value except the one-time clean-up of it, and no
 * download is kept on a second volume. A new use has to be a decision: change the lists here.
 */
class DownloadStorageAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val base = File(root, "src/main/java/com/gesaracino/cithara")

    private fun sources(): List<File> =
        File(root, "src/main/java").walkTopDown().filter { it.isFile && (it.extension == "java" || it.extension == "kt") }.toList()

    private fun File.path(): String = relativeTo(base).invariantSeparatorsPath

    private fun source(path: String): String = File(base, path).readText()

    @Test
    fun onlyTheMigrationReadsTheStoredDownloadStorage() {
        val readers = sources().filter { "getDownloadStoragePreference" in it.readText() }.map { it.path() }.sorted()

        assertEquals(listOf("util/DownloadStorageMigration.kt", "util/Preferences.kt"), readers)
    }

    @Test
    fun onlyTheStorageChangeAndTheMigrationWriteItAndNeverTheSdCardValue() {
        val writers = sources().filter { "setDownloadStoragePreference" in it.readText() }.map { it.path() }.sorted()

        assertEquals(listOf("util/DownloadStorage.kt", "util/DownloadStorageMigration.kt", "util/Preferences.kt"), writers)
        for (file in sources()) {
            assertFalse(
                "${file.path()} stores download storage 1",
                Regex("""setDownloadStoragePreference\(\s*1\s*\)""").containsMatchIn(file.readText()),
            )
        }
    }

    @Test
    fun theDownloadFolderOfTheAppIsNeverOnASecondVolume() {
        val text = source("util/DownloadUtil.java")
        val start = text.indexOf("private static synchronized File getDownloadDirectory")
        val end = text.indexOf("private static CacheDataSource.Factory buildReadOnlyCacheDataSource")
        assertTrue(start in 0 until end)
        val decision = text.substring(start, end)

        assertTrue(decision.contains("getExternalFilesDirs"))
        assertFalse("a second volume is read", Regex("""\[\s*1\s*]|getOrNull\(\s*1\s*\)|\bget\(\s*1\s*\)""").containsMatchIn(decision))
        assertFalse("the stored storage is read", decision.contains("getDownloadStoragePreference"))
    }

    @Test
    fun theSecondVolumeIsOnlyReadForTheStreamingCacheAndTheOneTimeCleanUp() {
        val secondVolume = Regex("""getExternalFilesDirs\([^)]*\)\s*(\[\s*1\s*]|\.getOrNull\(\s*1\s*\))""")
        val readers = sources().filter { secondVolume.containsMatchIn(it.readText()) }.map { it.path() }.sorted()

        assertEquals(
            listOf(
                "util/DownloadStorageMigration.kt",
                "util/StreamingCacheStorage.kt", // the streaming cache folder and its Settings row
            ),
            readers,
        )
    }

    @Test
    fun theStorageDialogOffersNoExternalChoice() {
        val dialog = source("ui/dialog/DownloadStorageDialog.java")

        assertFalse(dialog.contains("download_storage_external"))
        assertFalse(dialog.contains("setDownloadStoragePreference"))
        assertFalse(dialog.contains("removeAll"))
    }
}
