@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.remote.SubsonicLibraryApi
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.OpenFinding
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.bookmarks.BookmarksClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Bookmark
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.PlayQueue
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.Starred2
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.protocol.WriteTransport
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import kotlinx.coroutines.runBlocking
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Date
import kotlin.math.abs
import kotlin.random.Random

/**
 * INTEG-025: the real API client against each live server for favourites, ratings, plays, bookmarks and the play
 * queue (inventory areas FAV and HIST: TC-FAV-01-I to TC-FAV-10-I, TC-HIST-01-I to TC-HIST-11-I). Every request goes
 * through [LiveRoute], so a `-PserverRecord=true` run records it; without the switch it only forwards.
 *
 * What is run, by group:
 * - **Favourites** (FEAT-FAV-01 to 06, 09, 10; SUB-ANNOT-001): `star` and `unstar` of a song (`id`), an album
 *   (`albumId`) and an artist (`artistId`), one id per request, read back with `getStarred2` (the item is there with a
 *   `starred` date, and gone after `unstar`); two stars in a row keep their dates in order; the starred album and artist
 *   open with `getAlbum` and `getArtist`, which is what the offline copy and the home download row do.
 * - **The offline outbox** (FEAT-FAV-04; F-10): what a replay meets: a repeated `star` or `unstar`, and an item that
 *   is gone. The outbox deletes a row on any answer with `status` failed and keeps it on an HTTP error for ever, so the
 *   cases print how each server answers, and require the HTTP status to be a 2xx for a repeat.
 * - **Ratings** (FEAT-FAV-07, 08; SUB-ANNOT-002; F-11, F-14): `setRating` 1 to 5 and 0 on a song, read back with
 *   `getSong`; the same on an album through `id` (what the album menu sends). Ampache drops `rating=0` (F-11), so the
 *   plain zero case is skipped there as `open finding` and its twin, which runs only there, carries `@OpenFinding`.
 * - **Plays** (FEAT-HIST-01, 02; SUB-ANNOT-003; F-26): `scrobble` as "now playing" (`submission=false`, no `time`), as
 *   a play (`submission=true`) and as a play with `time` (a raw request). The play count before and after each call is
 *   printed per server; F-26 (Gonic counts "now playing") belongs to INTEG-032 and is only recorded here. SYNC-003:
 *   a play sent later is stored at its time (the song's `played` date, the play count +1), two plays sent one right
 *   after the other keep their own times, and the same song twice in a row is counted twice except where the server
 *   skips it (Ampache).
 * - **Bookmarks** (FEAT-HIST-05 to 08; SUB-QUEUE-002): `createBookmark` with a song id and a position in milliseconds,
 *   `getBookmarks` (the entry, the position, `created` and `changed`), a second `createBookmark` that replaces the
 *   first, the entry's album that opens with `getAlbum` (resume from a card), and `deleteBookmark`.
 * - **The play queue** (FEAT-HIST-10, 11; SUB-QUEUE-001): `savePlayQueue` as the GET and as the form POST (which is
 *   what a server that declares `formPost` gets: the whole queue in the body), a long queue of 300 songs, and
 *   `getPlayQueue` with `entry`, `current` and `position`; an account that never saved gets no queue (an exclusive case).
 * - **Ids** (SUB-ID-001, F-14): each call above uses the id kind the operation names (a media file for `scrobble`
 *   and `createBookmark`, `albumId` and `artistId` for `star`); the wrong kinds (an album id where a file is due) and
 *   ids that no item has are sent too, and what each server answers is printed.
 *
 * Not testable at the API: the scrobbling switch (FEAT-HIST-03) and the queue syncing switch (FEAT-HIST-09) are client
 * settings that decide whether a request is sent; their cases are skipped as `not applicable`.
 *
 * What a server is expected to do comes from `ServerExpectations` (the extensions it declares: `formPost`; the
 * accounts) and from the dataset (`tools/api-compat/dataset/spec.yaml`: the albums, songs and artists named below). The
 * few differences that the expectations do not hold (a server that drops a zero rating, one that keeps no position or
 * no order of a saved queue, one that needs a gap between two saves) are in [affectedBy], [positionKept], [orderKept]
 * and [savesNeedAGap], measured on the live servers on 2026-11-25. Questions where the servers differ (an item that is
 * gone, an album id where a file id is due) are printed per server and asserted only as "answered, no server error".
 *
 * Every case is run, or skipped with a ledger reason. Open findings: F-11 (a rating of 0 on Ampache). F-10 and F-14
 * are decisions of the client (which answers delete an outbox row, which ids are sent): the cases establish what each
 * server answers. F-26 is recorded.
 *
 * Shared servers: the cases write only to the `USER` account and restore what they changed (a star is undone, a
 * rating returns to its previous value, a bookmark to its previous position or is deleted, the saved queue returns to
 * the previous queue). No case asserts on state another suite can change: never on the whole starred list, on the
 * bookmarks of other songs, or on the queue beyond the write the case has just made. The case about an account that
 * never saved a queue runs only in an exclusive run (`CITHARA_IT_EXCLUSIVE=true`).
 *
 * Nothing prints a credential, a request line or an address; messages name statuses, codes and counts.
 */
