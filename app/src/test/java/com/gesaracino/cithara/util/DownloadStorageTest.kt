package com.gesaracino.cithara.util

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class DownloadStorageTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val tree = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FCithara"

    @Test
    fun aFolderMeansTheFolderChoiceAndNoFolderMeansTheAppsOwnStorage() {
        assertEquals(DownloadStorage.DIRECTORY, DownloadStorage.current(tree))
        assertEquals(DownloadStorage.INTERNAL, DownloadStorage.current(null))
        assertEquals(DownloadStorage.INTERNAL, DownloadStorage.current(""))
    }

    @Test
    fun theRefreshButtonIsVisibleOnlyWithADownloadFolder() {
        assertTrue(DownloadStorage.refreshButtonVisible(tree))
        assertFalse(DownloadStorage.refreshButtonVisible(null))
        assertFalse(DownloadStorage.refreshButtonVisible(""))
    }

    @Test
    fun theFolderIsShownByItsPathOnTheVolume() {
        assertEquals("Music/Cithara", DownloadStorage.folderLabel(tree))
        assertEquals(
            "Music",
            DownloadStorage.folderLabel("content://com.android.externalstorage.documents/tree/1A2B-3C4D%3AMusic"),
        )
    }

    @Test
    fun anAddressThatIsNotATreeIsShownAsItIs() {
        assertEquals("not a tree", DownloadStorage.folderLabel("not a tree"))
    }

    @Test
    fun theDownloadFolderIsTheFirstVolumeNeverTheSecond() {
        val primary = folder.newFolder("primary")
        val sdCard = folder.newFolder("sdcard")
        val internal = folder.newFolder("files")

        assertSame(primary, DownloadUtil.chooseDownloadDirectory(arrayOf(primary, sdCard), internal))
    }

    @Test
    fun withoutAWritablePrimaryVolumeItFallsBackToTheAppsFilesAndNotToTheSecondVolume() {
        val sdCard = folder.newFolder("sdcard")
        val internal = folder.newFolder("files")
        val readOnly = folder.newFolder("readonly").apply { setWritable(false) }

        assertSame(internal, DownloadUtil.chooseDownloadDirectory(arrayOf(null, sdCard), internal))
        assertSame(internal, DownloadUtil.chooseDownloadDirectory(arrayOf<File?>(), internal))
        assertSame(internal, DownloadUtil.chooseDownloadDirectory(arrayOf(File(folder.root, "missing"), sdCard), internal))
        if (!readOnly.canWrite()) {
            assertSame(internal, DownloadUtil.chooseDownloadDirectory(arrayOf(readOnly, sdCard), internal))
        }
    }
}
