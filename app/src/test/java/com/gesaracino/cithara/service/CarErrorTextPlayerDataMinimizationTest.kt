package com.gesaracino.cithara.service

import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.subsonic.media.MediaAnswerException
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.ui.feedback.PlaybackFailureText
import com.gesaracino.cithara.util.PlaybackFailure
import com.gesaracino.cithara.util.PlaybackFailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Data minimization at the MediaSession boundary: for every error path the app translates, what the session
 * exposes to controllers (the translated error's message, extras, cause, and its `toBundle()`, which is what a
 * remote controller and the platform session receive) holds no host, IP address, URL, credential, token or user
 * name, while classification gives the same result as on the raw error. The raw error is untouched (internal).
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class CarErrorTextPlayerDataMinimizationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private companion object {
        const val HOST = "music.example.invalid"
        const val IP = "192.0.2.10"
        const val USER = "alice"
        const val TOKEN = "t0k3nValue"
        const val SALT = "s4ltValue"
        const val PASSWORD = "p4ssw0rdValue"
        const val RENDERER = "Living Room TV"
        const val URL = "https://$HOST:4533/rest/stream.view?id=42&u=$USER&t=$TOKEN&s=$SALT&p=$PASSWORD"
        val SENSITIVE = listOf(HOST, IP, USER, TOKEN, SALT, PASSWORD, RENDERER, "https://", "http://", "/rest/", "stream.view", "u=", "&t=", "&s=", "&p=")
    }

    private class ErrorPlayer(val error: PlaybackException?) : SimpleBasePlayer(Looper.getMainLooper()) {
        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAll(Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_CURRENT_MEDIA_ITEM).build())
            .setPlaylist(listOf(MediaItemData.Builder("a").setMediaItem(MediaItem.Builder().setMediaId("a").build()).build()))
            .setPlaybackState(if (error != null) Player.STATE_IDLE else Player.STATE_READY)
            .setPlayerError(error)
            .build()
    }

    private class Case(val name: String, val error: PlaybackException)

    private fun raw(code: Int, cause: Throwable?, message: String = "Source error: $URL") = PlaybackException(message, cause, code)

    private fun http(status: Int, code: Int = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) =
        raw(code, java.io.IOException("Response code: $status for $URL ($IP)"))

    private fun subsonic(code: Int) =
        raw(PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE, java.io.IOException("Subsonic error $code from $URL as $USER"))

    private fun cases(): List<Case> = buildList {
        for (s in listOf(401, 403, 404, 410, 502, 503, 504)) add(Case("stream http $s", http(s)))
        for (c in listOf(40, 41, 42, 43, 44, 50, 70, 30, 0)) add(Case("subsonic $c", subsonic(c)))
        add(Case("subsonic 70 (MediaAnswerException)", raw(PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE, MediaAnswerException.of(ApiOutcome.NotFound, 70, empty = false))))
        add(Case("network failure", raw(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, java.net.UnknownHostException("Unable to resolve host \"$HOST\": $IP"))))
        add(Case("network timeout", raw(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, java.net.SocketTimeoutException("timeout to $URL"))))
        // a download error: the downloader's IO failure for the song's stream URL
        add(Case("download", raw(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, java.io.IOException("Download failed: $URL"), "Download of $HOST failed")))
        // a Cast error: the Cast player reports a remote error naming the receiver and the stream
        add(Case("cast", raw(PlaybackException.ERROR_CODE_REMOTE_ERROR, null, "Cast load failed for $URL on $RENDERER")))
        // the three UPnP errors, in the shapes of UpnpPlayer's cannotUseTheStream, refused and cannotReachRenderer
        add(Case("upnp cannot use the stream", PlaybackException(
            "$RENDERER could not play the track from $HOST. A renderer fetches the stream from the music server itself",
            java.io.IOException("GET $URL: HTTP 502"), PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)))
        add(Case("upnp refused", PlaybackException("$RENDERER refused the track (UPnP error 701).",
            IllegalStateException("UPnP error 701 at $URL"), PlaybackException.ERROR_CODE_REMOTE_ERROR)))
        add(Case("upnp cannot reach the renderer", PlaybackException("Lost contact with $RENDERER.",
            java.net.ConnectException("connect to $IP failed ($HOST)"), PlaybackException.ERROR_CODE_REMOTE_ERROR)))
        add(Case("unsupported format", raw(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, null)))
        // original extras of an arbitrary kind must not cross either
        add(Case("raw error with extras", object : PlaybackException(
            "Source error $URL", java.io.IOException(URL), ERROR_CODE_IO_UNSPECIFIED,
            Bundle().apply { putString("url", URL); putString("user", USER); putBundle("nested", Bundle().apply { putString("token", TOKEN) }) }, 7L,
        ) {}))
    }

    private fun textFor(error: PlaybackException, online: Boolean) =
        PlaybackFailureText.text(context, PlaybackFailure.reasonOf(error, online), PlaybackFailure.subsonicCodeOf(error))

    private fun strings(bundle: Bundle?, out: MutableList<String> = mutableListOf()): List<String> {
        bundle ?: return out
        for (key in bundle.keySet()) {
            out += key
            when (val v = bundle.get(key)) {
                is String -> out += v
                is Bundle -> strings(v, out)
                is Array<*> -> v.forEach { out += it.toString() }
                is List<*> -> v.forEach { out += it.toString() }
                null -> Unit
                else -> out += v.toString()
            }
        }
        return out
    }

    private fun assertNothingSensitive(name: String, exposed: PlaybackException) {
        val seen = mutableListOf<String>()
        seen += exposed.message.orEmpty()
        seen += strings(exposed.extras)
        exposed.cause?.let { seen += it.javaClass.name; seen += it.message.orEmpty() }
        seen += strings(exposed.toBundle())
        seen += exposed.toBundle().toString()
        for (text in seen) for (value in SENSITIVE) {
            if (text.contains(value, ignoreCase = true)) fail("$name: '$value' found in '$text'")
        }
        assertNull("$name: no cause", exposed.cause)
        // Whatever the original's extras were, only the marker and the two numbers may be there.
        val allowed = setOf("com.gesaracino.cithara.CLASSIFIED", "com.gesaracino.cithara.HTTP_STATUS", "com.gesaracino.cithara.SUBSONIC_CODE")
        assertTrue("$name: extras ${exposed.extras.keySet()}", allowed.containsAll(exposed.extras.keySet()))
        for (key in exposed.extras.keySet()) assertTrue("$name: $key is not a number or flag", exposed.extras.get(key) is Int || exposed.extras.get(key) is Boolean)
    }

    private fun assertSameClassification(name: String, raw: PlaybackException, exposed: PlaybackException) {
        assertEquals(name, raw.errorCode, exposed.errorCode)
        assertEquals(name, raw.timestampMs, exposed.timestampMs)
        assertEquals("$name http", PlaybackFailure.httpStatusOf(raw), PlaybackFailure.httpStatusOf(exposed))
        assertEquals("$name subsonic", PlaybackFailure.subsonicCodeOf(raw), PlaybackFailure.subsonicCodeOf(exposed))
        assertEquals("$name recoverable", PlaybackFailure.isRecoverable(raw), PlaybackFailure.isRecoverable(exposed))
        assertEquals("$name retry code", PlaybackFailure.codeForRetryRules(raw), PlaybackFailure.codeForRetryRules(exposed))
        for (online in listOf(true, false)) {
            assertEquals("$name reason online=$online", PlaybackFailure.reasonOf(raw, online), PlaybackFailure.reasonOf(exposed, online))
        }
    }

    @Test
    fun everyTranslatedPathExposesNothingSensitiveAndClassifiesAsBefore() {
        for (case in cases()) {
            for (online in listOf(true, false)) {
                val exposed = CarErrorTextPlayer(ErrorPlayer(case.error)) { textFor(it, online) }.playerError
                assertNotNull(case.name, exposed)
                exposed!!
                assertEquals(case.name, textFor(case.error, online), exposed.message)
                assertNothingSensitive(case.name, exposed)
                assertSameClassification(case.name, case.error, exposed)
                // what a remote controller rebuilds from the bundle classifies the same too
                val remote = PlaybackException.fromBundle(exposed.toBundle())
                assertNothingSensitive("${case.name} (remote)", remote)
                assertSameClassification("${case.name} (remote)", case.error, remote)
            }
        }
    }

    @Test
    fun aTranslationThatThrowsExposesTheGenericSentenceAndNothingSensitive() {
        for (case in cases()) {
            val generic = PlaybackFailureText.text(context, PlaybackFailureReason.OTHER, null)
            val exposed = CarErrorTextPlayer(ErrorPlayer(case.error), { generic }) { throw IllegalStateException("no text for $URL") }.playerError!!
            assertEquals(case.name, generic, exposed.message)
            assertNothingSensitive(case.name, exposed)
            assertSameClassification(case.name, case.error, exposed)
        }
    }

    @Test
    fun aTranslationAndAFallbackThatBothThrowStillExposeNothingSensitive() {
        for (case in cases()) {
            val exposed = CarErrorTextPlayer(ErrorPlayer(case.error), { throw IllegalStateException(URL) }) { throw IllegalStateException(URL) }.playerError!!
            assertNull(case.name, exposed.message)
            assertNothingSensitive(case.name, exposed)
            assertSameClassification(case.name, case.error, exposed)
        }
    }

    @Test
    fun theRawErrorKeepsItsInternalDiagnostics() {
        val error = http(503)
        val player = ErrorPlayer(error)
        CarErrorTextPlayer(player) { "sentence" }.playerError
        assertTrue(error.message!!.contains(HOST))
        assertTrue(error.cause!!.message!!.contains(IP))
        assertTrue(player.playerError!!.message!!.contains(HOST))
        assertEquals(503, PlaybackFailure.httpStatusOf(error))
    }

    /** SessionNotices carry no extras of their own; the text is the phone's sentence for the given display name. */
    @Test
    fun theSessionNoticesCarryNoSensitiveExtras() {
        val notices = SessionNotices(context)
        val errors = listOf(
            notices.noConnection(), notices.serverNotAnswering("My server"), notices.serverNotAnswering(null, ConnectionStatus.Unreachable(com.gesaracino.cithara.core.network.FailureCause.CONNECT_REFUSED)),
            notices.mixOffline(true, null), notices.mixOffline(false, "My server"), notices.mixBusy(), notices.mixFailed(),
            notices.playbackFailed("Couldn't play this song."), notices.trialEnded(), notices.nothingFound("jazz"), notices.heartNotSaved(),
        )
        for (error in errors) {
            val seen = strings(error.extras) + error.message
            for (text in seen) for (value in SENSITIVE) assertTrue("'$value' in '$text'", !text.contains(value, ignoreCase = true))
            assertTrue(error.extras.isEmpty)
        }
    }
}
