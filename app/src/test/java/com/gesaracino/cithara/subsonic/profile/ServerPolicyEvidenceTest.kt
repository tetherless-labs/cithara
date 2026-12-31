package com.gesaracino.cithara.subsonic.profile

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * LIB-004, MEDIA-006: a rule of [ServerPolicies] may be `confirmed` only with recorded evidence: LIB-004's `quirk-*`
 * fixtures and MEDIA-005's `stream/measure-*` fixtures. For every confirmed rule this test
 * names the fixtures (`app/src/test/resources/subsonic/<server>-<version>/<operation>/<scenario>.json`, recorded on a
 * running server) that show the behaviour, asserts that each file exists and that it comes from the server and version
 * of the confirmation, and asserts what each fixture shows as far as a fixture can: the request that was sent, the
 * answer that came back (for a measurement of `stream`, the container of the first bytes and the content type). What a
 * fixture cannot show (a state that changed, or did not, between two requests) is shown
 * by the live case that recorded it and is named in the comment of the rule.
 *
 * A rule that becomes confirmed without an entry in [evidence] fails [everyConfirmedRuleNamesItsEvidence]; so does an
 * entry for a rule that is not confirmed. Plain JUnit: the fixtures are read from the source tree.
 */
class ServerPolicyEvidenceTest {

    // ---- reading fixtures

    private val resources: File = listOf(".", "app").map { File(it, "src/test/resources/subsonic") }.first { it.isDirectory }

    /** One recorded exchange. Credentials in it are placeholders (`{{u}}`, `{{t}}`, ...). */
    private class Fx(val path: String, val json: JsonObject) {
        private val metadata: JsonObject get() = json.getAsJsonObject("metadata")
        private val request: JsonObject get() = json.getAsJsonObject("request")
        private val response: JsonObject get() = json.getAsJsonObject("response")

        val server: String get() = metadata.get("server").asString
        val serverVersion: String get() = metadata.get("serverVersion").asString
        val recordedAt: String get() = metadata.get("recordedAt").asString
        val source: String get() = metadata.get("source").asString
        val method: String get() = request.get("method").asString
        val status: Int get() = response.get("status").asInt

        /** The value of a request parameter, from the query or the form; a repeated one comes back joined with a comma. */
        fun param(name: String): String? = values(name)?.joinToString(",")

        fun values(name: String): List<String>? {
            val element = request.getAsJsonObject("query")?.get(name) ?: request.getAsJsonObject("form")?.get(name) ?: return null
            return if (element.isJsonArray) element.asJsonArray.map { it.asString } else listOf(element.asString)
        }

        fun hasParam(name: String): Boolean = values(name) != null

        val contentType: String? get() = response.getAsJsonObject("headers")?.entrySet()?.firstOrNull { it.key.equals("Content-Type", true) }?.value?.asString

        /** The `subsonic-response` object of a JSON answer. */
        val envelope: JsonObject get() = response.getAsJsonObject("body").getAsJsonObject("subsonic-response")

        val ok: Boolean get() = envelope.get("status").asString == "ok"
        val errorCode: Int? get() = envelope.getAsJsonObject("error")?.get("code")?.asInt

        /** A media answer is stored as `binary`: `firstBytesHex`, `sha256`, `length`. */
        val binary: JsonObject get() = response.getAsJsonObject("binary")

        fun array(parent: String, child: String): List<JsonObject> =
            envelope.getAsJsonObject(parent)?.get(child).asObjects()

        private fun JsonElement?.asObjects(): List<JsonObject> = when {
            this == null || isJsonNull -> emptyList()
            isJsonArray -> (this as JsonArray).map { it.asJsonObject }
            else -> listOf(asJsonObject)
        }
    }

    private fun load(path: String): Fx {
        val file = File(resources, path)
        assertTrue("fixture $path does not exist", file.isFile)
        return Fx(path, JsonParser.parseString(file.readText()).asJsonObject)
    }

    /** The fixtures of one rule, by path. */
    private class Fixtures(private val byPath: Map<String, Fx>) {
        operator fun get(path: String): Fx = byPath[path] ?: throw AssertionError("$path is not one of the rule's fixtures: ${byPath.keys}")
    }

    private class Evidence(val paths: List<String>, val check: (Fixtures) -> Unit)

    /**
     * One MEDIA-005 measurement of `stream`: `measure-<variant>-<source>-<format>-<kbps>.json`, a plain request, and what
     * it showed: the HTTP status, the container of the first bytes (`firstBytesHex`) and, when given, the start of the
     * content type.
     */
    private class Row(
        val variant: String,
        val source: String,
        val format: String,
        val kbps: String,
        val container: String,
        val type: String? = null,
        val status: Int = 200,
    )

    private fun pathOf(folder: String, row: Row) = "$folder/stream/measure-${row.variant}-${row.source}-${row.format}-${row.kbps}.json"

    /** The evidence of a format rule: every [rows] fixture exists and shows the request and the answer it says. */
    private fun measurement(folder: String, rows: List<Row>, extra: (Fixtures) -> Unit = {}) =
        Evidence(rows.map { pathOf(folder, it) }) { fx ->
            for (row in rows) {
                val m = fx[pathOf(folder, row)]
                val what = "${row.variant} ${row.source} format=${row.format} maxBitRate=${row.kbps}"
                assertEquals("$what: the request asked for the format", row.format, m.param("format"))
                assertEquals("$what: the request set the limit", row.kbps, m.param("maxBitRate"))
                assertEquals("$what: status", row.status, m.status)
                assertEquals("$what: container of ${m.binary.get("firstBytesHex").asString.take(24)}", row.container, containerOfHex(m.binary.get("firstBytesHex").asString))
                row.type?.let { assertTrue("$what: content type ${m.contentType}", m.contentType.orEmpty().lowercase().startsWith(it)) }
            }
            extra(fx)
        }

