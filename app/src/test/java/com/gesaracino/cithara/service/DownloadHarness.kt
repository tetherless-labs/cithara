@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.service

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.utils.StringUtil
import com.gesaracino.cithara.testutil.library.LibraryWork
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.ui.server.EditedServerSession
import com.gesaracino.cithara.util.AppAccess
import com.gesaracino.cithara.util.DownloadIds
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.MappingUtil
import com.gesaracino.cithara.util.Preferences
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertEquals
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

/**
 * The real download manager, database and session of the app against local servers, for tests about where a download is
 * sent and with whose sign-in data. Accounts are synthetic and their secrets are made at run time; what is recorded
 * about a request names an account by a label, never a secret or an address.
 */
@OptIn(UnstableApi::class)
class DownloadHarness {
    val context: Context = ApplicationProvider.getApplicationContext()

    private val users = mapOf("account1" to "listener-one", "account2" to "listener-two")

    /** The secrets by label. */
    private val secrets = listOf("account1", "account1-newpw", "account2").associateWith { UUID.randomUUID().toString() }

    /** One request a server got: its label, the song, whose user name and whose secret it carried. */
    data class Seen(
        val host: String, val id: String?, val user: String, val secret: String,
        val legacy: Boolean = false, val customHeader: Boolean = false,
    ) {
        /** The operation asked for; two requests are compared without it. */
        var operation = ""

        /** The `Range` header, null for a request of the whole song. */
        var range: String? = null

        override fun toString() = listOf(host, operation).filter { it.isNotEmpty() }.joinToString(" ") + " id=$id user=$user secret=$secret" +
            (if (legacy) " legacy" else "") + (if (customHeader) " customHeader" else "")
    }

    /** The requests that name something to do or to read, in the order they arrived. */
    val seen = CopyOnWriteArrayList<Seen>()

    /** What the app asks a server about itself ([isAboutTheServer]), kept apart: it comes when the app sees fit. */
    val aboutTheServer = CopyOnWriteArrayList<Seen>()

    /** The address, user and secret of every entry a test has made, and their ids. */
    private val made = CopyOnWriteArrayList<Triple<String, String, String>>()
    private val madeIds = CopyOnWriteArraySet<String>()

    /** Whatever the test edits or switches: a server is asked about itself with the data of an entry of its own address. */
    fun assertServersAreAskedWithTheirOwnData() {
        val wrong = aboutTheServer.filterNot { call ->
            val address = hosts.single { it.label == call.host }.address
            made.any { (of, user, secret) -> of.trimEnd('/').equals(address, ignoreCase = true) && user == call.user && secret == call.secret }
        }
        assertEquals("asked with the data of another entry", emptyList<Seen>(), wrong)
    }

    private val hosts = ArrayList<Host>()

