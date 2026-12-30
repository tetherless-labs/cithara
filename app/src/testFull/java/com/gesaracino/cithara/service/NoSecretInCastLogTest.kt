package com.gesaracino.cithara.service

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.subsonic.auth.PasswordEncoding
import com.gesaracino.cithara.testutil.CapturedLog
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.net.URI
import java.util.UUID

/**
 * BS-004-008 (004-4): handing a queue to a Cast receiver, and a failure reported afterwards, write no user name,
 * password, token, salt or complete media address to the device log. The receiver's answers are simulated.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@androidx.annotation.OptIn(UnstableApi::class)
class NoSecretInCastLogTest : CastSessionHarness() {
    private val user = "listener-" + random()
    private val password = "password-" + random()
    private val log = CapturedLog()

    @Before
    fun capture() = log.start()

    @After
    fun stopCapture() = log.stop()

    @Test
    fun aQueueSignedInWithATokenLeavesNoSecretInTheLog() = castAndFail(legacy = false)

    @Test
    fun aQueueSignedInWithAPasswordLeavesNoSecretInTheLog() = castAndFail(legacy = true)

    private fun castAndFail(legacy: Boolean) {
        signIn("https://example.invalid", user)
        Preferences.setPassword(password)
        Preferences.setLowSecurity(legacy)
        Preferences.setToken(null)
        Preferences.setSalt(null)
        App.getSubsonicClientInstance(true)
        val songs = listOf("A", "L").map { song(it, 200).buildUpon().setUri(MusicUtil.getStreamUri(it)).build() }
        phone.setMediaItems(songs, 0, 0)
        phone.playWhenReady = true
        idle()

        val link = startSession()

        // The receiver was given the stream addresses with their sign-in values.
        val given = loadedItems().getJSONObject(0).getJSONObject("media").getString("contentUrl")
        assertTrue("harness: a stream address was sent", URI(given).path.endsWith("/rest/stream"))
        val values = URI(given).rawQuery.split('&').map { it.split('=', limit = 2) }
            .filter { it[0] in listOf("t", "s", "p") }
            .associate { it[0] to it[1].removePrefix("enc:").removePrefix("enc%3A") }
        assertEquals("harness: the sign-in mode", if (legacy) setOf("p") else setOf("t", "s"), values.keys)

        // The receiver refuses the queue, and then says it stopped on an error.
        link.say(JSONObject().put("type", "LOAD_FAILED").put("requestId", request("LOAD").getInt("requestId")))
        link.say(
            JSONObject().put("type", "MEDIA_STATUS").put("requestId", 0).put(
                "status",
                org.json.JSONArray().put(
                    JSONObject().put("mediaSessionId", 1).put("playerState", "IDLE").put("idleReason", "ERROR")
                        .put("currentTime", 0).put("supportedMediaCommands", 274447),
                ),
            ),
        )
        passAndFinish(5)

        // Media3's Cast player reports an error of its own only without a Cast context; the service's listener is the
        // same for every player.
        val failing = CastLikePlayer()
        service.initializePlayerListener(failing)
        failing.commit { items = 2 }
        failing.commit {
            playWhenReadyNow = true
            failure = PlaybackException("CastContext is null", null, PlaybackException.ERROR_CODE_REMOTE_ERROR)
        }
        idle()
        assertTrue("harness: the error was logged", log.hasLine("BaseMediaService", "onPlayerError"))

        val marks = listOf(
            CapturedLog.value("the user name", user),
            CapturedLog.value("the password", password),
            CapturedLog.value("the encoded password", PasswordEncoding.hex(password).removePrefix("enc:")),
        ) + values.values.map { CapturedLog.value("a sign-in value", it) } + CapturedLog.MEDIA_ADDRESS
        assertEquals("the device log", emptyList<String>(), log.find(marks))
    }

    private fun random() = UUID.randomUUID().toString().replace("-", "").take(16)
}
