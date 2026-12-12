package com.gesaracino.cithara.util

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.subsonic.Fixture
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.RecordingSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/**
 * MEDIA-007: the seek strategy is decided from the server's answer ([StreamSeekPolicy]).
 *
 * The decision itself is a pure function, tested here on answers built by hand and, as a contract, on the
 * MEDIA-005 measurements (`stream/measure-*.json`, every server and variant): the strategy chosen for what a
 * server really sent must be one the same server's range and offset rows show works.
 */
@RunWith(AndroidJUnit4::class)
class StreamSeekPolicyTest {

    private val unset = C.LENGTH_UNSET.toLong()

    private fun answer(length: Long, vararg headers: Pair<String, String>) =
        StreamAnswer(length, headers.associate { it.first to listOf(it.second) })

    private fun decide(
        answer: StreamAnswer?,
        extractorSeekable: Boolean = true,
        local: Boolean = false,
        offsetDeclared: Boolean = true,
        hasNetwork: Boolean = true,
        offsetIgnored: Boolean = false,
        rangesFailed: Boolean = false,
    ) = StreamSeekPolicy.decide(answer, extractorSeekable, local, offsetDeclared, hasNetwork, offsetIgnored, rangesFailed)

    private val original = answer(240_268, "Accept-Ranges" to "bytes", "Content-Type" to "audio/mpeg")
    private val chunked = answer(unset, "Transfer-Encoding" to "chunked", "Accept-Ranges" to "none", "Content-Type" to "audio/mpeg")

    // ---- a stream with a length and byte ranges is sought by bytes

    @Test
    fun anOriginalWithALengthAndRangesIsSoughtByBytesWhateverTheServerDeclares() {
        assertEquals(SeekStrategy.BYTES, decide(original, offsetDeclared = true))
        assertEquals(SeekStrategy.BYTES, decide(original, offsetDeclared = false))
    }

    @Test
    fun anAnswerWithALengthAndNoAcceptRangesHeaderIsSoughtByBytes() {
        // Nextcloud Music sends no Accept-Ranges for the whole file and honours the range all the same.
        assertEquals(SeekStrategy.BYTES, decide(answer(240_268, "Content-Type" to "audio/mpeg"), offsetDeclared = false))
    }

    @Test
    fun aFinishedTranscodeAnswerWithALengthAndRangesIsSoughtByBytes() {
        // Navidrome and Gonic: the same request again comes from their transcode cache, with a length and ranges.
        assertEquals(SeekStrategy.BYTES, decide(answer(721_385, "Accept-Ranges" to "bytes")))
    }

    @Test
    fun aStreamWithNoAnswerYetIsLeftToTheContainer() {
        assertEquals(SeekStrategy.BYTES, decide(null, extractorSeekable = true))
        assertEquals(SeekStrategy.TIME_OFFSET, decide(null, extractorSeekable = false))
    }

    // ---- otherwise timeOffset, when the server declares it

    @Test
    fun aChunkedTranscodeIsSoughtWithTheTimeOffsetWhenTheServerDeclaresIt() {
        assertEquals(SeekStrategy.TIME_OFFSET, decide(chunked, extractorSeekable = false))
    }

    @Test
    fun aChunkedAnswerIsNotSoughtByBytesEvenIfTheContainerCouldBe() {
        // An MP3 with a table of contents reads as seekable; the server cannot start a stream at a byte.
        assertEquals(SeekStrategy.TIME_OFFSET, decide(chunked, extractorSeekable = true))
        assertEquals(SeekStrategy.NONE, decide(chunked, extractorSeekable = true, offsetDeclared = false))
    }

    @Test
    fun aChunkedTranscodeWithoutTheExtensionCannotBeSought() {
        // Nextcloud Music with ffmpeg: chunked, a range answers 416, transcodeOffset is not declared.
        assertEquals(SeekStrategy.NONE, decide(chunked, extractorSeekable = false, offsetDeclared = false))
    }

    @Test
    fun noTimeOffsetIsMadeWithoutANetwork() {
        assertEquals(SeekStrategy.NONE, decide(chunked, extractorSeekable = false, hasNetwork = false))
    }

    @Test
    fun anOffsetTheServerIgnoredIsNotUsedAgain() {
        assertEquals(SeekStrategy.NONE, decide(chunked, extractorSeekable = false, offsetIgnored = true))
    }

