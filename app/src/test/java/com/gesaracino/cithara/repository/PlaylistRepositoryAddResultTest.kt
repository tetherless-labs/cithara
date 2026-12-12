package com.gesaracino.cithara.repository

import org.junit.Assert.assertEquals
import org.junit.Test

/** How an add's outcome (saved, songs queued, songs asked) reaches the caller. */
class PlaylistRepositoryAddResultTest {
    private class Recorder : PlaylistRepository.AddToPlaylistCallback {
        val calls = mutableListOf<String>()
        override fun onSuccess() { calls += "success" }
        override fun onFailure() { calls += "failure" }
        override fun onAllSkipped() { calls += "allSkipped" }
        override fun onQueued() { calls += "queued" }
        override fun onPartlySkipped(added: Int, asked: Int) { calls += "partly $added/$asked" }
    }

    private fun answer(saved: Boolean, queued: Int, asked: Int) =
        Recorder().also { PlaylistRepository.deliverAdd(it, saved, queued, asked) }.calls

    @Test fun everySongQueuedIsAPlainQueued() = assertEquals(listOf("queued"), answer(true, 3, 3))

    @Test fun noSongQueuedIsAllSkipped() = assertEquals(listOf("allSkipped"), answer(true, 0, 2))

    @Test fun someSongsQueuedIsPartlySkippedWithTheCounts() = assertEquals(listOf("partly 1/3"), answer(true, 1, 3))

    @Test fun aSaveThatFailedIsAFailureWhateverTheCount() = assertEquals(listOf("failure"), answer(false, 0, 2))

    private fun unchecked(saved: Boolean, queued: Int, asked: Int) =
        Recorder().also { PlaylistRepository.deliverAdd(it, saved, queued, asked, true) }.calls

    @Test fun anUncheckedAddThatQueuedEverythingIsReportedAsUnchecked() {
        val calls = mutableListOf<String>()
        val callback = object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() {}
            override fun onFailure() {}
            override fun onAllSkipped() {}
            override fun onQueuedUnchecked() { calls += "unchecked" }
        }
        PlaylistRepository.deliverAdd(callback, true, 2, 2, true)
        assertEquals(listOf("unchecked"), calls)
    }

    @Test fun anUncheckedAddThatTheOutboxStillFilteredKeepsTheSkipMessages() {
        assertEquals(listOf("allSkipped"), unchecked(true, 0, 2))
        assertEquals(listOf("partly 1/3"), unchecked(true, 1, 3))
        assertEquals(listOf("failure"), unchecked(false, 0, 2))
    }

    @Test fun aCallerThatDoesNotOverrideQueuedUncheckedSeesQueued() {
        val calls = mutableListOf<String>()
        val callback = object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() {}
            override fun onFailure() {}
            override fun onAllSkipped() {}
            override fun onQueued() { calls += "queued" }
        }
        callback.onQueuedUnchecked()
        assertEquals(listOf("queued"), calls)
    }

    @Test fun aNullCallbackIsIgnored() = PlaylistRepository.deliverAdd(null, true, 0, 2)

    @Test fun aCallerThatDoesNotOverridePartlySkippedSeesQueued() {
        val calls = mutableListOf<String>()
        val callback = object : PlaylistRepository.AddToPlaylistCallback {
            override fun onSuccess() {}
            override fun onFailure() {}
            override fun onAllSkipped() {}
            override fun onQueued() { calls += "queued" }
        }
        PlaylistRepository.deliverAdd(callback, true, 1, 3)
        assertEquals(listOf("queued"), calls)
    }
}
