@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.security.MessageDigest
import java.util.UUID

/**
 * LIB-004 (discovery): the server behaviours that no earlier suite had measured, kept as regression cases. One class for
 * the whole task (it applies to several servers, so it is not in a server-specific suite); every case says which servers
 * it runs on and is skipped as `not applicable` elsewhere. Scenarios are named `quirk-<short-name>`; a recording
 * (`-PserverRecord=true --tests 'LIB004QuirksSuite.<case>'`) writes only the cases named.
 *
 * - **F-27, `getAlbumList2` type `byYear`** on Ampache, LMS, Navidrome and Nextcloud Music: the order of the answer for a
 *   range with `fromYear < toYear` and for the reversed one (`fromYear > toYear`), over the whole library and over a
 *   window. The specification (`Endpoints/getAlbumList2.md`) says the reversed range gives a reverse chronological list.
 *   Gonic is measured by `GonicSpecificSuite` (newest first whichever way round the range is given), so it is skipped here.
 *   Read-only.
 * - **FU-56, F-16, a bare artist id as the id of `getCoverArt`** on Navidrome: the artist's id (what `getArtist` returns
 *   as `id`), with no `ar-` prefix and no timestamp, is asked for as a cover, next to three controls: the `coverArt` of
 *   the artist's first album (a real image), the bare id of an album without art (the server's placeholder) and an id
 *   nothing has. Read-only; the answers are recorded as their first bytes, their SHA-256 and their length.
 *
 * - **F-06, the Nextcloud account password** on Nextcloud Music: the account's own (web) password, in plain mode, is
 *   refused with error 40 (the one failed sign-in of the case); as a token it gets 41. Needs `USER_WEB_PASSWORD`.
 *
 * Nothing here writes to a server or prints a credential, a request line or an address; apart from the one refused
 * password above, nothing sends a wrong password.
 */
