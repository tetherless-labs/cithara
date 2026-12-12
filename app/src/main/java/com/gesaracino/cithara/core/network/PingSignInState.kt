package com.gesaracino.cithara.core.network

import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import okhttp3.HttpUrl

/**
 * Reads a ping answer for the sign-in flag of [ServerReachability]:
 * - status `ok` clears it (the credentials were accepted);
 * - status `failed` with a sign-in code sets it. The codes are the ones `RemoteError.Subsonic`
 *   calls `AUTH` (40 to 44); error 50 means the credentials are accepted, so it changes nothing;
 * - anything else (no body, another code, a missing status) changes nothing.
 *
 * Only an answer to a request for the active server counts. The interceptor does not look into
 * response bodies, so this runs where the ping answer is read.
 */
object PingSignInState {
    /** For the answer of a ping to [url]: ignored unless [url] belongs to the signed-in server's address. */
    @JvmStatic
    fun record(answer: SubsonicResponse?, url: HttpUrl) {
        if (!NetworkGraph.isActiveServerUrl(url)) return
        record(NetworkGraph.serverReachability, answer)
    }

    /** The same, for the active server's reachability [reachability]. */
    @JvmStatic
    fun record(reachability: ServerReachability, answer: SubsonicResponse?) {
        when (answer?.status) {
            ResponseStatus.OK -> reachability.recordSignedIn()
            ResponseStatus.FAILED ->
                if (RemoteError.Subsonic(answer.error?.code).code == AUTH) reachability.recordSignInRefused()
        }
    }

    private const val AUTH = "AUTH"
}
