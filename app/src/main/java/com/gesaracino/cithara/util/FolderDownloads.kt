package com.gesaracino.cithara.util

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.service.DownloadProgressState
import com.gesaracino.cithara.service.DownloaderManager
import com.gesaracino.cithara.subsonic.models.Child
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * What one folder download needs: the song and, when it comes from a playlist, the playlist.
 *
 * It travels in a tag of the work, not in its input data. `WorkManager.updateWork` replaces a
 * waiting work with a new request, which has to carry the same payload, and a `WorkInfo` shows its
 * tags but not its input data. The song as JSON is around 1 KB, so a tag holds it where the 10 KB
 * limit of the input data was never close either.
 */
data class FolderDownloadRequest(
    val song: Child,
    val playlistId: String? = null,
    val playlistName: String? = null,
    /**
     * The server the song was asked from, captured when the download was enqueued: the work can run
     * after a switch of server, and the row it writes belongs to this one. `''` for a work queued
     * before downloads had a server.
     */
    val serverId: String = "",
) {
    /**
     * The tags that carry this request: its server and song id (as a [DownloadIds] request id), for
     * [FolderDownloads.pendingSongIds], and the payload.
     */
    fun tags(): Set<String> {
        val payload = JsonObject()
        // As a Child even when it is a Download, which declares the id a second time.
        payload.add(SONG, GSON.toJsonTree(song, Child::class.java))
        playlistId?.let { payload.addProperty(PLAYLIST_ID, it) }
        playlistName?.let { payload.addProperty(PLAYLIST_NAME, it) }
        payload.addProperty(SERVER_ID, serverId)
        return setOf(SONG_PREFIX + DownloadIds.requestId(serverId, song.id), PAYLOAD_PREFIX + payload)
    }

    private class EpochDateAdapter : TypeAdapter<Date>() {
        override fun write(out: JsonWriter, value: Date?) {
            if (value == null) out.nullValue() else out.value(value.time)
        }

        override fun read(reader: JsonReader): Date? {
            if (reader.peek() == JsonToken.NULL) {
                reader.nextNull()
                return null
            }
            return Date(reader.nextLong())
        }
    }

    companion object {
        const val SONG_PREFIX = "folder-download-song:"
        const val PAYLOAD_PREFIX = "folder-download-payload:"
        private const val SONG = "song"
        private const val PLAYLIST_ID = "playlistId"
        private const val PLAYLIST_NAME = "playlistName"
        private const val SERVER_ID = "serverId"

        // Dates as epoch milliseconds: the default text form drops them to the second and follows the locale.
        private val GSON: Gson = GsonBuilder().registerTypeAdapter(Date::class.java, EpochDateAdapter()).create()

        /** The request a work carries, or null when its tags hold none that reads. */
        @JvmStatic
        fun fromTags(tags: Set<String>): FolderDownloadRequest? {
            val payload = tags.firstOrNull { it.startsWith(PAYLOAD_PREFIX) }?.removePrefix(PAYLOAD_PREFIX) ?: return null
            return runCatching {
                val json = JsonParser.parseString(payload).asJsonObject
                val song = GSON.fromJson(json.get(SONG), Child::class.java)
                // A song without an id reads back with a null one, which the type does not show.
                if (runCatching { song.id.isEmpty() }.getOrDefault(true)) return@runCatching null
                FolderDownloadRequest(
                    song,
                    json.get(PLAYLIST_ID)?.takeUnless { it.isJsonNull }?.asString,
                    json.get(PLAYLIST_NAME)?.takeUnless { it.isJsonNull }?.asString,
                    json.get(SERVER_ID)?.takeUnless { it.isJsonNull }?.asString ?: "",
                )
            }.getOrNull()
        }
    }
}

/**
 * Downloads to the download folder run as one unique work per song, so they wait for the network the
 * "Download only on Wi-Fi" setting asks for, retry, and survive the process (WorkManager keeps
 * them). The work never runs in the foreground and is never expedited.
 *
 * Everything that waits on WorkManager blocks, so call it off the main thread; [enqueue] and
 * [updateConstraints] hop to their own thread.
 */
@OptIn(UnstableApi::class)
object FolderDownloads {
    private const val LOG_TAG = "FolderDownloads"

    /** On every folder download work: cancelling by it cancels them all. */
    const val TAG = "folder-download"

    const val BACKOFF_SECONDS = 30L

