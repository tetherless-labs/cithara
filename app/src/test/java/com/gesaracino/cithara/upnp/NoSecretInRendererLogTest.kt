@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.upnp

import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.auth.PasswordEncoding
import com.gesaracino.cithara.testutil.CapturedLog
import com.gesaracino.cithara.testutil.network.LocalWeb
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import com.google.common.util.concurrent.MoreExecutors
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.URI
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * BS-004-008 (004-4): playing on a UPnP renderer writes no user name, password, token, salt or complete media address
 * to the device log. The app's player and control point send the app's stream addresses to a local stand-in renderer.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@androidx.annotation.OptIn(UnstableApi::class)
class NoSecretInRendererLogTest {
    private val renderer = LocalWeb()
    private val user = "listener-" + random()
    private val password = "password-" + random()

    // Nothing asks this address: only the renderer would fetch from it.
    @get:Rule
    val subsonic = SubsonicClientRule({ "http://music.test:4533" }, user = user, password = password)

    private val log = CapturedLog()
    private val signInValues = HashSet<String>()
    private val signInNames = HashSet<String>()

    @Before
    fun setUp() = log.start()

    @After
    fun tearDown() {
        log.stop()
        renderer.close()
    }

    @Test
    fun aRendererThatTakesTheSongAndTheNextOneLeavesNoSecretInTheLog() = bothSignIns {
        renderer.answer = { ok(it) }

        play()

        assertTrue("harness: the song was handed over", "SetAVTransportURI" in actions())
        assertTrue("harness: the next song was handed over", "SetNextAVTransportURI" in actions())
    }

    @Test
    fun aRendererThatRefusesTheSongLeavesNoSecretInTheLog() = bothSignIns {
        for (code in listOf(714, 716)) {
            renderer.answer = { if (action(it) == "SetAVTransportURI") fault(code) else ok(it) }

            play()

            assertTrue("harness: the song was handed over", "SetAVTransportURI" in actions())
        }
        assertTrue("harness: the refusal was logged", log.hasLine("UpnpPlayer", "playback on the renderer stopped"))
    }

    @Test
    fun aRendererThatDoesNotAnswerLeavesNoSecretInTheLog() = bothSignIns {
        renderer.answer = { noAnswer() }

        play()

        assertTrue("harness: the song was sent", "SetAVTransportURI" in actions())
        assertTrue("harness: the failure was logged", log.hasLine("UpnpPlayer", "playback on the renderer stopped"))
    }

    @Test
    fun aRendererThatDoesNotAnswerForTheNextSongLeavesNoSecretInTheLog() = bothSignIns {
        renderer.answer = { if (action(it) == "SetNextAVTransportURI") noAnswer() else ok(it) }

        play()

        assertTrue("harness: the next song was sent", "SetNextAVTransportURI" in actions())
        assertTrue("harness: the failure was logged", log.hasLine("UpnpPlayer", "did not take a next track"))
    }

    // --- playing ---

    /** Plays two songs on the renderer until the app has sent and read everything, then releases the player. */
    private fun play() {
        renderer.requests.clear()
        val control = renderer.url("/control")
        val device = UpnpDevice(
            "uuid:stand-in", "Stand-in", "Example", "Renderer",
            mapOf(UpnpDevice.AV_TRANSPORT to control), control,
        )
        val thread = Executors.newSingleThreadExecutor()
        val player = UpnpPlayer(
            UpnpControlPoint(), device, Looper.getMainLooper(), MoreExecutors.listeningDecorator(thread),
        )
        player.setMediaItems(listOf(song("song-1"), song("song-2")))
        finish(thread)
        // Play only once the song is loaded, so that the requests have one order.
        if (player.playerError == null) {
            player.play()
            finish(thread)
        }
        player.release()
        assertTrue("harness: the player ended", thread.awaitTermination(30, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
        noteSignIn()
    }

    /** What is queued on the player's thread and on the main thread has run, and what that queued in turn. */
    private fun finish(thread: java.util.concurrent.ExecutorService) = repeat(3) {
        thread.submit {}.get(30, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun song(id: String) = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(id)
                .setExtras(Bundle().apply { putString("type", Constants.MEDIA_TYPE_MUSIC) }).build(),
        ).build()

    // --- the stand-in renderer ---

    private fun action(request: RecordedRequest) =
        request.headers["SOAPAction"].orEmpty().substringAfter('#').trim('"')

    private fun actions() = renderer.requests.map { action(it) }

    private fun ok(request: RecordedRequest) = soap(200, "<u:${action(request)}Response/>")

    private fun fault(code: Int) = soap(
        500,
        "<s:Fault><detail><UPnPError><errorCode>$code</errorCode>" +
            "<errorDescription>Refused</errorDescription></UPnPError></detail></s:Fault>",
    )

    private fun soap(status: Int, body: String) = MockResponse.Builder().code(status)
        .addHeader("Content-Type", "text/xml")
        .body("""<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>$body</s:Body></s:Envelope>""")
        .build()

    private fun noAnswer() = MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()

    // --- what must not be there ---

    private fun bothSignIns(scenario: () -> Unit) {
        for (legacy in listOf(false, true)) {
            // As a sign-in from the server list does: a stored token and salt would be used before the password.
            Preferences.setToken(null)
            Preferences.setSalt(null)
            subsonic.signIn(legacy)
            scenario()
        }
        assertEquals("harness: both sign-in modes were used", setOf("t", "s", "p"), signInNames)
        val marks = listOf(
            CapturedLog.value("the user name", user),
            CapturedLog.value("the password", password),
            CapturedLog.value("the encoded password", PasswordEncoding.hex(password).removePrefix("enc:")),
        ) + signInValues.map { CapturedLog.value("a sign-in value", it) } + CapturedLog.MEDIA_ADDRESS
        assertEquals("the device log", emptyList<String>(), log.find(marks))
    }

    /** The sign-in values of the stream addresses the renderer was given. */
    private fun noteSignIn() {
        val sent = renderer.requests.map { it.body.snapshot().utf8() }
            .mapNotNull { Regex("<(?:CurrentURI|NextURI)>([^<]*)</").find(it)?.groupValues?.get(1) }
        assertTrue("harness: a stream address was sent", sent.isNotEmpty())
        for (address in sent) {
            val uri = URI(address.replace("&amp;", "&"))
            assertTrue("harness: it is a stream address", uri.path.endsWith("/rest/stream"))
            for (parameter in uri.rawQuery.split('&')) {
                val (name, value) = parameter.split('=', limit = 2)
                if (name !in listOf("t", "s", "p")) continue
                signInNames += name
                signInValues += value.removePrefix("enc:").removePrefix("enc%3A")
            }
        }
    }

    private fun random() = UUID.randomUUID().toString().replace("-", "").take(16)
}