    /** The container of the first bytes of an answer, as hex (the 40 bytes a fixture keeps are enough). */
    private fun containerOfHex(hex: String): String {
        val b = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xff else -1
        fun text(from: Int, s: String) = s.indices.all { at(from + it) == s[it].code }
        return when {
            b.isEmpty() -> "empty"
            text(0, "fLaC") -> "flac"
            // Only the first 40 bytes are kept: an Ogg page of Opus names itself in its first packet, "OpusHead", within them.
            text(0, "OggS") -> if (String(b, Charsets.ISO_8859_1).contains("OpusHead")) "ogg-opus" else "ogg-vorbis"
            text(0, "ID3") -> "mp3"
            at(0) == 0xff && (at(1) and 0xf0) == 0xf0 -> if ((at(1) and 0x06) == 0) "aac-adts" else "mp3"
            text(4, "ftyp") -> "mp4"
            text(0, "<?xml") -> "xml"
            at(0) == '<'.code -> "xml"
            else -> "unknown"
        }
    }

    private fun songs(fx: Fx, parent: String): List<JsonObject> = fx.array(parent, "song")

    private fun playlistsOf(fx: Fx): List<JsonObject> = fx.array("playlists", "playlist")

    // ---- the evidence, rule by rule

    private val evidence: Map<String, Evidence> = mapOf(
        // F-15, LMS 3.82.0: a genre or a year range changes nothing about what comes back.
        ServerPolicies.LMS_RANDOM_SONGS_IGNORES_GENRE_YEARS to Evidence(
            listOf(
                "lms-3.82.0/getRandomSongs/quirk-random-genre.json",
                "lms-3.82.0/getRandomSongs/quirk-random-unknown-genre.json",
                "lms-3.82.0/getRandomSongs/quirk-random-years.json",
                "lms-3.82.0/getGenres/quirk-genres.json",
            ),
        ) { fx ->
            val genre = fx["lms-3.82.0/getRandomSongs/quirk-random-genre.json"]
            assertEquals("Ambient", genre.param("genre"))
            val genreSongs = songs(genre, "randomSongs")
            val ambient = fx["lms-3.82.0/getGenres/quirk-genres.json"].array("genres", "genre").first { it.get("value").asString == "Ambient" }.get("songCount").asInt
            assertTrue("the genre Ambient has $ambient songs; the list holds ${genreSongs.size}", genreSongs.size > ambient)
            assertTrue("songs of other genres came back", genreSongs.any { it.get("genre")?.asString != "Ambient" })

            val unknown = fx["lms-3.82.0/getRandomSongs/quirk-random-unknown-genre.json"]
            assertTrue("a genre that no song has is answered with songs", songs(unknown, "randomSongs").isNotEmpty())
            assertTrue(unknown.ok)

            val years = fx["lms-3.82.0/getRandomSongs/quirk-random-years.json"]
            assertEquals("1900", years.param("fromYear"))
            assertEquals("1900", years.param("toYear"))
            val yearSongs = songs(years, "randomSongs")
            assertTrue("songs came back for the years 1900 to 1900", yearSongs.isNotEmpty())
            assertTrue("no song is from 1900: the years were ignored", yearSongs.none { it.get("year")?.asInt == 1900 })
        },

        // F-11, Ampache 8.4.0: a parameter whose value is 0 is dropped.
        ServerPolicies.AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED to Evidence(
            listOf(
                "ampache-8.4.0/setRating/quirk-rating-zero.json",
                "ampache-8.4.0/createBookmark/quirk-position-zero.json",
                "ampache-8.4.0/updatePlaylist/quirk-index-zero-get.json",
                "ampache-8.4.0/search3/quirk-count-zero.json",
                "ampache-8.4.0/search3/quirk-count-three.json",
                "ampache-8.4.0/getRandomSongs/quirk-size-zero.json",
            ),
        ) { fx ->
            val rating = fx["ampache-8.4.0/setRating/quirk-rating-zero.json"]
            assertEquals("0", rating.param("rating"))
            assertEquals("a rating of 0 reads as a missing parameter", 10, rating.errorCode)

            val bookmark = fx["ampache-8.4.0/createBookmark/quirk-position-zero.json"]
            assertEquals("0", bookmark.param("position"))
            assertEquals("a position of 0 reads as a missing parameter", 10, bookmark.errorCode)

            // The playlist keeps its first song: the live case reads the entries back; the fixture shows the plain ok.
            val index = fx["ampache-8.4.0/updatePlaylist/quirk-index-zero-get.json"]
            assertEquals("0", index.param("songIndexToRemove"))
            assertTrue("songIndexToRemove=0 is answered ok", index.ok)

            val zero = fx["ampache-8.4.0/search3/quirk-count-zero.json"]
            val three = fx["ampache-8.4.0/search3/quirk-count-three.json"]
            assertEquals("0", zero.param("songCount"))
            assertEquals("3", three.param("songCount"))
            assertEquals("a count of 3 is honoured", 3, songs(three, "searchResult3").size)
            assertTrue("a count of 0 gave ${songs(zero, "searchResult3").size} songs: the default, not none", songs(zero, "searchResult3").size > 3)

            val random = fx["ampache-8.4.0/getRandomSongs/quirk-size-zero.json"]
            assertEquals("0", random.param("size"))
            assertTrue("size=0 gave songs: the default, not none", songs(random, "randomSongs").isNotEmpty())
        },

        // F-18, Ampache 8.4.0: a create with the name of the caller's public playlist reuses it.
        ServerPolicies.AMPACHE_CREATE_PLAYLIST_REFILLS_EXISTING to Evidence(
            listOf(
                "ampache-8.4.0/createPlaylist/quirk-same-name-refill.json",
                "ampache-8.4.0/getPlaylists/quirk-same-name-count.json",
                "ampache-8.4.0/createPlaylist/quirk-same-name-no-songs.json",
                "ampache-8.4.0/createPlaylist/quirk-same-name-private.json",
            ),
        ) { fx ->
            val refill = fx["ampache-8.4.0/createPlaylist/quirk-same-name-refill.json"]
            val playlist = refill.envelope.getAsJsonObject("playlist")
            val name = refill.param("name")!!
            assertEquals(name, playlist.get("name").asString)
            val sent = refill.values("songId")!!
            assertEquals("the playlist holds the songs sent with the second create", sent, playlist.getAsJsonArray("entry").map { it.asJsonObject.get("id").asString })

            val count = fx["ampache-8.4.0/getPlaylists/quirk-same-name-count.json"]
            val same = playlistsOf(count).filter { it.get("name").asString == name }
            assertEquals("one playlist of that name, not two", listOf(playlist.get("id").asString), same.map { it.get("id").asString })

            val noSongs = fx["ampache-8.4.0/createPlaylist/quirk-same-name-no-songs.json"]
            assertFalse(noSongs.hasParam("songId"))
            assertEquals("a create without songs reuses the playlist", playlist.get("id").asString, noSongs.envelope.getAsJsonObject("playlist").get("id").asString)
            assertEquals("and keeps its songs", sent.size, noSongs.envelope.getAsJsonObject("playlist").get("songCount").asInt)

            val private = fx["ampache-8.4.0/createPlaylist/quirk-same-name-private.json"]
            assertEquals(name, private.param("name"))
            assertNotEquals("a private playlist of that name is not reused", playlist.get("id").asString, private.envelope.getAsJsonObject("playlist").get("id").asString)
        },

        // F-18, Ampache 8.4.0: every write of a playlist sets its visibility. Each write is followed by a read of the state.
        ServerPolicies.AMPACHE_PLAYLIST_WRITES_SET_VISIBILITY to Evidence(
            listOf("create", "rename", "public-true", "add", "public-false")
                .map { "ampache-8.4.0/getPlaylists/quirk-visibility-after-$it.json" } +
                listOf("rename", "public-true", "add", "public-false")
                    .map { "ampache-8.4.0/updatePlaylist/quirk-visibility-$it.json" } +
                listOf(
                    "ampache-8.4.0/updatePlaylist/quirk-replace-make-private.json",
                    "ampache-8.4.0/getPlaylists/quirk-replace-before.json",
                    "ampache-8.4.0/createPlaylist/quirk-replace-by-id.json",
                    "ampache-8.4.0/getPlaylists/quirk-replace-after.json",
                ),
        ) { fx ->
            fun update(name: String) = fx["ampache-8.4.0/updatePlaylist/quirk-visibility-$name.json"]
            fun publicAfter(path: String, id: String) =
                playlistsOf(fx["ampache-8.4.0/getPlaylists/$path.json"]).single { it.get("id").asString == id }.get("public").asBoolean
            val id = update("rename").param("playlistId")!!
            assertTrue("a new playlist is public", publicAfter("quirk-visibility-after-create", id))

            assertTrue(update("rename").hasParam("name"))
            assertFalse(update("rename").hasParam("public"))
            assertFalse("a rename without public makes it private", publicAfter("quirk-visibility-after-rename", id))
            assertEquals("true", update("public-true").param("public"))
            assertTrue("public=true is honoured", publicAfter("quirk-visibility-after-public-true", id))
            assertTrue(update("add").hasParam("songIdToAdd"))
            assertFalse(update("add").hasParam("public"))
            assertFalse("an added song without public makes it private", publicAfter("quirk-visibility-after-add", id))
            assertEquals("false", update("public-false").param("public"))
            assertFalse("public=false leaves it private", publicAfter("quirk-visibility-after-public-false", id))

            val replaced = fx["ampache-8.4.0/createPlaylist/quirk-replace-by-id.json"].param("playlistId")!!
            assertEquals(replaced, fx["ampache-8.4.0/updatePlaylist/quirk-replace-make-private.json"].param("playlistId"))
            assertFalse("private before the replacement", publicAfter("quirk-replace-before", replaced))
            assertTrue("a replacement of the songs makes it public", publicAfter("quirk-replace-after", replaced))
        },

        // F-19, Ampache 8.4.0: no or empty homepageUrl is error 0; a single space is accepted.
        ServerPolicies.AMPACHE_RADIO_STATION_NEEDS_HOMEPAGE_URL to Evidence(
            listOf(
                "ampache-8.4.0/createInternetRadioStation/quirk-no-homepage.json",
                "ampache-8.4.0/createInternetRadioStation/quirk-empty-homepage.json",
                "ampache-8.4.0/createInternetRadioStation/quirk-blank-homepage.json",
                "ampache-8.4.0/createInternetRadioStation/quirk-with-homepage.json",
                "ampache-8.4.0/updateInternetRadioStation/quirk-no-homepage.json",
                "ampache-8.4.0/updateInternetRadioStation/quirk-with-homepage.json",
                "ampache-8.4.0/createInternetRadioStation/space-homepage.json",
                "ampache-8.4.0/updateInternetRadioStation/space-homepage.json",
                "ampache-8.4.0/getInternetRadioStations/space-homepage-after-update.json",
            ),
        ) { fx ->
            val create = fx["ampache-8.4.0/createInternetRadioStation/quirk-no-homepage.json"]
            assertFalse(create.hasParam("homepageUrl"))
            assertEquals("a create without homepageUrl", 0, create.errorCode)

            val empty = fx["ampache-8.4.0/createInternetRadioStation/quirk-empty-homepage.json"]
            assertEquals("", empty.param("homepageUrl"))
            assertEquals("an empty homepageUrl fails the same way", 0, empty.errorCode)

            val blank = fx["ampache-8.4.0/createInternetRadioStation/quirk-blank-homepage.json"]
            assertEquals(" ", blank.param("homepageUrl"))
            assertTrue("a single space is accepted", blank.ok)

            val control = fx["ampache-8.4.0/createInternetRadioStation/quirk-with-homepage.json"]
            assertTrue(control.hasParam("homepageUrl"))
            assertTrue("a create with a home page works", control.ok)

            val update = fx["ampache-8.4.0/updateInternetRadioStation/quirk-no-homepage.json"]
            assertFalse(update.hasParam("homepageUrl"))
            assertEquals("an update without homepageUrl", 0, update.errorCode)
            val updateControl = fx["ampache-8.4.0/updateInternetRadioStation/quirk-with-homepage.json"]
            assertTrue(updateControl.hasParam("homepageUrl"))
            assertTrue("an update with a home page works", updateControl.ok)

            // SYNC-002 (2026-11-27): the update with a single space is accepted too, and both read back as an empty home page.
            val createSpace = fx["ampache-8.4.0/createInternetRadioStation/space-homepage.json"]
            assertEquals(" ", createSpace.param("homepageUrl"))
            assertTrue("a create with a single space is accepted", createSpace.ok)
            val updateSpace = fx["ampache-8.4.0/updateInternetRadioStation/space-homepage.json"]
            assertEquals(" ", updateSpace.param("homepageUrl"))
            assertTrue("an update with a single space is accepted", updateSpace.ok)
            val readBack = fx["ampache-8.4.0/getInternetRadioStations/space-homepage-after-update.json"]
                .array("internetRadioStations", "internetRadioStation").single { it.get("id").asString == updateSpace.param("id") }
            assertEquals("the station is stored with an empty home page", "", readBack.get("homePageUrl").asString)
        },

        // FU-56 item 1, Navidrome 0.64.2: an artist id with no prefix is a cover id, and an image comes back.
        ServerPolicies.NAVIDROME_COVER_ART_ACCEPTS_BARE_ARTIST_ID to Evidence(
            listOf(
                "navidrome-0.64.2/getArtist/quirk-artist-lookup.json",
                "navidrome-0.64.2/getCoverArt/quirk-bare-artist-id.json",
                "navidrome-0.64.2/getCoverArt/quirk-bare-artist-id-second.json",
                "navidrome-0.64.2/getCoverArt/quirk-placeholder-control.json",
                "navidrome-0.64.2/getCoverArt/quirk-album-cover-control.json",
                "navidrome-0.64.2/getCoverArt/quirk-unknown-id.json",
            ),
        ) { fx ->
            val artistId = fx["navidrome-0.64.2/getArtist/quirk-artist-lookup.json"].envelope.getAsJsonObject("artist").get("id").asString
            val cover = fx["navidrome-0.64.2/getCoverArt/quirk-bare-artist-id.json"]
            assertEquals("the cover was asked for with the artist's id, as getArtist gives it", artistId, cover.param("id"))
            assertFalse("a bare id has no prefix", artistId.startsWith("ar-") || artistId.contains('_'))
            assertEquals(200, cover.status)
            assertTrue("content type ${cover.contentType}", cover.contentType.orEmpty().startsWith("image/"))
            assertTrue("first bytes of a WebP image: ${cover.binary.get("firstBytesHex").asString.take(40)}", isWebP(cover.binary.get("firstBytesHex").asString))
            assertTrue(cover.binary.get("length").asLong > 0)

            // What the image is: the same bytes for a second artist, so a placeholder for artists, not the picture of one artist.
            val second = fx["navidrome-0.64.2/getCoverArt/quirk-bare-artist-id-second.json"]
            assertNotEquals("the second artist is another artist", cover.param("id"), second.param("id"))
            assertEquals(cover.binary.get("sha256").asString, second.binary.get("sha256").asString)
            // Not the placeholder of albums, and not an album's picture.
            val albumPlaceholder = fx["navidrome-0.64.2/getCoverArt/quirk-placeholder-control.json"]
            assertTrue("the control is an image", albumPlaceholder.contentType.orEmpty().startsWith("image/"))
            assertNotEquals(cover.binary.get("sha256").asString, albumPlaceholder.binary.get("sha256").asString)
            val albumCover = fx["navidrome-0.64.2/getCoverArt/quirk-album-cover-control.json"]
            assertTrue("the control is an image", albumCover.contentType.orEmpty().startsWith("image/"))
            assertNotEquals(cover.binary.get("sha256").asString, albumCover.binary.get("sha256").asString)

            val unknown = fx["navidrome-0.64.2/getCoverArt/quirk-unknown-id.json"]
            assertEquals("an id nothing has is an error, not an image", 70, unknown.errorCode)
        },

        // F-06, LMS 3.82.0: only the user's API key is accepted.
        ServerPolicies.LMS_ACCOUNT_PASSWORD_REFUSED to Evidence(
            listOf(
                "lms-3.82.0/ping/quirk-account-password-token.json",
                "lms-3.82.0/ping/quirk-account-password-legacy.json",
                "lms-3.82.0/ping/quirk-api-key-token.json",
                "lms-3.82.0/ping/quirk-api-key-plain.json",
            ),
        ) { fx ->
            // The test accounts have no web password, so the value sent is a stand-in text (the rule's reason says so).
            assertEquals("a value that is not the key, token mode", 40, fx["lms-3.82.0/ping/quirk-account-password-token.json"].errorCode)
            val legacy = fx["lms-3.82.0/ping/quirk-account-password-legacy.json"]
            assertTrue("plain mode: p is sent", legacy.hasParam("p"))
            assertEquals("a value that is not the key, plain mode", 40, legacy.errorCode)
            assertTrue("the key in token mode", fx["lms-3.82.0/ping/quirk-api-key-token.json"].ok)
            assertTrue("the key in plain mode", fx["lms-3.82.0/ping/quirk-api-key-plain.json"].ok)
        },

        // F-06, Ampache 8.4.0: a token made with the account password is error 40; p with it, and a token with the Subsonic password, work.
        ServerPolicies.AMPACHE_ACCOUNT_PASSWORD_REFUSED to Evidence(
            listOf(
                "ampache-8.4.0/ping/quirk-token-account-password.json",
                "ampache-8.4.0/ping/quirk-password-method-account-password.json",
                "ampache-8.4.0/ping/quirk-token-subsonic-password.json",
            ),
        ) { fx ->
            val token = fx["ampache-8.4.0/ping/quirk-token-account-password.json"]
            assertTrue("a token is sent", token.hasParam("t") && token.hasParam("s"))
            assertEquals("a token made with the account password: 40, not 41", 40, token.errorCode)
            val plain = fx["ampache-8.4.0/ping/quirk-password-method-account-password.json"]
            assertTrue("plain p is sent", plain.hasParam("p") && !plain.hasParam("t"))
            assertTrue("the same account signs in with p", plain.ok)
            val subsonic = fx["ampache-8.4.0/ping/quirk-token-subsonic-password.json"]
            assertTrue("a token is sent", subsonic.hasParam("t") && subsonic.hasParam("s"))
            assertTrue("a token made with the Subsonic password is accepted", subsonic.ok)
        },

        // F-06, Nextcloud Music 3.3.1: the account's own (web) password is refused; a token is always 41; the API password is accepted.
        ServerPolicies.NEXTCLOUD_MUSIC_ACCOUNT_PASSWORD_REFUSED to Evidence(
            listOf(
                "nextcloud-music-3.3.1/ping/quirk-account-password-legacy.json",
                "nextcloud-music-3.3.1/ping/quirk-account-password-token.json",
                "nextcloud-music-3.3.1/ping/quirk-password-accepted.json",
            ),
        ) { fx ->
            val plain = fx["nextcloud-music-3.3.1/ping/quirk-account-password-legacy.json"]
            assertTrue("plain mode: p is sent, no token", plain.hasParam("p") && !plain.hasParam("t"))
            assertEquals("the account password in plain mode", 40, plain.errorCode)
            val token = fx["nextcloud-music-3.3.1/ping/quirk-account-password-token.json"]
            assertTrue("token mode: t and s are sent, no p", token.hasParam("t") && token.hasParam("s") && !token.hasParam("p"))
            assertEquals("a token is never accepted", 41, token.errorCode)
            // The API password, in the same plain mode and for the same user, signs in: so the refusal above is about the value.
            val accepted = fx["nextcloud-music-3.3.1/ping/quirk-password-accepted.json"]
            assertTrue("plain mode: p is sent", accepted.hasParam("p") && !accepted.hasParam("t"))
            assertEquals(plain.param("u"), accepted.param("u"))
            assertTrue("the API password in plain mode is accepted", accepted.ok)
        },

        // FU-58, Ampache 8.4.0: readonly true on the owner's own playlists, whose writes work.
        ServerPolicies.AMPACHE_OWN_PLAYLISTS_MARKED_READONLY to Evidence(
            listOf(
                "ampache-8.4.0/getPlaylists/own-readonly.json",
                "ampache-8.4.0/updatePlaylist/own-write.json",
                "ampache-8.4.0/getPlaylists/quirk-readonly-public.json",
                "ampache-8.4.0/getPlaylists/quirk-readonly-private.json",
                "ampache-8.4.0/updatePlaylist/quirk-readonly-make-private.json",
                "ampache-8.4.0/getPlaylists/other-user-view.json",
                "ampache-8.4.0/updatePlaylist/other-user-add.json",
            ),
        ) { fx ->
            // `{{u}}` is the name of the account that made the request (the recorder replaces it exactly, in this letter case).
            val own = fx["ampache-8.4.0/getPlaylists/own-readonly.json"]
            assertEquals("{{u}}", own.param("u"))
            val mine = playlistsOf(own).filter { it.get("owner").asString == "{{u}}" }
            assertTrue("the signed-in user's own playlist is listed", mine.isNotEmpty())
            assertTrue("readonly is true on every playlist of its owner: $mine", mine.all { it.get("readonly").asBoolean })
            assertTrue("...and the owner's write to it was accepted", fx["ampache-8.4.0/updatePlaylist/own-write.json"].ok)

            val publicOne = playlistsOf(fx["ampache-8.4.0/getPlaylists/quirk-readonly-public.json"]).filter { it.get("owner").asString == "{{u}}" }
            val privateOne = playlistsOf(fx["ampache-8.4.0/getPlaylists/quirk-readonly-private.json"]).filter { it.get("owner").asString == "{{u}}" }
            assertTrue("a public playlist of the owner", publicOne.isNotEmpty() && publicOne.all { it.get("public").asBoolean && it.get("readonly").asBoolean })
            assertTrue("a private playlist of the owner", privateOne.isNotEmpty() && privateOne.all { !it.get("public").asBoolean && it.get("readonly").asBoolean })
            val makePrivate = fx["ampache-8.4.0/updatePlaylist/quirk-readonly-make-private.json"]
            assertEquals("false", makePrivate.param("public"))
            assertTrue("the owner's write was accepted", makePrivate.ok)

            // Another user's public playlist is readonly true too, and its writes are refused: readonly does not tell them apart.
            val view = fx["ampache-8.4.0/getPlaylists/other-user-view.json"]
            val others = playlistsOf(view).filter { it.get("id").asString.startsWith("pl-") && it.get("owner").asString != "{{u}}" }
            assertTrue("another user's public playlist is listed", others.isNotEmpty() && others.all { it.get("public").asBoolean })
            assertTrue("readonly on another user's playlist: $others", others.all { it.get("readonly").asBoolean })
            assertEquals("a write to it is refused", 50, fx["ampache-8.4.0/updatePlaylist/other-user-add.json"].errorCode)
            // The system smart playlists are the only ones with readonly false.
            val system = playlistsOf(view).filter { it.get("owner").asString == "System" }
            assertTrue("system playlists are listed", system.isNotEmpty())
            assertTrue("readonly on the system playlists", system.none { it.get("readonly").asBoolean })
        },

        // F-12, MEDIA-006, Navidrome 0.64.2: mp3, opus and aac are produced from a FLAC and from an MP3 file, with and
        // without a limit; flac from an MP3 file is Ogg Opus.
        ServerPolicies.NAVIDROME_TRANSCODE_FORMATS to measurement(
            "navidrome-0.64.2",
            listOf(
                Row("default", "flac", "mp3", "0", "mp3", "audio/mpeg"),
                Row("default", "flac", "mp3", "128", "mp3", "audio/mpeg"),
                Row("default", "mp3", "mp3", "0", "mp3", "audio/mpeg"),
                Row("default", "flac", "opus", "0", "ogg-opus", "audio/ogg"),
                Row("default", "flac", "opus", "128", "ogg-opus", "audio/ogg"),
                Row("default", "mp3", "opus", "0", "ogg-opus", "audio/ogg"),
                Row("default", "mp3", "opus", "128", "ogg-opus", "audio/ogg"),
                Row("default", "flac", "aac", "0", "aac-adts", "audio/aac"),
                Row("default", "flac", "aac", "128", "aac-adts", "audio/aac"),
                Row("default", "mp3", "aac", "0", "aac-adts", "audio/aac"),
                Row("default", "mp3", "aac", "128", "aac-adts", "audio/aac"),
                // flac: FLAC from a FLAC file, but Ogg Opus (not FLAC) from an MP3 file, so it is not offered.
                Row("default", "flac", "flac", "0", "flac", "audio/flac"),
                Row("default", "mp3", "flac", "0", "ogg-opus", "audio/ogg"),
                Row("default", "mp3", "flac", "128", "ogg-opus", "audio/ogg"),
            ),
        ),

        // F-12, MEDIA-006, Gonic 0.23.0: mp3 and opus are produced (with a limit below the source's bitrate, or none); aac
        // and flac are not formats it knows: the original file comes back.
        ServerPolicies.GONIC_TRANSCODE_FORMATS to measurement(
            "gonic-0.23.0",
            listOf(
                Row("default", "flac", "mp3", "0", "mp3", "audio/mpeg"),
                Row("default", "mp3", "mp3", "0", "mp3", "audio/mpeg"),
                Row("default", "flac", "opus", "0", "ogg-opus", "audio/ogg"),
                Row("default", "mp3", "opus", "0", "ogg-opus", "audio/ogg"),
                // With a limit the test FLAC (about 99 kbps) is not below, the original comes back: the server's choice.
                Row("default", "flac", "mp3", "128", "flac", "audio/flac"),
                Row("default", "flac", "aac", "0", "flac", "audio/flac"),
                Row("default", "flac", "aac", "128", "flac", "audio/flac"),
                Row("default", "mp3", "aac", "0", "mp3", "audio/mpeg"),
                Row("default", "mp3", "aac", "128", "mp3", "audio/mpeg"),
                Row("default", "flac", "flac", "0", "flac", "audio/flac"),
                Row("default", "flac", "flac", "128", "flac", "audio/flac"),
                Row("default", "mp3", "flac", "0", "mp3", "audio/mpeg"),
                Row("default", "mp3", "flac", "128", "mp3", "audio/mpeg"),
            ),
        ),

        // F-12, MEDIA-006, LMS 3.82.0: mp3 and opus are produced with and without a limit; aac gives the original file
        // (the FLAC of a FLAC source is the proof: aac from FLAC is FLAC); flac with a limit from an MP3 file is HTTP 400.
        ServerPolicies.LMS_TRANSCODE_FORMATS to measurement(
            "lms-3.82.0",
            listOf(
                Row("default", "flac", "mp3", "0", "mp3", "audio/mpeg"),
                Row("default", "flac", "mp3", "128", "mp3", "audio/mpeg"),
                Row("default", "mp3", "mp3", "128", "mp3", "audio/mpeg"),
                Row("default", "flac", "opus", "0", "ogg-opus", "audio/ogg"),
                Row("default", "flac", "opus", "128", "ogg-opus", "audio/ogg"),
                Row("default", "mp3", "opus", "0", "ogg-opus", "audio/ogg"),
                Row("default", "mp3", "opus", "128", "ogg-opus", "audio/ogg"),
                Row("default", "flac", "aac", "0", "flac", "audio/flac"),
                Row("default", "flac", "aac", "128", "flac", "audio/flac"),
                Row("default", "mp3", "aac", "0", "mp3", "audio/mpeg"),
                Row("default", "mp3", "aac", "128", "mp3", "audio/mpeg"),
                Row("default", "mp3", "flac", "0", "flac", "audio/flac"),
                Row("default", "mp3", "flac", "128", "empty", null, status = 400),
            ),
        ),

        // F-12, MEDIA-006, Ampache 8.4.0: with no transcoder (default) every format answers the original file; with the
        // server's transcoder (transcode) mp3 is MP3 with and without a limit, opus is Ogg Opus only with a limit, aac with
        // a limit is HTTP 500 and flac without a limit is MP3.
        ServerPolicies.AMPACHE_TRANSCODE_FORMATS to measurement(
            "ampache-8.4.0",
            listOf(
                Row("default", "flac", "mp3", "0", "flac", "audio/flac"),
                Row("default", "flac", "opus", "128", "flac", "audio/flac"),
                Row("default", "flac", "aac", "128", "flac", "audio/flac"),
                Row("default", "mp3", "mp3", "0", "mp3", "audio/mpeg"),
                Row("transcode", "flac", "mp3", "0", "mp3", "audio/mpeg"),
                Row("transcode", "flac", "mp3", "128", "mp3", "audio/mpeg"),
                Row("transcode", "mp3", "mp3", "128", "mp3", "audio/mpeg"),
                Row("transcode", "flac", "opus", "0", "mp3", "audio/mpeg"),
                Row("transcode", "flac", "opus", "128", "ogg-opus", "audio/ogg"),
                Row("transcode", "flac", "aac", "0", "mp3", "audio/mpeg"),
                Row("transcode", "flac", "aac", "128", "empty", "text/html", status = 500),
                Row("transcode", "flac", "flac", "0", "mp3", "audio/mpeg"),
                Row("transcode", "flac", "flac", "128", "flac", "audio/flac"),
            ),
        ),

        // F-12, MEDIA-006, Nextcloud Music 3.3.1: with no ffmpeg (default) every format answers the original file; with
        // ffmpeg mp3, opus and aac are produced, with and without a limit; flac with a limit is an XML error answered
        // HTTP 200 (the fixture keeps the first 40 bytes of the 299-byte document: the error code is in the live case).
        ServerPolicies.NEXTCLOUD_MUSIC_TRANSCODE_FORMATS to measurement(
            "nextcloud-music-3.3.1",
            listOf(
                Row("default", "flac", "mp3", "0", "flac", "audio/flac"),
                Row("default", "flac", "opus", "0", "flac", "audio/flac"),
                Row("default", "flac", "aac", "128", "flac", "audio/flac"),
                Row("default", "mp3", "mp3", "0", "mp3", "audio/mpeg"),
                Row("ffmpeg", "flac", "mp3", "0", "mp3", "audio/mpeg"),
                Row("ffmpeg", "flac", "mp3", "128", "mp3", "audio/mpeg"),
                Row("ffmpeg", "mp3", "mp3", "128", "mp3", "audio/mpeg"),
                Row("ffmpeg", "flac", "opus", "0", "ogg-opus", "audio/ogg"),
                Row("ffmpeg", "flac", "opus", "128", "ogg-opus", "audio/ogg"),
                Row("ffmpeg", "mp3", "opus", "128", "ogg-opus", "audio/ogg"),
                Row("ffmpeg", "flac", "aac", "0", "aac-adts", "audio/aac"),
                Row("ffmpeg", "flac", "aac", "128", "aac-adts", "audio/aac"),
                Row("ffmpeg", "mp3", "aac", "128", "aac-adts", "audio/aac"),
                Row("ffmpeg", "flac", "flac", "0", "flac", "audio/flac"),
                Row("ffmpeg", "flac", "flac", "128", "xml", "application/xml"),
                Row("ffmpeg", "mp3", "flac", "128", "xml", "application/xml"),
            ),
        ),
        // F-17, Gonic 0.23.0: with no channel and no episode the two lists are null, not left out and not [].
        ServerPolicies.GONIC_EMPTY_PODCAST_LISTS_AS_NULL to Evidence(
            listOf(
                "gonic-0.23.0/getPodcasts/list.json",
                "gonic-0.23.0/getPodcasts/media-episodes.json",
                "gonic-0.23.0/getPodcasts/after-delete.json",
                "gonic-0.23.0/getNewestPodcasts/count-20.json",
            ),
        ) { fx ->
            fun assertNullList(path: String, container: String, list: String) {
                val answer = fx[path]
                assertTrue("$path: ok", answer.ok)
                val found = answer.envelope.getAsJsonObject(container)
                assertTrue("$path: $container.$list was sent", found.has(list))
                assertTrue("$path: $container.$list is null", found.get(list).isJsonNull)
                assertEquals("$path: the answer names its server", ServerPolicies.TYPE_GONIC, answer.envelope.get("type").asString)
            }
            assertNullList("gonic-0.23.0/getPodcasts/list.json", "podcasts", "channel")
            assertNullList("gonic-0.23.0/getPodcasts/media-episodes.json", "podcasts", "channel")
            assertNullList("gonic-0.23.0/getPodcasts/after-delete.json", "podcasts", "channel")
            assertNullList("gonic-0.23.0/getNewestPodcasts/count-20.json", "newestPodcasts", "episode")
        },
    )

