@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.testutil.network

import android.content.Context
import android.security.KeyChain
import com.gesaracino.cithara.App
import com.gesaracino.cithara.util.ClientCertManager
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.RecordedRequest
import okhttp3.Dns
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.net.InetAddress
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLSocketFactory

/** The device's key store, holding the one synthetic certificate of a test. */
@Implements(KeyChain::class)
class SyntheticKeyChain {
    companion object {
        const val ALIAS = "synthetic-client"

        @Volatile
        var tls: LocalTls? = null

        @JvmStatic
        @Implementation
        fun getCertificateChain(context: Context, alias: String): Array<X509Certificate>? =
            tls?.takeIf { alias == ALIAS }?.let { arrayOf(it.clientCertificate) }

        @JvmStatic
        @Implementation
        fun getPrivateKey(context: Context, alias: String): PrivateKey? = tls?.takeIf { alias == ALIAS }?.clientKey
    }
}

/**
 * The app's own client-certificate setup, as at start-up, with one change: the synthetic server certificate is trusted.
 * Which certificate is offered, and to whom, stays the choice of the app's key manager. Needs [SyntheticKeyChain] among
 * the test's shadows.
 */
class AppClientCertificate {
    val tls = LocalTls()
    private val sockets = AppSockets()

    fun setUp() {
        SyntheticKeyChain.tls = tls
        ClientCertManager.setupSslSocketFactory(App.getContext())
        val app = checkNotNull(ClientCertManager.sslSocketFactory) { "the app made no socket factory" }
        sockets.use(tls.clientSocketsWith(arrayOf(keyManagerOf(app))))
    }

    fun choose() = Preferences.setClientCert(SyntheticKeyChain.ALIAS)

    fun restore() {
        sockets.restore()
        Preferences.setClientCert(null)
        SyntheticKeyChain.tls = null
    }

    /** Whether the server that received [request] got the certificate on that connection. */
    fun offeredWith(request: RecordedRequest): Boolean =
        request.handshake!!.peerCertificates.contains(tls.clientCertificate)

    // The app gives its key manager to the factory only; Robolectric's TLS provider (Conscrypt) keeps it in two fields.
    private fun keyManagerOf(factory: SSLSocketFactory): KeyManager {
        val parameters = read(factory, "sslParameters")
        return read(parameters, "x509KeyManager") as KeyManager
    }

    private fun read(owner: Any, name: String): Any =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)!!

    companion object {
        /** Gives the names of [LocalTls.SERVER_NAMES] to this machine, as a name server would. */
        val names = Dns { host -> listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1))) }
    }
}
