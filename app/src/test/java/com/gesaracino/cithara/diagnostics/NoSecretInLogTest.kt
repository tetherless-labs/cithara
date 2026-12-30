@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.diagnostics

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bumptech.glide.Glide
import com.gesaracino.cithara.App
import com.gesaracino.cithara.glide.CustomGlideRequest
import com.gesaracino.cithara.subsonic.auth.PasswordEncoding
import com.gesaracino.cithara.testutil.CapturedLog
import com.gesaracino.cithara.testutil.network.AppRequests
import com.gesaracino.cithara.testutil.network.LocalWeb
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.MockResponse
import mockwebserver3.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * BS-004-008 (004-4): no user name, password, token, salt or complete media address in a line of the device log, and
 * no address in the exported server log. Requests, covers and songs, signed in with a token and with a password, through
 * the app's clients and local servers.
 *
 * A failure that a caller logs is added with its whole cause chain, as `Log.w(tag, message, error)` writes it.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@androidx.annotation.OptIn(UnstableApi::class)
class NoSecretInLogTest {
    private val webs = ArrayList<LocalWeb>()
    private var server = web()
    private val user = "listener-" + random()
    private val password = "password-" + random()
    private var address: () -> String = { server.url() }

    @get:Rule
    val subsonic = SubsonicClientRule({ address() }, user = user, password = password)

    private val log = CapturedLog()
    private var covers = 0

    @Before
    fun setUp() {
        resetDownloadUtil()
        Glide.tearDown()
        log.start()
    }

    @After
    fun tearDown() {
        log.stop()
        resetDownloadUtil()
        Glide.tearDown()
        webs.forEach { it.close() }
    }

    @Test
    fun apiRequestsThatSucceedAndFailLogNoSecret() = bothSignIns {
        apiRequest()
        for (answer in failures()) {
            server.answer = { answer }
            apiRequest()
        }
        server.answer = { server.usual(it) }
        refusedConnection { apiRequest() }
    }

    @Test
    fun coversThatSucceedFailAndAreRedirectedLogNoSecretAndNoMediaAddress() = bothSignIns {
        cover()
        for (answer in failures()) {
            server.answer = { answer }
            cover()
        }
        refusedConnection { cover() }
        // Another port, without a query in the new address.
        val other = web()
        server.redirect { other.url("/redirect-target") }
        cover()
        assertEquals("harness: the redirect was followed", 1, other.requests.size)
        assertNoTarget(other)
    }

    @Test
    fun songsThatPlayFailAndAreRedirectedLogNoSecretAndNoMediaAddress() = bothSignIns {
        play()
        for (answer in failures()) {
            server.answer = { answer }
            play()
        }
        refusedConnection { play() }

        // Another port, with the request's query in the new address.
        val refused = web()
        server.redirect { refused.url("/redirect-target?" + it.requestUrl!!.encodedQuery) }
        play()
        assertEquals("harness: the step was not taken", 0, refused.requests.size)
        assertNoTarget(refused)

        // Another port, without a query in the new address.
        val other = web()
        server.redirect { other.url("/redirect-target/stream") }
        play()
        assertEquals("harness: the redirect was followed", 1, other.requests.size)
        assertNoTarget(other)
    }

    @Test
    fun theExportedServerLogNamesNoAddressAndNoSecret() = bothSignIns {
        for (answer in failures()) {
            server.answer = { answer }
            apiRequest()
            cover()
            play()
        }
        val other = web()
        server.redirect { other.url("/redirect-target?" + it.requestUrl!!.encodedQuery) }
        play()
        other.answer = { MockResponse.Builder().code(404).build() }
        server.redirect { other.url("/redirect-target") }
        apiRequest()
        cover()
        refusedConnection {
            apiRequest()
            cover()
            play()
        }

        val text = export()

        assertTrue("harness: the export holds the failed requests", listOf("HTTP 500", "ping", "stream", "getCoverArt").all { it in text })
        val marks = secrets() + listOf("an address" to Regex("""://|localhost|127\.0\.0\.1|redirect-target"""))
        assertEquals("the exported server log", emptyList<String>(), marks.filter { it.second.containsMatchIn(text) }.map { it.first })
    }

    // --- what is asked of the server ---

    private fun apiRequest() {
        try {
            AppRequests.onAnotherThread { App.getSubsonicClientInstance(false).systemClient.ping().execute() }
        } catch (e: java.util.concurrent.ExecutionException) {
            log.add("a caller of the API", e)
        }
        noteSignIn(server)
    }

    // A failed cover load is not added: its message holds the address, and the app logs class names only for it.
    private fun cover() {
        AppRequests.loadCover(CustomGlideRequest.createUrl("cover-${covers++}", 300))
        noteSignIn(server)
    }

