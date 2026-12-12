package com.gesaracino.cithara.ui.server

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.model.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** The card of a server says how it signs in: with the token, or with the password (Legacy). */
@RunWith(AndroidJUnit4::class)
class ServerCardAdapterTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private val adapter = ServerCardAdapter(object : ServerCardAdapter.Listener {
        override fun onSignIn(server: Server) = Unit
        override fun onMoreActions(server: Server) = Unit
    })

    private fun server(lowSecurity: Boolean) = Server(
        serverId = "id-1", serverName = "Music", username = "user", password = "secret",
        address = "http://music.example.org", timestamp = 0L,
        isLowSecurity = lowSecurity, clientCert = null,
    )

    private fun bound(server: Server, status: ServerStatus?, signingIn: Boolean = false): TextView {
        val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
        holder.bind(ServerCardAdapter.Row(server, lastUsed = false, status = status, signingIn = signingIn))
        return holder.itemView.findViewById(R.id.server_method)
    }

    private val online = ServerStatus.Online("Navidrome 0.64.2")

    @Test
    fun anOnlineServerOnTheTokenMethodSaysSo() {
        val line = bound(server(lowSecurity = false), online)
        assertEquals(View.VISIBLE, line.visibility)
        assertEquals(context.getString(R.string.signin_method_token), line.text.toString())
    }

    @Test
    fun anOnlineLegacyServerSaysItUsesThePassword() {
        val line = bound(server(lowSecurity = true), online)
        assertEquals(View.VISIBLE, line.visibility)
        assertEquals(context.getString(R.string.signin_method_password), line.text.toString())
    }

    @Test
    fun theMethodIsNotToldOfAServerThatDidNotAnswer() {
        listOf(
            null,
            ServerStatus.Checking,
            ServerStatus.Unreachable(),
            ServerStatus.CertificateRefused,
            ServerStatus.DeviceOffline,
            ServerStatus.WrongCredentials(),
            ServerStatus.MethodRefused,
            ServerStatus.Failed("x"),
        ).forEach { status ->
            assertEquals("$status", View.GONE, bound(server(lowSecurity = true), status).visibility)
        }
    }

    @Test
    fun theMethodWaitsWhileASignInIsGoingOn() {
        assertEquals(View.GONE, bound(server(lowSecurity = false), online, signingIn = true).visibility)
    }

    @Test
    fun theLineIsPlainTextOfTheStringsAndHoldsNoCredential() {
        assertNull(ServerCardAdapter.methodText(context, server(lowSecurity = false), null, false))
        val text = ServerCardAdapter.methodText(context, server(lowSecurity = true), online, false)!!
        assertEquals(false, text.contains("secret"))
    }
}
