package com.gesaracino.cithara.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Where the streaming cache lives: the stored choice, and the card that may be missing. */
class StreamingCacheStorageTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private val filesDir get() = File(tmp.root, "files").also { it.mkdirs() }
    private val internal get() = File(tmp.root, "internal").also { it.mkdirs() }
    private val card get() = File(tmp.root, "card").also { it.mkdirs() }

    @Test
    fun aCardIsTheSecondEntryWhenItIsThere() {
        assertEquals(card, StreamingCacheStorage.card(arrayOf(internal, card)))
    }

    @Test
    fun noCardWhenTheSecondEntryIsNullMissingOrThereAreNoVolumes() {
        assertNull(StreamingCacheStorage.card(arrayOf(internal, null)))
        assertNull(StreamingCacheStorage.card(arrayOf<File?>(internal)))
        assertNull(StreamingCacheStorage.card(emptyArray<File?>()))
        assertNull(StreamingCacheStorage.card(null))
    }

    @Test
    fun externalOnlyCountsWhileTheCardIsThere() {
        assertEquals(StreamingCacheStorage.EXTERNAL, StreamingCacheStorage.effective(stored = 1, hasCard = true))
        assertEquals(StreamingCacheStorage.INTERNAL, StreamingCacheStorage.effective(stored = 1, hasCard = false))
        assertEquals(StreamingCacheStorage.INTERNAL, StreamingCacheStorage.effective(stored = 0, hasCard = true))
        assertEquals(StreamingCacheStorage.INTERNAL, StreamingCacheStorage.effective(stored = 0, hasCard = false))
    }

    @Test
    fun theDirectoryFollowsTheStoredChoiceWithACard() {
        val volumes = arrayOf<File?>(internal, card)
        assertEquals(card, StreamingCacheStorage.directory(volumes, filesDir, stored = 1))
        assertEquals(internal, StreamingCacheStorage.directory(volumes, filesDir, stored = 0))
    }

    @Test
    fun aStoredExternalWithTheCardGoneIsTheInternalDirectory() {
        // The second entry is null (card removed) or absent (one volume): not a null, not a crash.
        assertEquals(internal, StreamingCacheStorage.directory(arrayOf(internal, null), filesDir, stored = 1))
        assertEquals(internal, StreamingCacheStorage.directory(arrayOf<File?>(internal), filesDir, stored = 1))
    }

    @Test
    fun withNoUsableExternalVolumeTheAppsOwnFilesFolderIsUsed() {
        val files = filesDir
        assertSame(files, StreamingCacheStorage.directory(arrayOf<File?>(null), files, stored = 0))
        assertSame(files, StreamingCacheStorage.directory(emptyArray<File?>(), files, stored = 1))
        assertSame(files, StreamingCacheStorage.directory(null, files, stored = 1))
        val readOnly = internal.also { it.setWritable(false) }
        try {
            if (!readOnly.canWrite()) assertSame(files, StreamingCacheStorage.directory(arrayOf<File?>(readOnly), files, stored = 0))
        } finally {
            readOnly.setWritable(true)
        }
    }

    @Test
    fun theStoredValueIsNeverRewrittenByTheDirectoryChoice() {
        val text = File(root, "src/main/java/com/gesaracino/cithara/util/DownloadUtil.java").readText()
        val start = text.indexOf("private static synchronized File getStreamingCacheDirectory")
        val end = text.indexOf("private static synchronized File getDownloadDirectory")
        assertTrue(start in 0 until end)
        assertFalse(text.substring(start, end).contains("setStreamingCacheStoragePreference"))
    }

    @Test
    fun theFolderSizeAddsEveryFileInTheTree() {
        val content = File(tmp.root, "streaming_cache").also { it.mkdirs() }
        File(content, "a.exo").writeBytes(ByteArray(1000))
        File(content, "sub").mkdirs()
        File(content, "sub/b.exo").writeBytes(ByteArray(24))
        assertEquals(1024L, StreamingCacheStorage.folderSize(content))
    }

    @Test
    fun aMissingOrNullFolderIsZeroAndIsNotCreated() {
        val missing = File(tmp.root, "never")
        assertEquals(0L, StreamingCacheStorage.folderSize(missing))
        assertFalse(missing.exists())
        assertEquals(0L, StreamingCacheStorage.folderSize(null))
    }

    @Test
    fun aDisabledSizeStillGivesTheEvictorARealLimit() {
        // Built while Disabled, then 128 chosen in the same process: a 0-byte limit would evict every span at once.
        // And the limit is the largest offered size, so a cache only opened to read trims nothing.
        assertEquals(4096L * 1024 * 1024, StreamingCacheStorage.evictorBytes(0))
        assertEquals(128L * 1024 * 1024, StreamingCacheStorage.evictorBytes(128))
        assertEquals(4096L * 1024 * 1024, StreamingCacheStorage.evictorBytes(4096))
    }

    @Test
    fun theDisabledLimitIsTheLargestSizeTheSettingOffers() {
        val xml = File(root, "src/main/res/values/arrays.xml").readText()
        val block = xml.substringAfter("<string-array name=\"streaming_cache_size_values\">").substringBefore("</string-array>")
        val largest = Regex("<item>(\\d+)</item>").findAll(block).map { it.groupValues[1].toLong() }.max()
        assertEquals(largest, StreamingCacheStorage.DISABLED_EVICTOR_MIB)
    }

    @Test
    fun theSettingsSummaryNeverBuildsTheCache() {
        val util = File(root, "src/main/java/com/gesaracino/cithara/util/DownloadUtil.java").readText()
        val start = util.indexOf("public static long getStreamingCacheDiskUsage")
        val end = util.indexOf("// Batches the download service")
        assertTrue(start in 0 until end)
        assertFalse(util.substring(start, end).contains("getStreamingCache(context)"))
        assertFalse(util.contains("getStreamingCacheSize(Context"))

        val fragment = File(root, "src/main/java/com/gesaracino/cithara/ui/fragment/SettingsContainerFragment.java").readText()
        assertTrue(fragment.contains("getStreamingCacheDiskUsage"))
        assertFalse(fragment.contains("DownloadUtil.getStreamingCacheSize"))
    }
}