    inner class Host(val label: String) {
        private val web = MockWebServer()

        /** Answers 503. */
        @Volatile var down = false

        /** Answers 401 to a request that carries one of these secret labels. */
        @Volatile var refused: Set<String> = emptySet()

        /** Answers this instead of the song. */
        @Volatile var answers: MockResponse? = null

        /** Breaks the connection halfway through the song. */
        @Volatile var cutOff = false

        /** Holds every answer back until released. */
        @Volatile var hold: CountDownLatch? = null

        /** Answers 302 with this as the `Location`, built from the query of the request. */
        @Volatile var redirect: ((String) -> String)? = null

        init {
            web.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    val password = url.queryParameter("p")
                    val token = url.queryParameter("t")
                    val salt = url.queryParameter("s")
                    val user = url.queryParameter("u")
                    val entry = Seen(
                        label, url.queryParameter("id"),
                        users.entries.firstOrNull { it.value == user }?.key ?: "none",
                        secretLabel(password, token, salt),
                        legacy = password != null,
                        customHeader = request.headers["X-Harness"] != null,
                    ).apply {
                        operation = operationOf(request)
                        range = request.headers["Range"]
                    }
                    if (isAboutTheServer(request)) aboutTheServer += entry else seen += entry
                    hold?.await(30, TimeUnit.SECONDS)
                    redirect?.let { return MockResponse.Builder().code(302).addHeader("Location", it(url.encodedQuery.orEmpty())).build() }
                    if (down) return MockResponse.Builder().code(503).build()
                    if (entry.secret in refused) return MockResponse.Builder().code(401).build()
                    answers?.let { return it }
                    val answer = MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg")
                        .body(Buffer().write(content(label, url.queryParameter("id"))))
                    // In chunks: a client sees that the answer broke off, whatever it knows of the length.
                    if (cutOff && url.queryParameter("id") != null) {
                        answer.chunkedBody(Buffer().write(content(label, url.queryParameter("id"))), 100)
                            .socketPolicy(SocketPolicy.DisconnectDuringResponseBody)
                    }
                    return answer.build()
                }
            }
            web.start()
        }

        val port: Int get() = web.port
        val address: String get() = "http://localhost:$port"

        fun close() = web.close()
    }

    private fun secretLabel(password: String?, token: String?, salt: String?): String =
        secrets.entries.firstOrNull { (_, secret) ->
            (token != null && salt != null && StringUtil.tokenize(secret + salt) == token) ||
                (password != null && password == "enc:" + secret.toByteArray().joinToString("") { "%02x".format(it) })
        }?.key ?: "none"

    fun host(label: String) = Host(label).also { hosts += it }

    fun content(host: String, id: String?) = "ID3 audio of song $id from $host ".repeat(40).toByteArray()

    fun server(
        id: String, address: String, user: String = "account1", secret: String? = user,
        legacy: Boolean = false, customHeaders: String? = null,
    ) = Server(id, id, users.getValue(user), secret?.let { secrets.getValue(it) } ?: "", address, 0L, legacy, null, customHeaders)
        .also { made += Triple(address, user, secret ?: "none"); madeIds += id }

    fun <T> io(body: suspend () -> T): T = runBlocking(Dispatchers.IO) { body() }

    private var installTimeBefore: Long? = null

    private fun packageInfo() = shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName)

    fun setUp() {
        // New downloads are allowed. The Play edition counts its trial from the install time, which Robolectric leaves
        // at 0 (a trial that ended long ago): the app is installed now. Full and Libre never read it.
        installTimeBefore = packageInfo().firstInstallTime
        packageInfo().firstInstallTime = System.currentTimeMillis()
        check(AppAccess.isDownloadAllowed()) { "new downloads are refused" }
        resetDownloadUtil()
        App.getInstance().preferences.edit().clear().commit()
        LibraryWork.emptyDatabase()
    }

    fun tearDown() {
        hosts.forEach { it.hold?.countDown() }
        resetDownloadUtil()
        // With no server in use nothing new is asked for; what is under way ends while its server still answers.
        storeServerId(null)
        val ended = runCatching { LibraryWork.end(*madeIds.toTypedArray()) }
        App.getInstance().preferences.edit().clear().commit()
        App.getSubsonicClientInstance(true)
        hosts.forEach { it.close() }
        // A server that did not answer is recorded as unreachable for the whole process: every later test would start offline.
        OfflineModeState().forgetServer()
        installTimeBefore?.let { packageInfo().firstInstallTime = it }
        ended.getOrThrow()
    }

    /**
     * Stores the active server id. The process-wide observer keeps the preferences of the first application of the
     * JVM, which Robolectric replaces between tests, so the id is written there too.
     */
    fun storeServerId(id: String?) {
        Preferences.setServerId(id)
        val observer = ActiveServer::class.java.declaredMethods.first { it.name.contains("getObserver") }
            .apply { isAccessible = true }.invoke(ActiveServer)
        val prefs = observer.javaClass.declaredFields.first { SharedPreferences::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }.get(observer) as SharedPreferences
        prefs.edit().putString("server_id", id).commit()
    }

    fun insert(vararg servers: Server) = servers.forEach { server -> io { LibraryGraph.database.serverDao().insertNew(server) } }

    /** What a sign-in from the server list does, after a sign-out. */
    fun signIn(server: Server) {
        Preferences.setToken(null)
        Preferences.setSalt(null)
        storeServerId(server.serverId)
        Preferences.setServer(server.address)
        Preferences.setUser(server.username)
        Preferences.setPassword(server.password)
        Preferences.setLowSecurity(server.isLowSecurity)
        Preferences.setCustomHeaders(server.customHeaders)
        App.getSubsonicClientInstance(true)
    }

    /** What the server form does at a save: the row is written on another thread, the session is updated at once. */
    fun saveEditedForm(server: Server, redirectOrigin: String? = null) {
        ServerRepository().update(server, redirectOrigin)
        EditedServerSession.applyIfSignedIn(server)
        afterEdit()
    }

    /** The row is written, and what follows it for the downloads is done, before the session is updated. */
    fun saveRowThenSession(server: Server, redirectOrigin: String? = null) {
        ServerRepository().update(server, redirectOrigin)
        afterEdit()
        EditedServerSession.applyIfSignedIn(server)
        idle()
    }

    /** The session is updated before the row is written. */
    fun saveSessionThenRow(server: Server, redirectOrigin: String? = null) {
        EditedServerSession.applyIfSignedIn(server)
        ServerRepository().update(server, redirectOrigin)
        afterEdit()
    }

    /** Waits for the write of a saved form and for what it starts for the downloads. */
    fun afterEdit() {
        val written = CountDownLatch(1)
        // The writer thread runs in order, and what follows a save for the downloads runs inside the save.
        ServerRepository().findById("") { written.countDown() }
        until("the save to end") { written.count == 0L }
        idle()
    }

    /** Waits for what the writer thread was given; reads no saved server. */
    fun afterWrites() {
        val done = CountDownLatch(1)
        ServerRepository.afterSaves { done.countDown() }
        until("the writer thread") { done.count == 0L }
        idle()
    }

    fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            check(System.nanoTime() < end) { "timed out: $what; seen=$seen" }
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
    }

    val manager: DownloadManager get() = DownloadUtil.getDownloadManager(context)
    private val tracker: DownloaderManager get() = DownloadUtil.getDownloadTracker(context)

    /** Delivers what was started on the download service and waits until the manager has nothing left to do. */
    fun idle() {
        until("the download manager to be idle") {
            deliverServiceStarts()
            manager.isIdle
        }
    }

    private fun deliverServiceStarts() {
        val app = shadowOf(ApplicationProvider.getApplicationContext<Application>())
        ShadowLooper.idleMainLooper()
        generateSequence { app.nextStartedService }.forEach { intent ->
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<DownloadRequest>("download_request")?.let { manager.addDownload(it) }
            intent.getStringExtra("content_id")?.takeIf { intent.action?.endsWith("REMOVE_DOWNLOAD") == true }
                ?.let { manager.removeDownload(it) }
        }
        ShadowLooper.idleMainLooper()
    }

    fun song(id: String, title: String = "Song $id") = Child(id).apply {
        this.title = title
        artist = "Artist"
        album = "Album"
        duration = 100
        suffix = "mp3"
        contentType = "audio/mpeg"
    }

    /** "Download" on a song of the active server. */
    fun download(serverId: String, songId: String) {
        val song = song(songId)
        tracker.download(MappingUtil.mapDownload(song), com.gesaracino.cithara.model.Download(song, serverId))
        until("the row of $songId") { rows(serverId).any { it.id == songId } }
        deliverServiceStarts()
    }

    /** "Download" on a list of songs, as a kept playlist or the starred sync asks for it. */
    fun downloadList(serverId: String, vararg songIds: String) {
        DownloadUtil.download(context, serverId, songIds.map { song(it) }, null, null)
        until("the rows of the list") { rows(serverId).map { it.id }.containsAll(songIds.toList()) }
        deliverServiceStarts()
    }

    /** The keys of what the download storage holds, whole or in part. */
    fun storedKeys(): Set<String> {
        val cache = DownloadUtil::class.java.getDeclaredField("downloadCache").apply { isAccessible = true }.get(null) as Cache
        return cache.keys.toSet()
    }

    fun deleteEntry(server: Server) = io { LibraryGraph.database.serverDao().delete(server) }

    /** While [block] runs, reading a saved server fails. */
    fun <T> withUnreadableEntries(block: () -> T): T {
        fun rename(from: String, to: String) =
            io { LibraryGraph.database.openHelper.writableDatabase.execSQL("ALTER TABLE $from RENAME TO $to") }
        rename("server", "server_unreadable")
        try {
            return block()
        } finally {
            rename("server_unreadable", "server")
        }
    }

    /** A download that waits: nothing is sent until [run]. */
    fun queueHeld(serverId: String, songId: String) {
        hold()
        download(serverId, songId)
        idle()
        check(state(serverId, songId) == Download.STATE_QUEUED) { "not waiting" }
    }

    /** A download that was sent once and failed. */
    fun queueFailed(host: Host, serverId: String, songId: String) {
        host.down = true
        run()
        download(serverId, songId)
        awaitState(serverId, songId, Download.STATE_FAILED)
        host.down = false
    }

    fun hold() {
        settings()
        manager.pauseDownloads()
        ShadowLooper.idleMainLooper()
    }

    /** Lets the waiting downloads run and waits until they are done. */
    fun run() {
        settings()
        manager.resumeDownloads()
        idle()
    }

    /** False: the download manager keeps the retries the app builds it with, as in production. Set before [run]. */
    var oneRequestEachAttempt = true

    /** No network requirement, and one request for each attempt: Media3's own retries would repeat what is counted. */
    private fun settings() {
        manager.requirements = Requirements(0)
        if (oneRequestEachAttempt) manager.minRetryCount = 0
    }

    private fun stored(serverId: String, songId: String): Download? {
        ShadowLooper.idleMainLooper()
        return manager.downloadIndex.getDownload(DownloadIds.requestId(serverId, songId))
    }

    fun state(serverId: String, songId: String): Int? = stored(serverId, songId)?.state

    /** The download has reached [state], and the app has been told: the manager stores a state before it reports it. */
    fun awaitState(serverId: String, songId: String, state: Int) {
        until("$songId of $serverId to reach state $state") { state(serverId, songId) == state }
        idle()
    }

    fun request(serverId: String, songId: String): DownloadRequest = stored(serverId, songId)!!.request

    fun rows(serverId: String) = io { LibraryGraph.database.downloadDao().getEveryRowSync(serverId) }

    /** The process ends: the manager and the caches go, what is on disk stays. */
    fun processRestart() {
        resetDownloadUtil()
    }

    private fun resetDownloadUtil() {
        val type = DownloadUtil::class.java
        fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
        (field("downloadManager").get(null) as DownloadManager?)?.let(::release)
        ShadowLooper.idleMainLooper()
        listOf("downloadCache", "streamingCache").forEach { (field(it).get(null) as Cache?)?.release() }
        listOf(
            "dataSourceFactory", "httpDataSourceFactory", "databaseProvider", "streamingCacheDirectory", "downloadDirectory",
            "downloadCache", "streamingCache", "downloadManager", "downloaderManager", "downloadNotificationHelper",
        ).forEach { field(it).set(null, null) }
        // Kept by the class, not by the manager: a new process has asked for nothing yet.
        (DownloaderManager::class.java.getDeclaredField("requested").apply { isAccessible = true }.get(null) as MutableSet<*>).clear()
        MappingUtil.invalidateDownloadCache()
    }

    /**
     * Releases [manager] and waits for its thread. A test that did not use the harness can leave one behind. Media3
     * then ends its thread and after that fails to unregister a receiver that Robolectric dropped with that test's
     * application: that error, of such a manager, is the only one expected.
     */
    private fun release(manager: DownloadManager) {
        fun read(name: String) = DownloadManager::class.java.getDeclaredField(name).apply { isAccessible = true }.get(manager)
        val thread = (read("internalHandler") as Handler).looper.thread
        try {
            manager.release()
        } catch (e: IllegalArgumentException) {
            if (read("context") === context.applicationContext || e.message?.startsWith("Receiver not registered") != true) throw e
        }
        thread.join(5_000)
        check(!thread.isAlive) { "the thread of the download manager did not end" }
    }

    /** What the sign-in state is told about refused downloads, while the harness is in use. */
    val refusals = CopyOnWriteArrayList<String>()
    private val productionReporter = DownloaderManager.authRefusalReporter

    fun recordRefusals() {
        DownloaderManager.authRefusalReporter = Consumer { refusals += it }
    }

    fun restoreRefusalReporter() {
        DownloaderManager.authRefusalReporter = productionReporter
    }

    companion object {
        fun operationOf(request: RecordedRequest) = request.requestUrl!!.pathSegments.last().removeSuffix(".view")

        /**
         * The app asks the server in use about itself a second after a sign-in, and before it reports a play. When that
         * arrives depends on how fast a test runs, and it names no song: it is no part of what a test counts.
         */
        fun isAboutTheServer(request: RecordedRequest) = operationOf(request) in setOf("ping", "getOpenSubsonicExtensions")

        /** What a server of a test answers to [isAboutTheServer]. */
        fun aboutTheServer(): MockResponse = MockResponse.Builder().addHeader("Content-Type", "application/json")
            .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build()
    }
}
