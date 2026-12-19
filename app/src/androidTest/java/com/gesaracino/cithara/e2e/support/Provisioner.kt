package com.gesaracino.cithara.e2e.support

import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.repository.SystemRepository
import com.gesaracino.cithara.ui.server.LastUsedServer
import com.gesaracino.cithara.ui.server.SignInCallback
import com.gesaracino.cithara.util.Preferences
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What the provisioner sets besides the sign-in.
 *
 * @property continuousPlay the "continuous play" setting. **Off by default** (FU-45): with it on,
 * `MediaManager.startQueue` of a one-album queue appends songs to the queue after a few seconds, so
 * a test that counts the queue sees 13 items for a 10-track album. An end-to-end test is
 * deterministic with it off; a test of continuous play itself turns it on with
 * `ProvisionOptions(continuousPlay = true)`. [StateReset] writes it again after it cleared the
 * preferences.
 * @property serverName the name of the server row (what the server list shows)
 */
data class ProvisionOptions(
    val continuousPlay: Boolean = false,
    val serverName: String = "Cithara E2E",
)

/**
 * Signs the app in to a test server without the sign-in screen (no non-interactive sign-in exists,
 * and the settings import leaves credentials out by design).
 *
 * It writes what `LoginFragment` writes: the `server` row, then the preferences of
 * `saveServerPreference`, in the same order. It builds the client, and sends the same ping as the
 * sign-in with the same callback class, so the rest of the app sees a user who tapped the server in
 * the list.
 *
 * **Per server.** Nothing here depends on the server: the [E2eConfig] decides.
 * - the address is `CLIENT_BASE_URL` of the server's secrets file, with `localhost` replaced by
 *   `10.0.2.2` (the emulator's name for the host machine); the port and the path stay: the
 *   servers listen on 4601 (Navidrome), 4602 (Gonic), 4603 (LMS), 4604 (Ampache) and 4605 (Nextcloud
 *   Music, whose address ends in `/index.php/apps/music/subsonic`);
 * - the password is the account's secret (password, LMS API key, Ampache Subsonic password,
 *   Nextcloud API password);
 * - sign-in is token and salt, except Legacy for Nextcloud Music, which refuses token sign-in
 *   (error 41): `e2eAuth` defaults from [com.gesaracino.cithara.servers.ServerExpectations].
 *
 * Refuses to run when the app already holds a sign-in: it would overwrite it, and [restore] would
 * then wipe it. Use an emulator with a fresh install. One provisioner holds one server; build
 * another for another server, after [restore].
 *
 * Messages fail with reasons that name no address, user name or secret.
 */
class Provisioner(val options: ProvisionOptions = ProvisionOptions()) {
    private var provisioned: Server? = null

    /** The row written by [signIn]; null before it and after [restore]. */
    val server: Server? get() = provisioned

    /** The row and preferences written by [signIn]; fails with a reason that names no value. */
    fun signIn(config: E2eConfig): Server {
        check(provisioned == null) { "this provisioner already holds a server; call restore() first" }
        check(Preferences.getServerId() == null && Preferences.getPassword() == null && Preferences.getToken() == null) {
            "the app already holds a sign-in; run the end-to-end tests on a fresh install"
        }
        val row = Server(
            serverId = UUID.randomUUID().toString(),
            serverName = options.serverName,
            username = config.user,
            password = config.secret,
            address = config.serverUrl,            timestamp = System.currentTimeMillis(),
            isLowSecurity = config.lowSecurity,
            clientCert = null,
            customHeaders = null,
        )
        applyOptions()
        AppDatabase.getInstance().serverDao().insert(row)
        provisioned = row

        // The order and the keys of LoginFragment.saveServerPreference.
        Preferences.setServerId(row.serverId)
        Preferences.setServer(row.address)
        Preferences.setUser(row.username)
        Preferences.setPassword(row.password)
        Preferences.setLowSecurity(row.isLowSecurity)
        Preferences.setClientCert(row.clientCert)
        Preferences.setCustomHeaders(row.customHeaders)
        App.getSubsonicClientInstance(true)

        // The shared servers are used by other suites at the same time, and a server under load (LMS) or one that throttles
        // after the wrong secrets of another case refuses a valid ping for a moment: the ping is sent again, with a growing pause,
        // before the sign-in is said to be refused. Nothing is saved by a refused ping, so the row and the preferences stay.
        var refusal: String? = null
        for (attempt in 1..SIGN_IN_ATTEMPTS) {
            val answered = CountDownLatch(1)
            refusal = null
            SystemRepository().checkUserCredential(
                SignInCallback(
                    row.serverId,
                    LastUsedServer.inApp(),
                    { answered.countDown() },
                    { exception, _ ->
                        refusal = describe(exception)
                        answered.countDown()
                    },
                ),
            )
            check(answered.await(SIGN_IN_TIMEOUT_S, TimeUnit.SECONDS)) {
                "the ${config.server.displayName} server did not answer the sign-in ping in $SIGN_IN_TIMEOUT_S s"
            }
            if (refusal == null) return row
            if (attempt < SIGN_IN_ATTEMPTS) Thread.sleep(SIGN_IN_PAUSES_MS[attempt - 1])
        }
        error("the ${config.server.displayName} server refused the sign-in ping ($refusal; $SIGN_IN_ATTEMPTS attempts)")
    }