    @Test
    fun aRangeThatWasRefusedIsNotUsed() {
        // HTTP 416 to a range: not seekable by bytes whatever the length said.
        assertEquals(SeekStrategy.NONE, decide(original, rangesFailed = true, offsetDeclared = false))
        assertEquals(SeekStrategy.TIME_OFFSET, decide(original, rangesFailed = true, offsetDeclared = true))
    }

    @Test
    fun aLengthWithRangesDeclinedByTheHeaderPrefersTheOffsetAndElseReadsOn() {
        val declined = answer(240_268, "Accept-Ranges" to "none")
        assertEquals(SeekStrategy.TIME_OFFSET, decide(declined))
        // Without the offset the HTTP source reads on to the position: slow, but it lands where it should.
        assertEquals(SeekStrategy.BYTES, decide(declined, offsetDeclared = false))
    }

    // ---- local data: bytes, with or without a network, never an offset

    @Test
    fun aDownloadedFileIsSoughtByBytesWithOrWithoutANetwork() {
        for (network in listOf(true, false)) {
            assertEquals(SeekStrategy.BYTES, decide(null, local = true, hasNetwork = network))
        }
    }

    @Test
    fun aFileThatCannotBeSoughtGetsNoTimeOffsetEither() {
        assertEquals(SeekStrategy.NONE, decide(null, local = true, extractorSeekable = false, offsetDeclared = true, hasNetwork = true))
    }

    @Test
    fun aStreamHeldWholeByTheCacheIsSoughtByBytesWithOrWithoutANetwork() {
        // A length and no response: the bytes come from the streaming or the download cache.
        val cached = StreamAnswer(721_385, emptyMap())
        assertTrue(cached.servedFromCache)
        for (network in listOf(true, false)) {
            assertEquals(SeekStrategy.BYTES, decide(cached, hasNetwork = network))
        }
    }

    @Test
    fun aCachedStreamThatCannotBeSoughtGetsNoTimeOffsetOnline() {
        assertEquals(SeekStrategy.NONE, decide(StreamAnswer(721_385, emptyMap()), extractorSeekable = false, offsetDeclared = true, hasNetwork = true))
    }

    @Test
    fun anAnswerWithNoLengthIsNotACachedOne() {
        // The cache holds only the start of a stream the server was still making: the server is asked for more.
        assertFalse(StreamAnswer(unset, emptyMap()).servedFromCache)
        assertEquals(SeekStrategy.TIME_OFFSET, decide(StreamAnswer(unset, emptyMap()), extractorSeekable = false))
    }

    @Test
    fun aChunkedStreamTheCacheHoldsWholeIsSoughtByBytesWithOrWithoutANetworkAndTheExtension() {
        // Nextcloud Music with ffmpeg once the song has come in whole: opened again from the cache, it has a length.
        for (network in listOf(true, false)) {
            for (declared in listOf(true, false)) {
                assertEquals(
                    SeekStrategy.BYTES,
                    StreamSeekPolicy.decide(chunked, extractorSeekable = false, local = false, offsetDeclared = declared, hasNetwork = network, offsetIgnored = false, cacheHoldsWhole = true),
                )
            }
        }
        assertEquals(SeekStrategy.NONE, decide(chunked, extractorSeekable = false, offsetDeclared = false))
    }

    // ---- was the offset honoured

    private fun honoured(
        offsetSeconds: Int,
        fullUs: Long = 30_000_000,
        streamUs: Long = C.TIME_UNSET,
        length: Long = unset,
        earlierOffset: Int = 0,
        earlierLength: Long = unset,
    ) = StreamSeekPolicy.offsetHonoured(offsetSeconds, fullUs, streamUs, length, earlierOffset, earlierLength)

    @Test
    fun aStreamThatIsTheRestOfTheSongHonouredTheOffset() {
        assertEquals(true, honoured(18, streamUs = 12_000_000))
    }

    @Test
    fun aStreamAsLongAsTheWholeSongIgnoredTheOffset() {
        assertEquals(false, honoured(18, streamUs = 30_000_000))
    }