    /** A WebP file starts with `RIFF`, four length bytes and `WEBP`. */
    private fun isWebP(firstBytesHex: String): Boolean =
        firstBytesHex.startsWith("52494646") && firstBytesHex.drop(16).startsWith("57454250")

    // ---- the tests

    @Test
    fun everyConfirmedRuleNamesItsEvidence() {
        val confirmed = ServerPolicies.RULES.filter { it.confirmed }.map { it.id }.toSet()
        assertEquals(
            "a rule is confirmed without an entry in this test (or an entry names a rule that is not confirmed)",
            confirmed,
            evidence.keys,
        )
        for ((id, entry) in evidence) {
            assertTrue("$id names no fixture", entry.paths.isNotEmpty())
            assertEquals("$id lists a fixture twice", entry.paths.size, entry.paths.toSet().size)
        }
    }

    @Test
    fun everyFixtureExistsAndComesFromTheServerAndVersionOfTheConfirmation() {
        val folderOfType = mapOf(
            ServerPolicies.TYPE_LMS to "lms",
            ServerPolicies.TYPE_AMPACHE to "ampache",
            ServerPolicies.TYPE_NAVIDROME to "navidrome",
            ServerPolicies.TYPE_NEXTCLOUD_MUSIC to "nextcloud-music",
            ServerPolicies.TYPE_GONIC to "gonic",
        )
        for ((id, entry) in evidence) {
            val rule = ServerPolicies.byId(id)!!
            val folder = "${folderOfType.getValue(rule.serverType)}-${rule.lastConfirmedServerVersion}"
            val dates = entry.paths.map { path ->
                assertTrue("$id: $path is not under $folder", path.startsWith("$folder/"))
                val fx = load(path)
                assertEquals("$id: $path server", folderOfType.getValue(rule.serverType), fx.server)
                assertEquals("$id: $path version", rule.lastConfirmedServerVersion, fx.serverVersion)
                assertEquals("$id: $path was recorded", "recorded", fx.source)
                assertTrue("$id: $path is dated ${fx.recordedAt}, after the last confirmation ${rule.lastConfirmedDate}", fx.recordedAt <= rule.lastConfirmedDate!!)
                fx.recordedAt
            }
            assertEquals("$id: the newest of its fixtures is the date of the last confirmation", rule.lastConfirmedDate, dates.max())
            assertTrue("$id: confirmed on ${rule.confirmedVersions}", rule.lastConfirmedServerVersion in rule.confirmedVersions)
        }
    }