@RunWith(AndroidJUnit4::class)
class LIB004QuirksSuite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private fun measure(text: String) = println("LIB-004 measure: ${sut.name} $text")

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, "quirk-$name", expected = expected)
    }

    private fun envelopeOf(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse
    }

    private fun ok(call: Call<ApiResponse>): SubsonicResponse {
        val answer = envelopeOf(call)
        assertEquals("status (error code ${answer.error?.code})", ResponseStatus.OK, answer.status)
        return answer
    }

    // ==== F-27: byYear ==========================================================================================

    /** How a list of years is ordered. */
    private enum class Order { ASCENDING, DESCENDING, NEITHER }

    /**
     * The order of the albums that have a year. An album the server sends without `year` (LMS does that for an album
     * whose tracks carry different years: it is read as 0) is left out of the judgement, and counted separately.
     */
    private fun orderOf(years: List<Int>): Order {
        val known = years.filter { it > 0 }
        return when {
            known == known.sorted() -> Order.ASCENDING // also a list of one year or of equal years: nothing to see
            known == known.sortedDescending() -> Order.DESCENDING
            else -> Order.NEITHER
        }
    }

    /**
     * F-27 (SUB-LIST-001): what `byYear` does with a range given in the order of the specification and with the reversed
     * range, on the servers that have not been measured yet. The first answer must hold the albums of the range only;
     * the order is what is measured (pinned below for each server). The specification asks for ascending for
     * `fromYear < toYear` and descending for `fromYear > toYear`.
     */
    @Test
    @SpecRequirement("SUB-LIST-001")
    fun byYearOrderForAForwardAndAReversedRange() {
        if (sut.name == "gonic") {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "Gonic's byYear order is measured by GonicSpecificSuite (INTEG-032)")
        }
        val client = live.client(AccountRole.USER)
        val names = HashMap<String, List<String>>()
        fun years(name: String, from: Int, to: Int): List<Int> {
            scenario("getAlbumList2", "by-year-$name", "byYear from $from to $to: the albums of the range, in the server's order")
            val albums = ok(client.albumSongListClient.getAlbumList2("byYear", 500, 0, from, to)).albumList2?.albums.orEmpty()
            names[name] = albums.map { it.name.orEmpty() }
            return albums.map { it.year }
        }
        val forward = years("forward", 1900, 2100)
        val reversed = years("reversed", 2100, 1900)
        val windowForward = years("window-forward", 1990, 2010)
        val windowReversed = years("window-reversed", 2010, 1990)
        measure("byYear 1900-2100: $forward")
        measure("byYear 2100-1900: $reversed")
        measure("byYear 1990-2010: $windowForward")
        measure("byYear 2010-1990: $windowReversed")
        measure("albums without a year (read as 0): forward ${forward.count { it == 0 }}, window ${windowForward.count { it == 0 }}")
        measure("the albums of 1900-2100 in the server's order: ${names.getValue("forward")}")
        val observed = "forward ${orderOf(forward)}, reversed ${orderOf(reversed)}, window forward ${orderOf(windowForward)}, window reversed ${orderOf(windowReversed)}"
        println("LIB-004 verdict: F-27 ${sut.name}: $observed; the reversed list is the same as the forward one: ${forward == reversed}")

        assertTrue("the library holds no albums: load the dataset", forward.isNotEmpty())
        assertEquals("the same albums come back for a range and its reverse", forward.sorted(), reversed.sorted())
        assertEquals("the same albums come back for a window and its reverse", windowForward.sorted(), windowReversed.sorted())
        assertTrue("an album outside 1990 to 2010 in the window", windowForward.any { it > 0 } && windowForward.filter { it > 0 }.all { it in 1990..2010 })
        assertTrue("an album outside 1900 to 2100 in the range", forward.all { it in 1900..2100 || it == 0 })

        val expected = EXPECTED_ORDER[sut.name]
        assertTrue("no pinned order for ${sut.name}: $observed", expected != null)
        assertEquals("forward range", expected!![0], orderOf(forward))
        assertEquals("reversed range", expected[1], orderOf(reversed))
        assertEquals("forward window", expected[0], orderOf(windowForward))
        assertEquals("reversed window", expected[1], orderOf(windowReversed))
        if (sut.name in SAME_FOR_REVERSED_RANGE) {
            assertEquals("the reversed range gives the same list as the forward one", forward, reversed)
            assertEquals("the reversed window gives the same list as the forward one", windowForward, windowReversed)
            val byName = names.getValue("forward")
            assertEquals("Ampache lists the albums of the range by name (F-27), not by year", byName.sortedWith(String.CASE_INSENSITIVE_ORDER), byName)
        }
    }

    // ==== FU-56, F-16: a bare artist id as a cover id (Navidrome) ===============================================

    private class Image(val status: Int, val contentType: String?, val bytes: ByteArray) {
        val kind: String get() = kindOf(bytes)
        val sha256: String get() = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun describe() = "HTTP $status, ${contentType ?: "no content type"}, $kind, ${bytes.size} bytes"
    }

    private fun cover(id: String, size: Int, name: String, expected: String): Image {
        val client = live.client(AccountRole.USER)
        scenario("getCoverArt", name, expected)
        val got = live.get("getCoverArt", client.params.toList() + listOf("id" to id, "size" to size.toString()))
        return Image(got.status, got.contentType, got.bytes)
    }

    /**
     * FU-56 item 1, F-16: Navidrome answers `getCoverArt` with a bare artist id (the id `getArtist` gives, not a `coverArt`
     * token) with an image. The artist of the dataset has no `coverArt` in `getArtists` and `getArtist`, so the artist page
     * has no id to ask with today. The case also says what the image is: the artist's (equal to the cover of its first
     * album, which is what Navidrome falls back to) or the placeholder (equal to the answer for an album without art).
     * The controls: the first album's `coverArt` (an image), the bare id of the dataset's album without art (the
     * placeholder), an id nothing has (an error document).
     */
    @Test
    @SpecRequirement("SUB-MEDIA-003")
    fun aBareArtistIdIsAnsweredWithAnImage() {
        if (sut.name != "navidrome") {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "a bare artist id is a Navidrome behaviour; ${sut.expectations.displayName} is not Navidrome")
        }
        val client = live.client(AccountRole.USER)

        scenario("getArtists", "artist-lookup", "the artists, to find a dataset artist with albums that have art")
        val artists = envelopeOf(client.browsingClient.getArtists()).artists?.indices.orEmpty().flatMap { it.artists.orEmpty() }
        val artist = artists.firstOrNull { it.name == "Lumen Fields" }
            ?: SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset artist 'Lumen Fields' is not on Navidrome: load the dataset")
        val other = artists.firstOrNull { it.id != artist.id && !it.id.isNullOrBlank() }
            ?: SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset holds a single artist")
        scenario("getArtist", "artist-lookup", "the artist with its albums and their coverArt")
        val albums = ok(client.browsingClient.getArtist(artist.id!!)).artist?.albums.orEmpty()
        val albumCover = albums.firstNotNullOfOrNull { it.coverArtId }
            ?: SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "no album of the artist has a coverArt")
        scenario("getAlbumList2", "no-art-lookup", "the album catalogue, to find the dataset album without art")
        val noArt = ok(client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null)).albumList2?.albums.orEmpty()
            .firstOrNull { it.name == "Тихие Огни" }
            ?: SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset album 'Тихие Огни' (no art) is not on Navidrome")

        val size = 300
        val artistCover = cover(artist.id!!, size, "bare-artist-id", "getCoverArt with a bare artist id: an image")
        val otherArtistCover = cover(other.id!!, size, "bare-artist-id-second", "getCoverArt with the bare id of another artist: the same image if it is a placeholder for artists")
        val albumControl = cover(albumCover, size, "album-cover-control", "getCoverArt with the coverArt of the artist's first album: an image")
        val placeholder = cover(noArt.id!!, size, "placeholder-control", "getCoverArt with the bare id of an album without art: the placeholder image")
        val unknown = cover("it-l004-" + UUID.randomUUID().toString().take(8), size, "unknown-id", "getCoverArt with an id nothing has: an error document")
        measure("bare artist id: ${artistCover.describe()}; another artist: ${otherArtistCover.describe()}; album cover control: ${albumControl.describe()}; placeholder control: ${placeholder.describe()}; unknown id: ${unknown.describe()}")
        measure(
            "bare artist id equals the first album's cover: ${artistCover.sha256 == albumControl.sha256}; " +
                "equals the album placeholder: ${artistCover.sha256 == placeholder.sha256}; equals another artist's: ${artistCover.sha256 == otherArtistCover.sha256}",
        )

        assertEquals("HTTP status for a bare artist id", 200, artistCover.status)
        assertTrue("content type for a bare artist id: ${artistCover.contentType}", artistCover.contentType.orEmpty().startsWith("image/"))
        assertTrue("first bytes for a bare artist id: ${artistCover.kind}", artistCover.kind in IMAGE_KINDS)
        assertEquals("HTTP status of the album control", 200, albumControl.status)
        assertTrue("the album control is not an image: ${albumControl.kind}", albumControl.kind in IMAGE_KINDS)
        assertTrue("the placeholder control is not an image: ${placeholder.kind}", placeholder.kind in IMAGE_KINDS)
        assertFalse("an id nothing has was answered with an image", unknown.kind in IMAGE_KINDS)
        assertEquals("HTTP status for the bare id of another artist", 200, otherArtistCover.status)
        assertTrue("the bare id of another artist is not an image: ${otherArtistCover.kind}", otherArtistCover.kind in IMAGE_KINDS)
        // What the image is: two artists with no image of their own get the same bytes, which is a placeholder for artists
        // (a different file from the placeholder for albums), not a picture of the artist.
        assertEquals("the image of a bare artist id is the same for two artists", artistCover.sha256, otherArtistCover.sha256)
        assertFalse("the artist image is the album placeholder", artistCover.sha256 == placeholder.sha256)
        assertFalse("the artist image is the cover of the artist's first album", artistCover.sha256 == albumControl.sha256)
        println(
            "LIB-004 verdict: FU-56 navidrome bare artist id: ${artistCover.contentType}, ${artistCover.kind}; " +
                "the same bytes for two artists (an artist placeholder, not a picture of the artist): ${artistCover.sha256 == otherArtistCover.sha256}; " +
                "same as the album placeholder: ${artistCover.sha256 == placeholder.sha256}; same as the first album's cover: ${artistCover.sha256 == albumControl.sha256}",
        )
    }

    // ==== F-06: the Nextcloud account password (Nextcloud Music) =================================================

    /**
     * F-06: Nextcloud Music accepts only the API password generated in its Music settings; the password of the Nextcloud
     * account itself (`USER_WEB_PASSWORD` of the secrets file, the one that signs in to the web UI) is refused. A plain
     * (Legacy) `ping` with it is answered error 40 (one failed sign-in); the same value as a token is answered 41 like
     * any token. The case skips as `needs configuration` when the secrets file has no web password. The password is only
     * ever sent through the route (the recorder writes it as `{{p}}`) and never put in a message.
     */
    @Test
    @SpecRequirement("OS-AUTH-002", "SUB-AUTH-001", "SUB-ERR-001")
    fun theNextcloudAccountPasswordIsRefusedWithError40() {
        if (sut.name != "nextcloud") {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "the account password rule is checked here for Nextcloud Music; ${sut.expectations.displayName} is not Nextcloud Music")
        }
        val account = sut.assumeAccount(AccountRole.USER)
        val web = account.webPassword
            ?: SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the secrets file has no USER_WEB_PASSWORD: run tools/api-compat/servers/nextcloud/init.sh")
        assertTrue("the web password is the API password: the case proves nothing", web != account.secret)

        scenario("ping", "account-password-legacy", "ping with p=enc:<hex of the Nextcloud account password>: error 40")
        val plain = envelopeOf(live.client(live.server(account, legacy = true).copy(password = web)).systemClient.ping())
        val plainCode = plain.error?.code
        measure("plain ping with the account password: ${plain.status}, error $plainCode")

        scenario("ping", "account-password-token", "ping with t and s made with the Nextcloud account password: error 41, like any token")
        val token = envelopeOf(live.client(live.server(account, legacy = false).copy(password = web)).systemClient.ping())
        val tokenCode = token.error?.code
        measure("token ping with the account password: ${token.status}, error $tokenCode")

        println("LIB-004 verdict: F-06 nextcloud: the account password in plain mode is answered ${plain.status} error $plainCode; as a token error $tokenCode")
        assertEquals("plain ping with the account password", ResponseStatus.FAILED, plain.status)
        assertEquals("error code of the account password in plain mode", 40, plainCode)
        assertEquals("token ping with the account password", ResponseStatus.FAILED, token.status)
        assertEquals("error code of a token", 41, tokenCode)
    }

    private companion object {
        /** `[forward, reversed]`: the order the answer has for `fromYear < toYear` and for `fromYear > toYear`, pinned per server after the first run. */
        val EXPECTED_ORDER: Map<String, List<Order>> = mapOf(
            "navidrome" to listOf(Order.ASCENDING, Order.DESCENDING),
            "lms" to listOf(Order.ASCENDING, Order.DESCENDING),
            "nextcloud" to listOf(Order.ASCENDING, Order.DESCENDING),
            "ampache" to listOf(Order.NEITHER, Order.NEITHER),
        )

        /** Servers whose answer does not depend on the order of `fromYear` and `toYear` at all (Ampache: its own order, the range only filters). */
        val SAME_FOR_REVERSED_RANGE = setOf("ampache")

        val IMAGE_KINDS = setOf("jpeg", "png", "webp", "gif")

        fun kindOf(b: ByteArray): String {
            fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xff else -1
            fun text(from: Int, s: String) = s.indices.all { at(from + it) == s[it].code }
            return when {
                b.isEmpty() -> "empty"
                at(0) == 0xff && at(1) == 0xd8 -> "jpeg"
                at(0) == 0x89 && text(1, "PNG") -> "png"
                text(0, "RIFF") && text(8, "WEBP") -> "webp"
                text(0, "GIF8") -> "gif"
                at(0) == '<'.code -> "xml"
                at(0) == '{'.code -> "json"
                else -> "unknown"
            }
        }
    }
}
