@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.service

import android.net.Uri
import android.provider.DocumentsContract
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.offline.Download
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.subsonic.media.FolderDocumentsProvider
import com.gesaracino.cithara.util.ClientCertManager
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.ExternalAudioWriter
import com.gesaracino.cithara.util.FolderTransferOutcome
import com.gesaracino.cithara.util.Preferences
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLEncoder
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * Redirects of songs and downloads (ADR-004 004-5): no step from https to http, and the sign-in data and the custom
 * headers go to no other origin (scheme, host and port). The player's source, a Media3 download and a download to a
 * folder, against local servers; the evidence is what they received. The sign-in data is made at run time.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class MediaRedirectTest {
    private val x = DownloadHarness()
    private val webs = ArrayList<Web>()

    private val token = hex(32)
    private val salt = hex(16)
    private val password = "enc:" + hex(16)
    private val apiKey = UUID.randomUUID().toString()
    private val audio = "ID3 audio of a song ".repeat(200).toByteArray()

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private var clientSocketsBefore: SSLSocketFactory? = null
    private var connectionSocketsBefore: SSLSocketFactory? = null

    @Before
    fun setUp() {
        OfflineModeState().establish(online = true)
        x.setUp()
        x.recordRefusals()
        clientSocketsBefore = clientSockets.get(null) as SSLSocketFactory?
        connectionSocketsBefore = HttpsURLConnection.getDefaultSSLSocketFactory()
    }

    @After
    fun tearDown() {
        clientSockets.set(null, clientSocketsBefore)
        connectionSocketsBefore?.let { HttpsURLConnection.setDefaultSSLSocketFactory(it) }
        x.restoreRefusalReporter()
        x.tearDown()
        webs.forEach { it.close() }
    }

    // --- the player's source: what is refused ---

    @Test
    fun aTokenNeverGoesToAnotherPortOfTheSameHost() {
        val origin = Web()
        val other = Web()
        origin.redirect { other.url("/rest/stream?" + it.query()) }
        assertRefused(origin.stream(signedQuery()), other)
    }

    @Test
    fun aLegacyPasswordNeverGoesToAnotherPortOfTheSameHost() {
        val origin = Web()
        val other = Web()
        origin.redirect { other.url("/rest/stream?" + it.query()) }
        assertRefused(origin.stream("u=listener&p=$password&id=42"), other)
    }

    @Test
    fun anApiKeyNeverGoesToAnotherHost() {
        val origin = Web()
        val other = Web()
        origin.redirect { other.url("/rest/stream?" + it.query(), host = "127.0.0.1") }
        assertRefused(origin.stream("apiKey=$apiKey&id=42"), other)
    }

    @Test
    fun aRenamedParameterIsStillTheSignInData() {
        for ((name, value) in listOf("t" to token, "s" to salt, "p" to password, "apiKey" to apiKey)) {
            val origin = Web()
            val other = Web()
            origin.redirect { other.url("/login?x=" + encode(value)) }
            assertRefused(origin.stream("u=listener&$name=${encode(value)}&id=42"), other, case = name)
        }
    }

    @Test
    fun anAddressNestedInALoginAddressIsRead() {
        for (times in 1..2) {
            val origin = Web()
            val login = Web()
            origin.redirect { request ->
                var nested = origin.url("/rest/stream?" + request.query())
                repeat(times) { nested = encode(nested) }
                login.url("/?rd=$nested", host = "127.0.0.1")
            }
            assertRefused(origin.stream("u=listener&p=$password&id=42"), login, case = "encoded $times times")
        }
    }

    @Test
    fun signInDataInThePathOrTheFragmentCounts() {
        for (path in listOf("/a/$token/b", "/a#$token")) {
            val origin = Web()
            val other = Web()
            origin.redirect { other.url(path) }
            assertRefused(origin.stream(signedQuery()), other, case = path.take(3))
        }
    }

    @Test
    fun aChainStopsAtTheStepThatWouldCarryTheData() {
        // Over a harmless host to one that would get the data.
        val origin = Web()
        val harmless = Web()
        val last = Web()
        origin.redirect { harmless.url("/hop?from=origin") }
        harmless.redirect { last.url("/rest/stream?" + signedQuery()) }
        assertRefused(origin.stream(signedQuery()), last, case = "over another host")
        assertEquals("the harmless host is visited", 1, harmless.requests.size)

        // Twice on the origin, then away with the query.
        val second = Web()
        val away = Web()
        second.redirect { request ->
            if (request.path() == "/rest/stream") second.url("/moved?" + request.query()) else away.url("/x?" + request.query())
        }
        assertRefused(second.stream(signedQuery()), away, case = "after a step on the origin")
        assertEquals(2, second.requests.size)
    }

    @Test
    fun anUpperCaseAddressOfAnotherPortGetsNothing() {
        val origin = Web()
        val other = Web()
        origin.redirect { "HTTP://LOCALHOST:${other.port}/rest/stream?" + it.query() }
        assertRefused(origin.stream(signedQuery()), other)
    }

    @Test
    fun httpsNeverStepsDownToHttp() {
        trustSyntheticCertificate()
        for (query in listOf(signedQuery(), "id=42")) {
            val origin = Web(https = true)
            val plain = Web()
            origin.redirect { plain.url("/rest/stream?" + it.query()) }
            assertRefused(origin.stream(query), plain, case = if (query == "id=42") "without data" else "with data")
        }
    }

    @Test
    fun aLaterStepFromHttpsToHttpIsRefused() {
        trustSyntheticCertificate()
        val origin = Web()
        val secure = Web(https = true)
        val plain = Web()
        origin.redirect { secure.url("/hop") }
        secure.redirect { plain.url("/episode.mp3") }
        assertRefused(origin.stream("id=42"), plain)
        assertEquals(1, secure.requests.size)
    }

    @Test
    fun httpToHttpsWithTheQueryCopiedIsRefused() {
        trustSyntheticCertificate()
        val origin = Web()
        val secure = Web(https = true)
        origin.redirect { secure.url("/rest/stream?" + it.query()) }
        assertRefused(origin.stream(signedQuery()), secure)
    }

    @Test
    fun anUntrustedCertificateIsStillRefused() {
        val origin = Web()
        val secure = Web(https = true)
        origin.redirect { secure.url("/episode.mp3", host = "127.0.0.1") }
        val failure = runCatching { play(origin.stream(signedQuery())) }.exceptionOrNull()
        assertTrue("$failure", generateSequence(failure) { it.cause }.any { it is SSLException })
        assertEquals(0, secure.requests.size)
    }

    // --- the player's source: what is followed ---

    @Test
    fun httpToHttpsWithoutSignInDataIsFollowed() {
        trustSyntheticCertificate()
        val origin = Web()
        val secure = Web(https = true)
        origin.redirect { secure.url("/episode.mp3") }
        assertArrayEquals(audio, play(origin.stream(signedQuery())))
        assertEquals(listOf("/episode.mp3"), secure.requests.map { it.path() })
    }

    @Test
    fun theSameOriginKeepsTheQuery() {
        for ((case, location) in listOf<Pair<String, Web.(RecordedRequest) -> String>>(
            "relative" to { "/moved?" + it.query() },
            "upper case" to { "HTTP://LOCALHOST:$port/moved?" + it.query() },
        )) {
            val origin = Web()
            origin.redirect { if (it.path() == "/moved") null else origin.location(it) }
            assertArrayEquals(case, audio, play(origin.stream(signedQuery())))
            assertEquals(case, listOf(token, token), origin.requests.map { it.parameter("t") })
        }
    }

    @Test
    fun anotherPortAndAnotherHostWithoutSignInDataAreFollowedWithNothing() {
        for (host in listOf("localhost", "127.0.0.1")) {
            val origin = Web()
            val other = Web()
            signInAt(origin)
            origin.redirect { other.url("/episode.mp3?id=42", host = host) }
            assertArrayEquals(host, audio, play(origin.stream(signedQuery())))
            assertEquals(host, 1, other.requests.size)
            assertNothingOfTheSignIn(other.requests.single())
        }
    }

    @Test
    fun everyRedirectStatusIsFollowed() {
        for (status in listOf(301, 302, 303, 307, 308)) {
            val origin = Web()
            val other = Web()
            origin.redirect(status) { other.url("/episode.mp3") }
            assertArrayEquals("$status", audio, play(origin.stream(signedQuery())))
        }
    }

    @Test
    fun aChainOverHarmlessHostsIsFollowed() {
        val origin = Web()
        val first = Web()
        val second = Web()
        origin.redirect { first.url("/a") }
        first.redirect { second.url("/b", host = "127.0.0.1") }
        assertArrayEquals(audio, play(origin.stream(signedQuery())))
        assertEquals(1, second.requests.size)
    }

    @Test
    fun customHeadersGoOnlyToTheOriginOfTheServerAtEveryStep() {
        val origin = Web()
        val otherPort = Web()
        val otherHost = Web()
        signInAt(origin)
        origin.redirect { request ->
            if (request.path() == "/back") null else otherPort.url("/a")
        }
        otherPort.redirect { otherHost.url("/b", host = "127.0.0.1") }
        otherHost.redirect { origin.url("/back") }
        assertArrayEquals(audio, play(origin.stream(signedQuery())))
        assertEquals("the server", listOf("yes", "yes"), origin.requests.map { it.headers["X-Harness"] })
        assertNull("another port", otherPort.requests.single().headers["X-Harness"])
        assertNull("another host", otherHost.requests.single().headers["X-Harness"])
    }

    // --- a Media3 download ---

    @Test
    fun aDownloadRedirectedToAnotherPortWithTheQueryFailsAndReachesNothing() {
        val origin = Web()
        val other = Web()
        signInAt(origin)
        x.run()
        x.download("S", "7")
        x.awaitState("S", "7", Download.STATE_COMPLETED)

        origin.redirect { other.url("/rest/download?" + it.query()) }
        x.download("S", "42")
        x.until("42 ended") { x.state("S", "42") in listOf(Download.STATE_FAILED, Download.STATE_COMPLETED) }
        x.idle()
        assertEquals("requests at the other port", 0, other.requests.size)
        assertEquals("the refused step is a failed download", Download.STATE_FAILED, x.state("S", "42"))
        assertEquals("one attempt", 1, origin.requests.count { it.parameter("id") == "42" })
        assertEquals("what was complete stays", Download.STATE_COMPLETED, x.state("S", "7"))
        assertEquals("nobody is asked to sign in", emptyList<String>(), x.refusals.toList())
    }

    @Test
    fun aDownloadRedirectedToAnotherPortWithoutSignInDataCompletes() {
        val origin = Web()
        val other = Web()
        signInAt(origin)
        origin.redirect { other.url("/episode.mp3") }
        x.run()
        x.download("S", "42")
        x.awaitState("S", "42", Download.STATE_COMPLETED)
        assertNothingOfTheSignIn(other.requests.single())
    }

    // --- a download to a folder ---

    @Test
    fun aFolderDownloadRedirectedToAnotherPortWithTheQueryFailsAndReachesNothing() {
        val folder = prepareFolder()
        val origin = Web()
        val other = Web()
        signInAt(origin, customHeaders = null)
        origin.redirect { other.url("/rest/download?" + it.query()) }
        assertEquals(FolderTransferOutcome.GIVE_UP, transfer("42"))
        assertEquals("requests at the other port", 0, other.requests.size)
        assertNothingSaved(folder)
    }

    @Test
    fun aFolderDownloadNeverStepsDownToHttpNorCarriesTheDataNested() {
        trustSyntheticCertificate()
        val folder = prepareFolder()
        val origin = Web(https = true)
        val plain = Web()
        val login = Web(https = true)
        signInAt(origin)
        origin.redirect { plain.url("/episode.mp3") }
        assertEquals("https to http", FolderTransferOutcome.GIVE_UP, transfer("42"))
        origin.redirect { login.url("/?rd=" + encode(encode(origin.url("/rest/download?" + it.query())))) }
        assertEquals("nested", FolderTransferOutcome.GIVE_UP, transfer("42"))
        assertEquals(0, plain.requests.size)
        assertEquals(0, login.requests.size)
        assertNothingSaved(folder)
    }

    @Test
    fun aFolderDownloadFollowsSafeStepsToOtherPortsAndHosts() = assertAFolderDownloadFollowsSafeSteps(headers = null)

    @Test
    fun aFolderDownloadSendsTheCustomHeadersOnlyToItsServer() = assertAFolderDownloadFollowsSafeSteps("X-Harness: yes")

    private fun assertAFolderDownloadFollowsSafeSteps(headers: String?) {
        prepareFolder()
        val origin = Web()
        val otherPort = Web()
        val otherHost = Web()
        signInAt(origin, headers)
        origin.redirect { if (it.path() == "/back") null else otherPort.url("/a") }
        otherPort.redirect { otherHost.url("/b", host = "127.0.0.1") }
        otherHost.redirect { origin.url("/back") }
        assertEquals(FolderTransferOutcome.SAVED, transfer("42"))
        val expected = headers?.let { "yes" }
        assertEquals("the server", listOf(expected, expected), origin.requests.map { it.headers["X-Harness"] })
        assertNull("another port", otherPort.requests.single().headers["X-Harness"])
        assertNull("another host", otherHost.requests.single().headers["X-Harness"])
        assertNothingOfTheSignIn(otherPort.requests.single())
    }

    @Test
    fun aFolderDownloadFollowsHttpToHttpsWithoutSignInData() {
        trustSyntheticCertificate()
        prepareFolder()
        val origin = Web()
        val secure = Web(https = true)
        signInAt(origin, customHeaders = null)
        origin.redirect { secure.url("/episode.mp3") }
        assertEquals(FolderTransferOutcome.SAVED, transfer("42"))
        assertEquals(1, secure.requests.size)
    }

    // --- helpers ---

    private inner class Web(val https: Boolean = false) {
        private val web = MockWebServer()
        val requests = CopyOnWriteArrayList<RecordedRequest>()

        @Volatile var answer: (RecordedRequest) -> MockResponse = { song(it) }

        init {
            if (https) web.useHttps(synthetic.first)
            web.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (DownloadHarness.isAboutTheServer(request)) return DownloadHarness.aboutTheServer()
                    requests += request
                    return answer(request)
                }
            }
            web.start()
            webs += this
        }

        val port: Int get() = web.port

        fun url(path: String, host: String = "localhost") = "${if (https) "https" else "http"}://$host:$port$path"

        fun stream(query: String) = url("/rest/stream?$query")

        /** Every request is answered with [status] and what [location] says; the song when it says nothing. */
        fun redirect(status: Int = 302, location: (RecordedRequest) -> String?) {
            answer = { request ->
                location(request)?.let { MockResponse.Builder().code(status).addHeader("Location", it).build() } ?: song(request)
            }
        }

        fun close() = web.close()
    }

    private fun song(request: RecordedRequest) =
        MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg").body(Buffer().write(audio)).build()

    private fun RecordedRequest.path() = requestUrl!!.encodedPath

    private fun RecordedRequest.query() = requestUrl!!.encodedQuery.orEmpty()

    private fun RecordedRequest.parameter(name: String) = requestUrl!!.queryParameter(name)

    private fun signedQuery() = "u=listener&t=$token&s=$salt&id=42"

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

    private fun hex(length: Int) = UUID.randomUUID().toString().replace("-", "").take(length)

    private fun play(url: String): ByteArray = read(DownloadUtil.getHttpDataSourceFactory().createDataSource(), DataSpec(Uri.parse(url)))

    private fun read(source: DataSource, spec: DataSpec): ByteArray {
        try {
            source.open(spec)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val read = source.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) return out.toByteArray()
                out.write(buffer, 0, read)
            }
        } finally {
            source.close()
        }
    }

    /** The redirect is not followed: an ordinary HTTP status for the player, and no request at [target]. */
    private fun assertRefused(url: String, target: Web, status: Int = 302, case: String = "") {
        val failure = runCatching { play(url) }.exceptionOrNull()
        assertEquals("requests at the forbidden target $case", 0, target.requests.size)
        assertTrue("an HTTP failure $case, was ${failure?.javaClass?.simpleName}", failure is HttpDataSource.InvalidResponseCodeException)
        assertEquals(case, status, (failure as HttpDataSource.InvalidResponseCodeException).responseCode)
    }

    private fun assertNothingOfTheSignIn(request: RecordedRequest) {
        val line = request.requestLine + " " + request.headers.toString()
        for (value in listOf(token, salt, password.removePrefix("enc:"), apiKey)) assertTrue("sign-in data sent", value !in line)
        assertNull("custom header", request.headers["X-Harness"])
        assertNull("authorization", request.headers["Authorization"])
    }

    private fun signInAt(web: Web, customHeaders: String? = "X-Harness: yes") {
        x.deleteEntry(x.server("S", ""))
        val entry = x.server("S", web.url(""), customHeaders = customHeaders)
        x.insert(entry)
        x.signIn(entry)
    }

    private fun prepareFolder(): File {
        val folder = temporaryFolder.newFolder()
        FolderDocumentsProvider.folder = folder
        Robolectric.setupContentProvider(FolderDocumentsProvider::class.java, FolderDocumentsProvider.AUTHORITY)
        Preferences.setDownloadDirectoryUri(
            DocumentsContract.buildTreeDocumentUri(FolderDocumentsProvider.AUTHORITY, FolderDocumentsProvider.ROOT_ID).toString(),
        )
        return folder
    }

    private fun transfer(songId: String): FolderTransferOutcome {
        val executor = Executors.newSingleThreadExecutor()
        try {
            return executor.submit(
                Callable { ExternalAudioWriter.transfer(x.context, "S", x.song(songId), null, null) { false } },
            ).get(60, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
    }

    private fun assertNothingSaved(folder: File) {
        assertEquals("no file", 0, folder.listFiles().orEmpty().size)
        assertEquals("no row", 0, x.rows("S").size)
    }

    private val clientSockets =
        ClientCertManager::class.java.getDeclaredField("sslSocketFactory").apply { isAccessible = true }

    /** A certificate for localhost and 127.0.0.1, made for this run: the server's factory and one that trusts it. */
    private val synthetic: Pair<SSLSocketFactory, SSLSocketFactory> by lazy {
        val file = File(temporaryFolder.newFolder(), "synthetic.p12")
        val pass = hex(24)
        val keytool = ProcessBuilder(
            File(System.getProperty("java.home")!!, "bin/keytool").path, "-genkeypair", "-alias", "synthetic", "-keyalg", "RSA",
            "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
            "-storetype", "PKCS12", "-keystore", file.path, "-storepass", pass, "-keypass", pass,
        ).redirectErrorStream(true).start()
        check(keytool.waitFor(60, TimeUnit.SECONDS) && keytool.exitValue() == 0) { "no certificate" }
        val store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, pass.toCharArray()) } }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(store, pass.toCharArray()) }
        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("synthetic", store.getCertificate("synthetic"))
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
        fun factory(init: SSLContext.() -> Unit) = SSLContext.getInstance("TLS").apply(init).socketFactory
        factory { init(keys.keyManagers, null, null) } to factory { init(null, trust.trustManagers, null) }
    }

    /** What the client-certificate setup does at startup, with a factory that trusts the synthetic certificate. */
    private fun trustSyntheticCertificate() {
        clientSockets.set(null, synthetic.second)
        HttpsURLConnection.setDefaultSSLSocketFactory(synthetic.second)
    }
}
