package com.gesaracino.cithara.util

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.service.DownloaderManager
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Deleting a server removes all of its downloads and none of another's; fake data only. */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class ServerDownloadPurgeTest {
    private class FakeBackend(val rows: List<Download>) : ServerDownloadPurge.Backend {
        val events = mutableListOf<String>()
        val remainingRows = rows.toMutableList()

        override fun cancelFolderWorks(serverId: String) { events += "cancel:$serverId" }
        override fun rowsOf(serverId: String) = remainingRows.filter { it.serverId == serverId }
        override fun removeMedia3(requestId: String) { events += "media3:$requestId" }
        override fun deleteFolderFile(row: Download) { events += "file:${row.serverId}|${row.id}" }
        override fun deleteRows(serverId: String, ids: List<String>) {
            events += "rows:$serverId:${ids.joinToString(",")}"
            remainingRows.removeAll { it.serverId == serverId && it.id in ids }
        }
    }

    private fun row(server: String, id: String, uri: String?) = Download(id, downloadUri = uri, serverId = server)

    @Test
    fun theServersRowsGoByTheirStorageAndTheOthersStay() {
        val backend = FakeBackend(
            listOf(
                row("A", "1", "https://music.test.invalid/rest/stream?id=1"),
                row("A", "2", "content://tree/doc/2"),
                row("A", "3", "file:///music/3.mp3"),
                row("A", "4", ""),
                row("A", "5", null),
                row("B", "1", "https://music.test.invalid/rest/stream?id=1"),
                row("B", "2", "content://tree/doc/2"),
            ),
        )

        ServerDownloadPurge.purge("A", backend)

        assertEquals(
            listOf(
                "cancel:A",
                "media3:A|1",
                "file:A|2",
                "file:A|3",
                "media3:A|4",
                "media3:A|5",
                "rows:A:1,2,3,4,5",
            ),
            backend.events,
        )
        assertEquals(listOf("B", "B"), backend.remainingRows.map { it.serverId })
    }

    @Test
    fun anEpisodeDownloadGoesWithItsServerAndTheOthersEpisodeStays() {
        fun episode(server: String, id: String, uri: String) =
            Download(id, downloadUri = uri, serverId = server).apply { type = "podcast" }
        val backend = FakeBackend(
            listOf(
                episode("A", "stream-1", "https://music.test.invalid/rest/download?id=stream-1"),
                episode("A", "stream-2", "content://tree/doc/stream-2"),
                episode("B", "stream-1", "https://music.test.invalid/rest/download?id=stream-1"),
            ),
        )

        ServerDownloadPurge.purge("A", backend)

        assertEquals(
            listOf("cancel:A", "media3:A|stream-1", "file:A|stream-2", "rows:A:stream-1,stream-2"),
            backend.events,
        )
        assertEquals(listOf("B"), backend.remainingRows.map { it.serverId })
        assertEquals(listOf("podcast"), backend.remainingRows.map { it.type })
    }

    @Test
    fun aServerWithNoDownloadsStillCancelsItsWorks() {
        val backend = FakeBackend(listOf(row("B", "1", "content://x")))
        ServerDownloadPurge.purge("A", backend)
        assertEquals(listOf("cancel:A"), backend.events)
    }

    @Test
    fun anEmptyServerIdDoesNothing() {
        val backend = FakeBackend(listOf(row("", "1", "content://x")))
        ServerDownloadPurge.purge("", backend)
        assertEquals(emptyList<String>(), backend.events)
    }

    @Test
    fun cancellingAServersFolderWorksLeavesTheOthers() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            // The works have no network constraint: they wait inside the worker, which this one does.
            Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(WaitingFolderWorkers()).build(),
        )
        val workManager = WorkManager.getInstance(context)
        fun request(server: String, id: String) = FolderDownloadRequest(Child(id).apply { title = "Song $id" }, null, null, server)
        FolderDownloads.enqueueNow(
            workManager, context,
            listOf(request("A", "1"), request("A", "2"), request("B", "1")),
            false, DownloaderManager.getRemovalGeneration(),
        )

        assertEquals(2, FolderDownloads.cancelServerNow(workManager, "A"))

        val pending = workManager.getWorkInfos(
            WorkQuery.Builder.fromTags(listOf(FolderDownloads.TAG))
                .addStates(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)).build(),
        ).get()
        assertEquals(1, pending.size)
        assertEquals(setOf("1"), FolderDownloads.pendingSongIds(workManager, "B"))
        assertEquals(emptySet<String>(), FolderDownloads.pendingSongIds(workManager, "A"))
    }
}
