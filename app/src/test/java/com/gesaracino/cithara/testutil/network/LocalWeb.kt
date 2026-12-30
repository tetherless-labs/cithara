@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.testutil.network

import com.gesaracino.cithara.util.ClientCertManager
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import java.io.File
import java.net.InetAddress
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * A certificate for a local server and one for a client, made for this run. The server's names are `localhost`,
 * `127.0.0.1` and [SERVER_NAMES], for tests that give the app's client a name for this machine.
 */
class LocalTls {
    private val serverStore = generate("server", "-ext", "SAN=dns:localhost,ip:127.0.0.1," + SERVER_NAMES.joinToString(",") { "dns:$it" })
    private val clientStore = generate("client")

    val clientCertificate = clientStore.first.getCertificate("client") as X509Certificate
    val clientKey = clientStore.first.getKey("client", clientStore.second) as PrivateKey

    /** Trusts the server's certificate. */
    val serverTrust: X509TrustManager = trustOf(serverStore.first.getCertificate("server") as X509Certificate)

    /** For a server: its own certificate; it trusts the client's. */
    val serverSockets: SSLSocketFactory = sockets(keysOf(serverStore), trustOf(clientCertificate))

    /** For a client that trusts the server and has no certificate. */
    val clientSockets: SSLSocketFactory = sockets(emptyArray(), serverTrust)

    /** For a client that trusts the server and chooses its certificate with [keys]. */
    fun clientSocketsWith(keys: Array<KeyManager>): SSLSocketFactory = sockets(keys, serverTrust)

    private fun sockets(keys: Array<KeyManager>, trust: X509TrustManager) =
        SSLContext.getInstance("TLS").apply { init(keys, arrayOf(trust), null) }.socketFactory

    private fun keysOf(store: Pair<KeyStore, CharArray>): Array<KeyManager> =
        KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store.first, store.second) }.keyManagers

    private fun trustOf(certificate: X509Certificate): X509TrustManager {
        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("trusted", certificate)
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun generate(alias: String, vararg extra: String): Pair<KeyStore, CharArray> {
        val file = File.createTempFile(alias, ".p12").apply { delete(); deleteOnExit() }
        val password = UUID.randomUUID().toString()
        val keytool = ProcessBuilder(
            File(System.getProperty("java.home")!!, "bin/keytool").path, "-genkeypair", "-alias", alias, "-keyalg", "RSA",
            "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost", *extra,
            "-storetype", "PKCS12", "-keystore", file.path, "-storepass", password, "-keypass", password,
        ).redirectErrorStream(true).start()
        check(keytool.waitFor(60, TimeUnit.SECONDS) && keytool.exitValue() == 0) { "no certificate" }
        val store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, password.toCharArray()) } }
        file.delete()
        return store to password.toCharArray()
    }

    companion object {
        val SERVER_NAMES = listOf("music.test", "other.test", "radio.test")
    }
}

/**
 * Gives the app's clients a socket factory, as its client-certificate setup does at start-up, and takes it back. The
 * app's API, cover and song clients and every `HttpsURLConnection` use it from their next creation.
 */
class AppSockets {
    private val field = ClientCertManager::class.java.getDeclaredField("sslSocketFactory").apply { isAccessible = true }
    private val before = field.get(null) as SSLSocketFactory?
    private val connectionBefore = HttpsURLConnection.getDefaultSSLSocketFactory()

    fun use(sockets: SSLSocketFactory) {
        field.set(null, sockets)
        HttpsURLConnection.setDefaultSSLSocketFactory(sockets)
    }

    fun restore() {
        field.set(null, before)
        connectionBefore?.let { HttpsURLConnection.setDefaultSSLSocketFactory(it) }
    }
}

/**
 * A server on this machine that records what it receives. Unless told otherwise it answers as a Subsonic server would:
 * a cover, a song or an `ok` answer, by the request's path.
 */
class LocalWeb(tls: LocalTls? = null, askForClientCertificate: Boolean = false) {
    private val web = MockWebServer()
    private val scheme = if (tls == null) "http" else "https"

    val requests = CopyOnWriteArrayList<RecordedRequest>()

    @Volatile
    var answer: (RecordedRequest) -> MockResponse = { usual(it) }

    init {
        if (tls != null) web.useHttps(tls.serverSockets)
        if (askForClientCertificate) web.requestClientAuth()
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return answer(request)
            }
        }
        web.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    val port: Int get() = web.port

    fun url(path: String = "", host: String = "localhost") = "$scheme://$host:$port$path"

    /** Every request is answered with a redirect to what [location] says; as usual when it says nothing. */
    fun redirect(location: (RecordedRequest) -> String?) {
        answer = { request ->
            location(request)?.let { MockResponse.Builder().code(302).addHeader("Location", it).build() } ?: usual(request)
        }
    }

    /** The paths asked for, in order. */
    fun paths(): List<String> = requests.map { it.requestUrl!!.encodedPath }

    fun close() = web.close()

    fun usual(request: RecordedRequest): MockResponse {
        val path = request.requestUrl!!.encodedPath
        val answer = MockResponse.Builder()
        return when {
            path.endsWith("getCoverArt") -> answer.addHeader("Content-Type", "image/png").body(Buffer().write(PICTURE))
            path.endsWith("stream") || path.endsWith("download") ->
                answer.addHeader("Content-Type", "audio/mpeg").body(Buffer().write(AUDIO))
            else -> answer.addHeader("Content-Type", "application/json").body(OK)
        }.build()
    }

    companion object {
        const val OK = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
        val PICTURE = ByteArray(64) { (it * 5).toByte() }
        val AUDIO = "ID3 audio of a song ".repeat(200).toByteArray()
    }
}
