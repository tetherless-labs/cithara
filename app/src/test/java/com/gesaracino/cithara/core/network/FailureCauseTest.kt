package com.gesaracino.cithara.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLProtocolException
import javax.net.ssl.SSLPeerUnverifiedException

class FailureCauseTest {
    @Test
    fun directExceptionsMapToTheirCause() {
        assertEquals(FailureCause.CONNECT_REFUSED, FailureCause.of(ConnectException("Connection refused")))
        assertEquals(FailureCause.CONNECT_REFUSED, FailureCause.of(ConnectException("failed to connect: ECONNREFUSED")))
        assertEquals(FailureCause.CONNECT_REFUSED, FailureCause.of(ConnectException()))
        assertEquals(FailureCause.NO_ROUTE, FailureCause.of(ConnectException("Network is unreachable")))
        assertEquals(FailureCause.NO_ROUTE, FailureCause.of(ConnectException("failed: EHOSTUNREACH")))
        assertEquals(FailureCause.CONNECT_TIMEOUT, FailureCause.of(ConnectException("failed: ETIMEDOUT")))
        assertEquals(FailureCause.HOST_NOT_FOUND, FailureCause.of(UnknownHostException("music.example")))
        assertEquals(FailureCause.NO_ROUTE, FailureCause.of(NoRouteToHostException("No route to host")))
        assertEquals(FailureCause.CONNECT_TIMEOUT, FailureCause.of(SocketTimeoutException("connect timed out")))
        assertEquals(FailureCause.TLS, FailureCause.of(SSLHandshakeException("handshake")))
        assertEquals(FailureCause.TLS, FailureCause.of(SSLPeerUnverifiedException("hostname")))
    }

    @Test
    fun onlyRealTlsFailuresAreTls() {
        val reset = "Read error: ssl=0x1: I/O error during system call, Connection reset by peer"
        assertEquals(FailureCause.MID_EXCHANGE, FailureCause.of(SSLException(reset)))
        assertEquals(FailureCause.MID_EXCHANGE, FailureCause.of(IOException("w", SSLException(reset))))
        assertFalse(FailureCause.of(SSLException(reset)).isConnectPhase)
        val broken = "Write error: ssl=0x1: I/O error during system call, Broken pipe"
        assertEquals(FailureCause.MID_EXCHANGE, FailureCause.of(SSLException(broken)))
        assertEquals(FailureCause.MID_EXCHANGE, FailureCause.of(SSLException("x", java.net.SocketException("Connection reset"))))
        assertEquals(FailureCause.MID_EXCHANGE, FailureCause.of(SSLException("x", java.io.EOFException())))
        assertEquals(FailureCause.TLS, FailureCause.of(SSLException("Unable to parse TLS packet header")))
        assertEquals(FailureCause.TLS, FailureCause.of(SSLException("handshake failed")))
        assertEquals(
            FailureCause.TLS,
            FailureCause.of(
                SSLException("Read error: ssl=0x1: Failure in SSL library, usually a protocol error (TLSV1_ALERT_CERTIFICATE_REQUIRED)"),
            ),
        )
        assertEquals(FailureCause.TLS, FailureCause.of(SSLException("x")))
        assertEquals(FailureCause.TLS, FailureCause.of(SSLHandshakeException("h")))
        assertEquals(FailureCause.TLS, FailureCause.of(SSLPeerUnverifiedException("p")))
        assertEquals(FailureCause.TLS, FailureCause.of(SSLProtocolException("p")))
        assertEquals(FailureCause.TLS, FailureCause.of(SSLException("x", CertificateException("untrusted"))))
        assertEquals(FailureCause.TLS, FailureCause.of(SSLException("x", CertificateExpiredException("expired"))))
        assertEquals(
            FailureCause.TLS,
            FailureCause.of(IOException("w", SSLException("x", RuntimeException("y", CertificateException("c"))))),
        )
    }

    @Test
    fun midExchangeFailuresAreNotConnectPhase() {
        val errors = listOf(
            SocketTimeoutException("timeout"),
            SocketTimeoutException("Read timed out"),
            SocketException("Connection reset"),
            EOFException(),
            ProtocolException("unexpected end of stream"),
            InterruptedIOException("timeout"),
        )
        for (e in errors) {
            val cause = FailureCause.of(e)
            assertEquals("$e", FailureCause.MID_EXCHANGE, cause)
            assertFalse(cause.isConnectPhase)
        }
    }

    @Test
    fun cancelAndOtherFailures() {
        assertEquals(FailureCause.CANCELLED, FailureCause.of(IOException("Canceled")))
        assertEquals(FailureCause.CANCELLED, FailureCause.of(InterruptedIOException("interrupted")))
        assertEquals(FailureCause.OTHER, FailureCause.of(IOException("weird")))
        assertEquals(FailureCause.OTHER, FailureCause.of(IllegalStateException("not network")))
    }

    @Test
    fun wrappedCausesAreFollowed() {
        assertEquals(FailureCause.HOST_NOT_FOUND, FailureCause.of(IOException("wrapper", UnknownHostException("x"))))
        assertEquals(
            FailureCause.CONNECT_REFUSED,
            FailureCause.of(RuntimeException("a", IOException("b", ConnectException("Connection refused")))),
        )
        assertEquals(FailureCause.TLS, FailureCause.of(IOException("w", SSLHandshakeException("h"))))
    }

    @Test
    fun onlyTheConnectCausesAreConnectPhase() {
        val connect = setOf(
            FailureCause.CONNECT_REFUSED, FailureCause.HOST_NOT_FOUND, FailureCause.NO_ROUTE,
            FailureCause.CONNECT_TIMEOUT, FailureCause.TLS,
        )
        for (c in FailureCause.values()) assertEquals("$c", c in connect, c.isConnectPhase)
    }

    @Test
    fun aCallTimeoutIsNeitherASocketTimeoutNorACancel() {
        assertTrue(FailureCause.isCallTimeout(InterruptedIOException("timeout")))
        assertTrue(FailureCause.isCallTimeout(IOException("w", InterruptedIOException("timeout"))))
        assertTrue(FailureCause.isCallTimeout(InterruptedIOException("timeout").apply { initCause(SocketException("Socket closed")) }))
        assertFalse(FailureCause.isCallTimeout(SocketTimeoutException("timeout")))
        assertFalse(FailureCause.isCallTimeout(IOException("Canceled")))
        assertFalse(FailureCause.isCallTimeout(InterruptedIOException("interrupted")))
    }

    @Test
    fun theRootWalkIsBoundedAndNullWithoutAnIoException() {
        assertNull(FailureCause.rootNetworkCause(IllegalStateException("x")))
        var chain: Throwable = ConnectException("Connection refused")
        repeat(10) { chain = RuntimeException("w", chain) }
        assertEquals(FailureCause.OTHER, FailureCause.of(chain)) // too deep to reach the connect failure
    }
}
