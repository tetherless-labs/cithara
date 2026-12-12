package com.gesaracino.cithara.ui.server

import com.gesaracino.cithara.App
import com.gesaracino.cithara.interfaces.SystemCallback
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.model.ServerContext
import com.gesaracino.cithara.repository.SystemRepository
import com.gesaracino.cithara.subsonic.auth.SignInMethod
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.util.ServerHeaders

/** Pings a saved or not yet saved server, to tell what state it is in. */
fun interface ServerConnectionChecker {
    /** [onResult] is called once, from any thread. */
    fun check(server: Server, onResult: (ServerStatus) -> Unit)
}

/**
 * Pings with the credentials of [server] only: its own client is built for the call, so no
 * preference is written, the client of the signed-in server is not replaced, and nothing is logged.
 * A server that refuses the token method gets the password method over HTTPS, as a sign-in does
 * (`SignInNegotiator`), but the method that worked is not saved here: a check changes nothing.
 * Over plain HTTP the password is not sent, so the status is "refused sign-in method".
 * The server's custom headers are supplied for the length of the call.
 *
 * The client certificate of the server is not used: TLS only presents the one of the signed-in
 * server (see `ClientCertManager`), so a server that asks for one cannot be checked here.
 */
class SystemServerConnectionChecker : ServerConnectionChecker {
    override fun check(server: Server, onResult: (ServerStatus) -> Unit) {
        val context = ServerContext(
            addresses = listOf(server.address),
            customHeaders = server.customHeaders
        )
        ServerHeaders.addTestServer(context)
        fun finish(status: ServerStatus) {
            ServerHeaders.clearTestServer(context)
            onResult(status)
        }

        try {
            SystemRepository().checkUserCredential(
                { method -> App.getSubsonicClientInstance(server.copy(isLowSecurity = method == SignInMethod.PASSWORD)) },
                server.address,
                SignInMethod.of(server.isLowSecurity),
                object : SystemCallback {
                    override fun onSuccess(password: String?, token: String?, salt: String?, serverType: String?, serverVersion: String?) {
                        finish(ServerStatus.fromSuccess(serverType, serverVersion))
                    }

                    override fun onNetworkFailure(exception: Exception) {
                        finish(ServerStatus.fromNetworkFailure(exception, NetworkGraph.isDeviceConnected()))
                    }

                    override fun onError(exception: Exception) {
                        // The server answered, so this is not a network fault. With no network at
                        // all it never answered, and the cache makes a 504 of its own that arrives
                        // here instead of through onNetworkFailure.
                        finish(ServerStatus.fromError(exception, NetworkGraph.isDeviceConnected()))
                    }
                }
            )
        } catch (e: RuntimeException) {
            // The client could not be built or the call not started. Say it failed, not that it hangs.
            finish(ServerStatus.Failed(null))
        }
    }
}
