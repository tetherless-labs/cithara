package com.gesaracino.cithara.servertest.common

import androidx.media3.common.C
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.media.MediaUrlFactory
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.SeekStrategy
import com.gesaracino.cithara.util.StreamAnswer
import com.gesaracino.cithara.util.StreamSeekPolicy
import okhttp3.ConnectionPool
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * MEDIA-007: on the live server, the seek strategy the app derives from the answer to a plain `stream` request is one
 * the same server then honours. For the original of a FLAC and for its transcode to MP3 at 128 kbps:
 *
 * - [SeekStrategy.BYTES]: a `Range: bytes=N-` request is answered 206 with the matching `Content-Range`;
 * - [SeekStrategy.TIME_OFFSET]: a request with `timeOffset` answers a stream clearly shorter than the plain one, and the
 *   server declares `transcodeOffset`;
 * - [SeekStrategy.NONE]: neither works (Nextcloud Music with ffmpeg: a range answers 416, the offset is ignored and not
 *   declared).
 *
 * The decision is [StreamSeekPolicy.decide] on the answer as the player's data source sees it: the length that `open`
 * returns (the `Content-Length`, else unknown) and the response headers. **It talks to the live server directly**
 * (`sut.baseUrl`, a plain OkHttp client: HTTP/1.1, `Accept-Encoding: identity`, no recording through `LiveRoute`),
 * because the route re-serves every answer with the framing of the mock server and so hides the server's own. It only
 * reads: nothing is created, nothing needs cleaning up. Nothing is printed that carries a credential or an address.
 *
 * The MEDIA-005 fixtures hold the measurements this repeats on the live server of the run, so that the variants the
 * orchestrator runs (Ampache with its transcoder, Nextcloud Music with ffmpeg) are checked as well.
 */
@RunWith(AndroidJUnit4::class)
@SpecRequirement("SUB-MEDIA-004", "OS-MEDIA-001")
class MEDIA007SeekSuite {

    private val sut = ServerUnderTest.current()
    private val subsonic: SubsonicClientRule = sut.newClientRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SkipLedger()).around(subsonic)

    private val http: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    private class Reply(val status: Int, val headers: Headers, val received: Int) {
        val length: Long get() = headers["Content-Length"]?.trim()?.toLongOrNull() ?: C.LENGTH_UNSET.toLong()
    }

    /** Reads the whole answer (the dataset files are small) and keeps the status, the headers and the size. */
    private fun fetch(url: String, range: String?): Reply {
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply { if (range != null) header("Range", range) }.build()
        return try {
            http.newCall(request).execute().use { response ->
                var total = 0
                try {
                    val source = response.body.source()
                    val chunk = ByteArray(16 * 1024)
                    while (total < CAP) {
                        val read = source.read(chunk, 0, chunk.size)
                        if (read < 0) break
                        total += read
                    }
                } catch (e: IOException) {
                    // A reset in the middle: what arrived is what counts.
                }
                Reply(response.code, response.headers, total)
            }
        } catch (e: IOException) {
            Reply(0, Headers.headersOf(), 0)
        }
    }

    private fun songNamed(client: Subsonic, title: String): Child {
        val found = client.searchingClient.search3(title, 20, 0, 0, 0, 0, 0).execute().body()?.subsonicResponse?.searchResult3?.songs.orEmpty().firstOrNull { it.title == title }
        return found ?: SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset song '$title' is not on ${sut.name}: load the dataset (tools/api-compat)")
    }

    private fun declaresTheOffset(client: Subsonic): Boolean {
        val list = client.systemClient.getOpenSubsonicExtensions().execute().body()?.subsonicResponse?.openSubsonicExtensions.orEmpty()
        return list.any { it.name == "transcodeOffset" && it.versions.orEmpty().contains(1) }
    }

    @Test
    @SpecRequirement("SUB-MEDIA-004", "OS-MEDIA-001")
    fun theSeekStrategyOfEveryAnswerIsOneTheServerHonours() {
        val account = sut.assumeAccount(AccountRole.USER)
        val client = subsonic.client(sut.server(account))
        val song = songNamed(client, "Foghorn Overture")
        val declared = declaresTheOffset(client)
        val factory = MediaUrlFactory(client.url, client.params)
        println("MEDIA-007 seek: ${sut.name} declares transcodeOffset: $declared")

        val outcomes = ArrayList<String>()
        for ((format, bitrate) in listOf("raw" to "0", "mp3" to "128")) {
            fun urlOf(offset: Int) = factory.stream(song.id, offset, MediaUrlFactory.Transcoding(bitrate, format))
            val plain = fetch(urlOf(0), null)
            if (plain.status !in 200..299 || plain.received == 0) {
                println("MEDIA-007 seek: ${sut.name} $format/$bitrate: no audio (HTTP ${plain.status}), no seek to choose")
                continue
            }
            val answer = StreamAnswer(plain.length, plain.headers.toMultimap())
            // A container with a length can be sought by bytes; one without cannot: what the extractor says of the stream.
            val strategy = StreamSeekPolicy.decide(answer, extractorSeekable = answer.lengthKnown, local = false, offsetDeclared = declared, hasNetwork = true, offsetIgnored = false)

            val start = maxOf(1, plain.received / 4)
            val ranged = fetch(urlOf(0), "bytes=$start-")
            val rangeWorks = ranged.status == 206 && ranged.headers["Content-Range"].orEmpty().trim().startsWith("bytes $start-")
            val offset = fetch(urlOf(10), null)
            val offsetWorks = offset.status in 200..299 && offset.received > 0 && offset.received < plain.received * 0.97

            println("MEDIA-007 seek: ${sut.name} $format/$bitrate: length ${if (answer.lengthKnown) answer.length.toString() else "unknown"}, ranges ${if (rangeWorks) "honoured" else "HTTP ${ranged.status}"}, offset ${if (offsetWorks) "honoured" else "not honoured"} -> $strategy")
            outcomes += "$format/$bitrate $strategy"
            when (strategy) {
                SeekStrategy.BYTES -> assertTrue("${sut.name} $format/$bitrate: seek by bytes chosen but a range answered HTTP ${ranged.status}", rangeWorks)
                SeekStrategy.TIME_OFFSET -> {
                    assertTrue("${sut.name} $format/$bitrate: seek by timeOffset chosen but the offset answered ${offset.received} of ${plain.received} bytes (HTTP ${offset.status})", offsetWorks)
                    assertTrue("seek by timeOffset needs the extension", declared)
                }
                SeekStrategy.NONE -> {
                    assertTrue("${sut.name} $format/$bitrate: no seek chosen but a range is honoured", !rangeWorks)
                    assertTrue("${sut.name} $format/$bitrate: no seek chosen but the offset is declared and honoured", !(declared && offsetWorks))
                }
            }
        }
        assertTrue("nothing was measured on ${sut.name}", outcomes.isNotEmpty())
        // What a server sends for "raw" is what it answers, not what the install is assumed to be: Ampache with its
        // transcoder sends a chunked MP3 even for raw and honours timeOffset (TIME_OFFSET), the stock install sends the file
        // (BYTES). Each outcome was checked against the same server's range and offset behaviour above.
    }

    private companion object {
        /** The dataset files are far smaller. */
        const val CAP = 64 * 1024 * 1024
    }
}