    @Test
    fun aLengthThatShrinksByTheOffsetIsHonouredAndOneThatDoesNotIsIgnored() {
        // Navidrome, flac to mp3 at 128 kbps, offset 10 of 30 s: 320980 of 481059 bytes.
        assertEquals(true, honoured(10, length = 320_980, earlierLength = 481_059))
        // Nextcloud Music with ffmpeg: the same size with and without the offset.
        assertEquals(false, honoured(10, length = 480_697, earlierLength = 480_697))
    }

    @Test
    fun anAnswerThatTellsNothingGivesNoVerdict() {
        // A chunked stream has no length and no duration of its own.
        assertNull(honoured(18))
        assertNull(honoured(18, fullUs = C.TIME_UNSET, streamUs = 12_000_000))
    }

    @Test
    fun anOffsetNotLaterThanTheEarlierRequestGivesNoVerdict() {
        assertNull(honoured(0, length = 100, earlierLength = 100))
        assertNull(honoured(5, length = 100, earlierOffset = 5, earlierLength = 100))
    }

    // ---- the probe

    private class FakeSource(var length: Long, var headers: Map<String, List<String>>, var fail: IOException? = null) : DataSource {
        val opened = ArrayList<DataSpec>()
        override fun addTransferListener(transferListener: TransferListener) {}
        override fun open(dataSpec: DataSpec): Long {
            opened += dataSpec
            fail?.let { throw it }
            return length
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = null
        override fun getResponseHeaders() = headers
        override fun close() {}
    }

    private fun spec(address: String, position: Long = 0) = DataSpec.Builder().setUri(Uri.parse(address)).setPosition(position).build()

    @Test
    fun theProbeKeepsTheAnswerToEveryRequestFromTheFirstByteByItsOffset() {
        val answers = StreamAnswers()
        val source = FakeSource(unset, mapOf("Accept-Ranges" to listOf("none")))
        val probe = AnswerProbingDataSource(source, answers)

        probe.open(spec("http://server/rest/stream?id=a&format=mp3"))
        source.length = 320_980
        source.headers = mapOf("Accept-Ranges" to listOf("bytes"))
        probe.open(spec("http://server/rest/stream?timeOffset=10&id=a&format=mp3"))

        val base = answers.plain(0)!!
        assertFalse(base.lengthKnown)
        assertTrue(base.rangesDeclinedByHeader)
        val offset = answers.plain(10)!!
        assertEquals(320_980L, offset.length)
        assertFalse(offset.rangesDeclinedByHeader)
        assertNull(answers.plain(20))
        // The base answer has no length, so the nearest earlier length is the offset request's.
        assertEquals(10 to 320_980L, answers.latestKnownLengthBefore(11))
        assertEquals(10 to 320_980L, answers.latestKnownLengthBefore(20))
        assertNull(answers.latestKnownLengthBefore(10))
    }

    @Test
    fun aRequestFromAByteInTheMiddleIsNotAnAnswerToTheStream() {
        val answers = StreamAnswers()
        val source = FakeSource(500, mapOf("Content-Range" to listOf("bytes 100-599/600")))
        AnswerProbingDataSource(source, answers).open(spec("http://server/rest/stream?id=a", position = 100))

        assertNull(answers.plain(0))
    }

    @Test
    fun anHttp416ToARangedRequestIsRemembered() {
        val answers = StreamAnswers()
        val ranged = spec("http://server/rest/stream?id=a&format=mp3", position = 60_092)
        val refusal = HttpDataSource.InvalidResponseCodeException(416, "Range Not Satisfiable", null, emptyMap(), ranged, ByteArray(0))
        val probe = AnswerProbingDataSource(FakeSource(unset, emptyMap(), fail = refusal), answers)

        val thrown = runCatching { probe.open(ranged) }.exceptionOrNull()

        assertTrue(thrown === refusal)
        assertTrue(answers.rangesFailed(0))
    }

    /** A chunked transcode that answers a range with 416 (nextcloud-music-3.3.1/stream/measure-ffmpeg-flac-mp3-128-range). */
    private class NoRangesSource(private val bytes: ByteArray) : DataSource {
        val opened = ArrayList<Long>()
        private var at = 0
        override fun addTransferListener(transferListener: TransferListener) {}
        override fun open(dataSpec: DataSpec): Long {
            opened += dataSpec.position
            if (dataSpec.position > 0) {
                throw HttpDataSource.InvalidResponseCodeException(416, "Range Not Satisfiable", null, emptyMap(), dataSpec, ByteArray(0))
            }
            at = 0
            return C.LENGTH_UNSET.toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (at >= bytes.size) return C.RESULT_END_OF_INPUT
            val n = minOf(length, bytes.size - at)
            System.arraycopy(bytes, at, buffer, offset, n)
            at += n
            return n
        }
        override fun getUri(): Uri? = null
        override fun getResponseHeaders(): Map<String, List<String>> = mapOf("Transfer-Encoding" to listOf("chunked"))
        override fun close() {}
    }