    private val PENDING_STATES = listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)
    private val WAITING_STATES = listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED)

    // One thread, in order: an update of the constraints runs after the enqueues before it.
    private val executor = Executors.newSingleThreadExecutor()

    @JvmStatic
    fun uniqueName(serverId: String, songId: String): String = "folder-download:" + DownloadIds.requestId(serverId, songId)

    /**
     * With a network at the device, no network constraint, whatever [wifiOnly] says: WorkManager's
     * `CONNECTED` and `UNMETERED` both need a validated network (`NET_CAPABILITY_VALIDATED`, see
     * `NetworkTypeCompat` of WorkManager 2.12), and a LAN-only Wi-Fi is never validated, so a work
     * would wait there while the server answers (OTH-07). [FolderDownloadWorker] checks the
     * connection and "Download only on Wi-Fi" itself ([DownloadGate.currentWait]) and asks for a
     * retry, and a reconnect schedules the backed-off works at once ([retryDeferred]).
     *
     * With no network at the device at all ([deviceConnected] false) the work waits on the system
     * for one (`UNMETERED` with [wifiOnly], else `CONNECTED`): a work per song waking with an
     * exponential backoff for hours, each time to find nothing, cost a wake-up and a notification per
     * song (P3-D-06). The gate moves the waiting works back to no constraint as soon as a network
     * is there ([updateConstraints]), which is what makes a LAN-only Wi-Fi work.
     */
    @JvmStatic
    @JvmOverloads
    fun networkType(wifiOnly: Boolean, deviceConnected: Boolean = true): NetworkType = when {
        deviceConnected -> NetworkType.NOT_REQUIRED
        wifiOnly -> NetworkType.UNMETERED
        else -> NetworkType.CONNECTED
    }

    @JvmStatic
    @JvmOverloads
    fun constraints(wifiOnly: Boolean, deviceConnected: Boolean = true): Constraints =
        Constraints.Builder().setRequiredNetworkType(networkType(wifiOnly, deviceConnected)).build()

    /** Whether the device has a network (validated or not); true when it cannot be told. */
    private fun deviceConnected(): Boolean =
        try {
            NetworkGraph.isDeviceConnected()
        } catch (e: RuntimeException) {
            true
        }

    @JvmStatic
    @JvmOverloads
    fun buildRequest(request: FolderDownloadRequest, wifiOnly: Boolean, id: UUID? = null, deviceConnected: Boolean = true): OneTimeWorkRequest {
        val builder = OneTimeWorkRequestBuilder<FolderDownloadWorker>()
            .setConstraints(constraints(wifiOnly, deviceConnected))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(TAG)
        request.tags().forEach { builder.addTag(it) }
        if (id != null) builder.setId(id)
        return builder.build()
    }

    /**
     * Queues the songs that have no download work yet, on a thread of its own, and returns how many
     * were handed over. A song whose work is still enqueued, blocked or running is left to it, and
     * so is every song if "Delete saved items" ran in the meantime.
     */
    @JvmStatic
    fun enqueue(context: Context, serverId: String, songs: List<Child>, playlistId: String?, playlistName: String?): Int {
        val appContext = context.applicationContext
        val generation = DownloaderManager.getRemovalGeneration()
        val wifiOnly = Preferences.isDownloadWifiOnly()
        val connected = deviceConnected()
        // The server is the caller's, read when the user asked: the work runs later, maybe after a switch.
        val requests = songs.map { FolderDownloadRequest(it, playlistId, playlistName, serverId) }
        executor.execute {
            try {
                enqueueNow(WorkManager.getInstance(appContext), appContext, requests, wifiOnly, generation, connected)
            } catch (e: RuntimeException) {
                Log.w(LOG_TAG, "Folder downloads not queued", e)
            }
        }
        return songs.size
    }

    internal fun enqueueNow(
        workManager: WorkManager,
        context: Context,
        requests: List<FolderDownloadRequest>,
        wifiOnly: Boolean,
        generation: Int,
        deviceConnected: Boolean = true,
    ): Int {
        if (generation != DownloaderManager.getRemovalGeneration()) {
            Log.i(LOG_TAG, "Every download was removed meanwhile; not queueing ${requests.size} songs")
            return 0
        }

        val pending = pendingRequestIds(workManager)
        var queued = 0
        for (request in requests.distinctBy { it.serverId to it.song.id }) {
            if (DownloadIds.requestId(request.serverId, request.song.id) in pending) continue
            // Counted before it is queued, so the total of the progress notification is right while a long list goes in.
            DownloadProgressState.getInstance().onEnqueue(context)
            workManager.enqueueUniqueWork(uniqueName(request.serverId, request.song.id), ExistingWorkPolicy.KEEP, buildRequest(request, wifiOnly, null, deviceConnected))
            queued++
        }
        return queued
    }

    /**
     * Points the folder works that still wait at the network the setting asks for now, on a thread
     * of its own. A work that is running keeps the one it started with.
     */
    @JvmStatic
    fun updateConstraints(context: Context, wifiOnly: Boolean) {
        val appContext = context.applicationContext
        val connected = deviceConnected()
        executor.execute {
            try {
                updateConstraintsNow(WorkManager.getInstance(appContext), wifiOnly, connected)
            } catch (e: RuntimeException) {
                Log.w(LOG_TAG, "Folder download constraints not updated", e)
            }
        }
    }

    internal fun updateConstraintsNow(workManager: WorkManager, wifiOnly: Boolean, deviceConnected: Boolean = true): Int {
        val query = WorkQuery.Builder.fromTags(listOf(TAG)).addStates(WAITING_STATES).build()
        var updated = 0
        for (info in workManager.getWorkInfos(query).get()) {
            if (info.constraints.requiredNetworkType == networkType(wifiOnly, deviceConnected)) continue
            val request = FolderDownloadRequest.fromTags(info.tags) ?: continue
            workManager.updateWork(buildRequest(request, wifiOnly, info.id, deviceConnected))
            updated++
        }
        return updated
    }

    /**
     * Schedules the folder works that backed off, at once, on a thread of its own: the app is back
     * online, or "Download only on Wi-Fi" no longer has to wait. A work that backed off while the
     * connection was missing would otherwise wait for its next backoff time, which doubles up to
     * hours (OTH-07). Works that never ran are left alone.
     */
    @JvmStatic
    fun retryDeferred(context: Context) {
        val appContext = context.applicationContext
        val wifiOnly = Preferences.isDownloadWifiOnly()
        val connected = deviceConnected()
        executor.execute {
            try {
                retryDeferredNow(WorkManager.getInstance(appContext), wifiOnly, connected)
            } catch (e: RuntimeException) {
                Log.w(LOG_TAG, "Folder downloads not scheduled again", e)
            }
        }
    }

    /**
     * Replaces every enqueued work that has run before (it is backing off), or that still carries a
     * network constraint from before [networkType] had none, with a fresh one for the same song:
     * it runs at once and its attempt count starts again. A running work is not touched.
     */
    internal fun retryDeferredNow(workManager: WorkManager, wifiOnly: Boolean, deviceConnected: Boolean = true): Int {
        val query = WorkQuery.Builder.fromTags(listOf(TAG)).addStates(listOf(WorkInfo.State.ENQUEUED)).build()
        var scheduled = 0
        for (info in workManager.getWorkInfos(query).get()) {
            if (info.runAttemptCount == 0 && info.constraints.requiredNetworkType == networkType(wifiOnly, deviceConnected)) continue
            val request = FolderDownloadRequest.fromTags(info.tags) ?: continue
            workManager.enqueueUniqueWork(
                uniqueName(request.serverId, request.song.id),
                ExistingWorkPolicy.REPLACE,
                buildRequest(request, wifiOnly, null, deviceConnected),
            )
            scheduled++
        }
        return scheduled
    }

    /**
     * Cancels every folder work, waiting and running, and clears the progress notification. Waits
     * until the cancellation is recorded, so what comes next (deleting files) does not race a work
     * that starts meanwhile. A transfer already running notices at its next block and stops.
     */
    @JvmStatic
    fun cancelAll(context: Context) {
        val appContext = context.applicationContext
        WorkManager.getInstance(appContext).cancelAllWorkByTag(TAG).result.get()
        DownloadProgressState.getInstance().clear(appContext)
    }

    /** Cancels the work of these songs of this server, if they have one. Does not wait. */
    @JvmStatic
    fun cancel(context: Context, serverId: String, songIds: Collection<String>) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        songIds.forEach { workManager.cancelUniqueWork(uniqueName(serverId, it)) }
    }

    /**
     * Cancels every pending work of this server, with or without a row yet, and waits until the
     * cancellation is recorded. The server is read from each work's song tag (its request id), so
     * works of other servers are left alone. Blocks.
     */
    @JvmStatic
    fun cancelServer(context: Context, serverId: String): Int =
        cancelServerNow(WorkManager.getInstance(context.applicationContext), serverId)

    internal fun cancelServerNow(workManager: WorkManager, serverId: String): Int {
        val query = WorkQuery.Builder.fromTags(listOf(TAG)).addStates(PENDING_STATES).build()
        var cancelled = 0
        for (info in workManager.getWorkInfos(query).get()) {
            val owner = info.tags
                .firstOrNull { it.startsWith(FolderDownloadRequest.SONG_PREFIX) }
                ?.removePrefix(FolderDownloadRequest.SONG_PREFIX)
                ?.let { DownloadIds.parse(it) }
            if (owner?.serverId != serverId) continue
            workManager.cancelWorkById(info.id).result.get()
            cancelled++
        }
        return cancelled
    }

    /** The songs of this server whose work is enqueued, blocked or running, also after the process was restarted. Blocks. */
    @JvmStatic
    fun pendingSongIds(context: Context, serverId: String): Set<String> =
        pendingSongIds(WorkManager.getInstance(context.applicationContext), serverId)

    internal fun pendingSongIds(workManager: WorkManager, serverId: String): Set<String> =
        pendingRequestIds(workManager)
            .mapNotNull { DownloadIds.parse(it) }
            .filter { it.serverId == serverId }
            .map { it.songId }
            .toSet()

    /** The [DownloadIds] request ids of the works that are enqueued, blocked or running. */
    internal fun pendingRequestIds(workManager: WorkManager): Set<String> {
        val query = WorkQuery.Builder.fromTags(listOf(TAG)).addStates(PENDING_STATES).build()
        return workManager.getWorkInfos(query).get()
            .flatMap { it.tags }
            .filter { it.startsWith(FolderDownloadRequest.SONG_PREFIX) }
            .map { it.removePrefix(FolderDownloadRequest.SONG_PREFIX) }
            .toSet()
    }
}