    /**
     * What a refusal says, without a value that must not be shown: the class, and the message with the run's user and secret taken
     * out and shortened (the app wraps a network failure and a non-OK status in a plain `Exception`, so the class alone does not tell
     * a refused account from a timeout).
     */
    private fun describe(exception: Exception): String {
        val message = E2eSecrets.scrub(exception.message.orEmpty()).take(MESSAGE_LIMIT)
        return if (message.isEmpty()) exception.javaClass.simpleName else "${exception.javaClass.simpleName}: $message"
    }

    /**
     * Writes the settings of [options]. [signIn] calls it, and so does [StateReset] after it cleared
     * the preferences. The settings keep their keys and defaults; only the value is written.
     */
    fun applyOptions() {
        // The Settings key of "continuous play" (Preferences.kt, CONTINUOUS_PLAY). The key is private
        // there, and Preferences has no setter; SupportSelfTest reads it back through
        // Preferences.isContinuousPlayEnabled(), so a renamed key fails the self-test.
        App.getInstance().preferences.edit().putBoolean(CONTINUOUS_PLAY_KEY, options.continuousPlay).commit()
    }

    /**
     * Takes over the sign-in that an earlier process of the same check wrote with [signIn] (the process-termination check of
     * REM-007 runs in three instrumentation runs, the app's data kept between them), so that [restore] and
     * [StateReset] work in the later run. Fails when the app holds no sign-in or this provisioner already holds one.
     */
    fun adopt(): Server {
        check(provisioned == null) { "this provisioner already holds a server" }
        val id = checkNotNull(Preferences.getServerId()) { "the app holds no sign-in to adopt" }
        val row = checkNotNull(AppDatabase.getInstance().serverDao().getById(id)) { "the signed-in server has no row" }
        provisioned = row
        return row
    }

    /** Removes what [signIn] wrote, the way logging out and deleting the server do. Safe to call twice. */
    fun restore() {
        val row = provisioned ?: return
        provisioned = null
        ServerRepository.DeleteThreadSafe(AppDatabase.getInstance().serverDao(), row).run()
        LastUsedServer.inApp().forget(row.serverId)
        // LoginFragment.resetServerPreference.
        Preferences.setServerId(null)
        Preferences.setServer(null)
        Preferences.setUser(null)
        Preferences.setPassword(null)
        Preferences.setToken(null)
        Preferences.setSalt(null)
        Preferences.setLowSecurity(false)
        Preferences.setClientCert(null)
        Preferences.setCustomHeaders(null)
        App.getSubsonicClientInstance(true)
    }

    private companion object {
        const val SIGN_IN_TIMEOUT_S = 30L
        const val SIGN_IN_ATTEMPTS = 3
        val SIGN_IN_PAUSES_MS = longArrayOf(4_000L, 12_000L)
        const val MESSAGE_LIMIT = 80
        const val CONTINUOUS_PLAY_KEY = "continuous_play"
    }
}