    private fun readAll(source: DataSource): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(7)
        while (true) {
            val n = source.read(buffer, 0, buffer.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    @Test
    fun aRangeThatAChunkedServerRefusesIsReadOnFromTheStartInsteadOfFailing() {
        val bytes = ByteArray(100) { it.toByte() }
        val answers = StreamAnswers()
        val source = NoRangesSource(bytes)
        val probe = AnswerProbingDataSource(source, answers)
        probe.open(spec("http://server/rest/stream?id=a&format=mp3"))
        probe.close()

        // The extractor asks for byte 44 (what the player did at the start of a song with a saved position).
        val length = probe.open(spec("http://server/rest/stream?id=a&format=mp3", position = 44))

        assertEquals(C.LENGTH_UNSET.toLong(), length)
        assertEquals("from byte 44 on, as asked", bytes.drop(44), readAll(probe).toList())
        assertEquals("the refused range, then the stream from its start", listOf(0L, 44L, 0L), source.opened)
        assertTrue(answers.rangesFailed(0))
        // Remembered: the next range is not tried.
        probe.close()
        probe.open(spec("http://server/rest/stream?id=a&format=mp3", position = 10))
        assertEquals(listOf(0L, 44L, 0L, 0L), source.opened)
        assertEquals(bytes.drop(10), readAll(probe).toList())
    }

    @Test
    fun aBoundedRequestThatHadToBeReadOnStopsAtItsLength() {
        val bytes = ByteArray(100) { it.toByte() }
        val probe = AnswerProbingDataSource(NoRangesSource(bytes), StreamAnswers().also { it.recordRangeFailure(0) })
        val bounded = DataSpec.Builder().setUri(Uri.parse("http://server/rest/stream?id=a")).setPosition(20).setLength(30).build()

        assertEquals(30L, probe.open(bounded))
        assertEquals(bytes.drop(20).take(30), readAll(probe).toList())
    }

    @Test
    fun aFailureOfTheFirstRequestIsNotARangeFailure() {
        val answers = StreamAnswers()
        val first = spec("http://server/rest/stream?id=a")
        val refusal = HttpDataSource.InvalidResponseCodeException(416, "Range Not Satisfiable", null, emptyMap(), first, ByteArray(0))
        runCatching { AnswerProbingDataSource(FakeSource(unset, emptyMap(), fail = refusal), answers).open(first) }

        assertFalse(answers.rangesFailed(0))
    }

    // ---- MEDIA-005's measurements: the strategy chosen for what a server sent works on that server

    private class Measure(val fixture: Fixture, val variant: String, val source: String, val format: String, val bitrate: String, val mode: String) {
        val verdict: String = fixture.metadata.expected.split(" | ").firstOrNull { it.startsWith("verdict: ") }.orEmpty().removePrefix("verdict: ")
        private fun header(name: String) = fixture.response.headers.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }
        val length: Long = header("Content-Length").firstOrNull()?.toLongOrNull()?.takeIf { fixture.response.status == 200 && it > 0 } ?: C.LENGTH_UNSET.toLong()
        val headers: Map<String, List<String>> = fixture.response.headers.groupBy({ it.first }, { it.second })
        val key get() = "${fixture.metadata.server} $variant $source $format $bitrate"
    }

    private fun measurements(): List<Measure> {
        val root = RecordingSwitch.defaultOutputRoot()
        return root.listFiles { f -> f.isDirectory && !f.name.startsWith("loader-test") && !f.name.startsWith("spec-") }.orEmpty().sortedBy { it.name }
            .flatMap { server -> File(server, "stream").listFiles { f -> f.name.startsWith("measure-") && f.name.endsWith(".json") }.orEmpty().sortedBy { it.name } }
            .map { file ->
                val fixture = FixtureLoader.parse(file.readText(), "${FixtureLoader.ROOT}/${file.parentFile.parentFile.name}/stream/${file.name}")
                // measure-<variant>-<source>-<format>-<bitrate>[-repeat|-range|-offset]
                val parts = fixture.metadata.scenario.removePrefix("measure-").split('-')
                Measure(fixture, parts[0], parts[1], parts[2], parts[3], parts.getOrNull(4)?.let { if (it == "repeat") "plain-repeat" else it } ?: "plain")
            }
    }

    private fun declaresTheOffset(server: String): Boolean {
        val file = File(RecordingSwitch.defaultOutputRoot(), "$server/getOpenSubsonicExtensions/handshake.json")
        val fixture = FixtureLoader.parse(file.readText(), "${FixtureLoader.ROOT}/$server/getOpenSubsonicExtensions/handshake.json")
        return Regex("\"name\"\\s*:\\s*\"transcodeOffset\"").containsMatchIn(fixture.response.body.utf8())
    }

    @Test
    fun theStrategyForEveryMeasuredAnswerWorksOnTheServerThatSentIt() {
        val all = measurements()
        assertTrue("no measurement fixtures", all.size > 400)
        val byKey = all.groupBy { it.key }
        val declared = all.map { it.fixture.metadata.server + "-" + it.fixture.metadata.serverVersion }.distinct().associateWith { declaresTheOffset(it) }
        val counts = HashMap<SeekStrategy, Int>()

        for ((key, rows) in byKey) {
            val plain = rows.firstOrNull { it.mode == "plain" } ?: continue
            // A request the server refuses (HTTP 500, an error document) plays nothing: there is no seek to choose.
            if (plain.fixture.response.status != 200 || !plain.verdict.startsWith("audio")) continue
            val range = rows.firstOrNull { it.mode == "range" }
            val offset = rows.firstOrNull { it.mode == "offset" }
            val server = plain.fixture.metadata.server + "-" + plain.fixture.metadata.serverVersion
            // A container with a length can be sought; one without cannot (what the extractor says of the bytes).
            val strategy = decide(StreamAnswer(plain.length, plain.headers), extractorSeekable = plain.length != unset, offsetDeclared = declared.getValue(server))
            counts.merge(strategy, 1, Int::plus)

            when (strategy) {
                SeekStrategy.BYTES -> assertTrue("$key: bytes chosen but the range was not honoured: ${range?.verdict}", range != null && range.fixture.response.status == 206 && range.verdict.startsWith("honoured"))
                SeekStrategy.TIME_OFFSET -> assertTrue("$key: the offset was chosen but the server did not honour it: ${offset?.verdict}", offset != null && offset.verdict.startsWith("honoured"))
                SeekStrategy.NONE -> {
                    // Nothing works on this server: a range is refused or ignored and an offset is not declared or ignored.
                    assertFalse("$key: no seek chosen but the range works", range != null && range.fixture.response.status == 206)
                    assertFalse("$key: no seek chosen but the offset works and is declared", declared.getValue(server) && offset != null && offset.verdict.startsWith("honoured"))
                }
            }
        }

        // All three outcomes occur in the measurements: originals, chunked transcodes, and Nextcloud's.
        assertTrue(counts.toString(), counts.getOrDefault(SeekStrategy.BYTES, 0) > 50)
        assertTrue(counts.toString(), counts.getOrDefault(SeekStrategy.TIME_OFFSET, 0) > 10)
        assertTrue(counts.toString(), counts.getOrDefault(SeekStrategy.NONE, 0) > 0)
    }

    @Test
    fun nextcloudMusicWithFfmpegCannotBeSoughtAndTheOthersCan() {
        val rows = measurements().filter { it.mode == "plain" && it.format == "mp3" && it.source == "flac" }
        val serversThatCannot = HashSet<String>()
        for (row in rows) {
            val server = row.fixture.metadata.server + "-" + row.fixture.metadata.serverVersion
            val strategy = decide(StreamAnswer(row.length, row.headers), extractorSeekable = row.length != unset, offsetDeclared = declaresTheOffset(server))
            if (strategy == SeekStrategy.NONE) serversThatCannot += "${row.fixture.metadata.server} ${row.variant}"
        }
        assertEquals(setOf("nextcloud-music ffmpeg"), serversThatCannot)
    }
}