@RunWith(AndroidJUnit4::class)
class INTEG025Suite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val expectations get() = sut.expectations

    // ---- what the dataset holds (tools/api-compat/dataset/spec.yaml) -----------------------------------------
    //
    // Items no other suite is known to write to; every case restores what it changes anyway.

    private companion object {
        const val STAR_ALBUM_OF_SONGS = "Harbour Lights"
        const val STAR_SONG = "Slack Water"
        const val STAR_SONG_2 = "Gulls Over Pier Nine"
        const val STAR_ALBUM = "Two Windows"
        const val STAR_ARTIST = "Lumen Fields"
        const val RATE_ALBUM = "Long Road Home"
        const val RATE_SONG = "Short Way Home"
        const val PLAY_SONG = "Foghorn Overture"
        const val BOOKMARK_SONG = "Open Shutters"
        const val BOOKMARK_SONG_2 = "Her Side of the Glass"
        /** Small albums whose songs the plays with a past `time` go to (other suites browse them; this is the only one that plays them). */
        val TIME_ALBUMS = setOf(
            "Orchard Suite", "Summer Tape", "Midnight Mixtape", "Rainy Day Sampler", "Sparks & Embers + Ashes #3 (100% Live)",
            "Café Nocturne", "Format Sampler", "Words Without Music", "Loose Ends",
        )
        const val QUEUE_ALBUM = "Two Windows"
        const val LONG_QUEUE_ALBUM = "Short Cuts"
        const val BOOKMARK_POSITION = 90_000L
        const val BOOKMARK_POSITION_2 = 95_500L
        // Inside the duration of every song of the albums used: Ampache cuts the position to the song's duration.
        const val QUEUE_POSITION = 12_500L
        const val LONG_QUEUE_POSITION = 500L

        /**
         * Ampache stores `current` of a save only some time after the previous save (matrix Q-05 says 2 s; measured
         * on 2026-11-25: 2.2 s is not enough, the song is lost and no position is kept, 3.5 s is).
         */
        const val SAVE_GAP_MS = 3_500L

        @Volatile
        var lastSaveAt = 0L

        fun stamp(millis: Long): String = Instant.ofEpochMilli(millis).toString()
    }

    // ---- findings and per-server facts that the expectations do not hold -------------------------------------

    /** Servers a finding lists, confirmed on the live servers on 2026-11-25. */
    private fun affectedBy(finding: String): Boolean = sut.name in when (finding) {
        "F-11" -> setOf("ampache") // rating=0 is dropped by the server (error 10): a rating cannot be cleared
        else -> emptySet()
    }

    /** The plain case of a behaviour that a finding lists for some servers: skipped there, the twin runs instead. */
    private fun skipWhereOpen(finding: String, twin: String) {
        if (affectedBy(finding)) {
            SkipLedger.skip(SkipCategory.OPEN_FINDING, "${expectations.displayName} is listed by $finding: $twin covers it")
        }
    }

    /** The case with `@OpenFinding`: it runs only where the finding lists the server. */
    private fun runOnlyWhereOpen(finding: String) {
        if (!affectedBy(finding)) notApplicable("$finding does not list ${expectations.displayName}: the plain case covers it")
    }

    /** True when `getPlayQueue` gives back the position that `savePlayQueue` was sent (matrix Q-04, Q-05: not on LMS). */
    private val positionKept: Boolean get() = sut.name != "lms"

    /**
     * True when `getPlayQueue` lists the entries in the order they were saved and `current` is still the saved song.
     * LMS lists them in an order of its own and, as measured on 2026-11-25, then names another entry as `current`
     * (matrix Q-04: "entry order is not guaranteed"); the other four servers keep both.
     */
    private val orderKept: Boolean get() = sut.name != "lms"

    /** True when a save within [SAVE_GAP_MS] of the previous one loses its `current` and position (Ampache, matrix Q-05). */
    private val savesNeedAGap: Boolean get() = sut.name == "ampache"

    // ---- helpers ---------------------------------------------------------------------------------------------

    private fun user(): ServerUnderTest.Account = sut.assumeAccount(AccountRole.USER)

    private fun notApplicable(reason: String): Nothing = SkipLedger.skip(SkipCategory.NOT_APPLICABLE, reason)

    private fun needsConfiguration(reason: String): Nothing = SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, reason)

    private fun measure(text: String) = println("INTEG-025 measure: ${expectations.name} $text")

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, name, expected = expected)
    }

    private val exclusiveRun: Boolean get() = System.getenv("CITHARA_IT_EXCLUSIVE") == "true"

    /** What a call got: the HTTP status and, for a 2xx with a body, the envelope. */
    private class Answer(val http: Int, val envelope: SubsonicResponse?) {
        val accepted: Boolean get() = http in 200..299 && envelope?.status == ResponseStatus.OK
        val code: Int? get() = envelope?.error?.code

        fun describe(): String = when {
            envelope == null -> "HTTP $http without an envelope"
            envelope.status == ResponseStatus.OK -> "HTTP $http ok"
            else -> "HTTP $http ${envelope.status} error ${code ?: "without a code"}"
        }

        override fun toString(): String = describe()
    }

    private fun answer(call: Call<ApiResponse>): Answer {
        val response = call.execute()
        return Answer(response.code(), if (response.isSuccessful) response.body()?.subsonicResponse else null)
    }

    private fun assertAccepted(label: String, got: Answer) {
        assertTrue("$label: not accepted (${got.describe()})", got.accepted)
    }

    /**
     * The answer to a call that may be refused or accepted, by server: no server error, and an HTTP 2xx has an envelope
     * (a refusal is `failed` with a code; LMS also answers some refusals as a bare HTTP 4xx).
     */
    private fun assertAnswered(label: String, got: Answer) {
        assertTrue("$label: ${got.describe()} is a server error", got.http < 500)
        if (got.http in 200..299) {
            assertNotNull("$label: ${got.describe()}", got.envelope)
            if (!got.accepted) assertNotNull("$label: a failed answer has no error code", got.code)
        }
    }

    /** The envelope of a call that must be accepted. */
    private fun envelope(label: String, call: Call<ApiResponse>): SubsonicResponse {
        val got = answer(call)
        assertAccepted(label, got)
        return got.envelope!!
    }

    /** What a raw answer says, read from JSON (`"status":"failed"`, `"code":70`). */
    private class Reading(val http: Int, val status: String?, val code: Int?, val body: String) {
        val accepted: Boolean get() = http in 200..299 && status == "ok"

        fun describe(): String = "HTTP $http ${status ?: "no status"}${code?.let { " error $it" }.orEmpty()}"

        override fun toString(): String = describe()
    }

    private fun read(raw: LiveRoute.RawAnswer): Reading {
        val body = raw.body
        val status = Regex("\"status\"\\s*:\\s*\"(\\w+)\"").find(body)?.groupValues?.get(1)
            ?: Regex("status=\"(\\w+)\"").find(body)?.groupValues?.get(1)
        val code = Regex("\"error\"\\s*:\\s*\\{[^}]*?\"code\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toInt()
            ?: Regex("<error\\s[^>]*?code=\"(\\d+)\"").find(body)?.groupValues?.get(1)?.toInt()
        return Reading(raw.status, status, code, body)
    }

    /** A raw GET with the credentials of [client] (the route's `get` adds none), through the route. */
    private fun rawCall(client: Subsonic, operation: String, vararg query: Pair<String, String>): Reading =
        read(live.get(operation, client.params.toList() + query.toList()))

    private fun drain() {
        live.takeRequests()
    }

    // ---- helpers: what is on the server ----------------------------------------------------------------------

    private val albumCache = HashMap<String, List<AlbumID3>>()

    private fun albumsNamed(client: Subsonic, name: String): List<AlbumID3> = albumCache.getOrPut(name) {
        scenario("getAlbumList2", "lookup", "the albums of the dataset by name")
        val list = envelope("getAlbumList2", client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null))
            .albumList2?.albums.orEmpty()
        list.filter { it.name == name }
    }

    private fun albumNamed(client: Subsonic, name: String): AlbumID3 =
        albumsNamed(client, name).firstOrNull() ?: needsConfiguration("the dataset album '$name' is not on ${expectations.name}: load the dataset (tools/api-compat)")

    /** The songs of every album called [name], in disc and track order (Gonic files each disc directory as an album). */
    private fun songsOfAlbum(client: Subsonic, name: String): List<Child> {
        val albums = albumsNamed(client, name)
        if (albums.isEmpty()) needsConfiguration("the dataset album '$name' is not on ${expectations.name}: load the dataset (tools/api-compat)")
        return albums.flatMap {
            scenario("getAlbum", "lookup", "the songs of an album of the dataset")
            envelope("getAlbum", client.browsingClient.getAlbum(it.id!!)).album?.songs.orEmpty()
        }.sortedWith(compareBy({ it.discNumber ?: 1 }, { it.track ?: 0 }))
    }

    private fun songTitled(client: Subsonic, album: String, title: String): Child =
        songsOfAlbum(client, album).firstOrNull { it.title == title }
            ?: needsConfiguration("the dataset song '$title' is not on ${expectations.name}: load the dataset (tools/api-compat)")

    private fun artistNamed(client: Subsonic, name: String): String {
        scenario("getArtists", "lookup", "the artist index")
        val index = envelope("getArtists", client.browsingClient.getArtists()).artists
        return index?.indices.orEmpty().flatMap { it.artists.orEmpty() }.firstOrNull { it.name == name }?.id
            ?: needsConfiguration("the dataset artist '$name' is not on ${expectations.name}: load the dataset (tools/api-compat)")
    }

    /** An id of the right shape for this server that no item has: a real id with its digits replaced. */
    private fun missingIdLike(realId: String): String {
        val digits = Regex("\\d+$").find(realId) ?: return "zz-it-i025-missing"
        return realId.substring(0, digits.range.first) + "987654"
    }

    // ---- helpers: favourites ---------------------------------------------------------------------------------

    /** The kinds of item that `star` takes, with the parameter that names each (SUB-ID-001). */
    private enum class Kind(val label: String, val parameter: String) {
        SONG("song", "id"),
        ALBUM("album", "albumId"),
        ARTIST("artist", "artistId"),
    }

    private fun others(kind: Kind): Array<String> = Kind.entries.filter { it != kind }.map { it.parameter }.toTypedArray()

    private fun starCall(client: Subsonic, kind: Kind, id: String, on: Boolean): Call<ApiResponse> {
        val annotation = client.mediaAnnotationClient
        val song = if (kind == Kind.SONG) id else null
        val album = if (kind == Kind.ALBUM) id else null
        val artist = if (kind == Kind.ARTIST) id else null
        return if (on) annotation.star(song, album, artist) else annotation.unstar(song, album, artist)
    }

    private fun setStar(client: Subsonic, kind: Kind, id: String, on: Boolean, name: String, expected: String): Answer {
        scenario(if (on) "star" else "unstar", "${kind.label}-$name", expected)
        return answer(starCall(client, kind, id, on))
    }

    private fun starred(client: Subsonic, name: String): Starred2 {
        scenario("getStarred2", name, "the starred songs, albums and artists of the account, each with a starred date")
        return envelope("getStarred2", client.albumSongListClient.getStarred2()).starred2 ?: Starred2()
    }

    private fun starDateOf(list: Starred2, kind: Kind, id: String): Pair<Boolean, Date?> = when (kind) {
        Kind.SONG -> list.songs.orEmpty().firstOrNull { it.id == id }.let { (it != null) to it?.starred }
        Kind.ALBUM -> list.albums.orEmpty().firstOrNull { it.id == id }.let { (it != null) to it?.starred }
        Kind.ARTIST -> list.artists.orEmpty().firstOrNull { it.id == id }.let { (it != null) to it?.starred }
    }

    private fun isStarred(client: Subsonic, kind: Kind, id: String, name: String): Boolean =
        starDateOf(starred(client, name), kind, id).first

    /**
     * Runs [body] on an item that is not starred, and puts the star back as it was: an item that was starred before is
     * unstarred first and starred again at the end.
     */
    private fun <T> keepingStarState(client: Subsonic, kind: Kind, id: String, body: () -> T): T {
        val was = isStarred(client, kind, id, "before")
        try {
            if (was) setStar(client, kind, id, false, "prepare", "unstar of an item the case starts with")
            return body()
        } finally {
            runCatching {
                if (isStarred(client, kind, id, "restore") != was) {
                    setStar(client, kind, id, was, "restore", "the star put back as it was")
                }
            }
        }
    }

    private fun idOf(client: Subsonic, kind: Kind): String = when (kind) {
        Kind.SONG -> songTitled(client, STAR_ALBUM_OF_SONGS, STAR_SONG).id
        Kind.ALBUM -> albumNamed(client, STAR_ALBUM).id!!
        Kind.ARTIST -> artistNamed(client, STAR_ARTIST)
    }

    // ---- helpers: ratings ------------------------------------------------------------------------------------

    private fun setRating(client: Subsonic, id: String, rating: Int, name: String, expected: String): Answer {
        scenario("setRating", name, expected)
        return answer(client.mediaAnnotationClient.setRating(id, rating))
    }

    private fun songRatingOf(client: Subsonic, id: String): Int {
        scenario("getSong", "rating-read-back", "the song with its userRating")
        return envelope("getSong", client.browsingClient.getSong(id)).song?.userRating ?: 0
    }

    private fun albumRatingOf(client: Subsonic, id: String): Int {
        scenario("getAlbum", "rating-read-back", "the album with its userRating")
        return envelope("getAlbum", client.browsingClient.getAlbum(id)).album?.userRating ?: 0
    }

    /** Runs [body], then puts the rating back to what [read] gave before. A rating that cannot be cleared stays. */
    private fun <T> keepingRating(client: Subsonic, id: String, read: () -> Int, body: () -> T): T {
        val previous = read()
        try {
            return body()
        } finally {
            runCatching {
                if (read() != previous) setRating(client, id, previous, "restore", "the rating put back as it was")
            }
        }
    }

    // ---- helpers: plays --------------------------------------------------------------------------------------

    private fun playCountOf(client: Subsonic, id: String): Long? {
        scenario("getSong", "play-count", "the song with its playCount")
        return envelope("getSong", client.browsingClient.getSong(id)).song?.playCount
    }

    /** True when the server skips a play of the song that the previous play of the same client was (Ampache: that play, or one under 5 s earlier). */
    private val skipsTheSameSongInARow: Boolean get() = sut.name == "ampache"

    /** What `getSong` says of the plays of a song: the count and the `played` date (null when absent or not a date). */
    private class SongPlays(val count: Long, val playedMs: Long?, val playedRaw: String?) {
        fun playedText(): String = playedMs?.let { stamp(it) } ?: (playedRaw?.let { "unreadable ($it)" } ?: "absent")
    }

    /** `getSong` as a raw call: the model has no `played`. The scenario [name] is the fixture of the read. */
    private fun playsOf(client: Subsonic, id: String, name: String): SongPlays {
        scenario("getSong", name, "the song with its playCount and its played date")
        val got = rawCall(client, "getSong", "id" to id)
        assertTrue("getSong for the plays of a song: ${got.describe()}", got.accepted)
        val count = Regex("\"playCount\"\\s*:\\s*(\\d+)").find(got.body)?.groupValues?.get(1)?.toLong() ?: 0L
        // A song never played has no date, or an empty one (Gonic, LMS, Nextcloud Music).
        val raw = Regex("\"played\"\\s*:\\s*\"([^\"]*)\"").find(got.body)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        val millis = raw?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
        return SongPlays(count, millis, raw)
    }

    /** A time [seconds] ago, in whole seconds, as milliseconds since 1970 (what `time` carries). Never in the future. */
    private fun secondsAgo(seconds: Long): Long = (System.currentTimeMillis() / 1000 - seconds) * 1000

    private var timeSongs: List<Child>? = null

    /**
     * A song of the small dataset albums in [TIME_ALBUMS] that was never played, or else one whose `played` is earlier
     * than [notAfter]; the start is random. Never-played songs go first because Ampache skips a play when the previous
     * play of the client before that time is the same song: a song played a few minutes ago by an earlier run can be
     * that song. Songs of [taken] are left out. The lookups have scenario names of their own: the shared `lookup`
     * ones would overwrite the fixtures that other cases recorded.
     */
    private fun songPlayedBefore(client: Subsonic, notAfter: Long, taken: Set<String> = emptySet()): Child {
        val songs = timeSongs ?: run {
            scenario("getAlbumList2", "played-album-lookup", "the albums of the dataset by name, to find the albums whose songs are played")
            val albums = envelope("getAlbumList2", client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null))
                .albumList2?.albums.orEmpty().filter { it.name in TIME_ALBUMS }
            albums.flatMap {
                scenario("getAlbum", "played-songs-lookup", "the songs of an album whose songs are played")
                envelope("getAlbum", client.browsingClient.getAlbum(it.id!!)).album?.songs.orEmpty()
            }.also { timeSongs = it }
        }
        if (songs.size < 8) needsConfiguration("the dataset albums $TIME_ALBUMS have ${songs.size} songs on ${expectations.name}: load the dataset (tools/api-compat)")
        val start = Random.nextInt(songs.size)
        val order = songs.indices.map { songs[(start + it) % songs.size] }.filter { it.id !in taken }
        val played = mutableListOf<Pair<Child, Long>>()
        for (song in order) {
            val at = playsOf(client, song.id, "played-lookup").playedMs ?: return song
            played.add(song to at)
        }
        return played.firstOrNull { it.second < notAfter - 2_000L }?.first
            ?: throw AssertionError("no song of $TIME_ALBUMS on ${expectations.name} was played before ${stamp(notAfter)}")
    }

    /** Ampache ignores a scrobble less than 2 s after a `savePlayQueue` of the user; the suite's saves are spaced the same way. */
    private fun awaitAfterQueueSave() {
        val wait = SAVE_GAP_MS - (System.currentTimeMillis() - lastSaveAt)
        if (wait > 0) Thread.sleep(wait)
    }

    private fun assertPlayedAt(label: String, expected: Long, after: SongPlays) {
        val played = after.playedMs
        assertNotNull("$label: the song has no readable played date (${after.playedText()})", played)
        assertTrue("$label: played is ${after.playedText()}, expected ${stamp(expected)} within 1 s", abs(played!! - expected) <= 1_000L)
    }

    /** What the `played` date became, for the report: the sent time, the arrival time, unchanged, or another value. */
    private fun describePlayed(played: Long?, before: Long?, expected: Long, sentAt: Long, receivedAt: Long): String = when {
        played == null -> "played is absent or unreadable"
        abs(played - expected) <= 1_000L -> "played is the sent time"
        played == before -> "played is unchanged"
        played in (sentAt - 2_000L)..(receivedAt + 2_000L) -> "played is the arrival time"
        else -> "played is another value, ${played - expected} ms from the sent time"
    }

    // ---- helpers: bookmarks and the play queue ---------------------------------------------------------------

    private fun bookmarksOf(client: Subsonic, name: String): List<Bookmark> {
        scenario("getBookmarks", name, "the bookmarks of the account, as one object or as an array")
        return envelope("getBookmarks", client.bookmarksClient.getBookmarks()).bookmarks?.bookmarks.orEmpty()
    }

    private fun bookmarkOf(client: Subsonic, id: String, name: String): Bookmark? =
        bookmarksOf(client, name).filter { it.entry?.id == id }.also { assertTrue("${it.size} bookmarks for one song", it.size <= 1) }.firstOrNull()

    /** The bookmark of [id] is back to [previous]: put again at its position, or deleted when there was none. */
    private fun restoreBookmark(client: Subsonic, id: String, previous: Bookmark?) = runCatching {
        if (previous != null) {
            scenario("createBookmark", "restore", "the bookmark put back as it was")
            answer(client.bookmarksClient.createBookmark(id, previous.position))
        } else if (bookmarkOf(client, id, "restore") != null) {
            scenario("deleteBookmark", "restore", "the bookmark of the case removed")
            answer(client.bookmarksClient.deleteBookmark(id))
        }
    }

    /** The bookmarks client with the transport fixed: the GET, or the form POST of a server that declares `formPost`. */
    private fun bookmarks(client: Subsonic, formPost: Boolean): BookmarksClient =
        BookmarksClient(client, if (formPost) WriteTransport.formPost() else WriteTransport.get())

    private fun playQueueOf(client: Subsonic, name: String): PlayQueue? {
        scenario("getPlayQueue", name, "the saved queue with entry, current and position, or none")
        return envelope("getPlayQueue", client.bookmarksClient.getPlayQueue()).playQueue
    }

    private fun saveQueue(client: Subsonic, formPost: Boolean, ids: List<String>, current: String?, position: Long, name: String): Answer {
        scenario("savePlayQueue", name, "the queue saved with the ids in order, current and position")
        if (savesNeedAGap) {
            val wait = SAVE_GAP_MS - (System.currentTimeMillis() - lastSaveAt)
            if (wait > 0) Thread.sleep(wait)
        }
        try {
            return answer(bookmarks(client, formPost).savePlayQueue(ids, current, position))
        } finally {
            lastSaveAt = System.currentTimeMillis()
        }
    }

    /**
     * What a read-back queue is checked for: the saved songs (as a set and in number), and, where the server keeps them
     * ([orderKept], [positionKept]), the order, `current` and the position. The order and `current` found are printed.
     */
    private fun assertQueueReadBack(label: String, saved: List<String>, current: String, position: Long, back: PlayQueue?) {
        assertNotNull("getPlayQueue gave no queue after savePlayQueue ($label)", back)
        val backIds = back!!.entries.orEmpty().map { it.id }
        assertEquals("the number of entries ($label)", saved.size, backIds.size)
        assertEquals("the saved songs ($label)", saved.toSet(), backIds.toSet())
        measure(
            "saved queue ($label): order ${if (backIds == saved) "kept" else "not kept"}, " +
                "current is entry ${saved.indexOf(current)} of the save and ${backIds.indexOf(back.current)} of the answer " +
                "(${if (back.current == current) "the saved song" else "another song"}), " +
                "position ${back.position} for $position",
        )
        if (orderKept) {
            assertEquals("the order of the saved songs ($label)", saved, backIds)
            assertEquals("current ($label)", current, back.current)
        } else {
            assertTrue("current ($label) is not one of the entries", back.current in backIds)
        }
        if (positionKept) {
            val got = back.position ?: -1L
            assertTrue("position read back is $got for $position ($label)", got in (position - 1_000)..position)
        }
    }

    /** Runs [body] and puts the queue back: saved again as it was, or cleared (a save without ids) when there was none. */
    private fun <T> keepingQueue(client: Subsonic, body: () -> T): T {
        val previous = playQueueOf(client, "before")
        try {
            return body()
        } finally {
            runCatching {
                val ids = previous?.entries.orEmpty().map { it.id }
                saveQueue(client, false, ids, previous?.current?.takeIf { ids.isNotEmpty() }, previous?.position ?: 0L, "restore")
            }
        }
    }

    // ==== Favourites (FEAT-FAV-01, 02, 03; SUB-ANNOT-001) ====================================================

    /**
     * Star and unstar of one item: the call carries the parameter of its kind and no other id; the item is in
     * `getStarred2` with a `starred` date after `star` and gone after `unstar`.
     */
    private fun starAndUnstar(kind: Kind) {
        val client = live.client(user())
        val id = idOf(client, kind)
        keepingStarState(client, kind, id) {
            drain()
            val on = setStar(client, kind, id, true, "star", "star answers ok for the ${kind.label} (the id in ${kind.parameter})")
            assertAccepted("star of the ${kind.label}", on)
            RequestAssertions.of(live.takeRequests().single())
                .method("GET").operation("star").parameter(kind.parameter, id).lacksParameters(*others(kind))

            val (listed, date) = starDateOf(starred(client, "read-back"), kind, id)
            assertTrue("the starred ${kind.label} is not in getStarred2", listed)
            assertNotNull("the starred ${kind.label} has no starred date: Cithara shows no item without one", date)

            drain()
            val off = setStar(client, kind, id, false, "unstar", "unstar answers ok for the ${kind.label}")
            assertAccepted("unstar of the ${kind.label}", off)
            RequestAssertions.of(live.takeRequests().single())
                .method("GET").operation("unstar").parameter(kind.parameter, id).lacksParameters(*others(kind))
            assertFalse("the unstarred ${kind.label} is still in getStarred2", starDateOf(starred(client, "after-unstar"), kind, id).first)
        }
    }

    /** TC-FAV-01-I: `star(id=<song>)` and `unstar`, read back with `getStarred2`. */
    @Test
    @SpecRequirement("SUB-ANNOT-001", "SUB-ID-001")
    fun aSongIsStarredAndUnstarredById() = starAndUnstar(Kind.SONG)

    /** TC-FAV-02-I: `star(albumId=<album>)` (the ID3 album id goes in `albumId`) and `unstar`. */
    @Test
    @SpecRequirement("SUB-ANNOT-001", "SUB-ID-001")
    fun anAlbumIsStarredAndUnstarredByAlbumId() = starAndUnstar(Kind.ALBUM)

    /** TC-FAV-03-I: `star(artistId=<artist>)` and `unstar`. */
    @Test
    @SpecRequirement("SUB-ANNOT-001", "SUB-ID-001")
    fun anArtistIsStarredAndUnstarredByArtistId() = starAndUnstar(Kind.ARTIST)

    // ==== The offline outbox: what a replay meets (FEAT-FAV-04; F-10) ========================================

    /**
     * TC-FAV-04-I: the outbox sends the newest row of an item, one request each, also when the item already has that
     * state. A repeated `star` or `unstar` must end in the same state and must be answered with an HTTP 2xx: the outbox
     * keeps a row for ever on any other HTTP status, and deletes it on `status` failed whatever the code (F-10).
     */
    @Test
    @SpecRequirement("SUB-ANNOT-001")
    fun aRepeatedStarOrUnstarEndsInTheSameStateWithAnHttpSuccess() {
        val client = live.client(user())
        val id = idOf(client, Kind.SONG)
        keepingStarState(client, Kind.SONG, id) {
            assertAccepted("the first star", setStar(client, Kind.SONG, id, true, "first", "the first star of the replay"))
            val again = setStar(client, Kind.SONG, id, true, "repeat", "a star of an item that is already starred (an outbox replay)")
            measure("a repeated star: ${again.describe()}")
            assertTrue("a repeated star is answered with ${again.describe()}: the outbox would keep the row for ever", again.http in 200..299)
            assertTrue("the song is not starred after two stars", isStarred(client, Kind.SONG, id, "after-repeat"))

            assertAccepted("the first unstar", setStar(client, Kind.SONG, id, false, "first", "the first unstar of the replay"))
            val unstarAgain = setStar(client, Kind.SONG, id, false, "repeat", "an unstar of an item that is not starred (an outbox replay)")
            measure("a repeated unstar: ${unstarAgain.describe()}")
            assertTrue("a repeated unstar is answered with ${unstarAgain.describe()}: the outbox would keep the row for ever", unstarAgain.http in 200..299)
            assertFalse("the song is starred after two unstars", isStarred(client, Kind.SONG, id, "after-repeat"))
        }
    }

    /**
     * TC-FAV-04-I (an item that is gone): a like of an item the server no longer has. Cithara deletes the row on a
     * failed envelope (code 70 is the one that means "gone") and keeps it on an HTTP error, so the class of the answer is
     * the fact; it is printed per operation and kind. Some servers refuse it (error 70), some accept it and do nothing
     * (Navidrome), so the case asks only for an answer that is not a server error.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-001", "SUB-RESP-003")
    fun aStarOfAnItemThatIsGoneIsAnsweredWithoutAServerError() {
        val client = live.client(user())
        val song = idOf(client, Kind.SONG)
        val album = idOf(client, Kind.ALBUM)
        val artist = idOf(client, Kind.ARTIST)
        val missing = mapOf(Kind.SONG to missingIdLike(song), Kind.ALBUM to missingIdLike(album), Kind.ARTIST to missingIdLike(artist))
        for (kind in Kind.entries) {
            for (on in listOf(true, false)) {
                val got = setStar(client, kind, missing.getValue(kind), on, "missing", "a ${if (on) "star" else "unstar"} of a ${kind.label} id that no item has")
                measure("${if (on) "star" else "unstar"} of a missing ${kind.label} id: ${got.describe()}")
                assertAnswered("${if (on) "star" else "unstar"} of a missing ${kind.label} id", got)
            }
        }
    }

    // ==== Starred lists and the offline copy (FEAT-FAV-05, 06, 09, 10) ========================================

    /**
     * TC-FAV-05-I: the starred songs list is `getStarred2` songs with their `starred` date, which Cithara sorts newest
     * first. Two songs starred one after the other come back with dates in that order (equal when the server keeps
     * whole seconds), and each song carries what a row shows.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-001")
    fun twoStarredSongsKeepTheirStarOrder() {
        val client = live.client(user())
        val first = songTitled(client, STAR_ALBUM_OF_SONGS, STAR_SONG)
        val second = songTitled(client, STAR_ALBUM_OF_SONGS, STAR_SONG_2)
        keepingStarState(client, Kind.SONG, first.id) {
            keepingStarState(client, Kind.SONG, second.id) {
                assertAccepted("star of the first song", setStar(client, Kind.SONG, first.id, true, "order-first", "the first of two stars"))
                Thread.sleep(1_100) // a server that keeps whole seconds then gives two different dates
                assertAccepted("star of the second song", setStar(client, Kind.SONG, second.id, true, "order-second", "the second of two stars"))

                val list = starred(client, "order")
                val a = list.songs.orEmpty().firstOrNull { it.id == first.id }
                val b = list.songs.orEmpty().firstOrNull { it.id == second.id }
                assertNotNull("the first starred song is not in getStarred2", a)
                assertNotNull("the second starred song is not in getStarred2", b)
                assertNotNull("the first starred song has no starred date", a!!.starred)
                assertNotNull("the second starred song has no starred date", b!!.starred)
                assertTrue("the second star is dated before the first", !b.starred!!.before(a.starred!!))
                measure("two stars 1.1 s apart: dates ${if (b.starred!!.after(a.starred!!)) "in order" else "equal"}")
                assertEquals("title of a starred song", STAR_SONG, a.title)
                assertFalse("a starred song has no album", a.album.isNullOrBlank())
                assertFalse("a starred song has no artist", a.artist.isNullOrBlank())
            }
        }
    }

    /**
     * TC-FAV-06-I, TC-FAV-09-I, TC-FAV-10-I: the starred albums and artists lists, and what the offline copy and the home
     * download row read for each: `getAlbum` of a starred album (its songs) and `getArtist` of a starred artist (its
     * albums, from which one `getAlbum` each).
     */
    @Test
    @SpecRequirement("SUB-ANNOT-001")
    fun aStarredAlbumAndArtistOpenWithGetAlbumAndGetArtist() {
        val client = live.client(user())
        val albumId = idOf(client, Kind.ALBUM)
        val artistId = idOf(client, Kind.ARTIST)
        keepingStarState(client, Kind.ALBUM, albumId) {
            keepingStarState(client, Kind.ARTIST, artistId) {
                assertAccepted("star of the album", setStar(client, Kind.ALBUM, albumId, true, "copy", "the album the offline copy reads"))
                assertAccepted("star of the artist", setStar(client, Kind.ARTIST, artistId, true, "copy", "the artist the offline copy reads"))

                val list = starred(client, "copy")
                val album = list.albums.orEmpty().firstOrNull { it.id == albumId }
                val artist = list.artists.orEmpty().firstOrNull { it.id == artistId }
                assertNotNull("the starred album is not in getStarred2", album)
                assertNotNull("the starred artist is not in getStarred2", artist)
                assertEquals("name of the starred album", STAR_ALBUM, album!!.name)
                assertEquals("name of the starred artist", STAR_ARTIST, artist!!.name)
                assertNotNull("the starred album has no starred date", album.starred)
                assertNotNull("the starred artist has no starred date", artist.starred)

                scenario("getAlbum", "starred-album", "the starred album with its songs")
                val withSongs = envelope("getAlbum", client.browsingClient.getAlbum(albumId)).album
                assertTrue("the starred album has no songs", withSongs?.songs.orEmpty().isNotEmpty())
                scenario("getArtist", "starred-artist", "the starred artist with its albums")
                val withAlbums = envelope("getArtist", client.browsingClient.getArtist(artistId)).artist
                val albums = withAlbums?.albums.orEmpty()
                assertTrue("the starred artist has no albums", albums.isNotEmpty())
                assertTrue("the albums of the starred artist are ${albums.mapNotNull { it.name }}", albums.any { it.name == "Harbour Lights" })
                scenario("getAlbum", "starred-artist-album", "an album of the starred artist")
                assertTrue("an album of the starred artist has no songs", envelope("getAlbum", client.browsingClient.getAlbum(albums.first().id!!)).album?.songs.orEmpty().isNotEmpty())
            }
        }
    }

    // ==== Ratings (FEAT-FAV-07, 08; SUB-ANNOT-002; F-11, F-14) ===============================================

    /** TC-FAV-07-I: the rating dialog and the player bar send `setRating(id=<song>, rating=1..5)`; `getSong` reads each back. */
    @Test
    @SpecRequirement("SUB-ANNOT-002")
    fun ratingsOneToFiveAreStoredOnASong() {
        val client = live.client(user())
        val song = songTitled(client, "Long Road Home", RATE_SONG)
        keepingRating(client, song.id, { songRatingOf(client, song.id) }) {
            for (stars in 1..5) {
                drain()
                val got = setRating(client, song.id, stars, "song-$stars", "setRating $stars on a song")
                assertAccepted("setRating $stars", got)
                RequestAssertions.of(live.takeRequests().single())
                    .method("GET").operation("setRating").parameter("id", song.id).parameter("rating", stars.toString())
                assertEquals("the rating read back after setRating $stars", stars, songRatingOf(client, song.id))
            }
        }
    }

    /** TC-FAV-07-I: a rating of 0 removes the rating (spec: "or 0 to remove the rating"). */
    @Test
    @SpecRequirement("SUB-ANNOT-002")
    fun aRatingOfZeroRemovesTheRatingOfASong() {
        skipWhereOpen("F-11", "aRatingOfZeroRemovesTheRatingOfASongOnAServerThatDropsIt")
        ratingZeroRemoves()
    }

    /** F-11: Ampache drops `rating=0` (error 10), so a rating cannot be cleared; this runs only there and expects the failure. */
    @Test
    @OpenFinding("F-11")
    @SpecRequirement("SUB-ANNOT-002")
    fun aRatingOfZeroRemovesTheRatingOfASongOnAServerThatDropsIt() {
        runOnlyWhereOpen("F-11")
        ratingZeroRemoves()
    }

    private fun ratingZeroRemoves() {
        val client = live.client(user())
        val song = songTitled(client, "Long Road Home", RATE_SONG)
        keepingRating(client, song.id, { songRatingOf(client, song.id) }) {
            assertAccepted("setRating 4", setRating(client, song.id, 4, "song-4", "setRating 4 before the removal"))
            assertEquals("the rating before the removal", 4, songRatingOf(client, song.id))
            drain()
            val zero = setRating(client, song.id, 0, "song-0", "setRating 0 removes the rating")
            RequestAssertions.of(live.takeRequests().single())
                .method("GET").operation("setRating").parameter("id", song.id).parameter("rating", "0")
            measure("setRating 0: ${zero.describe()}")
            assertAccepted("setRating 0", zero)
            assertEquals("the rating after setRating 0", 0, songRatingOf(client, song.id))
        }
    }

    /**
     * TC-FAV-08-I: the album menu sends `setRating(id=<ALBUM id>, rating)`, the ID3 album id in the generic `id`
     * parameter (F-14: the spec describes it as a file or folder id). `getAlbum` reads `userRating` back. What each
     * server does is printed. SUB-ID-001.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-002", "SUB-ID-001")
    fun anAlbumIsRatedThroughIdAndClearedWithZero() {
        val client = live.client(user())
        val album = albumNamed(client, RATE_ALBUM)
        keepingRating(client, album.id!!, { albumRatingOf(client, album.id!!) }) {
            drain()
            val rated = setRating(client, album.id!!, 3, "album-3", "setRating 3 with an album id")
            measure("setRating 3 of an album id: ${rated.describe()}")
            RequestAssertions.of(live.takeRequests().single()).method("GET").operation("setRating").parameter("id", album.id!!).parameter("rating", "3")
            assertAccepted("setRating of an album id", rated)
            val stored = albumRatingOf(client, album.id!!)
            measure("album rating read back: $stored")
            assertEquals("the album rating read back after setRating 3", 3, stored)

            if (!affectedBy("F-11")) {
                assertAccepted("setRating 0 of an album id", setRating(client, album.id!!, 0, "album-0", "setRating 0 with an album id"))
                assertEquals("the album rating read back after setRating 0", 0, albumRatingOf(client, album.id!!))
            }
        }
    }

    /** SUB-ANNOT-002: a rating of an item that is gone is answered without a server error (Navidrome, Gonic and Nextcloud refuse it; LMS and Ampache accept it). */
    @Test
    @SpecRequirement("SUB-ANNOT-002", "SUB-RESP-003")
    fun aRatingOfAnItemThatIsGoneIsAnsweredWithoutAServerError() {
        val client = live.client(user())
        val song = songTitled(client, "Long Road Home", RATE_SONG)
        val got = setRating(client, missingIdLike(song.id), 3, "missing", "setRating of an id that no item has")
        measure("setRating of a missing id: ${got.describe()}")
        assertAnswered("setRating of a missing id", got)
    }

    // ==== Plays (FEAT-HIST-01, 02, 03; SUB-ANNOT-003; F-26) ==================================================

    /**
     * TC-HIST-01-I: the "now playing" call of every track start: `scrobble(id, submission=false)`, no `time`. It is
     * accepted; whether the server shows the song as playing and whether its play count moves (Gonic counts it, F-26) is
     * printed.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-003", "SUB-ID-001")
    fun aNowPlayingScrobbleIsAcceptedWithoutATime() {
        val client = live.client(user())
        val song = songTitled(client, STAR_ALBUM_OF_SONGS, PLAY_SONG)
        val before = playCountOf(client, song.id)
        drain()
        scenario("scrobble", "now-playing", "a now playing notification: submission=false, no time")
        val got = answer(client.mediaAnnotationClient.scrobble(song.id, false))
        assertAccepted("scrobble as now playing", got)
        RequestAssertions.of(live.takeRequests().single())
            .method("GET").operation("scrobble").parameter("id", song.id).parameter("submission", "false").lacksParameters("time")
        val after = playCountOf(client, song.id)
        val nowPlaying = rawCall(client, "getNowPlaying")
        measure("now playing: play count $before -> $after (F-26), getNowPlaying ${nowPlaying.describe()} lists the song: ${nowPlaying.body.contains(song.id)}")
    }

    /**
     * TC-HIST-02-I: the completed play: `scrobble(id, submission=true)`, no `time`. It is accepted; the play count
     * before and after is printed. Until F-26 was fixed this was what Cithara sent; since SYNC-003 the app sends `time`
     * on every play (a play made offline is queued and sent later with the time it was listened to), so this case stays
     * as the baseline of a play without `time` (the behaviour the app no longer has but the servers must keep: older
     * clients and other tools send it). The plays with `time` are the cases below.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-003", "SUB-ID-001")
    fun aCompletedPlayIsAcceptedWithoutATime() {
        val client = live.client(user())
        val song = songTitled(client, STAR_ALBUM_OF_SONGS, PLAY_SONG)
        val before = playCountOf(client, song.id)
        drain()
        scenario("scrobble", "submission", "a play: submission=true, no time")
        val got = answer(client.mediaAnnotationClient.scrobble(song.id, true))
        assertAccepted("scrobble as a play", got)
        RequestAssertions.of(live.takeRequests().single())
            .method("GET").operation("scrobble").parameter("id", song.id).parameter("submission", "true").lacksParameters("time")
        measure("a play: play count $before -> ${playCountOf(client, song.id)}")
    }

    /**
     * SUB-ANNOT-003: a delayed play carries `time`, the milliseconds since 1970 at which it was listened to. The
     * client never sends one (F-26), so this is a raw request through the route with the client's credentials. The
     * server accepts it.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-003")
    fun aPlayWithATimeIsAccepted() {
        val client = live.client(user())
        val song = songTitled(client, STAR_ALBUM_OF_SONGS, PLAY_SONG)
        val before = playCountOf(client, song.id)
        scenario("scrobble", "submission-with-time", "a play with the time at which it was listened to")
        val listenedAt = System.currentTimeMillis() - 3_600_000L
        val got = rawCall(client, "scrobble", "id" to song.id, "submission" to "true", "time" to listenedAt.toString())
        measure("a play with a time: ${got.describe()}, play count $before -> ${playCountOf(client, song.id)}")
        assertTrue("scrobble with a time: ${got.describe()}", got.accepted)
    }

    /**
     * SYNC-003: a play sent later is recorded at the time it was listened to. A raw play (`submission=true`) with a
     * `time` of a few minutes ago, on a song whose `played` date is absent or earlier: the play count rises by 1 and the
     * song's `played` date (the OpenSubsonic "last played", read with `getSong`) is that time, within one second. What
     * `played` became (the sent time, the arrival time, unchanged, another value such as a time-zone shift) is printed.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-003")
    fun aPlaySentLaterIsRecordedAtItsTime() {
        val client = live.client(user())
        val listenedAt = secondsAgo(3 * 60)
        val song = songPlayedBefore(client, listenedAt)
        val before = playsOf(client, song.id, "played-before")
        drain()
        awaitAfterQueueSave()
        val sentAt = System.currentTimeMillis()
        scenario("scrobble", "submission-with-past-time", "a play sent later: the time at which it was listened to, a few minutes ago")
        val got = rawCall(client, "scrobble", "id" to song.id, "submission" to "true", "time" to listenedAt.toString())
        val receivedAt = System.currentTimeMillis()
        assertTrue("scrobble with a past time: ${got.describe()}", got.accepted)
        val after = playsOf(client, song.id, "played-after")
        measure("a play sent 180 s late: played ${before.playedText()} -> ${after.playedText()} (sent time ${stamp(listenedAt)}, now ${stamp(receivedAt)}): ${describePlayed(after.playedMs, before.playedMs, listenedAt, sentAt, receivedAt)}; play count ${before.count} -> ${after.count}")
        assertEquals("play count after a play with a past time", before.count + 1, after.count)
        assertPlayedAt("a play sent 180 s late", listenedAt, after)
    }

    /**
     * SYNC-003: what a flush of the offline queue sends: two plays of two different songs one right after the other,
     * with times 10 and 5 minutes ago (oldest first). Both are counted (each play count rises by 1) and each song's
     * `played` date is its own time, within one second.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-003")
    fun twoPlaysSentOneAfterTheOtherAreEachRecordedAtTheirOwnTime() {
        val client = live.client(user())
        val firstAt = secondsAgo(10 * 60)
        val secondAt = secondsAgo(5 * 60)
        val first = songPlayedBefore(client, firstAt)
        val second = songPlayedBefore(client, secondAt, taken = setOf(first.id))
        val firstBefore = playsOf(client, first.id, "flush-first-before")
        val secondBefore = playsOf(client, second.id, "flush-second-before")
        drain()
        awaitAfterQueueSave()
        val sentAt = System.currentTimeMillis()
        scenario("scrobble", "flush-first", "the older play of a flush: 10 minutes ago")
        val gotFirst = rawCall(client, "scrobble", "id" to first.id, "submission" to "true", "time" to firstAt.toString())
        scenario("scrobble", "flush-second", "the newer play of a flush, right after the first: 5 minutes ago")
        val gotSecond = rawCall(client, "scrobble", "id" to second.id, "submission" to "true", "time" to secondAt.toString())
        val receivedAt = System.currentTimeMillis()
        assertTrue("first scrobble of the flush: ${gotFirst.describe()}", gotFirst.accepted)
        assertTrue("second scrobble of the flush: ${gotSecond.describe()}", gotSecond.accepted)
        val firstAfter = playsOf(client, first.id, "flush-first-after")
        val secondAfter = playsOf(client, second.id, "flush-second-after")
        measure("flush, song 1 (600 s late): played ${firstBefore.playedText()} -> ${firstAfter.playedText()} (sent time ${stamp(firstAt)}): ${describePlayed(firstAfter.playedMs, firstBefore.playedMs, firstAt, sentAt, receivedAt)}; play count ${firstBefore.count} -> ${firstAfter.count}")
        measure("flush, song 2 (300 s late): played ${secondBefore.playedText()} -> ${secondAfter.playedText()} (sent time ${stamp(secondAt)}): ${describePlayed(secondAfter.playedMs, secondBefore.playedMs, secondAt, sentAt, receivedAt)}; play count ${secondBefore.count} -> ${secondAfter.count}")
        assertEquals("play count of the older play of the flush", firstBefore.count + 1, firstAfter.count)
        assertEquals("play count of the newer play of the flush", secondBefore.count + 1, secondAfter.count)
        assertPlayedAt("the older play of the flush", firstAt, firstAfter)
        assertPlayedAt("the newer play of the flush", secondAt, secondAfter)
    }

    /**
     * SYNC-003: the same song played twice in a row while offline, sent one right after the other with times 30 and 25
     * minutes ago. Every server counts both (+2) except Ampache, which skips a play when the previous play of the same
     * client before that time is the same song (+1; its `played` date is then the first time). The last played date is
     * the later time everywhere else. The play counts and dates are printed.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-003")
    fun theSameSongPlayedTwiceInARowIsCountedTwiceExceptWhereTheServerSkipsIt() {
        val client = live.client(user())
        val firstAt = secondsAgo(30 * 60)
        val secondAt = secondsAgo(25 * 60)
        val song = songPlayedBefore(client, firstAt)
        val before = playsOf(client, song.id, "same-song-before")
        drain()
        awaitAfterQueueSave()
        val sentAt = System.currentTimeMillis()
        scenario("scrobble", "same-song-first", "the first of two plays of one song, 30 minutes ago")
        val gotFirst = rawCall(client, "scrobble", "id" to song.id, "submission" to "true", "time" to firstAt.toString())
        scenario("scrobble", "same-song-second", "the second play of the same song, right after the first: 25 minutes ago")
        val gotSecond = rawCall(client, "scrobble", "id" to song.id, "submission" to "true", "time" to secondAt.toString())
        val receivedAt = System.currentTimeMillis()
        assertTrue("first scrobble of the song: ${gotFirst.describe()}", gotFirst.accepted)
        assertTrue("second scrobble of the song: ${gotSecond.describe()}", gotSecond.accepted)
        val after = playsOf(client, song.id, "same-song-after")
        val expectedPlays = if (skipsTheSameSongInARow) 1 else 2
        val expectedPlayedAt = if (skipsTheSameSongInARow) firstAt else secondAt
        measure("the same song twice (1800 s and 1500 s late): played ${before.playedText()} -> ${after.playedText()} (sent times ${stamp(firstAt)}, ${stamp(secondAt)}): ${describePlayed(after.playedMs, before.playedMs, expectedPlayedAt, sentAt, receivedAt)}; play count ${before.count} -> ${after.count} (${after.count - before.count} counted of 2 sent)")
        assertEquals("plays counted of two plays of one song in a row", before.count + expectedPlays, after.count)
        assertPlayedAt("the same song twice in a row", expectedPlayedAt, after)
    }

    /** SUB-ANNOT-003, SUB-ID-001: a play of an id that no item has is answered without a server error (Navidrome accepts it and does nothing). */
    @Test
    @SpecRequirement("SUB-ANNOT-003", "SUB-ID-001", "SUB-RESP-003")
    fun aScrobbleOfAnItemThatIsGoneIsAnsweredWithoutAServerError() {
        val client = live.client(user())
        val song = songTitled(client, STAR_ALBUM_OF_SONGS, PLAY_SONG)
        scenario("scrobble", "missing", "a play of an id that no item has")
        val got = answer(client.mediaAnnotationClient.scrobble(missingIdLike(song.id), true))
        measure("scrobble of a missing id: ${got.describe()}")
        assertAnswered("scrobble of a missing id", got)
    }

    /** TC-HIST-03-I: the scrobbling switch decides whether a request is sent; there is no request for a server to answer. */
    @Test
    @SpecRequirement("SUB-ANNOT-003")
    fun theScrobblingSwitchIsAClientSetting() {
        notApplicable("the scrobbling switch (FEAT-HIST-03) is a client setting: no request reaches a server (see the unit tests of the settings)")
    }

    // ==== Bookmarks (FEAT-HIST-05, 06, 07, 08; SUB-QUEUE-002) ================================================

    /**
     * TC-HIST-05-I, TC-HIST-06-I, TC-HIST-07-I, TC-HIST-08-I: a bookmark made on a song, read, replaced and deleted.
     * `createBookmark(id=<song>, position=<ms>)` is accepted; `getBookmarks` lists the song with that position (a server
     * that gives one bookmark as an object instead of an array is read too); a second call for the song replaces
     * the first (one bookmark per song); the entry's album opens with `getAlbum` and holds the song (the card's resume);
     * `deleteBookmark(id)` removes it. `created` and `changed` are printed (LMS and Navidrome send a constant date: Q-01).
     */
    @Test
    @SpecRequirement("SUB-QUEUE-002", "SUB-ID-001")
    fun aBookmarkIsCreatedReadReplacedAndDeleted() {
        val client = live.client(user())
        val song = songTitled(client, QUEUE_ALBUM, BOOKMARK_SONG)
        val previous = bookmarkOf(client, song.id, "before")
        try {
            drain()
            scenario("createBookmark", "ok", "a bookmark on a song at a position in milliseconds")
            val created = answer(client.bookmarksClient.createBookmark(song.id, BOOKMARK_POSITION))
            assertAccepted("createBookmark", created)
            RequestAssertions.of(live.takeRequests().single())
                .method("GET").operation("createBookmark").parameter("id", song.id).parameter("position", BOOKMARK_POSITION.toString())

            val bookmark = bookmarkOf(client, song.id, "created")
            assertNotNull("the bookmark is not in getBookmarks", bookmark)
            assertEquals("position of the bookmark", BOOKMARK_POSITION, bookmark!!.position)
            assertEquals("title of the bookmark's entry", BOOKMARK_SONG, bookmark.entry?.title)
            measure("bookmark: created ${bookmark.created?.let { dateKind(it) } ?: "absent"}, changed ${bookmark.changed?.let { dateKind(it) } ?: "absent"}, entry albumId ${if (bookmark.entry?.albumId.isNullOrBlank()) "absent" else "sent"}")

            // The card of "Continue listening": the entry's album is read and holds the song.
            val albumId = bookmark.entry?.albumId
            if (!albumId.isNullOrBlank()) {
                scenario("getAlbum", "bookmark-album", "the album of a bookmark, as the resume card reads it")
                val album = envelope("getAlbum", client.browsingClient.getAlbum(albumId)).album
                assertTrue("the album of the bookmark does not hold the song", album?.songs.orEmpty().any { it.id == song.id })
            }

            scenario("createBookmark", "replace", "a second bookmark on the same song replaces the first")
            assertAccepted("the second createBookmark", answer(client.bookmarksClient.createBookmark(song.id, BOOKMARK_POSITION_2)))
            val replaced = bookmarkOf(client, song.id, "replaced")
            assertNotNull("the bookmark is gone after the second createBookmark", replaced)
            assertTrue(
                "position after the second createBookmark is ${replaced!!.position}",
                replaced.position in (BOOKMARK_POSITION_2 - 1_000)..BOOKMARK_POSITION_2,
            )

            drain()
            scenario("deleteBookmark", "ok", "the bookmark of a song removed")
            val deleted = answer(client.bookmarksClient.deleteBookmark(song.id))
            assertAccepted("deleteBookmark", deleted)
            RequestAssertions.of(live.takeRequests().single())
                .method("GET").operation("deleteBookmark").parameter("id", song.id)
            assertTrue("the bookmark is still in getBookmarks after deleteBookmark", bookmarkOf(client, song.id, "deleted") == null)

            scenario("deleteBookmark", "again", "a second delete of a bookmark that is gone")
            val again = answer(client.bookmarksClient.deleteBookmark(song.id))
            measure("deleteBookmark of a bookmark that is gone: ${again.describe()}")
            assertTrue("a repeated deleteBookmark is answered with ${again.describe()}", again.http < 500)
        } finally {
            restoreBookmark(client, song.id, previous)
        }
    }

    /**
     * API-003, SUB-QUEUE-002: a bookmark at position 0, made by another client, does not make the bookmark list
     * unreadable. The account writes one at position 0 and a normal one on another song; the production read
     * (`LibraryRemoteDataSource.getBookmarks`, as the Continue Listening sync uses it) succeeds, returns the normal bookmark
     * with its position and the zero one as present, and never as a position above 0. Both bookmarks are removed again.
     * Where the server refuses position 0 (rule `ampache.zero-valued-parameters-dropped`, F-11) the case is not applicable.
     */
    @Test
    @SpecRequirement("SUB-QUEUE-002", "SUB-ID-001")
    fun aBookmarkAtPositionZeroDoesNotMakeTheListUnreadable() {
        val client = live.client(user())
        scenario("ping", "zero-position-profile", "ok, with the server's type")
        val profile = ServerProfile(type = envelope("ping", client.systemClient.ping()).type)
        if (ServerPolicies.isActive(ServerPolicies.AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED, profile)) {
            notApplicable("${expectations.displayName} refuses a bookmark position of 0 (rule ${ServerPolicies.AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED}, F-11): no such bookmark can exist")
        }
        val zeroSong = songTitled(client, QUEUE_ALBUM, BOOKMARK_SONG)
        val normalSong = songTitled(client, QUEUE_ALBUM, BOOKMARK_SONG_2)
        val previousZero = bookmarkOf(client, zeroSong.id, "before-zero")
        val previousNormal = bookmarkOf(client, normalSong.id, "before-normal")
        try {
            scenario("createBookmark", "zero-position", "a bookmark at position 0, as another client writes it")
            assertAccepted("createBookmark at position 0", answer(client.bookmarksClient.createBookmark(zeroSong.id, 0L)))
            scenario("createBookmark", "normal-next-to-zero", "a normal bookmark on another song")
            assertAccepted("createBookmark", answer(client.bookmarksClient.createBookmark(normalSong.id, BOOKMARK_POSITION)))
            drain()

            scenario("getBookmarks", "zero-position-production-read", "the production read succeeds and returns the normal bookmark")
            val result = runBlocking { LibraryRemoteDataSource(SubsonicLibraryApi(client)).getBookmarks() }

            val failure = (result as? RemoteResult.Failure)?.error?.code
            assertTrue("the production bookmark read failed with $failure", result is RemoteResult.Success)
            val bookmarks = (result as RemoteResult.Success).value.entries
            val normal = bookmarks.filter { it.entry?.id == normalSong.id }
            assertEquals("bookmarks of the normal song", 1, normal.size)
            assertEquals("position of the normal bookmark", BOOKMARK_POSITION, normal.single().position)
            val zero = bookmarks.filter { it.entry?.id == zeroSong.id }
            measure("zero-position bookmark: ${zero.size} listed, position ${zero.firstOrNull()?.position}")
            assertTrue("a bookmark at position 0 is listed with a position above 0", zero.all { it.position <= 0L })
        } finally {
            restoreBookmark(client, zeroSong.id, previousZero)
            restoreBookmark(client, normalSong.id, previousNormal)
            // A server may keep a row that getBookmarks does not list: delete it by id.
            if (previousZero == null) runCatching { client.bookmarksClient.deleteBookmark(zeroSong.id).execute() }
            if (previousNormal == null) runCatching { client.bookmarksClient.deleteBookmark(normalSong.id).execute() }
        }
    }

    private fun dateKind(date: Date): String = if (date.time in 946_684_800_000L..946_771_199_999L) "the constant 2000-01-01" else "a real date"

    /**
     * SUB-QUEUE-002, SUB-ID-001: a bookmark on an id that no item has is answered without a server error (Navidrome,
     * LMS refuse it; Gonic, Ampache and Nextcloud accept it). Whatever the server did is deleted again, and the
     * bookmark list must still be readable afterwards: a server that stores a bookmark for a missing item would
     * otherwise break `getBookmarks` for every client of the account (matrix Q-01).
     */
    @Test
    @SpecRequirement("SUB-QUEUE-002", "SUB-ID-001", "SUB-RESP-003")
    fun aBookmarkOfAnItemThatIsGoneIsAnsweredWithoutAServerError() {
        val client = live.client(user())
        val song = songTitled(client, QUEUE_ALBUM, BOOKMARK_SONG)
        val missing = missingIdLike(song.id)
        try {
            scenario("createBookmark", "missing", "a bookmark on an id that no item has")
            val got = answer(client.bookmarksClient.createBookmark(missing, BOOKMARK_POSITION))
            measure("createBookmark of a missing id: ${got.describe()}")
            assertAnswered("createBookmark of a missing id", got)
        } finally {
            runCatching {
                scenario("deleteBookmark", "missing", "a delete of a bookmark on an id that no item has")
                val deleted = answer(client.bookmarksClient.deleteBookmark(missing))
                measure("deleteBookmark of a missing id: ${deleted.describe()}")
            }
        }
        assertTrue("a bookmark on a missing id is listed after the delete", bookmarkOf(client, missing, "after-missing") == null)
    }

    // ==== Ids of the wrong kind (SUB-ID-001; F-14) ===========================================================

    /**
     * SUB-ID-001, F-14: an album id sent where a media file id is due (`scrobble`, `createBookmark`, and `star` through
     * `id`). A server may refuse it or take it; it must not fail with a server error, and what it did is printed. Whatever
     * it did is undone: a bookmark or a star it made is removed. (Airsonic Advanced, where the effect lands on another
     * item, is not under test any more.)
     */
    @Test
    @SpecRequirement("SUB-ID-001")
    fun anAlbumIdWhereAFileIdIsDueIsAnsweredWithoutAServerError() {
        val client = live.client(user())
        val album = albumNamed(client, RATE_ALBUM).id!!
        val wasStarred = isStarred(client, Kind.ALBUM, album, "before")
        val previousBookmark = bookmarkOf(client, album, "before")
        try {
            scenario("scrobble", "album-id", "a play with an album id where a media file is due")
            val scrobbled = answer(client.mediaAnnotationClient.scrobble(album, true))
            scenario("createBookmark", "album-id", "a bookmark with an album id where a media file is due")
            val bookmarked = answer(client.bookmarksClient.createBookmark(album, BOOKMARK_POSITION))
            scenario("star", "album-through-id", "a star of an album through the song parameter id")
            val starredThroughId = answer(client.mediaAnnotationClient.star(album, null, null))
            measure("album id as a file id: scrobble ${scrobbled.describe()}, createBookmark ${bookmarked.describe()}, star(id) ${starredThroughId.describe()}")
            assertAnswered("scrobble with an album id", scrobbled)
            assertAnswered("createBookmark with an album id", bookmarked)
            assertAnswered("star through id with an album id", starredThroughId)
        } finally {
            runCatching {
                if (!wasStarred && isStarred(client, Kind.ALBUM, album, "restore")) setStar(client, Kind.ALBUM, album, false, "restore", "the album unstarred again")
                if (!wasStarred) client.mediaAnnotationClient.unstar(album, null, null).execute()
            }
            restoreBookmark(client, album, previousBookmark)
            // A server that accepted the bookmark may keep a row that getBookmarks does not list: delete it by id.
            if (previousBookmark == null) runCatching { client.bookmarksClient.deleteBookmark(album).execute() }
        }
    }

    // ==== The play queue (FEAT-HIST-10, 11; SUB-QUEUE-001) ===================================================

    /**
     * TC-HIST-10-I, TC-HIST-11-I: a queue saved with `savePlayQueue` (the ids in order, `current` among them, a position)
     * and read back with `getPlayQueue`: the saved song ids and `current` (what the mini player's resume button
     * compares) come back, and so does the position unless the server keeps none ([positionKept]; Ampache cuts it
     * to whole seconds). The queue is saved as the GET and as the form POST of a server that declares `formPost`, and
     * put back to the previous queue. The order is printed. Never asserts more than the write just made: E2E tests save the
     * same account's queue.
     */
    @Test
    @SpecRequirement("SUB-QUEUE-001", "SUB-ID-001")
    fun aSavedQueueIsReadBackAsTheGetAndAsTheFormPost() {
        val client = live.client(user())
        val songs = songsOfAlbum(client, QUEUE_ALBUM)
        assertTrue("the album $QUEUE_ALBUM has ${songs.size} songs", songs.size >= 4)
        val ids = songs.map { it.id }
        val saves = mutableListOf(false to ids)
        if (expectations.declaresExtension("formPost")) saves += true to ids.reversed()
        keepingQueue(client) {
            for ((form, saved) in saves) {
                val current = saved[1]
                val label = if (form) "form" else "get"
                drain()
                val got = saveQueue(client, form, saved, current, QUEUE_POSITION, label)
                assertAccepted("savePlayQueue as the $label", got)
                val request = live.takeRequests().single()
                RequestAssertions.of(request)
                    .method(if (form) "POST" else "GET").operation("savePlayQueue")
                    .parameterValues("id", *saved.toTypedArray()).parameter("current", current).parameter("position", QUEUE_POSITION.toString())
                if (form) {
                    assertTrue("the form POST has no form body", request.headers["Content-Type"]?.startsWith("application/x-www-form-urlencoded") == true)
                    assertTrue("the form POST has a query: the ids and the credentials belong in the body", request.requestUrl!!.encodedQuery.isNullOrEmpty())
                }

                assertQueueReadBack("as the $label", saved, current, QUEUE_POSITION, playQueueOf(client, "saved-$label"))
            }
        }
    }

    /**
     * FEAT-HIST-10: Cithara saves every queue item in one request (F-07): 300 songs as the form POST (the whole queue in
     * the body), 40 as the GET. Both come back complete; the order is printed.
     */
    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun aLongQueueIsSavedAndReadBack() {
        val client = live.client(user())
        val songs = songsOfAlbum(client, LONG_QUEUE_ALBUM)
        if (songs.size < 300) needsConfiguration("the dataset album '$LONG_QUEUE_ALBUM' has ${songs.size} songs on ${expectations.name}, not 300: load the dataset (tools/api-compat)")
        val ids = songs.map { it.id }
        keepingQueue(client) {
            val plans = mutableListOf(false to ids.take(40))
            if (expectations.declaresExtension("formPost")) plans.add(0, true to ids.take(300))
            for ((form, saved) in plans) {
                val label = if (form) "form-300" else "get-40"
                drain()
                val got = saveQueue(client, form, saved, saved.first(), LONG_QUEUE_POSITION, label)
                assertAccepted("savePlayQueue of ${saved.size} songs", got)
                val request = live.takeRequests().single()
                RequestAssertions.of(request).method(if (form) "POST" else "GET").operation("savePlayQueue")
                    .parameterValues("id", *saved.toTypedArray())
                assertQueueReadBack("of ${saved.size} songs as the ${if (form) "form POST" else "GET"}", saved, saved.first(), LONG_QUEUE_POSITION, playQueueOf(client, "saved-$label"))
            }
        }
    }

    /**
     * SUB-QUEUE-001: `current` is meant to be one of the ids. A save whose `current` is none of them is answered
     * (accepted or refused) without a server error; what each server does is printed. The queue is put back.
     */
    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun aSaveWhoseCurrentIsNotInTheQueueIsAnsweredWithoutAServerError() {
        val client = live.client(user())
        val songs = songsOfAlbum(client, QUEUE_ALBUM)
        keepingQueue(client) {
            val got = saveQueue(client, false, songs.take(3).map { it.id }, missingIdLike(songs.first().id), 0L, "current-missing")
            measure("savePlayQueue with a current that is not in the queue: ${got.describe()}")
            assertTrue("savePlayQueue with an unknown current: ${got.describe()}", got.http < 500)
        }
    }

    /**
     * SUB-QUEUE-001: an account that never saved a queue gets no queue: the answer is accepted and holds no entry (or a
     * failed answer with code 70), whatever shape the member has (absent, `{}` or `[]` on Nextcloud Music), and
     * Cithara's parser reads it as "no queue". Needs an account no suite writes with, in a stack that is fresh: an
     * exclusive run (`CITHARA_IT_EXCLUSIVE=true`). It reads the queue of the first of the LIMITED, SPECIAL and ADMIN accounts
     * of the server (no other suite saves a queue with them) and writes nothing.
     */
    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun anAccountThatNeverSavedAQueueGetsNoQueue() {
        if (!exclusiveRun) needsConfiguration("runs only in an exclusive run (CITHARA_IT_EXCLUSIVE=true): it needs an account that never saved a queue")
        val account = listOf(AccountRole.LIMITED, AccountRole.SPECIAL, AccountRole.ADMIN).firstNotNullOfOrNull { sut.account(it) }
            ?: sut.assumeAccount(AccountRole.ADMIN)
        val client = live.client(account)
        scenario("getPlayQueue", "never-saved", "an account that never saved a queue: no queue, in whatever shape the server uses")
        val got = answer(client.bookmarksClient.getPlayQueue())
        measure("getPlayQueue of an account that never saved: ${got.describe()}, entries ${got.envelope?.playQueue?.entries?.size ?: "none"}")
        if (got.accepted) {
            val queue = got.envelope!!.playQueue
            if (queue != null && queue.entries.orEmpty().isNotEmpty()) {
                needsConfiguration("the ${account.role} account already has a saved queue: needs a fresh stack")
            }
            assertTrue("a queue that was never saved has entries", queue == null || queue.entries.orEmpty().isEmpty())
        } else {
            assertEquals("a queue that was never saved is answered ${got.describe()}", 70, got.code)
        }
    }

    /** TC-HIST-09-I: the queue syncing switch gates the two calls above; there is no request for a server to answer. */
    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun theQueueSyncingSwitchIsAClientSetting() {
        notApplicable("the queue syncing switch (FEAT-HIST-09) is a client setting: no request reaches a server (see the unit tests of the settings)")
    }
}
