package com.gesaracino.cithara.subsonic.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * MEDIA-004 (F-03): the places that take a cover or a folder download from the server without
 * Media3 judge the answer with [MediaAnswerCheck] before they keep it. These pin the lines that do
 * it, so a later change cannot take the check away; the behaviour is in `MediaErrorAnswerTest`.
 * (The playback path's line is pinned by `ServerLogAuditTest`.)
 */
class MediaGuardSinksAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private fun source(path: String) = File(root, "src/main/java/com/gesaracino/cithara/$path").readText()

    @Test
    fun theCoverFetcherJudgesTheAnswerBeforeHandingItToGlide() {
        val fetcher = source("glide/IPv6StringLoader.java")
        val check = fetcher.indexOf("MediaAnswerCheck.refusalOf(response.header(\"Content-Type\"), head)")
        val ready = fetcher.indexOf("callback.onDataReady(")
        assertTrue("the check is there", check > 0)
        assertTrue("and runs before the answer goes to Glide (and its disk cache)", check < ready)
        assertEquals("one hand-over only", 1, Regex("""onDataReady\(""").findAll(fetcher).count())
    }

    @Test
    fun theCoverProviderNeverHandsOverAnError() {
        val provider = source("provider/AlbumArtContentProvider.java")
        val check = provider.indexOf("MediaAnswerCheck.refusalOf(file)")
        val open = provider.indexOf("ParcelFileDescriptor.open(file")
        assertTrue(check > 0 && check < open)
    }

    @Test
    fun theFolderDownloadJudgesTheAnswerBeforeCreatingOrRecordingAnything() {
        val writer = source("util/ExternalAudioWriter.java")
        val check = writer.indexOf("MediaAnswerCheck.refusalOf(mimeType, remoteStream)")
        assertTrue("the check is there", check > 0)
        assertTrue("before the folder is touched", check < writer.indexOf("findFile(directory, fileName)"))
        assertTrue("before the file is created", check < writer.indexOf("directory.createFile("))
        assertTrue("before the download is recorded", check < writer.indexOf("recordDownload(serverId, child, existingFile.getUri()"))
        assertTrue(
            "a refusal ends as GIVE_UP when final and as RETRY otherwise",
            writer.contains("return refusal.isFinal() ? FolderTransferOutcome.GIVE_UP : FolderTransferOutcome.RETRY;"),
        )
    }
}