    @Test
    fun theFixturesShowTheBehaviourOfEachConfirmedRule() {
        for ((id, entry) in evidence) {
            val fixtures = Fixtures(entry.paths.associateWith { load(it) })
            try {
                entry.check(fixtures)
            } catch (e: AssertionError) {
                throw AssertionError("$id: ${e.message}", e)
            }
        }
    }

    @Test
    fun theFixturesHoldNoCredential() {
        for ((id, entry) in evidence) {
            for (path in entry.paths) {
                val text = File(resources, path).readText()
                for (forbidden in listOf("127.0.0.1", "localhost", "apiKey=")) {
                    assertFalse("$id: $path contains '$forbidden'", text.contains(forbidden))
                }
                // `enc:` may appear in the hand-written description of a case ("p=enc:"), never in what was sent or answered.
                val exchange = load(path).json.let { it.getAsJsonObject("request").toString() + it.getAsJsonObject("response").toString() }
                assertFalse("$id: $path sends or receives an encoded password", exchange.contains("enc:"))
                assertFalse("$id: $path has a literal token or salt", Regex("\"[ts]\"\\s*:\\s*\"(?!\\{\\{)").containsMatchIn(text))
                assertFalse("$id: $path has a literal password", Regex("\"p\"\\s*:\\s*\"(?!\\{\\{)").containsMatchIn(text))
            }
        }
    }
}
