package com.gesaracino.cithara.diagnostics

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.App
import com.gesaracino.cithara.BuildConfig
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.util.ConnectionUtil
import com.gesaracino.cithara.util.Preferences
import java.io.File
import java.io.IOException
import java.util.TimeZone
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer

/** Where the recorders report a request that went wrong. [ServerLog] is the one in the app. */
interface ServerEventSink {
    /** Whether anything is recorded at all. Checked first, so a log that is off costs nothing. */
    fun isRecording(): Boolean

    /**
     * The address label for [url] ("-": the server has one address), or null when [url] is not
     * under the signed-in server's address, so it is not recorded: another host.
     */
    fun addressLabel(url: String): String?

    /** Records that the request to [url] ended with [result] after [tookMs]. */
    fun record(url: String, address: String, result: String, tookMs: Long)
}

/**
 * The server log: the errors the server returns, kept on the phone for 7 days while "Record server
 * errors" (Settings › About) is on, which it is not by default. Off, nothing is recorded, not even
 * in the device log; turning it off and signing out delete it.
 *
 * - Recorded by [ServerLogInterceptor] (library requests, covers), [ServerLogDataSource] (streaming,
 *   downloads) and the folder download writer.
 * - Kept in memory ([ServerLogStore]) and in `server_log.jsonl` in the app's files, written a few
 *   seconds after a change on a thread of its own, and trimmed when written and when the app starts.
 * - Each event also goes to the device log under [TAG], for `adb logcat -s CitharaServer`.
 * - [export] writes the shareable text ([ServerLogReport]) into the cache, for the share sheet.
 */
object ServerLog : ServerEventSink {
    const val TAG = "CitharaServer"
    private const val FILE = "server_log.jsonl"
    private const val EXPORT_DIR = "server_log"
    private const val SAVE_DELAY_MS = 3000L

    private val store = ServerLogStore()
    private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ServerLog").apply { isDaemon = true } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val saveScheduled = AtomicBoolean(false)

    @Volatile
    private var loaded = false

    private val changeSeq = AtomicLong()
    private val changeCount = MutableLiveData(0L)

    /** Rises each time an entry is added or the log is cleared, for a screen that shows the count. */
    @JvmStatic
    fun changes(): LiveData<Long> = changeCount

    override fun isRecording(): Boolean = Preferences.isServerLogEnabled()

    override fun addressLabel(url: String): String? {
        val server = Preferences.getServer() ?: return null
        return if (ConnectionUtil.isUnderAddress(url, server)) "-" else null
    }

    override fun record(url: String, address: String, result: String, tookMs: Long) {
        if (!isRecording()) return
        val path = runCatching { java.net.URI(url).path }.getOrNull()
        val event = ServerEvent(System.currentTimeMillis(), Preferences.getServerId(), address, ServerErrors.requestName(path), result, tookMs)
        Log.i(TAG, ServerLogReport.deviceLogLine(event))
        io.execute {
            ensureLoaded()
            store.add(event)
            scheduleSave()
            changed()
        }
    }

    /** For callers outside OkHttp and Media3 (the folder download writer): a request with an error status. */
    @JvmStatic
    fun recordHttpStatus(url: String, code: Int, reason: String?, tookMs: Long) {
        if (!isRecording()) return
        val address = addressLabel(url) ?: return
        val result = ServerErrors.forHttpStatus(code, reason) ?: return
        record(url, address, result, tookMs)
    }

    /** For callers outside OkHttp and Media3: a request that got no answer. A cancellation is ignored. */
    @JvmStatic
    fun recordFailure(url: String, error: Throwable, tookMs: Long) {
        if (!isRecording()) return
        val address = addressLabel(url) ?: return
        val result = ServerErrors.noAnswer(error) ?: return
        record(url, address, result, tookMs)
    }

    /** At app start: trims a log that is on, so old entries go even if nothing new is recorded. */
    @JvmStatic
    fun onAppStart() {
        if (!isRecording()) return
        io.execute { ensureLoaded() }
    }

    /** Hands the entries, oldest first, to [callback] on the main thread. */
    @JvmStatic
    fun entries(callback: Consumer<List<ServerLogEntry>>) {
        io.execute {
            ensureLoaded()
            store.trim(System.currentTimeMillis())
            val snapshot = store.snapshot()
            main.post { callback.accept(snapshot) }
        }
    }

    /** Deletes every entry, in memory and on disk, and the exported files. */
    @JvmStatic
    fun clear() {
        io.execute {
            store.clear()
            loaded = true
            file().delete()
            exportDir().listFiles()?.forEach { it.delete() }
            changed()
        }
    }

    /**
     * Writes the shareable text into the cache and hands the file to [callback] on the main thread,
     * or null when it could not be written.
     */
    @JvmStatic
    fun export(callback: Consumer<File?>) {
        io.execute {
            ensureLoaded()
            val now = System.currentTimeMillis()
            store.trim(now)
            val result = try {
                val zone = TimeZone.getDefault()
                val text = ServerLogReport.render(header(now, zone), store.snapshot())
                val dir = exportDir().apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                File(dir, ServerLogReport.fileName(now, zone)).apply { writeText(text) }
            } catch (e: IOException) {
                Log.w(TAG, "export failed: ${e.javaClass.simpleName}")
                null
            } catch (e: RuntimeException) {
                Log.w(TAG, "export failed: ${e.javaClass.simpleName}")
                null
            }
            main.post { callback.accept(result) }
        }
    }

    @OptIn(UnstableApi::class)
    private fun header(now: Long, zone: TimeZone): ServerLogHeader {
        // Names that give an address away (the default name is the address) become "Server 1"…
        val names = try {
            ServerLogNames.labels(AppDatabase.getInstance().serverDao().allSync.map {
                NamedServer(it.serverId, it.serverName, listOf(it.address))
            })
        } catch (e: RuntimeException) {
            emptyMap()
        }
        val app = "Cithara ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), ${BuildConfig.FLAVOR} ${BuildConfig.BUILD_TYPE} build"
        val maker = Build.MANUFACTURER.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
        val device = "$maker ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        return ServerLogHeader(now, zone, app, device, names)
    }

    // On the io thread only.
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val file = file()
        if (!file.exists()) return
        val entries = try {
            file.readLines().mapNotNull(ServerLogStore::decode)
        } catch (e: IOException) {
            emptyList()
        }
        store.replaceAll(entries)
        if (store.trim(System.currentTimeMillis())) scheduleSave()
    }

    private fun changed() = changeCount.postValue(changeSeq.incrementAndGet())

    private fun scheduleSave() {
        if (!saveScheduled.compareAndSet(false, true)) return
        io.schedule({
            saveScheduled.set(false)
            save()
        }, SAVE_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    // On the io thread only. A log turned off meanwhile is not written back.
    private fun save() {
        if (!isRecording()) return
        val file = file()
        val entries = store.snapshot()
        if (entries.isEmpty()) {
            file.delete()
            return
        }
        val tmp = File(file.parentFile, "$FILE.tmp")
        try {
            tmp.writeText(entries.joinToString("\n", postfix = "\n") { ServerLogStore.encode(it) })
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        } catch (e: IOException) {
            Log.w(TAG, "save failed: ${e.javaClass.simpleName}")
        }
    }

    private fun context(): Context = App.getContext()

    private fun file() = File(context().filesDir, FILE)

    private fun exportDir() = File(context().cacheDir, EXPORT_DIR)
}
