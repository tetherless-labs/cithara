@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.common

import android.os.Looper
import android.provider.DocumentsContract
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.offline.Download
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.interfaces.ScanCallback
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.remote.SubsonicLibraryApi
import com.gesaracino.cithara.repository.ActionResult
import com.gesaracino.cithara.repository.PodcastRepository
import com.gesaracino.cithara.repository.RadioRepository
import com.gesaracino.cithara.repository.ScanRepository
import com.gesaracino.cithara.repository.SharingRepository
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.OpenFinding
import com.gesaracino.cithara.servertest.support.RadioOutboxHarness
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.service.DownloadHarness
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.lyrics.ChosenLyrics
import com.gesaracino.cithara.subsonic.lyrics.LyricsChoice
import com.gesaracino.cithara.subsonic.media.FolderDocumentsProvider
import com.gesaracino.cithara.subsonic.media.MediaUrlFactory
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.models.LyricsList
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.Share
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.radio.RadioCapabilities
import com.gesaracino.cithara.library.radio.RadioDeliveryReason
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence
import com.gesaracino.cithara.subsonic.capability.AnswerEvidenceClassifier
import com.gesaracino.cithara.subsonic.capability.CapabilityState
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.library.LibraryWork
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.ExternalAudioReader
import com.gesaracino.cithara.util.FolderDownloads
import com.gesaracino.cithara.util.MappingUtil
import com.gesaracino.cithara.util.MusicUtil
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ConnectionPool
import okhttp3.ExperimentalOkHttpApi
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import retrofit2.Call
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * INTEG-026: the real API client against each live server for lyrics, internet radio, podcasts, shares, scan and the
 * settings that reach the server (inventory areas LYR, RAD, POD, SHR and SET: TC-LYR-01-I to TC-LYR-05-I,
 * TC-RAD-01-I to TC-RAD-08-I, TC-POD-01-I to TC-POD-09-I, TC-SHR-02-I to TC-SHR-07-I, TC-SET-01-I, TC-SET-02-I,
 * TC-SET-03-I, TC-SET-05-I, TC-SET-06-I, TC-SET-07-I). Every request goes through [LiveRoute], so a
 * `-PserverRecord=true` run records it; without the switch it only forwards. Every case names the scenario of what it
 * sends.
 *
 * What is run, by group (the group titles are the comments in the body):
 * - **Lyrics** (LYR-01 to LYR-03, LYR-05; F-25): `getLyricsBySongId` and `getLyrics` on the five songs of the dataset's
 *   lyrics album (embedded, `.lrc`, `.txt`, both, none), read through the production `LyricsChoice`: plain and timed
 *   lines, `start` in milliseconds, the synced variant chosen whichever position the server gives it (Gonic sends the
 *   embedded one first, Nextcloud Music the synced one), the `offset` applied, and "nothing to show" falling back to
 *   `getLyrics`. LYR-05 (auto-download) sends the same two requests as LYR-01 and stores the answer locally, so it adds
 *   no case.
 * - **Unsupported operations** (EXT-002 to EXT-004; F-09): for each operation the matrix says the server lacks, one
 *   request; the server's own shape (HTTP 501, error 70 "view not found", error 0 "Not implemented" or "Requested
 *   action X is not supported") is a failure of that request only, never remembered as "not supported" (ADR-007), so
 *   the production repositories (`SharingRepository`, `PodcastRepository`, `ScanRepository`, `RadioRepository`) send
 *   the next request too. Ampache's `startScan` is a stub (it answers `ok`): that is what is asserted.
 * - **Internet radio** (RAD-01, RAD-03 to RAD-05, RAD-08; F-19, F-24): the list; add, edit and delete of a station
 *   that points at the local Icecast stream, through the production outbox (see the next paragraph) with every
 *   lifecycle stage checked; the home page left out (F-19; on Ampache also the single space SYNC-002 sends for it, on a
 *   create and an update); the last station deleted on the server and the list read again through `RadioRepository`
 *   with its cache (F-24); a station's cover; the production-path write on a server without a radio list (LMS: the create
 *   stays waiting with a server-problem reason, no create request, nothing remembered as not supported); and the local stream itself.
 * - **Podcasts** (POD-01 to POD-09; F-17): the channel list and the newest episodes with their `status`; a channel
 *   added from the local feed (`http://feed/feed.xml?run=it-i026-<random>`, the address the servers have inside the
 *   Docker network), listed, read with its three episodes and deleted; an episode downloaded by the server, streamed
 *   and deleted; and, for Nextcloud Music, which fetches nothing, the stream of an episode (a redirect to the feed).
 * - **A podcast episode saved on the phone** (BS-008-002, BS-000-607, BS-011-010): the app's own "Download", into the
 *   app's storage and into a chosen folder, then playback with the server gone. See F-33 below.
 * - **Shares** (SHR-02 to SHR-07; F-17): a song, an album and a playlist (the case's own) are shared, listed with the
 *   fields Cithara reads (id, url, description, expires, entry), updated (description and expiry in epoch milliseconds)
 *   and deleted.
 * - **Scan and Settings** (SET-01 to SET-03, SET-05 to SET-07; F-05): `getScanStatus` and the start-and-poll sequence
 *   through `ScanRepository` (a missing `count` must not stop the app); the music folders of the library picker; the
 *   order of one background refresh pass; the ids a playlist's entries carry and what a duplicate add does; the `size`
 *   of `getCoverArt`; the rating a song is read back with and `MusicUtil.ratingFilter`.
 *
 * What a server is expected to do comes from `ServerExpectations` (the operations it lacks) and from the dataset files
 * (`spec.yaml`: the lyrics, the playlists, the feed in `aux/`; `expected.yaml`: which side-car lyrics files each server
 * reads). Ids are found by browsing, never typed in. What no file says (which servers an open finding lists) is a
 * private table, with the evidence in the comment.
 *
 * **Radio writes run the production outbox** (`RadioOutboxHarness`, the durable radio outbox). Since the durable outbox, `RadioRepository` only saves a station intent (`PENDING`) and the outbox processor
 * sends it later, so a case cannot assert `OK` from the repository. The harness assembles, per case and over an
 * in-memory database, what `LibraryGraph` assembles (the `server` row of the account with the route's address,
 * `RadioOutbox`, `OutboxProcessor`, the write client, the profile recorded by the production `ServerProfileRefresher`
 * so Ampache's home-page rule is active as in the app) and a `RadioRepository` whose submitter does what
 * `RadioOutboxBridge` does; the case releases delivery with `deliver()` (the app's in-process trigger). Each write is
 * checked at every stage: saved (`PENDING`, one pending row, no request yet), dispatched (exactly one request of the
 * operation, with the parameters and the account's user), answered (confirmed: the row is acknowledged), the server's
 * state read through the raw client (independent of the cache), reconciled (cache, mapping, overlay) and terminal (no
 * row left). A failure names the stage that was not reached and the last stage completed. The cases never pass on
 * `PENDING` alone. The harness never writes the preferences (FU-19); the cases that read the list through the
 * repository (`getInternetRadioStations`) still put the route's own client in the static field of `App`
 * ([useAsActiveClient]), which the client rule of the route restores at the end of the case. The repositories of the
 * other groups that need Room get an in-memory database for the case. No production change. The other cases drive the
 * production clients and the production `LibraryRemoteDataSource`, `LyricsChoice`, `ApiOutcomeClassifier`,
 * `Capabilities` and `MediaUrlFactory` directly.
 *
 * Open findings: F-19 (Ampache: error 0 on a radio station without a home page) has a pair of cases, as INTEG-021 has
 * for F-15: the plain case runs where the server conforms and is skipped as `open finding` where the finding lists the
 * server; the case with `@OpenFinding` runs where the server is affected (it sends the create through the raw client,
 * without SYNC-002's workaround, and asserts that the request reached the server, so it stays an expected failure
 * until REL removes it) and is skipped as `not applicable` elsewhere. F-24
 * (an empty station list has no list key, so a deleted station kept showing from the cache) is fixed by SYNC-002: its
 * case is plain and runs everywhere. F-05 (a scan status without `count`), F-09 (operations sent without knowing whether the server has them)
 * and F-25 (lyrics variants, offset and fallback) are fixed by LIB-001, EXT-002 to EXT-004 and LIB-006, so their cases
 * carry no annotation: a failure there is a regression. F-17 is covered by the fields the cases require of the servers
 * (an episode's `status`, a station's `streamUrl`, a share's link in the answer to `createShare`); the unchecked reads
 * it lists are in dialogs and adapters, and none of the five servers sends a share without `expires` or a line without a
 * `value`, so no case is annotated for it.
 *
 * F-33 (the number after the 32 findings of the first server assessment): an episode saved on the phone is asked for
 * with `download`, not with an operation that Subsonic documents for episodes (`stream`); LMS refuses it (HTTP 400). Its
 * two cases check, each step with its own message: the episode is ready, the download ends saved, the copy is read
 * whole with the server gone and is the feed's file, and last the operation. So a failure at step 5 says that steps 1 to 4
 * held. The copy is read through the player's data source, from both places that play it; no player runs, no sound is heard.
 * Ampache takes no feed on a private address: its two cases need the address of a public feed in the environment
 * variable `CITHARA_IT_PUBLIC_PODCAST_FEED`, and without it they are skipped before any request: open, not passed.
 *
 * Writes: stations (`it-i026-<random>`), podcast channels (feed address `?run=it-i026-<random>`), shares and playlists
 * are made by a case, named uniquely and deleted in `finally`; a song's rating is put back to what it was; the minimum
 * rating preference is put back. `startScan` runs once per server and run, as the administrator, and only where the
 * server has it. No case asserts on a count another suite can change; the album count is compared across the scan only
 * in an exclusive run (`CITHARA_IT_EXCLUSIVE=true`).
 *
 * Every case is run, or skipped with a ledger reason: `unsupported` (the matrix), `not applicable` (the case is about
 * behaviour the server does not have, or a twin of an open-finding pair), `needs configuration` (an account is missing,
 * or the install lacks something the case needs: Ampache's podcast catalogue and `share` preference, image resizing, a
 * server whose own podcast download does not complete, a radio list that another run has filled) or `open finding`.
 *
 * Nothing prints a credential, a request line or an address; `RequestAssertions` messages name parameters only.
 */
@RunWith(AndroidJUnit4::class)
class INTEG026Suite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val expectations get() = sut.expectations

    // ---- helpers ---------------------------------------------------------------------------------------------

    private fun user(): ServerUnderTest.Account = sut.assumeAccount(AccountRole.USER)

    private fun admin(): ServerUnderTest.Account = sut.assumeAccount(AccountRole.ADMIN)

    private val subsonic by lazy { live.client(user()) }

    private val adminClient by lazy { live.client(admin()) }

    private val source by lazy { LibraryRemoteDataSource(SubsonicLibraryApi(subsonic)) }

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, name, expected = expected)
    }

    private fun measure(text: String) = println("INTEG-026 measure: ${sut.name} $text")

    private fun skip(category: SkipCategory, reason: String): Nothing = SkipLedger.skip(category, reason)

    private fun notApplicable(reason: String): Nothing = skip(SkipCategory.NOT_APPLICABLE, reason)

    private fun uniqueName(): String = "it-i026-" + UUID.randomUUID().toString().replace("-", "").take(10)

    /** The answer of a call that must reach the server: HTTP 200 and an envelope. */
    private fun envelopeOf(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse
    }

    /** An envelope whose status is ok. */
    private fun ok(call: Call<ApiResponse>): SubsonicResponse {
        val envelope = envelopeOf(call)
        assertEquals("status (error code ${envelope.error?.code})", ResponseStatus.OK, envelope.status)
        return envelope
    }

    /** What Cithara's classifier makes of the answer to [call]. */
    private fun outcomeOf(call: Call<ApiResponse>): ApiOutcome = ApiOutcomeClassifier.DEFAULT.classify(call.execute())

    /** The shape of an outcome for a printed measure: the class and the code, never the server's message. */
    private fun shapeOf(outcome: ApiOutcome): String = when (outcome) {
        is ApiOutcome.ServerError -> "ServerError(code ${outcome.code})"
        is ApiOutcome.Http -> "Http(${outcome.status})"
        else -> outcome.toString()
    }

    /** The value of a library request, or the case fails with the classified error (never a request). */
    private fun <T> remote(block: suspend (LibraryRemoteDataSource) -> RemoteResult<T>): T =
        when (val result = runBlocking { block(source) }) {
            is RemoteResult.Success -> result.value
            is RemoteResult.Failure -> throw AssertionError("the library request failed: ${result.error.code}")
        }

    private fun drain() {
        live.takeRequests()
    }

    private fun requestsOf(operation: String): List<RecordedRequest> =
        live.takeRequests().filter { it.requestUrl!!.pathSegments.last() == operation }

    /** Cithara's capability record over an in-memory store, for the server of this run. */
    private fun newCapabilities() = OperationCapabilities(ServerProfileStore(FakeSharedPreferences()), { CAPABILITY_SERVER_ID },
        managed = ServerOperations.MANAGED)

    /** Lets the client's threads and the main looper (where Retrofit delivers its answers) run until [condition] holds. */
    private fun waitFor(what: String, seconds: Long = 20, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            if (System.nanoTime() > deadline) throw AssertionError("timed out waiting for $what")
            Thread.sleep(25)
        }
    }

    /**
     * The repositories read the active server from the preferences (`App.getSubsonicClientInstance(false)`), which
     * the route does not write (FU-19). A case that runs a production repository puts the route's own client in the
     * static field of `App` instead: the repository then sends exactly what it would send, through the route. The
     * client rule of the route puts the old value back when the case ends, so nothing outlives the case. No
     * production change, no preference written.
     */
    private fun useAsActiveClient(client: Subsonic) {
        App::class.java.getDeclaredField("subsonic").apply { isAccessible = true }.set(null, client)
    }

    /** Runs [block] with an in-memory database as the app's (the radio list reads the stations of the device from it). */
    private fun <T> withInMemoryDatabase(block: (AppDatabase) -> T): T {
        // Bind LibraryGraph.database (a lazy that keeps its first value for the whole JVM) to the app's own database before it is swapped for a test one that is closed later.
        com.gesaracino.cithara.library.LibraryGraph.database
        val field = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val before = field.get(null)
        val database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        field.set(null, database)
        try {
            return block(database)
        } finally {
            field.set(null, before)
            database.close()
        }
    }

    private val exclusive: Boolean get() = System.getenv("CITHARA_IT_EXCLUSIVE") == "true"

    /** Servers the findings document lists as affected, confirmed on the live servers on 2026-11-25. */
    private fun affectedBy(finding: String): Boolean = sut.name in when (finding) {
        "F-19" -> setOf("ampache") // a radio station without a home page: error 0
        // F-24 (an empty station list has no list key, and the deleted station kept showing) is fixed by SYNC-002: no server is listed
        "F-24" -> emptySet<String>()
        else -> emptySet()
    }

    /** The plain case of a behaviour that a finding lists for some servers: skipped there, the twin runs instead. */
    private fun skipWhereOpen(finding: String, twin: String) {
        if (affectedBy(finding)) {
            skip(SkipCategory.OPEN_FINDING, "${expectations.displayName} is listed by $finding: $twin covers it")
        }
    }

    /** The case with `@OpenFinding`: it runs only where the finding lists the server. */
    private fun runOnlyWhereOpen(finding: String) {
        if (!affectedBy(finding)) notApplicable("$finding does not list ${expectations.displayName}: the plain case covers it")
    }

    // ---- helpers: what the dataset holds (tools/api-compat/dataset/spec.yaml) --------------------------------

    private fun catalogue(): List<AlbumID3> {
        scenario("getAlbumList2", "lookup", "a read that finds a dataset item by its name")
        val albums = ArrayList<AlbumID3>()
        var offset = 0
        while (true) {
            val page = remote { it.getAlbumListPage("alphabeticalByName", PAGE, offset, null) }
            albums += page
            if (page.size < PAGE) return albums
            offset += PAGE
            assertTrue("the catalogue does not end", offset < 10_000)
        }
    }

    private fun albumsNamed(name: String): List<AlbumID3> = catalogue().filter { it.name == name }

    private fun albumWithSongs(id: String): AlbumWithSongsID3 {
        scenario("getAlbum", "lookup", "a read that finds a dataset item by its name")
        return remote { it.getAlbum(id) }
    }

    private fun albumOrSkip(album: String): AlbumID3 =
        albumsNamed(album).firstOrNull()
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset album '$album' is not on ${expectations.displayName}: load the dataset (tools/api-compat)")

    /** The song of the dataset called [title] on the album [album], or the case is skipped: the dataset is not loaded. */
    private fun songNamed(album: String, title: String): Child {
        val albums = albumsNamed(album)
        if (albums.isEmpty()) {
            skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset album '$album' is not on ${expectations.displayName}: load the dataset (tools/api-compat)")
        }
        return albums.flatMap { albumWithSongs(it.id!!).songs.orEmpty() }.firstOrNull { it.title == title }
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset song '$title' is not on ${expectations.displayName}: load the dataset (tools/api-compat)")
    }

    // ==== Lyrics (LYR-01 to LYR-03, LYR-05; F-25) =============================================================

    private val lyricsAlbum = "Words Without Music"

    /**
     * Which side-car files the server reads as a lyrics source (`expected.yaml`: nav-lyrics, gon-lyrics, lms-lyrics,
     * amp-lyrics, nc-lyrics). Every server reads the lyrics embedded in the tags; Ampache reads no side-car file, and
     * Nextcloud Music reads `.lrc` but not `.txt`.
     */
    private val readsLrc: Boolean get() = sut.name != "ampache"

    private val readsTxt: Boolean get() = sut.name != "ampache" && sut.name != "nextcloud"

    /** The lyrics of a dataset song as its own `getLyricsBySongId` answer: one list, possibly none. */
    private fun lyricsListOf(song: Child, scenario: String, expected: String): LyricsList? {
        scenario("getLyricsBySongId", scenario, expected)
        return ok(subsonic.openClient.getLyricsBySongId(song.id!!)).lyricsList
    }

    /** What Cithara shows from the answer: the variant its choice takes (F-25, [LyricsChoice]), or null. */
    private fun shown(list: LyricsList?): ChosenLyrics? = LyricsChoice.choose(list, Locale.ENGLISH)

    /** The plain text of `getLyrics` for the song, as Cithara asks it (artist and title of the song), or null. */
    private fun plainLyricsOf(song: Child, scenario: String, expected: String): List<String>? {
        scenario("getLyrics", scenario, expected)
        val value = ok(subsonic.mediaRetrievalClient.getLyrics(song.artist, song.title)).lyrics?.value
        return value?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
    }

    private fun assertLyricsRequests(song: Child) {
        val sent = live.takeRequests()
        RequestAssertions.of(sent.first { it.requestUrl!!.pathSegments.last() == "getLyricsBySongId" })
            .method("GET").operation("getLyricsBySongId").parameter("id", song.id!!)
        RequestAssertions.of(sent.first { it.requestUrl!!.pathSegments.last() == "getLyrics" })
            .method("GET").operation("getLyrics").parameter("artist", song.artist!!).parameter("title", song.title!!)
    }

    private fun assertLines(label: String, expected: List<String>, shown: ChosenLyrics) {
        assertEquals("$label: the lines Cithara shows", expected, shown.lines.map { it.text }.filter { it.isNotEmpty() })
    }

    /**
     * TC-LYR-01-I, TC-LYR-02-I, TC-LYR-05-I: lyrics embedded in the tags (the dataset's `ly-embedded`, an mp3) are
     * found by `getLyricsBySongId`, shown as plain lines (no `start`), and the same words come back from `getLyrics`
     * with the song's artist and title. Every server reads embedded lyrics. TC-LYR-05-I (auto-download) makes the same
     * two requests as the panel: the cache it fills is local, so nothing else is asked of the server.
     */
    @Test
    @SpecRequirement("OS-LYRICS-001", "OS-LYRICS-002")
    fun embeddedLyricsAreShownAsPlainLinesAndGetLyricsAgrees() {
        sut.assumeExtensionDeclared("songLyrics")
        val song = songNamed(lyricsAlbum, "Embedded Verse")
        drain()
        val list = lyricsListOf(song, "embedded-only", "the embedded lyrics: one variant, plain lines, no start")
        val plain = plainLyricsOf(song, "embedded-only", "the embedded lyrics as plain text, one line per row")

        assertLyricsRequests(song)
        val chosen = shown(list)
        assertNotNull("no lyrics for a song with embedded lyrics", chosen)
        assertFalse("embedded lyrics are not synced", chosen!!.synced)
        assertTrue("an unsynced line has a time", chosen.lines.all { it.startMs == null })
        assertLines("embedded", EMBEDDED, chosen)
        assertEquals("getLyrics", EMBEDDED, plain)
    }

    /**
     * TC-LYR-03-I, OS-LYRICS-002: synced lyrics that exist only in a `.lrc` file (`ly-timed` on a flac) arrive as one
     * synced variant whose lines start at 0, 5500, 11000 and 16500 ms (`start` is in milliseconds, `offset` 0), and
     * `getLyrics` gives the same words without timestamps. Ampache reads no side-car file: the answer has no lyrics.
     */
    @Test
    @SpecRequirement("OS-LYRICS-001", "OS-LYRICS-002")
    fun syncedLyricsFromALrcFileKeepTheirTimes() {
        sut.assumeExtensionDeclared("songLyrics")
        val song = songNamed(lyricsAlbum, "Timed Chorus")
        drain()
        val list = lyricsListOf(song, "lrc-only", "the .lrc lyrics: one synced variant with start in milliseconds")
        val plain = plainLyricsOf(song, "lrc-only", "the .lrc lyrics as plain text without timestamps")

        assertLyricsRequests(song)
        val chosen = shown(list)
        if (!readsLrc) {
            assertNull("${expectations.displayName} reads no side-car file, yet it gave lyrics", chosen)
            assertNull("getLyrics", plain)
            return
        }
        assertNotNull("no lyrics for a song with a .lrc file", chosen)
        assertTrue("a .lrc variant is synced", chosen!!.synced)
        assertEquals("start of each line (ms, offset applied)", listOf(0L, 5500L, 11000L, 16500L), chosen.lines.map { it.startMs })
        assertLines("timed", TIMED, chosen)
        assertEquals("getLyrics gives the words without the timestamps", TIMED, plain)
    }

    /** TC-LYR-02-I: lyrics that exist only in a `.txt` file (`ly-plain` on an mp3): plain lines where the server reads `.txt`. */
    @Test
    @SpecRequirement("OS-LYRICS-001", "OS-LYRICS-002")
    fun plainLyricsFromATxtFileAreShownAsPlainLines() {
        sut.assumeExtensionDeclared("songLyrics")
        val song = songNamed(lyricsAlbum, "Plain Page")
        drain()
        val list = lyricsListOf(song, "txt-only", "the .txt lyrics: one variant, plain lines")
        val plain = plainLyricsOf(song, "txt-only", "the .txt lyrics as plain text")

        assertLyricsRequests(song)
        val chosen = shown(list)
        if (!readsTxt) {
            assertNull("${expectations.displayName} does not read .txt files, yet it gave lyrics", chosen)
            assertNull("getLyrics", plain)
            return
        }
        assertNotNull("no lyrics for a song with a .txt file", chosen)
        assertFalse("a .txt variant is not synced", chosen!!.synced)
        assertLines("plain", PLAIN, chosen)
        assertEquals("getLyrics", PLAIN, plain)
    }

    /**
     * TC-LYR-01-I, OS-LYRICS-001, F-25: a song with embedded lyrics and a `.lrc` file that word it differently
     * (`ly-both`). Where the server reads the file, Cithara shows the synced one (the file's wording), whichever
     * position the server gives it: Gonic sends the embedded variant first, Nextcloud Music sends the synced one first,
     * Navidrome and LMS send only the file's. Where it does not (Ampache) the embedded wording is shown. Every
     * variant's lines keep their order and the offset the server gave is applied to the starts.
     */
    @Test
    @SpecRequirement("OS-LYRICS-001", "OS-LYRICS-002")
    fun whenTwoVariantsExistTheSyncedOneIsShown() {
        sut.assumeExtensionDeclared("songLyrics")
        val song = songNamed(lyricsAlbum, "Both Ways")
        drain()
        val list = lyricsListOf(song, "both-sources", "the .lrc variant and the embedded variant, in the server's order")

        val variants = list?.structuredLyrics.orEmpty()
        measure("getLyricsBySongId 'Both Ways': ${variants.size} variants, synced=${variants.map { it.synced }}")
        assertTrue("a song with embedded lyrics has at least one variant", variants.isNotEmpty())
        val chosen = shown(list)
        assertNotNull(chosen)
        if (readsLrc) {
            assertTrue("the synced variant is the one shown", chosen!!.synced)
            assertLines("sidecar", SIDECAR, chosen)
            assertEquals(listOf(0L, 6000L, 12000L), chosen.lines.map { it.startMs })
        } else {
            assertFalse(chosen!!.synced)
            assertLines("embedded", EMBEDDED_BOTH, chosen)
        }
        for (variant in variants) {
            val offset = variant.offset.toLong()
            val one = LyricsChoice.choose(listOf(variant), Locale.ENGLISH)!!
            if (one.synced) {
                assertEquals("the start of a line is the server's start minus the offset", variant.line!!.map { it.start!!.toLong() - offset }, one.lines.map { it.startMs })
            }
        }
    }

    /**
     * TC-LYR-01-I: a song without lyrics (`Silent Page`): an `ok` answer without a variant for `getLyricsBySongId`,
     * which Cithara reads as "nothing to show" and answers with `getLyrics`, which also has nothing (a missing or empty
     * `lyrics` node or an empty value). The screen keeps whatever it showed.
     */
    @Test
    @SpecRequirement("OS-LYRICS-001", "SUB-RESP-003")
    fun aSongWithoutLyricsHasNothingToShowFromEitherCall() {
        sut.assumeExtensionDeclared("songLyrics")
        val song = songNamed(lyricsAlbum, "Silent Page")
        drain()
        val list = lyricsListOf(song, "none", "an ok answer without a lyrics variant")
        val plain = plainLyricsOf(song, "none", "an ok answer without a lyrics value")

        assertLyricsRequests(song)
        assertNull("lyrics for a song that has none", shown(list))
        assertNull("getLyrics", plain)
    }

    // ==== Unsupported operations (EXT-002, EXT-004; F-09) =====================================================

    private class Op(val name: String, val role: AccountRole, val send: (Subsonic) -> Call<ApiResponse>)

    private val radioOps = listOf(
        Op("getInternetRadioStations", AccountRole.USER) { it.internetRadioClient.getInternetRadioStations() },
        Op("createInternetRadioStation", AccountRole.ADMIN) { it.internetRadioClient.createInternetRadioStation(RADIO_STREAM, "it-i026-unsupported", null) },
        Op("updateInternetRadioStation", AccountRole.ADMIN) { it.internetRadioClient.updateInternetRadioStation(MISSING_ID, RADIO_STREAM, "it-i026-unsupported", null) },
        Op("deleteInternetRadioStation", AccountRole.ADMIN) { it.internetRadioClient.deleteInternetRadioStation(MISSING_ID) },
    )

    private val shareOps = listOf(
        Op("getShares", AccountRole.USER) { it.sharingClient.getShares() },
        Op("createShare", AccountRole.USER) { it.sharingClient.createShare(MISSING_ID, "it-i026-unsupported", null) },
        Op("updateShare", AccountRole.USER) { it.sharingClient.updateShare(MISSING_ID, "it-i026-unsupported", null) },
        Op("deleteShare", AccountRole.USER) { it.sharingClient.deleteShare(MISSING_ID) },
    )

    private val podcastOps = listOf(
        Op("getPodcasts", AccountRole.USER) { it.podcastClient.getPodcasts(false, null) },
        Op("getNewestPodcasts", AccountRole.USER) { it.podcastClient.getNewestPodcasts(20) },
        Op("createPodcastChannel", AccountRole.ADMIN) { it.podcastClient.createPodcastChannel(FEED_URL + "?run=it-i026-unsupported") },
        Op("deletePodcastChannel", AccountRole.ADMIN) { it.podcastClient.deletePodcastChannel(MISSING_ID) },
        Op("deletePodcastEpisode", AccountRole.ADMIN) { it.podcastClient.deletePodcastEpisode(MISSING_ID) },
        Op("downloadPodcastEpisode", AccountRole.ADMIN) { it.podcastClient.downloadPodcastEpisode(MISSING_ID) },
    )

    private val scanOps = listOf(
        Op("startScan", AccountRole.ADMIN) { it.mediaLibraryScanningClient.startScan() },
    )

    /**
     * What the matrix calls a stub: the operation is in the table of the server's operations, and answers `ok` without
     * doing anything, so the answer does not tell that it does nothing (`server-ampache.md` line 205:
     * `startScan` "does not start anything; returns the same `scanStatus` as `getScanStatus`").
     */
    private val stubs: Set<String> get() = if (sut.name == "ampache") setOf("startScan") else emptySet()

    /**
     * One request for each operation of [ops] that the server lacks (the matrix: `ServerExpectations`): the answer, in
     * whatever shape the server gives it, is a failure of that request only. It proves nothing about the server
     * (ADR-007): nothing is remembered, and the operation may be sent again. A stub answers `ok`.
     */
    private fun lackedOperationsAreNeverRecorded(group: String, ops: List<Op>) {
        val lacking = ops.filter { !expectations.supportsOperation(it.name) }
        if (lacking.isEmpty()) notApplicable("${expectations.displayName} implements every $group operation")
        drain()
        val capabilities = newCapabilities()
        for (op in lacking) {
            val client = live.client(sut.assumeAccount(op.role))
            scenario(op.name, "unsupported", "the server's own way of saying it does not have the operation")
            val response = op.send(client).execute()
            val outcome = ApiOutcomeClassifier.DEFAULT.classify(response)
            measure("${op.name} unsupported: ${shapeOf(outcome)}")
            capabilities.record(op.name, AnswerEvidenceClassifier.classify(response))
            if (op.name in stubs) {
                assertEquals("${op.name} is a stub: it answers ok and does nothing", ApiOutcome.Ok, outcome)
            } else {
                assertNotEquals("${op.name}: a failure is not a success", ApiOutcome.Ok, outcome)
                assertEquals("${op.name} after the answer", CapabilityState.UNKNOWN, capabilities.state(op.name))
            }
        }
        for (op in ops) {
            assertTrue("${op.name}: no answer switches an operation off", capabilities.allows(op.name))
        }
        assertEquals("one request for each operation", lacking.size, live.takeRequests().size)
    }

    /**
     * SUB-ERR-003: the radio operations of a server without internet radio (LMS: error 0 "Not implemented"). One request
     * each; the answer is a failure that proves nothing (never `Ok`), and handing it to the production radio decision
     * (`OperationCapabilities` over the radio operations) leaves the operation's state `UNKNOWN`: it is never remembered
     * as not supported, so the next request is sent again. Skipped as `not applicable` where the server has every radio
     * operation.
     */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun aServerWithoutRadioAnswersEveryRadioOperationWithAFailureThatIsNeverRememberedAsNotSupported() {
        val lacking = radioOps.filter { !expectations.supportsOperation(it.name) }
        if (lacking.isEmpty()) notApplicable("${expectations.displayName} implements every radio operation")
        drain()
        val capabilities = OperationCapabilities(ServerProfileStore(FakeSharedPreferences()), { CAPABILITY_SERVER_ID }, managed = RadioCapabilities.OPERATIONS)
        for (op in lacking) {
            val client = live.client(sut.assumeAccount(op.role))
            scenario(op.name, "unsupported", "the server's own way of answering a radio operation it does not have")
            val evidence = AnswerEvidenceClassifier.classify(op.send(client).execute())
            measure("${op.name} on a server without it: ${evidence.javaClass.simpleName}")
            assertNotEquals("${op.name}: a failure is not a success", AnswerEvidence.Ok, evidence)
            capabilities.record(op.name, evidence)
            assertEquals("${op.name} after the answer", CapabilityState.UNKNOWN, capabilities.state(op.name))
        }
        assertEquals("one request for each operation", lacking.size, live.takeRequests().size)
    }

    /** SUB-ERR-003, F-09: the share operations of a server without shares (Gonic: error 70 "view not found"; LMS, Nextcloud Music: error 0). */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun aServerWithoutSharesAnswersNotSupportedOnEveryShareOperation() = lackedOperationsAreNeverRecorded("share", shareOps)

    /** SUB-ERR-003, F-09: the podcast operations a server lacks (Navidrome: HTTP 501 on all of them; Nextcloud Music: error 0 on two). */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun aServerWithoutPodcastsAnswersNotSupportedOnTheMissingPodcastOperations() = lackedOperationsAreNeverRecorded("podcast", podcastOps)

    /** SUB-ERR-003, F-09: `startScan` where the server has no handler (Nextcloud Music) or only a stub (Ampache). */
    @Test
    @SpecRequirement("SUB-ERR-003", "SUB-BROWSE-003")
    fun aServerWithoutScanAnswersNotSupportedOrAnOkThatDoesNothing() = lackedOperationsAreNeverRecorded("scan", scanOps)

    /**
     * The production repositories, over the route, take nothing from such an answer. The share list on Gonic, LMS and
     * Nextcloud Music, the channel list on Navidrome, `startScan` on Nextcloud Music and the radio list are asked twice:
     * both calls reach the server, and nothing is remembered about the operation.
     */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun aRepositoryAsksAgainForAnOperationTheServerLacks() {
        val lacksRadio = !expectations.supportsOperation("getInternetRadioStations")
        val lacksShares = !expectations.supportsOperation("getShares")
        val lacksPodcasts = !expectations.supportsOperation("getPodcasts")
        val lacksScan = !expectations.supportsOperation("startScan") && "startScan" !in stubs
        if (!lacksRadio && !lacksShares && !lacksPodcasts && !lacksScan) {
            notApplicable("${expectations.displayName} implements the radio list, the share list, the podcast list and startScan")
        }
        val capabilities = newCapabilities()
        val client = live.client(sut.assumeAccount(AccountRole.ADMIN))
        useAsActiveClient(client)
        drain()
        withInMemoryDatabase {
            if (lacksRadio) {
                scenario("getInternetRadioStations", "unsupported", "the server's own way of saying it has no radio")
                askRadioTwice()
            }
            if (lacksShares) {
                scenario("getShares", "unsupported", "the server's own way of saying it has no shares")
                askTwice("getShares", capabilities) { done -> SharingRepository(capabilities).getSharesForRefresh { done() } }
            }
            if (lacksPodcasts) {
                scenario("getPodcasts", "unsupported", "the server's own way of saying it has no podcasts")
                askTwice("getPodcasts", capabilities) { done -> PodcastRepository(capabilities).getPodcastChannels { done() } }
            }
            if (lacksScan) {
                scenario("startScan", "unsupported", "the server's own way of saying it cannot scan")
                askTwice("startScan", capabilities) { done ->
                    ScanRepository(capabilities).startScan(object : ScanCallback {
                        override fun onFailed(result: ActionResult) = done()
                        override fun onError(exception: Exception) = done()
                    })
                }
            }
        }
    }

    /**
     * The radio list answered the way a server without radio does is a failure of that request only: it is asked again,
     * so both calls reach the server, and nothing is remembered about the operation.
     */
    private fun askRadioTwice() {
        val radioCapabilities = OperationCapabilities(ServerProfileStore(FakeSharedPreferences()), { CAPABILITY_SERVER_ID },
            managed = RadioCapabilities.OPERATIONS)
        val radio = RadioRepository(radioCapabilities)
        val before = live.requestCount
        radio.getInternetRadioStations()
        waitFor("the first radio list request") { live.requestCount == before + 1 }
        radio.getInternetRadioStations()
        waitFor("the second radio list request") { live.requestCount == before + 2 }
        assertEquals(CapabilityState.UNKNOWN, radioCapabilities.state(RadioCapabilities.LIST))
        measure("getInternetRadioStations: asked twice, nothing remembered")
    }

    /** Runs [ask] twice, each time to its end: the server sees both requests, and nothing is remembered. */
    private fun askTwice(operation: String, capabilities: OperationCapabilities, ask: (done: () -> Unit) -> Unit) {
        val before = live.requestCount
        repeat(2) { call ->
            val ended = AtomicBoolean()
            ask { ended.set(true) }
            waitFor("$operation to be answered") { ended.get() }
            assertEquals("$operation: each call reaches the server", before + call + 1, live.requestCount)
        }
        assertEquals(CapabilityState.UNKNOWN, capabilities.state(operation))
        measure("$operation: asked twice, nothing remembered")
    }

    // ==== Internet radio (RAD-01, RAD-03 to RAD-05, RAD-08; F-19, F-24) =======================================

    private fun stationsOf(client: Subsonic, scenarioName: String = "list"): List<InternetRadioStation> {
        scenario("getInternetRadioStations", scenarioName, "the stations of the server: id, name, streamUrl, homePageUrl")
        return ok(client.internetRadioClient.getInternetRadioStations()).internetRadioStations?.internetRadioStations.orEmpty()
    }

    /**
     * The production delivery path of a radio write over this case's route, database and server (see
     * [RadioOutboxHarness]): a write is saved by the repository (`PENDING`), delivered by the production outbox
     * processor when the case says so, and checked at every lifecycle stage. Close it with `use`.
     */
    private fun radioHarness(): RadioOutboxHarness = RadioOutboxHarness.open(live, admin())

    /** Delivers the saved [write] and checks the stages DISPATCHED and ANSWERED (the server read, RECONCILED and TERMINAL follow in the case). */
    private fun RadioOutboxHarness.dispatched(write: RadioOutboxHarness.StationWrite, params: Map<String, String>, absent: Set<String> = emptySet()) {
        deliver()
        assertDispatched(write, params, absent)
        awaitAnswered(write)
    }

    /** Removes the stations this case made (their names start with [prefix]); a failure is printed, not thrown over the case's own. */
    private fun deleteStationsNamed(client: Subsonic, prefix: String, cleanupScenario: String = "cleanup") {
        try {
            for (station in stationsOf(client, cleanupScenario).filter { it.name.orEmpty().startsWith(prefix) }) {
                scenario("deleteInternetRadioStation", cleanupScenario, "removes the station this case made")
                envelopeOf(client.internetRadioClient.deleteInternetRadioStation(station.id!!))
            }
        } catch (e: Exception) {
            measure("cleanup of the stations named $prefix failed: ${e.javaClass.simpleName}")
        }
    }

    /** TC-RAD-01-I: every user reads the station list; a station has an id, a name and a stream address. */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-RESP-002", "SUB-RESP-003")
    fun theStationListIsReadWithItsFields() {
        sut.assumeOperationSupported("getInternetRadioStations")
        drain()
        val stations = stationsOf(subsonic)

        RequestAssertions.of(live.takeRequests().single()).method("GET").operation("getInternetRadioStations").lacksParameters("id")
        measure("getInternetRadioStations: ${stations.size} stations")
        for (station in stations) {
            assertFalse("a station has no id", station.id.isNullOrBlank())
            assertFalse("a station has no name", station.name.isNullOrBlank())
            assertFalse("a station has no streamUrl", station.streamUrl.isNullOrBlank())
        }
    }

    /**
     * TC-RAD-03-I, TC-RAD-04-I, TC-RAD-05-I, TC-RAD-01-I: a station pointing at the local radio stream (the `aux` Icecast
     * mount, which a client plays itself) is added through the production repository, listed with the fields Cithara
     * reads, edited (a new name) and deleted; each step is read back. Named `it-i026-<random>` and deleted in `finally`.
     * Radio writes need the administrator on Navidrome, Gonic and Ampache (level 75); Nextcloud Music keeps stations per
     * user. The list is read by the account that wrote.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-RESP-002")
    fun aStationIsAddedListedEditedAndDeleted() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val client = adminClient
        val name = uniqueName()
        drain()
        radioHarness().use { h ->
            try {
                scenario("createInternetRadioStation", "with-homepage", "adds a station with name, stream address and home page")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.dispatched(created, mapOf("name" to name, "streamUrl" to RADIO_STREAM, "homepageUrl" to RADIO_HOME))

                val station = h.atStage(RadioOutboxHarness.Stage.SERVER_STATE, created) {
                    val found = stationsOf(client).firstOrNull { it.name == name }
                    assertNotNull("the station is not in the list after the create", found)
                    assertFalse("the station has no id", found!!.id.isNullOrBlank())
                    assertEquals("streamUrl", RADIO_STREAM, found.streamUrl)
                    assertEquals("homePageUrl", RADIO_HOME, found.homePageUrl)
                    found
                }
                measure("station fields: coverArt ${if (station.coverArt.isNullOrBlank()) "absent" else "sent"}")
                h.assertReconciled(created, station.id!!, RadioOutboxHarness.Station(name, RADIO_STREAM, RADIO_HOME))
                h.assertTerminal(created)

                val renamed = name + "-b"
                scenario("updateInternetRadioStation", "rename", "changes the name of the station")
                val updated = h.updateStation(station.id!!, renamed, RADIO_STREAM, RADIO_HOME)
                h.dispatched(updated, mapOf("id" to station.id!!, "name" to renamed, "streamUrl" to RADIO_STREAM))
                h.atStage(RadioOutboxHarness.Stage.SERVER_STATE, updated) {
                    val after = stationsOf(client)
                    assertTrue("the new name is not in the list", after.any { it.name == renamed && it.id == station.id })
                    val renamedStation = after.first { it.name == renamed && it.id == station.id }
                    assertEquals("streamUrl", RADIO_STREAM, renamedStation.streamUrl)
                    assertEquals("homePageUrl", RADIO_HOME, renamedStation.homePageUrl)
                    assertFalse("the old name is still in the list", after.any { it.name == name })
                }
                h.assertReconciled(updated, station.id!!, RadioOutboxHarness.Station(renamed, RADIO_STREAM, RADIO_HOME))
                h.assertTerminal(updated)

                scenario("deleteInternetRadioStation", "delete", "removes the station")
                val deleted = h.deleteStation(station.id!!)
                h.dispatched(deleted, mapOf("id" to station.id!!))
                h.atStage(RadioOutboxHarness.Stage.SERVER_STATE, deleted) {
                    assertFalse("the station is still in the list after the delete", stationsOf(client).any { it.id == station.id })
                }
                h.assertReconciled(deleted, station.id!!, null)
                h.assertTerminal(deleted)
            } finally {
                deleteStationsNamed(client, name)
            }
        }
    }

    /**
     * SUB-RADIO-001, F-19: the home page is optional in the specification and in Cithara's form (it is sent only when
     * the field is filled). A station with only a name and a stream address is added and edited. Skipped where the finding
     * lists the server; [aStationWithoutAHomePageIsRefusedByAmpache] covers it there.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aStationWithoutAHomePageIsAddedAndEdited() {
        sut.assumeOperationSupported("createInternetRadioStation")
        skipWhereOpen("F-19", "aStationWithoutAHomePageIsRefusedByAmpache")
        stationWithoutHomePage()
    }

    /**
     * F-19 on Ampache: error 0 on a create without `homepageUrl` (`H/InternetRadio:66`, a type error). It documents the
     * server's own behaviour, without Cithara's workaround (SYNC-002, which the outbox applies), so the create goes
     * through the raw client: the request must reach the server (HTTP 200 and an envelope) and the only thing that can
     * fail the case is the server's answer. When the server changes this passes.
     */
    @Test
    @OpenFinding("F-19")
    @SpecRequirement("SUB-RADIO-001")
    fun aStationWithoutAHomePageIsRefusedByAmpache() {
        sut.assumeOperationSupported("createInternetRadioStation")
        runOnlyWhereOpen("F-19")
        val client = adminClient
        val name = uniqueName()
        drain()
        try {
            scenario("createInternetRadioStation", "without-homepage", "adds a station with only a name and a stream address")
            val envelope = envelopeOf(client.internetRadioClient.createInternetRadioStation(RADIO_STREAM, name, null))
            RequestAssertions.of(requestsOf("createInternetRadioStation").single()).method("GET").operation("createInternetRadioStation")
                .parameter("name", name).parameter("streamUrl", RADIO_STREAM).lacksParameters("homepageUrl")
            measure("createInternetRadioStation without homepageUrl, raw client: ${envelope.status}")
            assertEquals("the create without a home page (error code ${envelope.error?.code})", ResponseStatus.OK, envelope.status)
        } finally {
            deleteStationsNamed(client, name)
        }
    }

    private fun stationWithoutHomePage() {
        val client = adminClient
        val name = uniqueName()
        drain()
        radioHarness().use { h ->
            try {
                scenario("createInternetRadioStation", "without-homepage", "adds a station with only a name and a stream address")
                val created = h.createStation(name, RADIO_STREAM, null)
                h.dispatched(created, mapOf("name" to name, "streamUrl" to RADIO_STREAM), absent = setOf("homepageUrl"))
                val station = h.atStage(RadioOutboxHarness.Stage.SERVER_STATE, created) {
                    val found = stationsOf(client).firstOrNull { it.name == name }
                    assertNotNull("the station is not in the list after the create", found)
                    assertFalse("the station has no id", found!!.id.isNullOrBlank())
                    assertEquals("streamUrl", RADIO_STREAM, found.streamUrl)
                    assertTrue("the station has a home page although none was given", found.homePageUrl.isNullOrBlank())
                    found
                }
                h.assertReconciled(created, station.id!!, RadioOutboxHarness.Station(name, RADIO_STREAM, null))
                h.assertTerminal(created)

                scenario("updateInternetRadioStation", "without-homepage", "changes the name of a station, with no home page sent")
                val updated = h.updateStation(station.id!!, name + "-b", RADIO_STREAM, null)
                h.dispatched(updated, mapOf("id" to station.id!!, "name" to name + "-b", "streamUrl" to RADIO_STREAM), absent = setOf("homepageUrl"))
                h.atStage(RadioOutboxHarness.Stage.SERVER_STATE, updated) {
                    val read = stationsOf(client).filter { it.id == station.id }
                    assertEquals("stations with the station's id after the update", 1, read.size)
                    assertEquals("the update did not change the name", name + "-b", read.single().name)
                    assertEquals("streamUrl", RADIO_STREAM, read.single().streamUrl)
                    assertTrue("the station has a home page although none was given", read.single().homePageUrl.isNullOrBlank())
                }
                h.assertReconciled(updated, station.id!!, RadioOutboxHarness.Station(name + "-b", RADIO_STREAM, null))
                h.assertTerminal(updated)
            } finally {
                deleteStationsNamed(client, name)
            }
        }
    }

    /**
     * SYNC-002 (F-19): where the Ampache rule is active, the outbox sends a single space for a missing home page, on a
     * create and on an update. The rule is applied by `RadioOutbox.perform` from the profile the production refresher
     * recorded for the server (the harness runs it), exactly as in the app. The create is confirmed by the recorded
     * `quirk-blank-homepage` fixture (LIB-004); this case checks the update, which LIB-004 did not run:
     * `updateInternetRadioStation/space-homepage` records what Ampache answers to an update whose home page is a space,
     * and the list read back shows what it stored. The station is the case's own (`it-s002-<random>`), deleted in `finally`.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aStationIsCreatedAndUpdatedWithoutAHomePageWhereTheServerNeedsOne() {
        sut.assumeOperationSupported("createInternetRadioStation")
        if (!affectedBy("F-19")) notApplicable("only Ampache has the rule that a home page is sent with every write")
        val client = adminClient
        val name = "it-s002-" + UUID.randomUUID().toString().replace("-", "").take(10)
        drain()
        radioHarness().use { h ->
            try {
                h.checkAt(RadioOutboxHarness.Stage.SAVED) {
                    assertEquals("the profile the refresher recorded is the server's", sut.name, h.profile().type?.lowercase())
                }
                scenario("createInternetRadioStation", "space-homepage", "adds a station with no home page: the outbox sends a single space")
                val created = h.createStation(name, RADIO_STREAM, null)
                h.dispatched(created, mapOf("name" to name, "streamUrl" to RADIO_STREAM, "homepageUrl" to " "))

                val station = h.atStage(RadioOutboxHarness.Stage.SERVER_STATE, created) {
                    val found = stationsOf(client, "space-homepage-after-create").firstOrNull { it.name == name }
                    assertNotNull("the station is not in the list after the create", found)
                    measure("home page read back after the create: ${if (found!!.homePageUrl == null) "absent" else if (found.homePageUrl!!.isEmpty()) "empty" else if (found.homePageUrl!!.isBlank()) "blank" else "a value"}")
                    assertEquals("streamUrl", RADIO_STREAM, found.streamUrl)
                    assertTrue("a home page that is a space reads back blank after the create", found.homePageUrl.isNullOrBlank())
                    found
                }
                h.assertReconciled(created, station.id!!, RadioOutboxHarness.Station(name, RADIO_STREAM, null))
                h.assertTerminal(created)

                scenario("updateInternetRadioStation", "space-homepage", "renames the station with no home page: the outbox sends a single space")
                val updated = h.updateStation(station.id!!, name + "-b", RADIO_STREAM, null)
                h.dispatched(updated, mapOf("id" to station.id!!, "name" to name + "-b", "streamUrl" to RADIO_STREAM, "homepageUrl" to " "))
                val renamed = h.atStage(RadioOutboxHarness.Stage.SERVER_STATE, updated) {
                    val read = stationsOf(client, "space-homepage-after-update").firstOrNull { it.id == station.id }
                    assertEquals("the update changed the name", name + "-b", read?.name)
                    assertEquals("streamUrl", RADIO_STREAM, read?.streamUrl)
                    measure("home page read back after the update: ${if (read?.homePageUrl == null) "absent" else if (read.homePageUrl!!.isEmpty()) "empty" else if (read.homePageUrl!!.isBlank()) "blank" else "a value"}")
                    assertTrue("a home page that is a space reads back blank", read?.homePageUrl.isNullOrBlank())
                    read
                }
                h.assertReconciled(updated, renamed!!.id!!, RadioOutboxHarness.Station(name + "-b", RADIO_STREAM, null))
                h.assertTerminal(updated)
            } finally {
                deleteStationsNamed(client, name, "space-homepage-cleanup")
            }
        }
    }

    /**
     * F-24, fixed by SYNC-002: the last station of a server is deleted, and Cithara's radio list, read again, is empty.
     * The case adds a station, reads the list through `RadioRepository` (which fills its cache), deletes the station on
     * the server, and reads the list again: an ok answer without a station (Navidrome, Gonic and Ampache send it
     * without a list, Nextcloud Music with an empty array) is the server's empty list, so the repository shows nothing
     * and its cached stations are gone. It needs a server with no other station; another run's station would make the
     * case meaningless, so it is skipped then. It runs on every server that has the operation; a failure is a regression.
     * (It replaces the twin `aDeletedLastStationStillShowsFromTheCache`, which covered the open finding.)
     */
    @Test
    @SpecRequirement("SUB-RADIO-002", "SUB-RESP-003")
    fun aDeletedLastStationLeavesTheRadioList() {
        sut.assumeOperationSupported("createInternetRadioStation")
        lastStationDeleted()
    }

    private fun lastStationDeleted() {
        val client = adminClient
        val name = uniqueName()
        drain()
        radioHarness().use { h ->
            val database = h.db
            try {
                val others = stationsOf(client, "precondition")
                if (others.isNotEmpty()) {
                    skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.displayName} has ${others.size} radio station(s) of another run: the case needs a server with none")
                }
                scenario("createInternetRadioStation", "last-station", "adds the only station of the server")
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.dispatched(created, mapOf("name" to name, "streamUrl" to RADIO_STREAM, "homepageUrl" to RADIO_HOME))
                val id = h.atStage(RadioOutboxHarness.Stage.SERVER_STATE, created) {
                    stationsOf(client, "lookup").first { it.name == name }.id!!
                }
                h.assertReconciled(created, id, RadioOutboxHarness.Station(name, RADIO_STREAM, RADIO_HOME))
                h.assertTerminal(created)

                h.checkAt(RadioOutboxHarness.Stage.RECONCILED, created) {
                    // The list as a screen reads it: through the repository of the case's server, which fills its cache.
                    useAsActiveClient(client)
                    scenario("getInternetRadioStations", "with-one-station", "the list holds the one station")
                    val first = h.repository.getInternetRadioStations()
                    waitFor("the station in the list") { first.value.orEmpty().any { it.name == name } }
                    waitFor("the station in the cache") { database.internetRadioStationDao().getAll(h.serverId).any { it.name == name } }

                    // The station is removed on the server by someone else (not through the outbox): F-24's scenario.
                    scenario("deleteInternetRadioStation", "last-station", "removes the only station of the server")
                    envelopeOf(client.internetRadioClient.deleteInternetRadioStation(id))

                    useAsActiveClient(client)
                    scenario("getInternetRadioStations", "after-delete", "an ok answer with no station, usually without a list key")
                    val wire = ok(client.internetRadioClient.getInternetRadioStations()).internetRadioStations
                    measure("empty station list on the wire: ${if (wire == null) "no internetRadioStations node" else if (wire.internetRadioStations == null) "a node without a list" else "an empty list"}")
                    useAsActiveClient(client)
                    val second = h.repository.getInternetRadioStations()
                    // The answer is read at once; what the repository does with it follows within moments.
                    val reappeared = AtomicReference(false)
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                    while (System.nanoTime() < deadline && !reappeared.get()) {
                        shadowOf(Looper.getMainLooper()).idle()
                        if (second.value.orEmpty().any { it.name == name }) reappeared.set(true)
                        Thread.sleep(25)
                    }
                    measure("radio list after the delete of the last station: ${if (reappeared.get()) "the deleted station is still shown" else "the deleted station is gone"}")
                    assertFalse("the station the server no longer lists is still shown", reappeared.get())
                    // The fixed behaviour: the repository's list for the server is empty and its cached stations are gone.
                    waitFor("the cache of the server to be emptied", seconds = 5) { database.internetRadioStationDao().getAll(h.serverId).none { it.name == name } }
                    assertTrue("the list is not empty after the last station was deleted", second.value.orEmpty().isEmpty())
                }
            } finally {
                deleteStationsNamed(client, name)
            }
        }
    }

    /**
     * TC-RAD-08-I: a station's cover. Cithara asks `getCoverArt` with the station's `coverArt` when the server sends one
     * (an id), and downloads it when it is an http(s) address. The case reads the fields of a station it adds; where
     * `coverArt` is sent as an id, the image must be served (Ampache hands out `li-` values that `getCoverArt` does not
     * accept, `server-ampache.md` line 277, so what it answers is measured and printed).
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-MEDIA-003")
    fun aStationsCoverArtIsServedWhenTheServerSendsOne() {
        sut.assumeOperationSupported("createInternetRadioStation")
        val client = adminClient
        val name = uniqueName()
        drain()
        radioHarness().use { h ->
            try {
                val created = h.createStation(name, RADIO_STREAM, RADIO_HOME)
                h.dispatched(created, mapOf("name" to name, "streamUrl" to RADIO_STREAM, "homepageUrl" to RADIO_HOME))
                val station = h.atStage(RadioOutboxHarness.Stage.SERVER_STATE, created) { stationsOf(client).first { it.name == name } }
                h.assertReconciled(created, station.id!!, RadioOutboxHarness.Station(name, RADIO_STREAM, RADIO_HOME))
                h.assertTerminal(created)
                val cover = station.coverArt
                if (cover.isNullOrBlank() || cover.startsWith("http")) {
                    measure("coverArt of a new station: ${if (cover.isNullOrBlank()) "none" else "an address"}")
                    notApplicable("${expectations.displayName} sends no cover id for a station without an uploaded image")
                }
                scenario("getCoverArt", "radio-station", "the cover of a station, or a refusal")
                h.checkAt(RadioOutboxHarness.Stage.TERMINAL, created) {
                    val fetched = fetch(MediaUrlFactory(client.url, client.params).cover(cover, 160))
                    measure("getCoverArt of a station's coverArt: HTTP ${fetched.status}, ${fetched.contentType}")
                    assertTrue("the station's cover is not served (HTTP ${fetched.status}, ${fetched.contentType})",
                        fetched.status in 200..299 && fetched.contentType.orEmpty().startsWith("image/"))
                }
            } finally {
                deleteStationsNamed(client, name)
            }
        }
    }

    /**
     * A write on a server that has no radio list, through the production path (LMS answers error 0 "Not implemented" to
     * every radio operation, which proves nothing about the server: it is a failure of that request only).
     *
     * 1. A create saved through the repository (`PENDING`) is delivered: the list read before it fails, so the row ends
     *    `retry` with the server-problem reason (never `refused`) and no create request is sent, also by a second pass
     *    with the clock past the backoff. Nothing is stored in the profile's `unsupportedOperations` and the radio
     *    list's state is not `NOT_SUPPORTED`.
     * 2. After the list has been read through the production `RadioRepository`, a second create is still queued
     *    (`PENDING`, a fresh row), not refused when it is saved, and still no create request is sent.
     *
     * Skipped where the matrix says the server has a radio list.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-ERR-003")
    fun aStationWrittenOnAServerWithoutTheRadioListWaitsWithAServerProblemWithoutAnyCreateRequest() {
        if (expectations.supportsOperation("getInternetRadioStations")) {
            notApplicable("${expectations.displayName} has a radio list: the write cases cover it")
        }
        val client = adminClient
        val name = uniqueName()
        drain()
        radioHarness().use { h ->
            // Step 1: the list read fails, the create waits.
            scenario("getInternetRadioStations", "unsupported", "the server's own way of answering a radio list it does not have")
            val write = h.createStation(name, RADIO_STREAM, RADIO_HOME)
            h.deliverAndAwait()
            h.awaitState(write, "retry", seconds = 10)
            h.clock.advance(OutboxProcessor.backoffMillis(6) + 1_000)
            h.deliverAndAwait()
            h.awaitState(write, "retry", seconds = 10)
            h.drain()
            h.checkAt(RadioOutboxHarness.Stage.ANSWERED, write) {
                assertEquals("the reason the waiting row keeps", RadioDeliveryReason.SERVER_PROBLEM, h.reasonOf(write))
                assertTrue("a create request was sent to a server without a radio list", h.writeRequests("createInternetRadioStation").isEmpty())
                assertTrue("the profile holds a record of an unsupported operation: ${h.profile().unsupportedOperations.keys}", h.profile().unsupportedOperations.isEmpty())
                assertNotEquals("the radio list is remembered as not supported", CapabilityState.NOT_SUPPORTED, h.listState())
            }
            measure("a create on a server without a radio list: retry with a server problem, no create request, nothing recorded")

            // Step 2: a list read through the repository changes nothing: a second create is queued, not refused.
            useAsActiveClient(client)
            val listsBefore = h.operationsSeen().count { it == "getInternetRadioStations" }
            h.repository.getInternetRadioStations()
            h.checkAt(RadioOutboxHarness.Stage.SAVED) {
                waitFor("the repository's radio list request") { h.drain(); h.operationsSeen().count { it == "getInternetRadioStations" } > listsBefore }
            }
            val attempt = h.tryCreateStation(name + "-2", RADIO_STREAM, RADIO_HOME)
            measure("a create after the radio list was read through the repository: the repository says ${attempt.kind}")
            h.checkAt(RadioOutboxHarness.Stage.SAVED, attempt.write) {
                assertEquals("a create on a server whose radio list failed", RadioRepository.WriteResult.Kind.PENDING, attempt.kind)
                assertNotNull("the second change was not saved", attempt.write)
                assertEquals("rows after the second save", 2, h.radioRows().size)
                assertTrue("the profile holds a record of an unsupported operation", h.profile().unsupportedOperations.isEmpty())
            }
            h.drain()
            h.checkAt(RadioOutboxHarness.Stage.SAVED) {
                assertTrue("a create request was sent to a server without a radio list", h.writeRequests("createInternetRadioStation").isEmpty())
            }
        }
    }

    /**
     * TC-RAD-02-E support: the stream the stations point at answers audio from the host, so the end-to-end suite can play
     * it. Skipped as `needs configuration` when the `aux` services are not up.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun theLocalRadioStreamAnswersAudio() {
        val answer = try {
            fetch(RADIO_STREAM, limit = 4096)
        } catch (e: java.io.IOException) {
            skip(SkipCategory.NEEDS_CONFIGURATION, "the aux radio stream is not up: tools/api-compat/up.sh aux")
        }
        assertEquals("HTTP status of the stream", 200, answer.status)
        assertTrue("content type ${answer.contentType}", answer.contentType.orEmpty().contains("ogg"))
    }

    // ==== Podcasts (POD-01 to POD-09; F-17) ====================================================================

    private fun channelsOf(client: Subsonic, includeEpisodes: Boolean = false, id: String? = null, scenarioName: String = "list"): List<PodcastChannel> {
        scenario("getPodcasts", scenarioName, "the channels of the server, with their episodes when asked")
        return ok(client.podcastClient.getPodcasts(includeEpisodes, id)).podcasts?.channels.orEmpty()
    }

    private fun episodesOf(client: Subsonic, channelId: String, scenarioName: String = "channel-page"): List<PodcastEpisode> =
        channelsOf(client, includeEpisodes = true, id = channelId, scenarioName = scenarioName).let { page ->
            // With an id the answer is that channel; a server that echoes the id differently still answers one channel.
            (page.firstOrNull { it.id == channelId } ?: page.firstOrNull())?.episodes.orEmpty()
        }

    /** Polls every half second until [condition] holds or [seconds] pass; no main looper is involved. */
    private fun poll(what: String, seconds: Long, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (!condition()) {
            if (System.nanoTime() > deadline) throw AssertionError("timed out waiting for $what")
            Thread.sleep(500)
        }
    }

    /**
     * Subscribes the administrator to the local feed under an address no other run uses (`?run=it-i026-<random>`: the
     * feed server ignores the query), waits until the server lists the channel, runs [block] and always deletes the
     * channel. The server fetches the feed itself, at the address it has inside the Docker network (`aux/README.md`).
     * A server that shows the channel's own address finds the channel by it; LMS shows the feed's web site address
     * instead (`server-lms.md` line 204), so the channel is the one new channel with the feed's title. With
     * [publicFeed] that address is subscribed as it is, and the channel is the one new channel.
     */
    private fun <T> withChannel(publicFeed: String? = null, block: (PodcastChannel, String) -> T): T {
        sut.assumeOperationSupported("createPodcastChannel")
        val client = adminClient
        val feed = publicFeed ?: "$FEED_URL?run=${uniqueName()}"
        val before = channelsOf(client, scenarioName = "precondition").mapNotNull { it.id }.toSet()
        var channelId: String? = null
        try {
            scenario("createPodcastChannel", "local-feed", "subscribes to the local feed; the server fetches it before it answers or soon after")
            val created = envelopeOf(client.podcastClient.createPodcastChannel(feed))
            measure("createPodcastChannel: status ${created.status}${created.error?.code?.let { ", error code $it" } ?: ""}")
            if (created.status != ResponseStatus.OK && created.error?.code in setOf(50, 70)) {
                // Ampache answers 70 when it has no podcast catalogue, 50 when the account's level is too low.
                skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.displayName} refuses a channel from the administrator (error ${created.error?.code}): init.sh sets up no podcast catalogue or podcast permission")
            }
            if (created.status != ResponseStatus.OK && publicFeed != null) {
                skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.displayName} refuses the public feed (error ${created.error?.code}): open, not passed")
            }
            if (created.status != ResponseStatus.OK && created.error?.code == 0 && sut.name == "ampache") {
                // Ampache 8.4.0 (PodcastCreator -> WebFetcher -> UrlValidator::resolvePinnedTarget) refuses any feed
                // that resolves to a private, reserved or link-local address, with no setting to allow it. The aux
                // feed lives on the Docker network (private), so it can never be added here; it answers error 0.
                measure("createPodcastChannel refused with error 0: Ampache's UrlValidator rejects a feed on a private address")
                skip(SkipCategory.NEEDS_CONFIGURATION, "Ampache refuses podcast feeds on private addresses (UrlValidator, error 0, no setting): the local feed cannot be added; a public feed would be needed")
            }
            assertEquals("the create", ResponseStatus.OK, created.status)
            var channel: PodcastChannel? = null
            poll("the channel in the list", 60) {
                val now = channelsOf(client, scenarioName = "after-create")
                channel = now.firstOrNull { it.url == feed }
                    ?: now.filter { it.id !in before && (publicFeed != null || it.title == FEED_TITLE) }.singleOrNull()
                channel != null
            }
            channelId = channel!!.id
            return block(channel!!, feed)
        } finally {
            try {
                val now = channelsOf(client, scenarioName = "cleanup")
                for (leftover in now.filter { it.id !in before && (it.id == channelId || it.url == feed) }) {
                    scenario("deletePodcastChannel", "cleanup", "removes the channel this case made")
                    envelopeOf(client.podcastClient.deletePodcastChannel(leftover.id!!))
                }
            } catch (e: Exception) {
                measure("cleanup of the podcast channel failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /** TC-POD-01-I, TC-POD-03-I: the channel list without episodes, as the Podcast tab and "See all" ask it. */
    @Test
    @SpecRequirement("SUB-POD-001", "SUB-RESP-003")
    fun theChannelListIsReadWithoutEpisodes() {
        sut.assumeOperationSupported("getPodcasts")
        drain()
        val channels = channelsOf(subsonic)

        RequestAssertions.of(live.takeRequests().single()).method("GET").operation("getPodcasts")
            .parameter("includeEpisodes", "false").lacksParameters("id")
        measure("getPodcasts: ${channels.size} channels")
        for (channel in channels) {
            assertFalse("a channel has no id", channel.id.isNullOrBlank())
            assertFalse("a channel has no title or url", channel.title.isNullOrBlank() && channel.url.isNullOrBlank())
        }
    }

    /** TC-POD-02-I: the newest episodes (`count=20`); each has an id, a title and a `status`, which Cithara filters on (`completed`). */
    @Test
    @SpecRequirement("SUB-POD-001", "SUB-RESP-003")
    fun theNewestEpisodesAreReadWithTheirStatus() {
        sut.assumeOperationSupported("getNewestPodcasts")
        drain()
        scenario("getNewestPodcasts", "count-20", "up to 20 episodes, newest first")
        val episodes = ok(subsonic.podcastClient.getNewestPodcasts(20)).newestPodcasts?.episodes.orEmpty()

        RequestAssertions.of(live.takeRequests().single()).method("GET").operation("getNewestPodcasts").parameter("count", "20")
        measure("getNewestPodcasts: ${episodes.size} episodes, statuses ${episodes.map { it.status }.toSet()}")
        assertTrue("more episodes than asked for", episodes.size <= 20)
        for (episode in episodes) {
            assertFalse("an episode has no id", episode.id.isNullOrBlank())
            assertFalse("an episode has no status (required by the specification; Cithara reads it)", episode.status.isNullOrBlank())
        }
    }

    /**
     * TC-POD-05-I, TC-POD-04-I, TC-POD-01-I, TC-POD-06-I: a channel is added from the local feed (`createPodcastChannel`
     * with the feed's address), listed, its page is read with its episodes (the feed's three episodes, each with a
     * `status`), and it is deleted; the deletion is read back. Named by its feed address `?run=it-i026-<random>` and
     * deleted in `finally`. The administrator: Navidrome refuses every podcast operation (the ledger says so).
     */
    @Test
    @SpecRequirement("SUB-POD-001", "SUB-RESP-003")
    fun aChannelIsAddedListedReadWithItsEpisodesAndDeleted() {
        withChannel { channel, feed ->
            val client = adminClient
            assertFalse("the channel has no id", channel.id.isNullOrBlank())
            measure("channel: title '${channel.title}', status ${channel.status}, url ${if (channel.url == feed) "is the feed's" else "differs"}")
            RequestAssertions.of(requestsOf("createPodcastChannel").single()).method("GET").operation("createPodcastChannel").parameter("url", feed)

            // The server fetches the episodes with the channel, or shortly after.
            var episodes = emptyList<PodcastEpisode>()
            poll("the three episodes of the feed", 90) {
                episodes = episodesOf(client, channel.id!!)
                episodes.size >= FEED_EPISODES.size
            }
            RequestAssertions.of(requestsOf("getPodcasts").last()).operation("getPodcasts").parameter("includeEpisodes", "true").parameter("id", channel.id!!)
            assertEquals("the episodes of the feed", FEED_EPISODES.toSet(), episodes.mapNotNull { it.title }.toSet())
            for (episode in episodes) {
                assertFalse("an episode has no id", episode.id.isNullOrBlank())
                assertFalse("an episode has no status", episode.status.isNullOrBlank())
            }
            measure("episodes: statuses ${episodes.map { it.status }}, streamId ${if (episodes.all { !it.streamId.isNullOrBlank() }) "on every episode" else "not on every episode"}, channelId ${if (episodes.all { it.channelId == channel.id }) "is the channel's id" else "differs from the channel's id"}")

            // TC-POD-02-I with episodes on the server: the newest list is not guaranteed to hold these (LMS asks no
            // order, Gonic lists every status), so only the fields Cithara reads are checked.
            scenario("getNewestPodcasts", "with-episodes", "up to 20 episodes, newest first, with the new channel's episodes")
            val newest = ok(client.podcastClient.getNewestPodcasts(20)).newestPodcasts?.episodes.orEmpty()
            measure("getNewestPodcasts with a new channel: ${newest.size} episodes, ${newest.count { it.title in FEED_EPISODES }} of the feed")
            assertTrue("more episodes than asked for", newest.size <= 20)
            for (episode in newest) {
                assertFalse("an episode has no id", episode.id.isNullOrBlank())
                assertFalse("an episode has no status", episode.status.isNullOrBlank())
            }

            scenario("deletePodcastChannel", "delete", "removes the channel")
            ok(client.podcastClient.deletePodcastChannel(channel.id!!))
            RequestAssertions.of(requestsOf("deletePodcastChannel").single()).operation("deletePodcastChannel").parameter("id", channel.id!!)
            assertFalse("the channel is still listed after the delete", channelsOf(client, scenarioName = "after-delete").any { it.id == channel.id })
        }
    }

    /**
     * TC-POD-08-I, TC-POD-09-I, TC-POD-07-I: the server is asked to download an episode (`downloadPodcastEpisode`), the
     * episode becomes `completed` (the only status Cithara plays), its `streamId` (else its id) is streamed and answers
     * audio, and the episode is deleted (`deletePodcastEpisode`: it no longer completes; Gonic keeps it listed as
     * `deleted`). Nextcloud Music has neither operation: [anEpisodeOfAFetchlessServerIsStreamedFromItsFeed] covers it.
     */
    @Test
    @SpecRequirement("SUB-POD-001", "SUB-ID-001")
    fun anEpisodeIsDownloadedStreamedAndDeleted() {
        sut.assumeOperationSupported("downloadPodcastEpisode")
        sut.assumeOperationSupported("deletePodcastEpisode")
        withChannel { channel, _ ->
            val client = adminClient
            var episodes = emptyList<PodcastEpisode>()
            poll("the episodes of the feed", 90) {
                episodes = episodesOf(client, channel.id!!)
                episodes.size >= FEED_EPISODES.size
            }
            val episode = episodes.first { it.title == FEED_EPISODES.first() }
            drain()

            scenario("downloadPodcastEpisode", "request", "asks the server to download the episode: ok, the download follows")
            ok(client.podcastClient.downloadPodcastEpisode(episode.id!!))
            RequestAssertions.of(requestsOf("downloadPodcastEpisode").single()).operation("downloadPodcastEpisode").parameter("id", episode.id!!)
            var completed: PodcastEpisode? = null
            val seen = LinkedHashSet<String?>()
            try {
                poll("the episode to be completed", 90) {
                    completed = episodesOf(client, channel.id!!, "wait-completed").firstOrNull { it.id == episode.id }
                    seen += completed?.status
                    completed?.status == "completed"
                }
            } catch (e: AssertionError) {
                // The server accepted the request and its own download did not finish: what Cithara does with the
                // answer is untested, but nothing in it is Cithara's to fix (LMS logs "Failed to download podcast episode"
                // for the local feed; the aux feed must be reachable and acceptable to the server's downloader).
                measure("episode status while waiting for the download: $seen")
                skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.displayName} did not complete the download of an episode of the local feed in 90 s (statuses seen: $seen)")
            }
            measure("episode status while waiting for the download: $seen")

            val streamId = completed!!.streamId ?: completed!!.id!!
            scenario("stream", "podcast-episode", "the audio of the downloaded episode")
            val played = fetch(MediaUrlFactory(client.url, client.params).stream(streamId, 0, null), limit = 64 * 1024)
            measure("stream of a completed episode: HTTP ${played.status}, ${played.contentType}, ${played.bytes.size} bytes, streamId ${if (completed!!.streamId == null) "absent (id used)" else "used"}")
            assertEquals("HTTP status of the episode's stream", 200, played.status)
            assertTrue("content type ${played.contentType}", played.contentType.orEmpty().lowercase().startsWith("audio/"))
            assertTrue("the stream holds no audio", played.bytes.size > 1024)

            scenario("deletePodcastEpisode", "delete", "removes the downloaded episode")
            ok(client.podcastClient.deletePodcastEpisode(episode.id!!))
            RequestAssertions.of(requestsOf("deletePodcastEpisode").single()).operation("deletePodcastEpisode").parameter("id", episode.id!!)
            val after = episodesOf(client, channel.id!!, "after-delete-episode").firstOrNull { it.id == episode.id }
            measure("episode after deletePodcastEpisode: ${after?.status ?: "no longer listed"}")
            assertTrue("the deleted episode is still completed", after == null || after.status != "completed")
        }
    }

    /**
     * TC-POD-09-I, SUB-POD-001 on Nextcloud Music: it fetches nothing (no `downloadPodcastEpisode`, `deletePodcastEpisode`),
     * every episode is `completed`, and `stream` of the episode's id is a redirect to the feed's own enclosure address
     * (`server-nextcloud-music.md` line 252), not audio: the player follows it. The route does not follow it either.
     */
    @Test
    @SpecRequirement("SUB-POD-001", "SUB-ID-001")
    fun anEpisodeOfAFetchlessServerIsStreamedFromItsFeed() {
        if (expectations.supportsOperation("downloadPodcastEpisode")) notApplicable("${expectations.displayName} downloads episodes: the download case covers the stream")
        withChannel { channel, _ ->
            val client = adminClient
            var episodes = emptyList<PodcastEpisode>()
            poll("the episodes of the feed", 90) {
                episodes = episodesOf(client, channel.id!!)
                episodes.size >= FEED_EPISODES.size
            }
            assertTrue("an episode is not completed: ${episodes.map { it.status }}", episodes.all { it.status == "completed" })
            val episode = episodes.first()
            val streamId = episode.streamId ?: episode.id!!
            drain()
            scenario("stream", "podcast-episode-redirect", "a redirect to the enclosure address of the feed")
            val answer = fetch(MediaUrlFactory(client.url, client.params).stream(streamId, 0, null), limit = 1024)
            measure("stream of an episode: HTTP ${answer.status}, ${answer.contentType}, ${answer.bytes.size} bytes")
            assertTrue("a redirect or audio, not an error (HTTP ${answer.status})", answer.status in 200..399)
        }
    }

    // ==== A podcast episode saved on the phone (BS-008-002, BS-000-607; F-33) ==================================

    /**
     * "Download" on an episode with the app's own storage (BS-008-002, BS-000-607): the steps of
     * [anEpisodeSavedOnThePhone]. The account that subscribes the channel is the one that is signed in and downloads:
     * the administrator, as some servers keep channels, or the right to add them, to it.
     */
    @Test
    @Config(sdk = [33])
    @OpenFinding("F-33")
    @SpecRequirement("SUB-POD-001", "SUB-ID-001")
    fun anEpisodeSavedInTheAppsStoragePlaysOfflineAndIsAskedForAsDocumented() = anEpisodeSavedOnThePhone(chosenFolder = false)

    /** The same with a download folder the user chose (BS-008-002, BS-000-607). */
    @Test
    @Config(sdk = [33])
    @OpenFinding("F-33")
    @SpecRequirement("SUB-POD-001", "SUB-ID-001")
    fun anEpisodeSavedInAChosenFolderPlaysOfflineAndIsAskedForAsDocumented() = anEpisodeSavedOnThePhone(chosenFolder = true)

    /**
     * 1. the channel is subscribed and the episode is ready on the server (a server that has
     *    `downloadPodcastEpisode` fetches it first);
     * 2. the app's "Download" on the episode; nothing else asks the server for the file;
     * 3. the download ends saved;
     * 4. with the server and the feed gone, the player's data source reads the copy to its end, from the channel and from
     *    Downloads, and it is the file of the feed (read before, not through the app's download: from the feed's published
     *    port; for a public feed, by an untranscoded `stream`). An episode that was not saved cannot be read then, so the
     *    bytes are those of the phone;
     * 5. the file was asked for with `stream`.
     *
     * Nextcloud Music answers with a redirect to the feed's own host, a name that only the containers know. For it the
     * route translates that address, and nothing else, to a relay of the published port: the redirect is the server's and
     * the app's client follows it. The relay notes each request for the feed and is closed before step 4. The requests for
     * the file are printed in their order, with the status of each answer.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun anEpisodeSavedOnThePhone(chosenFolder: Boolean) {
        val storage = if (chosenFolder) "chosen folder" else "app storage"
        sut.assumeOperationSupported("createPodcastChannel")
        // Before any request: without a public feed Ampache has nothing to show.
        val publicFeed = if (sut.name == "ampache") publicFeedOrSkip() else null
        val account = admin()
        val client = adminClient
        val feedPort = publishedFeedPort()
        withChannel(publicFeed) { channel, _ ->
            val episode = readyEpisode(client, channel, publicFeed != null)
            val fileId = episode.streamId ?: episode.id!!
            val served = fileOfTheFeed(client, fileId, publicFeed != null, feedPort)
            val fingerprint = "${served.size} bytes, SHA-256 ${served.toByteString().sha256().hex()}"
            measure("the episode's reference file, $storage: '${episode.title}', $fingerprint")

            // Each request for the file, in order, with the status of its answer: the server's, and the feed's after a redirect.
            val asked = CopyOnWriteArrayList<Pair<String, Int>>()
            val feed = if (sut.name == "nextcloud") FeedRelay(feedPort) { asked += FEED to it } else null
            val x = DownloadHarness()
            val offline = OfflineModeState()
            val folder = TemporaryFolder()
            var work: WorkManager? = null
            try {
                offline.establish(online = true)
                x.setUp()
                WorkManagerTestInitHelper.initializeTestWorkManager(
                    ApplicationProvider.getApplicationContext(),
                    androidx.work.Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
                )
                val workManager = WorkManager.getInstance(x.context).also { work = it }
                val server = live.server(account)
                x.insert(server)
                x.signIn(server)
                x.run()
                if (chosenFolder) useDownloadFolder(folder)

                // Step 2. The requests for the file are noted from here on.
                drain()
                live.changeAnswers { request, answer ->
                    val url = request.requestUrl
                    val operation = url?.pathSegments?.lastOrNull()?.removeSuffix(".view").orEmpty()
                    if (url?.queryParameter("id") == fileId && operation != "getCoverArt") asked += operation to answer.code
                    if (feed != null) withPublishedFeedAddress(answer, feed.port) else answer
                }
                val song = MappingUtil.episodeToChild(episode)
                assertNotNull("step 2 ($storage): the app offers no Download, the episode has no stream id", song)
                assertEquals("step 2 ($storage): downloads queued", 1, DownloadUtil.download(x.context, listOf(song!!), null, null))

                // Step 3. In a chosen folder the row is written after a transfer that succeeded; in the app's storage at once.
                val saved = if (chosenFolder) {
                    fun works() = workManager.getWorkInfosForUniqueWork(FolderDownloads.uniqueName(server.serverId, fileId)).get()
                    // A work that failed for now waits for its next attempt; one that runs has been counted already.
                    waitFor("step 3 ($storage): the folder work to end or to wait for a retry", seconds = 120) {
                        works().let { all ->
                            all.isNotEmpty() && all.all { it.state.isFinished || it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 }
                        }
                    }
                    works().all { it.state == WorkInfo.State.SUCCEEDED }
                } else {
                    waitFor("step 3 ($storage): the row of the episode") { x.rows(server.serverId).any { it.id == fileId } }
                    waitFor("step 3 ($storage): the download to end", seconds = 120) {
                        // The harness hands the app's download to the manager and waits 20 s at most; a large file takes longer.
                        try { x.idle() } catch (_: IllegalStateException) { }
                        x.state(server.serverId, fileId) in setOf(Download.STATE_COMPLETED, Download.STATE_FAILED)
                    }
                    x.state(server.serverId, fileId) == Download.STATE_COMPLETED
                }
                measure("an episode saved on the phone, $storage: ${if (saved) "saved" else "not saved"}, requests ${asked.joinToString(", ") { "${it.first} ${it.second}" }}")
                val answered = asked.firstOrNull()?.let { "\"${it.first}\" was answered HTTP ${it.second}" } ?: "no request reached the server"
                assertTrue("step 3 ($storage): the episode did not end saved: $answered", saved)
                waitFor("step 3 ($storage): the episode's row to say saved") {
                    x.rows(server.serverId).any { it.id == fileId && it.downloadState == 1 }
                }
                if (chosenFolder) {
                    waitFor("step 4 ($storage): the folder to show the saved episode") { ExternalAudioReader.getUri(episode) != null }
                }

                // Step 4.
                val notSaved = episodesOf(client, channel.id!!).firstOrNull { it.id != episode.id && !it.streamId.isNullOrBlank() }
                    ?: PodcastEpisode(id = MISSING_ID, streamId = MISSING_ID, title = "not saved")
                live.refuseConnections()
                feed?.close()
                offline.restore()
                offline.establish(online = false)
                assertFalse("step 4 ($storage): an episode that was not saved can be read with the server gone", canBeRead(MappingUtil.mapMediaItem(notSaved)))
                val fromChannel = MappingUtil.mapMediaItem(episode)
                if (chosenFolder) assertEquals("step 4 ($storage): what the channel plays", "content", fromChannel.localConfiguration!!.uri.scheme)
                assertPlays("step 4 ($storage), from its channel", fromChannel, served)
                val row = x.rows(server.serverId).single { it.id == fileId }
                assertEquals("step 4 ($storage): the type of the saved row", Constants.MEDIA_TYPE_PODCAST, row.type)
                assertPlays("step 4 ($storage), from Downloads", MappingUtil.mapMediaItem(row), served)
                measure("the saved copy, $storage: read to its end with the server gone, from its channel and from Downloads: $fingerprint")

                // Step 5.
                val operations = asked.map { it.first }.filter { it != FEED }.distinct()
                assertTrue(
                    "step 5 ($storage): saved and read with the server gone, but asked for with ${operations.joinToString { "\"$it\"" }}",
                    operations == listOf("stream"),
                )
            } finally {
                live.clearFaults()
                runCatching { feed?.close() }
                runCatching { folderThreadSettled() }
                runCatching { work?.cancelAllWork()?.result?.get() }
                offline.restore()
                // What the app started for this account ends before its row, the downloads and the preferences go.
                x.storeServerId(null)
                runCatching { LibraryWork.end(live.server(account).serverId) }
                x.tearDown()
                ExternalAudioReader.refreshCacheAsync()
                folder.delete()
            }
        }
    }

    /** The address Ampache is to subscribe, from the environment; the case is skipped without it, or in a recording run. */
    private fun publicFeedOrSkip(): String {
        val feed = System.getenv("CITHARA_IT_PUBLIC_PODCAST_FEED")?.trim()?.takeIf { it.isNotEmpty() }
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "open, not passed: ${expectations.displayName} takes only a public feed, set CITHARA_IT_PUBLIC_PODCAST_FEED")
        if (sut.recording) skip(SkipCategory.NEEDS_CONFIGURATION, "open, not passed: a recording would hold the public feed's address")
        return feed
    }

    /** Step 1: the episode as the app lists it once the server has it. The local feed's first one; a public feed's smallest. */
    private fun readyEpisode(client: Subsonic, channel: PodcastChannel, publicFeed: Boolean): PodcastEpisode {
        var episodes = emptyList<PodcastEpisode>()
        poll("step 1: the episodes of the feed", 90) {
            episodes = episodesOf(client, channel.id!!)
            episodes.size >= if (publicFeed) 1 else FEED_EPISODES.size
        }
        var episode = if (publicFeed) {
            episodes.filter { it.size != null }.minByOrNull { it.size!! } ?: episodes.first()
        } else {
            episodes.first { it.title == FEED_EPISODES.first() }
        }
        if ((episode.size ?: 0) > MAX_EPISODE_BYTES) {
            skip(SkipCategory.NEEDS_CONFIGURATION, "open, not passed: the smallest episode of the public feed is too large")
        }
        if (expectations.supportsOperation("downloadPodcastEpisode")) {
            val id = episode.id!!
            scenario("downloadPodcastEpisode", "request", "asks the server to download the episode: ok, the download follows")
            ok(client.podcastClient.downloadPodcastEpisode(id))
            try {
                poll("the episode to be completed", 90) {
                    episode = episodesOf(client, channel.id!!, "wait-completed").first { it.id == id }
                    episode.status == "completed"
                }
            } catch (e: AssertionError) {
                skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.displayName} did not complete its own download of the episode in 90 s (status ${episode.status})")
            }
        }
        assertEquals("step 1: the episode is not ready on the server", "completed", episode.status)
        return episode
    }

    /** The bytes of the episode, read without the app's download. */
    private fun fileOfTheFeed(client: Subsonic, fileId: String, publicFeed: Boolean, feedPort: Int): ByteArray {
        val url = if (publicFeed) {
            scenario("stream", "podcast-episode-reference", "the episode's file, not transcoded")
            MediaUrlFactory(client.url, client.params).stream(fileId, 0, MediaUrlFactory.Transcoding("0", "raw"))
        } else {
            // episode-1.mp3 is the file of the feed's first episode (aux/feed/feed.xml.template).
            "http://127.0.0.1:$feedPort/episode-1.mp3"
        }
        val file = fetch(url, limit = MAX_EPISODE_BYTES + 1)
        assertEquals("step 1: HTTP status of the episode's file", 200, file.status)
        if (file.bytes.size > MAX_EPISODE_BYTES) {
            skip(SkipCategory.NEEDS_CONFIGURATION, "open, not passed: the smallest episode of the public feed is too large")
        }
        assertTrue("step 1: the episode's file holds no audio", file.bytes.size > 1024)
        return file.bytes
    }

    /** The port the `aux` feed is published on, as `tools/api-compat` reads it: `.env`, else `.env.example`. */
    private fun publishedFeedPort(): Int {
        val tools = generateSequence(File(System.getProperty("user.dir")!!).absoluteFile) { it.parentFile }
            .map { File(it, "tools/api-compat") }
            .firstOrNull { it.isDirectory }
        val settings = listOf(".env", ".env.example").map { File(tools, it) }.firstOrNull { it.isFile }
        return settings?.readLines()?.firstOrNull { it.startsWith("FEED_PORT=") }?.substringAfter('=')?.trim()?.toIntOrNull()
            ?: 4631
    }

    /** A redirect to the feed's host inside the containers, with that host replaced by the published one. */
    private fun withPublishedFeedAddress(answer: MockResponse, feedPort: Int): MockResponse {
        val target = answer.headers["Location"]?.toHttpUrlOrNull()
        if (target == null || target.host != FEED_URL.toHttpUrl().host) return answer
        val published = target.newBuilder().host("127.0.0.1").port(feedPort).build()
        return answer.newBuilder().setHeader("Location", published.toString()).build()
    }

    /**
     * The feed's files for the app's client: each request goes on to the port the feed is published on, and [note] gets
     * the status of its answer. Closed, it answers nobody.
     */
    private inner class FeedRelay(published: Int, note: (Int) -> Unit) {
        private val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val target = request.requestUrl!!.newBuilder().scheme("http").host("127.0.0.1").port(published).build()
                    val forwarded = Request.Builder().url(target).apply { request.headers["Range"]?.let { header("Range", it) } }.build()
                    http.newCall(forwarded).execute().use { answer ->
                        note(answer.code)
                        return MockResponse.Builder().code(answer.code).apply {
                            for (name in listOf("Content-Type", "Content-Range", "Accept-Ranges")) answer.header(name)?.let { addHeader(name, it) }
                        }.body(Buffer().write(answer.body.bytes())).build()
                    }
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        val port: Int = server.port

        fun close() = server.shutdown()
    }

    private fun useDownloadFolder(folder: TemporaryFolder) {
        folder.create()
        FolderDocumentsProvider.folder = folder.newFolder("download-folder")
        Robolectric.setupContentProvider(FolderDocumentsProvider::class.java, FolderDocumentsProvider.AUTHORITY)
        Preferences.setDownloadDirectoryUri(
            DocumentsContract.buildTreeDocumentUri(FolderDocumentsProvider.AUTHORITY, FolderDocumentsProvider.ROOT_ID)
                .toString(),
        )
        ExternalAudioReader.refreshCacheAsync()
    }

    private fun folderThreadSettled() {
        val executor = FolderDownloads::class.java.getDeclaredField("executor").apply { isAccessible = true }.get(null)
        (executor as ExecutorService).submit {}.get(20, TimeUnit.SECONDS)
    }

    /** Whether the player's data source gives the first bytes of [item]. */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun canBeRead(item: MediaItem): Boolean {
        val source = DownloadUtil.getCacheDataSourceFactory(ApplicationProvider.getApplicationContext()).createDataSource()
        return try {
            source.open(DataSpec(item.localConfiguration!!.uri))
            source.read(ByteArray(1024), 0, 1024) > 0
        } catch (_: java.io.IOException) {
            false
        } finally {
            source.close()
        }
    }

    /** Reads [item] to its end through the player's data source; no message holds its address. */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun assertPlays(step: String, item: MediaItem, file: ByteArray) {
        val source = DownloadUtil.getCacheDataSourceFactory(ApplicationProvider.getApplicationContext()).createDataSource()
        val out = ByteArrayOutputStream()
        try {
            source.open(DataSpec(item.localConfiguration!!.uri))
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = source.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                out.write(buffer, 0, read)
            }
        } catch (e: java.io.IOException) {
            throw AssertionError("$step: the saved copy cannot be read (${e.javaClass.simpleName})")
        } finally {
            source.close()
        }
        assertArrayEquals("$step: the bytes of the feed's file", file, out.toByteArray())
    }

    // ==== Shares (SHR-02 to SHR-07; F-17) ======================================================================

    private fun sharesOf(client: Subsonic, scenarioName: String = "list"): List<Share> {
        scenario("getShares", scenarioName, "the shares of the account: id, url, description, expires, entry")
        return ok(client.sharingClient.getShares()).shares?.shares.orEmpty()
    }

    /**
     * Shares [itemId] as the account of the USER role with [description] (and [expiresMs] when given), hands the share the
     * server returned to [block], and always deletes it. A server that has sharing switched off (Ampache's `share`
     * preference, off by default; Navidrome's `EnableSharing`) refuses with error 50 or HTTP 501: the case is then
     * skipped as `needs configuration`.
     */
    private fun <T> withShare(itemId: String, description: String, expiresMs: Long? = null, block: (Share) -> T): T {
        sut.assumeOperationSupported("createShare")
        val client = subsonic
        var shareId: String? = null
        try {
            scenario("createShare", "ok", "creates a share of a song, an album or a playlist: the answer holds the created share")
            val response = client.sharingClient.createShare(itemId, description, expiresMs).execute()
            val envelope = response.body()?.subsonicResponse
            if (!response.isSuccessful || envelope?.status != ResponseStatus.OK) {
                val shape = shapeOf(ApiOutcomeClassifier.DEFAULT.classify(response))
                measure("createShare refused: $shape")
                skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.displayName} refuses createShare ($shape): sharing is switched off on this install")
            }
            val share = envelope!!.shares?.shares?.firstOrNull()
            shareId = share?.id
            assertNotNull("createShare answered ok without the created share", share)
            return block(share!!)
        } finally {
            try {
                for (leftover in sharesOf(client, "cleanup").filter { it.id == shareId || it.description == description }) {
                    scenario("deleteShare", "cleanup", "removes the share this case made")
                    envelopeOf(client.sharingClient.deleteShare(leftover.id!!))
                }
            } catch (e: Exception) {
                measure("cleanup of the share failed: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun assertSharedAndListed(share: Share, itemId: String, description: String) {
        assertFalse("the share has no id", share.id.isNullOrBlank())
        assertFalse("the share has no url", share.url.isNullOrBlank())
        val listed = sharesOf(subsonic).firstOrNull { it.id == share.id }
        assertNotNull("the share is not in the list", listed)
        assertEquals("description", description, listed!!.description)
        assertEquals("url", share.url, listed.url)
        measure("share: entries ${listed.entries?.size}, expires ${if (listed.expires == null) "not sent" else "sent"}, created ${if (listed.created == null) "not sent" else "sent"}, entry ids ${if (listed.entries.orEmpty().any { it.id == itemId }) "include the shared item" else "do not include the shared item"}")
    }

    private fun assertShareIsGoneAfterDelete(share: Share) {
        scenario("deleteShare", "delete", "removes the share")
        ok(subsonic.sharingClient.deleteShare(share.id!!))
        RequestAssertions.of(requestsOf("deleteShare").single()).operation("deleteShare").parameter("id", share.id!!)
        assertFalse("the share is still listed after the delete", sharesOf(subsonic, "after-delete").any { it.id == share.id })
    }

    /**
     * TC-SHR-02-I, TC-SHR-05-I, TC-SHR-07-I, SUB-SHARE-001: a song is shared with a description and no expiry (what the
     * song menu sends), the answer holds the created share with its link, the Home list shows it with the fields
     * Cithara reads, and the share is deleted and gone from the list.
     */
    @Test
    @SpecRequirement("SUB-SHARE-001", "SUB-ID-001")
    fun aSongIsSharedListedAndDeleted() {
        sut.assumeOperationSupported("createShare")
        val song = songNamed(lyricsAlbum, "Silent Page")
        val description = uniqueName()
        drain()
        withShare(song.id!!, description) { share ->
            RequestAssertions.of(requestsOf("createShare").single()).method("GET").operation("createShare")
                .parameter("id", song.id!!).parameter("description", description).lacksParameters("expires")
            assertSharedAndListed(share, song.id!!, description)
            assertShareIsGoneAfterDelete(share)
        }
    }

    /** TC-SHR-03-I: an album is shared (every server that has sharing takes an album id). */
    @Test
    @SpecRequirement("SUB-SHARE-001", "SUB-ID-001")
    fun anAlbumIsSharedListedAndDeleted() {
        sut.assumeOperationSupported("createShare")
        val album = albumOrSkip(lyricsAlbum)
        val description = uniqueName()
        drain()
        withShare(album.id!!, description) { share ->
            RequestAssertions.of(requestsOf("createShare").single()).operation("createShare").parameter("id", album.id!!).parameter("description", description)
            assertSharedAndListed(share, album.id!!, description)
            assertShareIsGoneAfterDelete(share)
        }
    }

    /** TC-SHR-04-I: a playlist is shared (the specification lists songs, albums and videos; Navidrome and Ampache take a playlist). The playlist is the case's own. */
    @Test
    @SpecRequirement("SUB-SHARE-001", "SUB-ID-001")
    fun aPlaylistIsSharedListedAndDeleted() {
        sut.assumeOperationSupported("createShare")
        val song = songNamed(lyricsAlbum, "Silent Page")
        val description = uniqueName()
        withPlaylist(listOf(song.id!!)) { playlistId ->
            drain()
            withShare(playlistId, description) { share ->
                RequestAssertions.of(requestsOf("createShare").single()).operation("createShare").parameter("id", playlistId).parameter("description", description)
                assertSharedAndListed(share, playlistId, description)
                assertShareIsGoneAfterDelete(share)
            }
        }
    }

    /**
     * TC-SHR-06-I: a share is updated as the share dialog does: a new description and an expiry given as epoch
     * milliseconds of the picked date at UTC midnight. The next list shows both. A share created without an expiry is
     * what the dialog edits (SUB-SHARE-001: `expires` is optional; F-17 is the dialog reading it unchecked).
     */
    @Test
    @SpecRequirement("SUB-SHARE-001")
    fun aSharesDescriptionAndExpiryAreUpdated() {
        sut.assumeOperationSupported("updateShare")
        val song = songNamed(lyricsAlbum, "Silent Page")
        val description = uniqueName()
        val updated = description + "-b"
        val expires = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            add(Calendar.DAY_OF_MONTH, 30)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        drain()
        withShare(song.id!!, description) { share ->
            scenario("updateShare", "description-and-expiry", "changes the description and sets the expiry (epoch milliseconds)")
            ok(subsonic.sharingClient.updateShare(share.id!!, updated, expires))
            RequestAssertions.of(requestsOf("updateShare").single()).operation("updateShare")
                .parameter("id", share.id!!).parameter("description", updated).parameter("expires", expires.toString())

            val listed = sharesOf(subsonic, "after-update").firstOrNull { it.id == share.id }
            assertNotNull("the share is not in the list after the update", listed)
            assertEquals("description", updated, listed!!.description)
            assertNotNull("expires is not sent after an update that set it", listed.expires)
            val difference = Math.abs(listed.expires!!.time - expires)
            measure("expires after update: ${difference / 1000} s from the requested instant")
            assertTrue("expires is ${difference / 3_600_000} hours from the requested date", difference < TimeUnit.DAYS.toMillis(1))
        }
    }

    // ==== Scan and Settings (SET-01 to SET-03, SET-05 to SET-07; F-05) ========================================

    private class ScanAnswer(val scanning: Boolean, val count: Long?)

    /** `ScanRepository`, as the Settings screen calls it, over the route; the answer reaches the callback or the case fails. */
    private fun scanThroughRepository(client: Subsonic, start: Boolean): ScanAnswer {
        useAsActiveClient(client)
        val repository = ScanRepository(newCapabilities())
        val answer = AtomicReference<ScanAnswer>()
        val failure = AtomicReference<Exception>()
        val callback = object : ScanCallback {
            override fun onSuccess(isScanning: Boolean, count: Long?) {
                answer.set(ScanAnswer(isScanning, count))
            }

            override fun onError(exception: Exception) {
                failure.set(exception)
            }
        }
        if (start) repository.startScan(callback) else repository.getScanStatus(callback)
        waitFor("the answer of ${if (start) "startScan" else "getScanStatus"}") { answer.get() != null || failure.get() != null }
        assertNull("the scan call failed (${failure.get()?.javaClass?.simpleName})", failure.get())
        return answer.get()
    }

    /**
     * TC-SET-02-I, SUB-BROWSE-003, F-05: `getScanStatus` for any user through `ScanRepository`. `scanning` is required and
     * `count` is not: LMS sends no count while it is idle (and Gonic none for an empty library). The callback is reached
     * whether or not there is a count (before LIB-001 the missing count was unboxed and the app stopped); a count that
     * is sent is not negative.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-003", "SUB-RESP-002")
    fun theScanStatusIsReadWithOrWithoutACount() {
        drain()
        scenario("getScanStatus", "idle", "scanning, and count where the server sends one")
        val status = scanThroughRepository(subsonic, start = false)

        RequestAssertions.of(live.takeRequests().single()).method("GET").operation("getScanStatus")
        measure("getScanStatus through ScanRepository: scanning ${status.scanning}, count ${status.count ?: "not sent"}")
        status.count?.let { assertTrue("the scan count $it is negative", it >= 0) }
    }

    /**
     * TC-SET-02-I, F-05: the Settings "Scan library" sequence as the administrator runs it: `startScan`, then
     * `getScanStatus` while the answer says `scanning`, until it does not (Cithara polls every 2 s with no limit; here
     * every second, for 3 minutes at most). The answer to `startScan` may itself lack a count. Run once per server and
     * run: a scan of the unchanged library is short, and other suites are reading the library meanwhile. In an
     * exclusive run (`CITHARA_IT_EXCLUSIVE=true`) the album count is also the same before and after the scan.
     * Ampache answers `startScan` with a stub and Nextcloud Music has no handler (the ledger says so).
     */
    @Test
    @SpecRequirement("SUB-BROWSE-003", "SUB-RESP-002")
    fun aScanIsStartedAndPolledUntilItEnds() {
        sut.assumeOperationSupported("startScan")
        val client = adminClient
        val albumsBefore = if (exclusive) catalogue().size else 0
        drain()

        scenario("startScan", "incremental", "starts a scan: the status, usually scanning")
        var status = scanThroughRepository(client, start = true)
        measure("startScan answered: scanning ${status.scanning}, count ${status.count ?: "not sent"}")
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3)
        var polls = 0
        while (status.scanning) {
            assertTrue("the scan does not end", System.nanoTime() < deadline)
            Thread.sleep(1000)
            scenario("getScanStatus", "polling", "scanning until the scan has ended")
            status = scanThroughRepository(client, start = false)
            polls++
        }
        measure("scan ended after $polls polls: count ${status.count ?: "not sent"}")
        val sent = live.takeRequests().map { it.requestUrl!!.pathSegments.last() }
        assertEquals("the first request starts the scan", "startScan", sent.first())
        assertTrue("every later request reads the status", sent.drop(1).all { it == "getScanStatus" })
        assertFalse("the scan has not ended", status.scanning)
        status.count?.let { assertTrue("the scan count $it is negative", it >= 0) }
        if (exclusive) {
            assertEquals("albums before and after a scan of an unchanged library", albumsBefore, catalogue().size)
        }
    }

    /**
     * TC-SET-01-I: the library picker is built from one `getMusicFolders`. Every folder has an id and a name (Cithara skips
     * a folder without an id), the ids differ, and the first one is accepted as `musicFolderId` by the artist list the
     * picker then filters (Nextcloud Music lists "Artists" and "Folders" with numeric ids -1 and -2).
     */
    @Test
    @SpecRequirement("SUB-RESP-002", "SUB-RESP-003")
    fun theMusicFoldersFillTheLibraryPicker() {
        drain()
        scenario("getMusicFolders", "picker", "the music folders: id and name")
        val folders = ok(subsonic.browsingClient.getMusicFolders()).musicFolders?.musicFolders.orEmpty()

        RequestAssertions.of(live.takeRequests().single()).method("GET").operation("getMusicFolders")
        measure("getMusicFolders: ${folders.size} folders: ${folders.map { it.name }}")
        assertTrue("the server lists no music folder", folders.isNotEmpty())
        for (folder in folders) {
            assertFalse("a folder has no id", folder.id.isNullOrBlank())
            assertFalse("a folder has no name", folder.name.isNullOrBlank())
        }
        assertEquals("folder ids are distinct", folders.size, folders.mapNotNull { it.id }.toSet().size)
        scenario("getArtists", "one-folder", "the artists of one music folder")
        ok(subsonic.browsingClient.getArtists(folders.first().id))
        RequestAssertions.of(requestsOf("getArtists").single()).operation("getArtists").parameter("musicFolderId", folders.first().id!!)
    }

    /**
     * TC-SET-03-I: one background refresh pass, in the order `LibrarySyncRunner` reads the server (the flush of queued
     * stars sends nothing here: the queue is empty): `getStarred2`, `getScanStatus`, the album pages (500), `getScanStatus`,
     * `getArtists`. Every step is answered `ok`; nothing is written.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-003", "SUB-RESP-003")
    fun aBackgroundRefreshPassReadsTheServerInItsOrder() {
        drain()
        scenario("getStarred2", "refresh-pass", "the starred items, read first by the refresh")
        remote { it.getStarred2() }
        scenario("getScanStatus", "refresh-before", "the scan status before the album sweep")
        remote { it.getScanStatus() }
        scenario("getAlbumList2", "refresh-sweep", "the album pages of 500 by name")
        val albums = remote { it.getAlbumListPage("alphabeticalByName", PAGE, 0, null) }
        scenario("getScanStatus", "refresh-after", "the scan status after the album sweep")
        remote { it.getScanStatus() }
        scenario("getArtists", "refresh-pass", "the artist index")
        remote { it.getArtistIndex(null) }

        val sent = live.takeRequests().map { it.requestUrl!!.pathSegments.last() }
        assertEquals("the requests of the pass", listOf("getStarred2", "getScanStatus", "getAlbumList2", "getScanStatus", "getArtists"), sent)
        assertTrue("the sweep read no album", albums.isNotEmpty())
    }

    /**
     * TC-SET-05-I: "allow playlist duplicates" off. Cithara reads the playlist and drops the ids already in it, by exact
     * match, before it adds anything: so the ids that `getPlaylist` gives for the entries must be the very ids the album
     * listing gave for the songs. The case adds one song to a playlist of its own and reads it back.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-ID-001")
    fun aPlaylistsEntriesCarryTheIdsOfTheSongsAddedToIt() {
        val song = songNamed(lyricsAlbum, "Plain Page")
        withPlaylist(listOf(song.id!!)) { playlistId ->
            drain()
            scenario("getPlaylist", "duplicates-off", "the songs of the playlist: the ids Cithara compares with the ones it adds")
            val entries = ok(subsonic.playlistClient.getPlaylist(playlistId)).playlist?.entries.orEmpty()
            RequestAssertions.of(live.takeRequests().single()).operation("getPlaylist").parameter("id", playlistId)
            assertEquals("the playlist's songs", listOf(song.id), entries.map { it.id })
        }
    }

    /**
     * TC-SET-05-I: "allow playlist duplicates" on. Cithara sends `updatePlaylist` with the songs to add and no check: the
     * server decides whether a song already in the playlist is kept once or added again (Cithara never asks). A new song
     * is added after the first; the same song added again leaves one or two copies, and the printed measure says which.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-ID-001")
    fun withDuplicatesAllowedASongAddedAgainIsKeptOnceOrAddedTwice() {
        val first = songNamed(lyricsAlbum, "Plain Page")
        val second = songNamed(lyricsAlbum, "Embedded Verse")
        withPlaylist(listOf(first.id!!)) { playlistId ->
            drain()
            scenario("updatePlaylist", "add-new-song", "adds a song that is not in the playlist")
            ok(subsonic.playlistClient.updatePlaylist(playlistId, null, null, arrayListOf(second.id!!), null))
            RequestAssertions.of(requestsOf("updatePlaylist").single()).method("GET").operation("updatePlaylist")
                .parameter("playlistId", playlistId).parameter("songIdToAdd", second.id!!)
            scenario("getPlaylist", "after-add", "the playlist with the added song")
            assertEquals("after adding a new song", listOf(first.id, second.id), ok(subsonic.playlistClient.getPlaylist(playlistId)).playlist?.entries.orEmpty().map { it.id })

            scenario("updatePlaylist", "add-duplicate", "adds a song that is already in the playlist")
            ok(subsonic.playlistClient.updatePlaylist(playlistId, null, null, arrayListOf(first.id!!), null))
            scenario("getPlaylist", "after-duplicate", "the playlist after the same song was added again")
            val ids = ok(subsonic.playlistClient.getPlaylist(playlistId)).playlist?.entries.orEmpty().map { it.id }
            measure("a song added twice to a playlist: ${ids.count { it == first.id }} copies, ${ids.size} entries")
            assertTrue("the song is neither kept nor added again: $ids", ids.count { it == first.id } in 1..2)
            assertTrue("the other song is lost: $ids", second.id in ids)
        }
    }

    /**
     * TC-SET-06-I: the image size setting. Cithara sends `size` only when the choice is not "original" (-1), for list covers
     * and the player alike. The request without it is served the stored image; the request with 160 is served an image no
     * longer than 160 px where the server resizes (INTEG-023 covers every size and the dataset's pictures; a server that
     * does not resize is skipped there and here). Only the request is Cithara's: `MediaUrlFactory`.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-003")
    fun theImageSizeIsSentOnlyWhenOneIsChosen() {
        val album = albumOrSkip("Orchard Suite")
        val cover = album.coverArtId ?: skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.displayName} sends no coverArt for 'Orchard Suite'")
        val factory = MediaUrlFactory(subsonic.url, subsonic.params)
        drain()
        scenario("getCoverArt", "no-size", "the cover as stored")
        val original = fetch(factory.cover(cover, -1))
        scenario("getCoverArt", "size-160", "the cover at most 160 px long")
        val small = fetch(factory.cover(cover, 160))

        val sent = live.takeRequests().filter { it.requestUrl!!.pathSegments.last() == "getCoverArt" }
        assertEquals(2, sent.size)
        RequestAssertions.of(sent[0]).operation("getCoverArt").parameter("id", cover).lacksParameters("size")
        RequestAssertions.of(sent[1]).operation("getCoverArt").parameter("id", cover).parameter("size", "160")
        for ((label, got) in listOf("without size" to original, "size=160" to small)) {
            assertEquals("$label: HTTP status", 200, got.status)
            assertTrue("$label: content type ${got.contentType}", got.contentType.orEmpty().lowercase().startsWith("image/"))
        }
        val originalEdge = longestEdge(original.bytes)
        val smallEdge = longestEdge(small.bytes)
        measure("cover without size: $originalEdge px; size=160: $smallEdge px")
        if (smallEdge > 160 && smallEdge == originalEdge) {
            skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.displayName} ignores size: image resizing is not enabled in this install")
        }
        assertTrue("size=160 gave a $smallEdge px image", smallEdge <= 160)
        assertTrue("the image without size ($originalEdge px) is smaller than the one with size 160 ($smallEdge px)", originalEdge >= smallEdge)
    }

    /**
     * TC-SET-07-I: the minimum star rating is applied by Cithara to the `userRating` the server sends. A song rated 2 is
     * read back as 2 (`setRating`, then `getSong`); `MusicUtil.ratingFilter` drops it when the minimum is 3, keeps it at 2,
     * and keeps a song with no rating at any minimum. The rating is put back (0 removes it) in `finally`.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-002")
    fun aRatedSongIsFilteredByTheMinimumRatingAndAnUnratedOneIsKept() {
        val rated = songNamed(lyricsAlbum, "Plain Page")
        val unrated = songNamed(lyricsAlbum, "Silent Page")
        scenario("getSong", "rating-before", "the song as it is rated before the case")
        val previous = ok(subsonic.browsingClient.getSong(rated.id!!)).song?.userRating ?: 0
        val preferences = App.getInstance().preferences
        val minimumBefore = preferences.all["min_star_rating"] as Int?
        try {
            scenario("setRating", "two-stars", "rates the song 2")
            ok(subsonic.mediaAnnotationClient.setRating(rated.id!!, 2))
            scenario("getSong", "rating-after", "the song with userRating 2")
            val reread = ok(subsonic.browsingClient.getSong(rated.id!!)).song
            assertEquals("userRating after setRating 2", 2, reread?.userRating)
            scenario("getSong", "rating-after", "a song nobody rated: no userRating")
            val noRating = ok(subsonic.browsingClient.getSong(unrated.id!!)).song
            assertNull("an unrated song has a rating", noRating?.userRating?.takeIf { it > 0 })

            fun survivors(minimum: Int): List<String?> {
                preferences.edit().putInt("min_star_rating", minimum).commit()
                val songs = arrayListOf(reread!!, noRating!!.apply { userRating = null })
                MusicUtil.ratingFilter(songs)
                return songs.map { it.id }
            }
            assertEquals("minimum 2 keeps both", listOf(rated.id, unrated.id), survivors(2))
            assertEquals("minimum 3 drops the rated song and keeps the unrated one", listOf(unrated.id), survivors(3))
        } finally {
            preferences.edit().apply { if (minimumBefore == null) remove("min_star_rating") else putInt("min_star_rating", minimumBefore) }.commit()
            try {
                scenario("setRating", "restore", "puts the rating back")
                envelopeOf(subsonic.mediaAnnotationClient.setRating(rated.id!!, previous))
            } catch (e: Exception) {
                measure("restoring the rating failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Width and height of a JPEG or PNG: the longer one, or the case fails. */
    private fun longestEdge(b: ByteArray): Int {
        fun at(i: Int) = if (i in b.indices) b[i].toInt() and 0xff else 0
        fun be16(i: Int) = (at(i) shl 8) or at(i + 1)
        fun be32(i: Int) = (be16(i) shl 16) or be16(i + 2)
        if (b.size > 24 && at(0) == 0x89 && at(1) == 'P'.code) return maxOf(be32(16), be32(20))
        if (at(0) == 0xff && at(1) == 0xd8) {
            var i = 2
            while (i + 9 < b.size) {
                if (at(i) != 0xff) {
                    i++
                    continue
                }
                val marker = at(i + 1)
                if (marker in 0xc0..0xcf && marker != 0xc4 && marker != 0xc8 && marker != 0xcc) return maxOf(be16(i + 5), be16(i + 7))
                i += 2 + be16(i + 2)
            }
        }
        throw AssertionError("the image's size cannot be read (${b.size} bytes)")
    }

    // ---- helpers: playlists of the case's own ----------------------------------------------------------------

    /** Makes a playlist of [songIds] named `it-i026-<random>`, runs [block] with its id and always deletes it. */
    private fun <T> withPlaylist(songIds: List<String>, block: (String) -> T): T {
        val client = subsonic
        val name = uniqueName()
        try {
            scenario("createPlaylist", "temporary", "creates a playlist of the case's own")
            ok(client.playlistClient.createPlaylist(null, name, ArrayList(songIds)))
            scenario("getPlaylists", "lookup", "finds the playlist the case made by its name")
            val id = ok(client.playlistClient.getPlaylists()).playlists?.playlists.orEmpty().first { it.name == name }.id
            return block(id)
        } finally {
            try {
                scenario("getPlaylists", "cleanup", "finds the playlist the case made by its name")
                for (leftover in ok(client.playlistClient.getPlaylists()).playlists?.playlists.orEmpty().filter { it.name == name }) {
                    scenario("deletePlaylist", "cleanup", "removes the playlist this case made")
                    envelopeOf(client.playlistClient.deletePlaylist(leftover.id))
                }
            } catch (e: Exception) {
                measure("cleanup of the playlist failed: ${e.javaClass.simpleName}")
            }
        }
    }

    // ---- helpers: reading a media URL directly ---------------------------------------------------------------

    private class Fetched(val status: Int, val contentType: String?, val bytes: ByteArray) {
        override fun toString(): String = "Fetched($status, ${bytes.size} bytes)"
    }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    /** GET [url]; at most [limit] bytes of the body are kept. Redirects are reported, not followed. */
    private fun fetch(url: String, limit: Long = Long.MAX_VALUE): Fetched {
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val source = response.body.source()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (total < limit) {
                val read = source.read(buffer, 0, minOf(buffer.size.toLong(), limit - total).toInt())
                if (read < 0) break
                out.write(buffer, 0, read)
                total += read
            }
            return Fetched(response.code, response.header("Content-Type"), out.toByteArray())
        }
    }

    companion object {
        private const val PAGE = 500
        private const val CAPABILITY_SERVER_ID = "it-i026"

        // The words of the dataset's lyrics (spec.yaml `lyrics`), one entry per line, as the servers send them.
        private val EMBEDDED = listOf("The kettle sings to an empty room", "Nobody asked it to", "Steam writes a name on the window", "And the window forgets it too")
        private val TIMED = listOf("Count the lamps along the quay", "One for each year we waited", "The water keeps the time for us", "Even when we leave it unmeasured")
        private val PLAIN = listOf("A page with no tune", "Read it slowly", "Nobody is counting the beats")
        private val SIDECAR = listOf("Sidecar copy: the door opens inward", "Sidecar copy: and the light comes in sideways", "Sidecar copy: nobody leaves the room")
        private val EMBEDDED_BOTH = listOf("Embedded copy: the door opens inward", "Embedded copy: and the light comes in sideways")

        /** An id of the right shape for every server that no item has. */
        private const val MISSING_ID = "it-i026-missing-987654"

        /** The radio stream of the `aux` services as the host reaches it (the client plays it itself): aux/README.md. */
        private const val RADIO_STREAM = "http://127.0.0.1:4632/test.ogg"
        private const val RADIO_HOME = "http://127.0.0.1:4632/"

        /** The podcast feed as the servers reach it, inside the Docker network (aux/README.md). */
        private const val FEED_URL = "http://feed/feed.xml"
        private const val FEED_TITLE = "Harbour Lane Tales"

        /** The name under which a request for the feed's own file is noted. */
        private const val FEED = "feed"

        /** The largest episode a case saves: the route and the case hold it in memory. */
        private const val MAX_EPISODE_BYTES = 50L * 1024 * 1024
        private val FEED_EPISODES = listOf("The Lamplighter's Map", "A Bell for the Baker", "Seven Gulls and a Ledger")
    }
}