    /** The app's chain of the player, to the end of the song or to its failure. */
    private fun play() {
        val source = DownloadUtil.getCacheDataSourceFactory(App.getContext()).createDataSource()
        try {
            AppRequests.onAnotherThread {
                try {
                    source.open(DataSpec(MusicUtil.getStreamUri("song-${covers++}")))
                    val buffer = ByteArray(4096)
                    while (source.read(buffer, 0, buffer.size) != C.RESULT_END_OF_INPUT) { /* to the end */ }
                } finally {
                    source.close()
                }
            }
        } catch (e: java.util.concurrent.ExecutionException) {
            log.add("the player", e.cause!!)
        }
        noteSignIn(server)
    }

    private fun failures(): List<MockResponse> = listOf(
        MockResponse.Builder().code(404).build(),
        MockResponse.Builder().code(500).build(),
        // A Subsonic error, in place of what was asked.
        MockResponse.Builder().addHeader("Content-Type", "application/json")
            .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":40,"message":"Wrong"}}}""")
            .build(),
        // The connection breaks during the answer.
        MockResponse.Builder().addHeader("Content-Type", "audio/mpeg").body(Buffer().write(LocalWeb.AUDIO))
            .socketPolicy(SocketPolicy.DisconnectDuringResponseBody).build(),
    )

    /** [requests] sent while nothing listens at the server's address. */
    private fun refusedConnection(requests: () -> Unit) {
        val answering = server
        server = web().also { it.close() }
        signIn()
        requests()
        server = answering
        signIn()
    }

    private fun signIn() {
        // As a sign-in from the server list does: a stored token and salt would be used before the password.
        Preferences.setToken(null)
        Preferences.setSalt(null)
        subsonic.signIn(legacy)
        Glide.tearDown()
    }

    // --- what must not be there ---

    private var legacy = false
    private val signInValues = HashSet<String>()
    private val signInNames = HashSet<String>()

    private fun bothSignIns(scenario: () -> Unit) {
        for (lowSecurity in listOf(false, true)) {
            legacy = lowSecurity
            server = web()
            signIn()
            scenario()
        }
        assertEquals("harness: both sign-in modes were used", setOf("t", "s", "p"), signInNames)
        assertEquals("the device log", emptyList<String>(), log.find(secrets() + CapturedLog.MEDIA_ADDRESS))
    }

    private fun noteSignIn(web: LocalWeb) {
        for (request in web.requests) {
            val url = request.requestUrl ?: continue
            for (name in listOf("t", "s", "p")) {
                val value = url.queryParameter(name) ?: continue
                signInNames += name
                signInValues += value.removePrefix("enc:")
            }
        }
    }

    private fun secrets(): List<Pair<String, Regex>> = listOf(
        CapturedLog.value("the user name", user),
        CapturedLog.value("the password", password),
        CapturedLog.value("the encoded password", PasswordEncoding.hex(password).removePrefix("enc:")),
    ) + signInValues.map { CapturedLog.value("a sign-in value", it) }

    private fun assertNoTarget(other: LocalWeb) = assertEquals(
        "the redirect target in the device log",
        emptyList<String>(),
        log.find(listOf("the redirect target" to Regex(":${other.port}\\b|redirect-target"))),
    )

    private fun export(): String {
        var file: File? = null
        var done = false
        ServerLog.export {
            file = it
            done = true
        }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!done && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("harness: the export was written", file != null)
        return file!!.readText()
    }

    private fun web() = LocalWeb().also { webs += it }

    private fun random() = UUID.randomUUID().toString().replace("-", "").take(16)

    /** DownloadUtil keeps its caches in statics, and Robolectric gives every test a new app folder: release them. */
    private fun resetDownloadUtil() {
        fun field(name: String) = DownloadUtil::class.java.getDeclaredField(name).apply { isAccessible = true }
        (field("downloadManager").get(null) as DownloadManager?)?.let { runCatching { it.release() } }
        (field("streamingCache").get(null) as SimpleCache?)?.let { runCatching { it.release() } }
        (field("downloadCache").get(null) as Cache?)?.let { runCatching { it.release() } }
        (field("databaseProvider").get(null) as StandaloneDatabaseProvider?)?.let { runCatching { it.close() } }
        for (name in listOf(
            "dataSourceFactory", "httpDataSourceFactory", "databaseProvider", "streamingCacheDirectory", "downloadDirectory",
            "downloadCache", "streamingCache", "downloadManager", "downloaderManager", "downloadNotificationHelper",
        )) {
            field(name).set(null, null)
        }
    }
}
