package com.gesaracino.cithara.subsonic.models

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test
import java.time.Instant
import java.util.Date

/**
 * TEST-010: the models of the user-data operations (playlists, bookmarks, the play queue,
 * podcasts, internet radio, shares, lyrics, the extension list and the error envelope), parsed
 * through [ApiResponse] with the Gson setup of `RetrofitClient` (its `init` block needs an `App`,
 * so the same adapters and leniency are built here, as [BrowsingModelsParsingTest] does).
 *
 * Every model has the same cases as in TEST-009: the example of the OpenSubsonic specification
 * (commit dfbfccf, the fixtures under `spec-dfbfccf/<operation>/`, copied verbatim), a minimal
 * answer (only the fields the specification marks required), missing optional fields, explicit
 * nulls, empty lists, missing lists, unknown fields and numbers sent as strings. A model that has
 * no list of its own ([Lyrics], [Line], [Error]) has the two list cases on the container that
 * holds it, or has none (noted where it applies). Expected values come from the specification's
 * examples and field tables, not from the model.
 *
 * A case the app cannot pass yet is `@Ignore`d with the finding that tracks it, and the task that
 * fixes it. Nothing here changes production code.
 */
@SpecRequirement("SUB-RESP-001")
class UserDataModelsParsingTest {

    private val gson: Gson = GsonBuilder()
        .registerTypeAdapter(Date::class.java, EmptyDateTypeAdapter())
        .registerTypeAdapter(Bookmarks::class.java, BookmarksDeserializer())
        .setLenient()
        .create()

    private fun parse(json: String): SubsonicResponse =
        gson.fromJson(json, ApiResponse::class.java).subsonicResponse

    /** An `ok` answer whose only member besides the envelope is [member] with the JSON [value]. */
    private fun answer(member: String, value: String): SubsonicResponse =
        parse("""{"subsonic-response":{"status":"ok","version":"1.16.1","$member":$value}}""")

    private fun specExample(operation: String, scenario: String = "example"): SubsonicResponse {
        val fixture = FixtureLoader.load("spec-dfbfccf/$operation/$scenario.json")
        return parse(fixture.response.body.utf8())
    }

    private fun at(iso: String): Date = Date(Instant.parse(iso).toEpochMilli())

    private fun assertAllNull(vararg fields: Pair<String, Any?>) {
        val present = fields.filter { it.second != null }.map { it.first }
        assertTrue("fields that are not null: $present", present.isEmpty())
    }

    private fun assertNoEntries(entries: List<*>?) =
        assertTrue("expected no entries, found $entries", entries.isNullOrEmpty())

    private fun assertEmptyList(entries: List<*>?) {
        assertNotNull("the empty array was read as null", entries)
        assertTrue(entries!!.isEmpty())
    }

    /** The fields the specification requires of a song: `id`, `isDir`, `title`. */
    private val requiredSong = """{"id":"s1","isDir":false,"title":"Song"}"""

    /** The fields the specification requires of a playlist (`Responses/playlist.md`). */
    private val requiredPlaylist =
        """{"id":"p1","name":"Mix","songCount":3,"duration":600,"created":"2023-03-16T03:18:41+00:00","changed":"2023-03-17T03:18:41+00:00"}"""

    // ------------------------------------------------------------------ Playlist

    @Test
    @SpecRequirement("SUB-RESP-005", "OS-PLAYLIST-001")
    fun playlist_specificationExample_readsBothPlaylists() {
        val playlists = specExample("getPlaylists").playlists!!.playlists!!

        assertEquals(2, playlists.size)
        val first = playlists[0]
        assertEquals("800000003", first.id)
        assertEquals("random - admin - private (admin)", first.name)
        assertEquals("admin", first.owner)
        assertEquals(false, first.isUniversal)
        assertEquals(at("2021-02-23T04:35:38Z"), first.created)
        assertEquals(at("2021-02-23T04:35:38Z"), first.changed)
        assertEquals(43, first.songCount)
        assertEquals(17875L, first.duration)
        val second = playlists[1]
        assertEquals("800000002", second.id)
        assertEquals(true, second.isUniversal)
        assertEquals(at("2021-02-23T04:34:56Z"), second.created)
        assertEquals(17786L, second.duration)
        // Fields the example does not send.
        assertAllNull("comment" to first.comment, "coverArtId" to first.coverArtId, "readonly" to first.readonly)
    }

    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun playlist_openSubsonicReadonlyAndTheOtherOptionalFields_areRead() {
        // The fragment of Responses/playlist.md (OpenSubsonic tab) adds readonly and validUntil; comment
        // and coverArt are optional fields of the table.
        val playlist = answer(
            "playlists",
            """{"playlist":[{"id":"800000075","name":"testcreate","owner":"user","public":true,
               "created":"2023-03-16T03:18:41+00:00","changed":"2023-03-16T03:18:41+00:00","songCount":1,
               "duration":304,"readonly":true,"validUntil":"2023-03-23T03:18:41+00:00",
               "comment":"c","coverArt":"pl-1"}]}"""
        ).playlists!!.playlists!![0]

        assertEquals(true, playlist.readonly)
        assertEquals("c", playlist.comment)
        assertEquals("pl-1", playlist.coverArtId)
        assertEquals("user", playlist.owner)
    }

    @Test
    @Ignore("FU-46: Playlist.allowedUsers has no @SerializedName, so the specification's key allowedUser is never read (unused by the app; not scheduled)")
    @SpecRequirement("OS-PLAYLIST-001")
    fun playlist_allowedUserList_isRead() {
        val playlist = answer(
            "playlists",
            """{"playlist":[{"id":"p1","name":"Mix","songCount":0,"duration":0,"allowedUser":["alice","bob"]}]}"""
        ).playlists!!.playlists!![0]

        assertEquals(listOf("alice", "bob"), playlist.allowedUsers)
    }

    @Test
    fun playlist_minimalAnswer_readsTheRequiredFields() {
        val playlist = answer("playlists", """{"playlist":[$requiredPlaylist]}""").playlists!!.playlists!![0]

        assertEquals("p1", playlist.id)
        assertEquals("Mix", playlist.name)
        assertEquals(3, playlist.songCount)
        assertEquals(600L, playlist.duration)
        assertEquals(at("2023-03-16T03:18:41Z"), playlist.created)
        assertEquals(at("2023-03-17T03:18:41Z"), playlist.changed)
        assertAllNull(
            "comment" to playlist.comment, "owner" to playlist.owner, "isUniversal" to playlist.isUniversal,
            "coverArtId" to playlist.coverArtId, "readonly" to playlist.readonly,
            "allowedUsers" to playlist.allowedUsers,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-002", "OS-PLAYLIST-001")
    fun playlist_missingOptionalFields_areNullNotFalse() {
        // Navidrome and Gonic omit `public` when it is false (evidence/server-navidrome.md), and a
        // server without OpenSubsonic omits readonly: both mean "not known", never false.
        val playlist = answer("playlists", """{"playlist":[{"id":"p1","name":"Mix","songCount":0,"duration":0}]}""")
            .playlists!!.playlists!![0]

        assertEquals("p1", playlist.id)
        assertNull(playlist.isUniversal)
        assertNull(playlist.readonly)
        assertNull(playlist.owner)
        assertNull(playlist.created)
        assertNull(playlist.changed)
        assertEquals(0, playlist.songCount)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun playlist_explicitNulls_areReadAsNoValue() {
        val playlist = answer(
            "playlists",
            """{"playlist":[{"id":"p1","name":null,"comment":null,"owner":null,"public":null,"readonly":null,
               "songCount":null,"duration":null,"created":null,"changed":null,"coverArt":null,
               "allowedUser":null}]}"""
        ).playlists!!.playlists!![0]

        assertEquals("p1", playlist.id)
        assertAllNull(
            "name" to playlist.name, "comment" to playlist.comment, "owner" to playlist.owner,
            "isUniversal" to playlist.isUniversal, "readonly" to playlist.readonly,
            "created" to playlist.created, "changed" to playlist.changed, "coverArtId" to playlist.coverArtId,
            "allowedUsers" to playlist.allowedUsers,
        )
        assertEquals(0, playlist.songCount)
        assertEquals(0L, playlist.duration)
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "SUB-RESP-007")
    fun playlist_emptyDateStrings_areReadAsNoDate() {
        val playlist = answer(
            "playlists",
            """{"playlist":[{"id":"p1","name":"Mix","songCount":1,"duration":1,"created":"","changed":""}]}"""
        ).playlists!!.playlists!![0]

        assertNull(playlist.created)
        assertNull(playlist.changed)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun playlist_emptyList_isAnEmptyResult() {
        assertEmptyList(answer("playlists", """{"playlist":[]}""").playlists!!.playlists)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun playlist_missingList_isAnEmptyResult() {
        // Navidrome and Gonic answer `"playlists": {}` for a user without playlists.
        val playlists = answer("playlists", "{}").playlists
        assertNotNull("the empty playlists element was read as no element", playlists)
        assertNoEntries(playlists!!.playlists)
        assertNull(answer("playlists", """{"playlist":null}""").playlists!!.playlists)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun playlist_unknownFields_areIgnored() {
        val playlist = answer(
            "playlists",
            """{"playlist":[{"id":"p1","name":"Mix","songCount":1,"duration":1,"smart":true,"rules":{"a":[1,2,{"b":null}]},
               "futureField":"x","x-vendor":[true]}]}"""
        ).playlists!!.playlists!![0]

        assertEquals("p1", playlist.id)
        assertEquals("Mix", playlist.name)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun playlist_numbersAndBooleansSentAsStrings_areRead() {
        val playlist = answer(
            "playlists",
            """{"playlist":[{"id":800000003,"name":"Mix","songCount":"43","duration":"17875","public":"true","readonly":"false"}]}"""
        ).playlists!!.playlists!![0]

        assertEquals("800000003", playlist.id)
        assertEquals(43, playlist.songCount)
        assertEquals(17875L, playlist.duration)
        assertEquals(true, playlist.isUniversal)
        assertEquals(false, playlist.readonly)
    }

    // ------------------------------------------------------------------ PlaylistWithSongs

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun playlistWithSongs_specificationExample_readsThePlaylistAndItsSong() {
        val playlist = specExample("getPlaylist").playlist!!

        // The id comes from the base class (issue #729): it must not be lost.
        assertEquals("800000075", playlist.id)
        assertEquals("testcreate", playlist.name)
        assertEquals("user", playlist.owner)
        assertEquals(true, playlist.isUniversal)
        assertEquals(at("2023-03-16T03:18:41Z"), playlist.created)
        assertEquals(1, playlist.songCount)
        assertEquals(304L, playlist.duration)
        val songs = playlist.entries!!
        assertEquals(1, songs.size)
        assertEquals("300000060", songs[0].id)
        assertEquals("200000002", songs[0].parentId)
        assertEquals("BrownSmoke", songs[0].title)
        assertEquals("Colorsmoke EP", songs[0].album)
        assertEquals("Synthetic", songs[0].artist)
        assertEquals(4, songs[0].track)
        assertEquals(2007, songs[0].year)
        assertEquals(304, songs[0].duration)
        assertEquals(20, songs[0].bitrate)
        assertEquals(792375L, songs[0].size)
        assertEquals("audio/x-ms-wma", songs[0].contentType)
        assertEquals("300000060", songs[0].coverArtId)
    }

    @Test
    fun playlistWithSongs_createPlaylistExample_readsTheCreatedPlaylist() {
        val playlist = specExample("createPlaylist").playlist!!

        assertEquals("800000075", playlist.id)
        assertEquals("testcreate", playlist.name)
        assertEquals(listOf("300000060"), playlist.entries!!.map { it.id })
    }

    @Test
    fun playlistWithSongs_minimalAnswer_hasNoSongs() {
        val playlist = answer("playlist", requiredPlaylist).playlist!!

        assertEquals("p1", playlist.id)
        assertEquals("Mix", playlist.name)
        assertNoEntries(playlist.entries)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun playlistWithSongs_missingOptionalFields_theSongsAreKept() {
        val playlist = answer("playlist", """{"id":"p1","name":"Mix","songCount":1,"duration":1,"entry":[$requiredSong]}""").playlist!!

        assertEquals(listOf("s1"), playlist.entries!!.map { it.id })
        assertAllNull("owner" to playlist.owner, "isUniversal" to playlist.isUniversal, "readonly" to playlist.readonly)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun playlistWithSongs_explicitNulls_areReadAsNoValue() {
        val playlist = answer(
            "playlist",
            """{"id":"p1","name":null,"owner":null,"public":null,"created":null,"entry":null,"songCount":null}"""
        ).playlist!!

        assertEquals("p1", playlist.id)
        assertAllNull(
            "name" to playlist.name, "owner" to playlist.owner, "isUniversal" to playlist.isUniversal,
            "created" to playlist.created, "entries" to playlist.entries,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun playlistWithSongs_emptyEntryList_isAPlaylistWithoutSongs() {
        val playlist = answer("playlist", """{"id":"p1","name":"Mix","songCount":0,"duration":0,"entry":[]}""").playlist!!

        assertEquals("p1", playlist.id)
        assertEmptyList(playlist.entries)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun playlistWithSongs_missingEntryList_isAPlaylistWithoutSongs() {
        // Navidrome omits `entry` for a playlist without songs.
        val playlist = answer("playlist", """{"id":"p1","name":"Mix","songCount":0,"duration":0}""").playlist!!

        assertEquals("p1", playlist.id)
        assertNoEntries(playlist.entries)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun playlistWithSongs_unknownFields_areIgnoredAlsoInTheSongs() {
        val playlist = answer(
            "playlist",
            """{"id":"p1","name":"Mix","validUntil":"2023-03-23T03:18:41+00:00","futureField":{"a":[1]},
               "entry":[{"id":"s1","isDir":false,"title":"Song","channelCount":2,"x-vendor":{"k":null}}]}"""
        ).playlist!!

        assertEquals("p1", playlist.id)
        assertEquals("Song", playlist.entries!![0].title)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun playlistWithSongs_numbersSentAsStrings_areReadAlsoInTheSongs() {
        val playlist = answer(
            "playlist",
            """{"id":75,"name":"Mix","songCount":"1","duration":"304",
               "entry":[{"id":60,"isDir":"false","title":"Song","track":"4","year":"2007","duration":"304","size":"792375"}]}"""
        ).playlist!!

        assertEquals("75", playlist.id)
        assertEquals(1, playlist.songCount)
        assertEquals(304L, playlist.duration)
        val song = playlist.entries!![0]
        assertEquals("60", song.id)
        assertEquals(4, song.track)
        assertEquals(792375L, song.size)
    }

    // ------------------------------------------------------------------ Bookmark

    @Test
    @SpecRequirement("SUB-QUEUE-002", "SUB-RESP-005")
    fun bookmark_specificationExample_readsBothBookmarks() {
        val bookmarks = specExample("getBookmarks").bookmarks!!.bookmarks!!

        assertEquals(2, bookmarks.size)
        val first = bookmarks[0]
        assertEquals(129000L, first.position)
        assertEquals("demo", first.username)
        assertEquals("", first.comment)
        assertEquals(at("2023-03-13T16:30:35Z"), first.created)
        assertEquals(at("2023-03-13T16:30:35Z"), first.changed)
        assertEquals("113bf5989ad15ce2cf1834ba9622983f", first.entry!!.id)
        assertEquals("Stay Out Here", first.entry!!.title)
        assertEquals("The Knife", first.entry!!.artist)
        assertEquals(11, first.entry!!.track)
        assertEquals(642, first.entry!!.duration)
        assertEquals(129000L, first.entry!!.bookmarkPosition)
        val second = bookmarks[1]
        assertEquals(7000L, second.position)
        assertEquals("playSub bookmark", second.comment)
        assertEquals(at("2023-03-25T11:44:51Z"), second.changed)
        assertEquals("2b42782333450d02b177823e729664af", second.entry!!.id)
        assertEquals(1L, second.entry!!.playCount)
    }

    @Test
    fun bookmark_minimalAnswer_readsTheRequiredFields() {
        val bookmark = answer(
            "bookmarks",
            """{"bookmark":[{"entry":$requiredSong,"position":5000,"username":"demo",
               "created":"2023-03-13T16:30:35Z","changed":"2023-03-13T16:30:35Z"}]}"""
        ).bookmarks!!.bookmarks!![0]

        assertEquals("s1", bookmark.entry!!.id)
        assertEquals(5000L, bookmark.position)
        assertEquals("demo", bookmark.username)
        assertEquals(at("2023-03-13T16:30:35Z"), bookmark.created)
        assertNull(bookmark.comment)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun bookmark_missingOptionalAndRequiredFields_areNullOrZero() {
        val bookmark = answer("bookmarks", """{"bookmark":[{"entry":$requiredSong}]}""").bookmarks!!.bookmarks!![0]

        assertEquals("s1", bookmark.entry!!.id)
        assertEquals(0L, bookmark.position)
        assertAllNull(
            "username" to bookmark.username, "comment" to bookmark.comment,
            "created" to bookmark.created, "changed" to bookmark.changed,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun bookmark_explicitNulls_areReadAsNoValue() {
        val bookmark = answer(
            "bookmarks",
            """{"bookmark":[{"entry":null,"position":null,"username":null,"comment":null,"created":null,"changed":null}]}"""
        ).bookmarks!!.bookmarks!![0]

        assertAllNull(
            "entry" to bookmark.entry, "username" to bookmark.username, "comment" to bookmark.comment,
            "created" to bookmark.created, "changed" to bookmark.changed,
        )
        assertEquals(0L, bookmark.position)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun bookmark_emptyList_isAnEmptyResult() {
        assertEmptyList(answer("bookmarks", """{"bookmark":[]}""").bookmarks!!.bookmarks)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun bookmark_missingList_isAnEmptyResult() {
        val bookmarks = answer("bookmarks", "{}").bookmarks
        assertNotNull("the empty bookmarks element was read as no element", bookmarks)
        assertNoEntries(bookmarks!!.bookmarks)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun bookmark_singleBookmarkSentAsAnObject_isAOneElementList() {
        // Navidrome sends one bookmark as an object (navidrome/navidrome#1099): BookmarksDeserializer.
        val bookmarks = answer(
            "bookmarks",
            """{"bookmark":{"entry":$requiredSong,"position":7000,"username":"demo"}}"""
        ).bookmarks!!.bookmarks!!

        assertEquals(1, bookmarks.size)
        assertEquals(7000L, bookmarks[0].position)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun bookmark_unknownFields_areIgnored() {
        val bookmark = answer(
            "bookmarks",
            """{"bookmark":[{"entry":{"id":"s1","isDir":false,"title":"Song","played":"2023-03-15T15:23:37Z"},
               "position":1,"username":"demo","futureField":{"a":[1,2]},"x-vendor":null}],"extra":1}"""
        ).bookmarks!!.bookmarks!![0]

        assertEquals(1L, bookmark.position)
        assertEquals("s1", bookmark.entry!!.id)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun bookmark_numbersSentAsStrings_areRead() {
        val bookmark = answer(
            "bookmarks",
            """{"bookmark":[{"entry":{"id":42,"isDir":"false","title":"Song","bookmarkPosition":"129000","duration":"642"},
               "position":"129000","username":"demo"}]}"""
        ).bookmarks!!.bookmarks!![0]

        assertEquals(129000L, bookmark.position)
        assertEquals("42", bookmark.entry!!.id)
        assertEquals(129000L, bookmark.entry!!.bookmarkPosition)
        assertEquals(642, bookmark.entry!!.duration)
    }

    // ------------------------------------------------------------------ PlayQueue

    @Test
    @SpecRequirement("SUB-QUEUE-001", "SUB-RESP-005")
    fun playQueue_specificationExample_readsTheQueue() {
        val queue = specExample("getPlayQueue").playQueue!!

        assertEquals("1234", queue.current)
        assertEquals(1000L, queue.position)
        assertEquals("user", queue.username)
        // Nine fraction digits are sent (Navidrome style); the date is kept to the millisecond.
        assertEquals(at("2023-03-10T02:19:35.784Z"), queue.changed)
        assertEquals("example client", queue.changedBy)
        val songs = queue.entries!!
        assertEquals(1, songs.size)
        assertEquals("1234", songs[0].id)
        assertEquals("Can I Help U?", songs[0].title)
        assertEquals("Comfort Fit", songs[0].artist)
        assertEquals(103, songs[0].duration)
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun playQueue_minimalAnswer_hasNoSongsAndNoCurrent() {
        // `current`, `position` and `entry` are optional.
        val queue = answer(
            "playQueue",
            """{"username":"user","changed":"2023-03-10T02:19:35Z","changedBy":"client"}"""
        ).playQueue!!

        assertEquals("user", queue.username)
        assertEquals("client", queue.changedBy)
        assertEquals(at("2023-03-10T02:19:35Z"), queue.changed)
        assertAllNull("current" to queue.current, "position" to queue.position)
        assertNoEntries(queue.entries)
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001", "SUB-RESP-002")
    fun playQueue_missingOptionalFields_areNull() {
        val queue = answer("playQueue", """{"entry":[$requiredSong]}""").playQueue!!

        assertEquals(listOf("s1"), queue.entries!!.map { it.id })
        assertAllNull(
            "current" to queue.current, "position" to queue.position, "username" to queue.username,
            "changed" to queue.changed, "changedBy" to queue.changedBy,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun playQueue_explicitNulls_areReadAsNoValue() {
        val queue = answer(
            "playQueue",
            """{"current":null,"position":null,"username":null,"changed":null,"changedBy":null,"entry":null}"""
        ).playQueue!!

        assertAllNull(
            "current" to queue.current, "position" to queue.position, "username" to queue.username,
            "changed" to queue.changed, "changedBy" to queue.changedBy, "entries" to queue.entries,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "SUB-RESP-007")
    fun playQueue_emptyEntryListAndEmptyDate_areAnEmptyQueue() {
        val queue = answer("playQueue", """{"username":"user","changed":"","changedBy":"","entry":[]}""").playQueue!!

        assertEmptyList(queue.entries)
        assertNull(queue.changed)
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001", "SUB-RESP-003")
    fun playQueue_missingElement_isNoQueue() {
        // A server that never saved a queue may leave the element out.
        val response = parse("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")

        assertEquals(ResponseStatus.OK, response.status)
        assertNull(response.playQueue)
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun playQueue_navidromeQueueNeverSaved_readsTheEmptyQueueObject() {
        // evidence/server-navidrome.md: an object with the user, an empty `changedBy` and the zero date.
        val queue = answer(
            "playQueue",
            """{"username":"user","changed":"0001-01-01T00:00:00Z","changedBy":""}"""
        ).playQueue!!

        assertEquals("user", queue.username)
        assertNoEntries(queue.entries)
        assertNull(queue.current)
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun playQueue_emptyArrayInsteadOfTheObject_isReadAsNoQueue() {
        val response = answer("playQueue", "[]")

        assertEquals(ResponseStatus.OK, response.status)
        assertTrue(response.playQueue == null || response.playQueue!!.entries.isNullOrEmpty())
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun playQueue_unknownFields_areIgnored() {
        val queue = answer(
            "playQueue",
            """{"current":"1","position":2,"username":"u","changed":"2023-03-10T02:19:35Z","changedBy":"c",
               "version":3,"futureField":{"a":[{"b":null}]},"entry":[{"id":"1","isDir":false,"title":"T","x":1}]}"""
        ).playQueue!!

        assertEquals("1", queue.current)
        assertEquals(2L, queue.position)
        assertEquals(listOf("1"), queue.entries!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun playQueue_positionAsStringAndCurrentAsNumber_areRead() {
        // Test plan U-06: Ampache sends the position as a string, some servers the song id as a number.
        val queue = answer(
            "playQueue",
            """{"current":1234,"position":"1000","username":"u","changed":"2023-03-10T02:19:35Z","changedBy":"c"}"""
        ).playQueue!!

        assertEquals("1234", queue.current)
        assertEquals(1000L, queue.position)
    }

    // ------------------------------------------------------------------ PodcastChannel

    @Test
    @SpecRequirement("SUB-POD-001", "SUB-RESP-005")
    fun podcastChannel_specificationExample_readsBothEntries() {
        val channels = specExample("getPodcasts").podcasts!!.channels!!

        assertEquals(2, channels.size)
        // The first entry of the specification's example has the shape of an episode, not of a channel.
        assertEquals("7390", channels[0].id)
        assertEquals("Jonas Gahr Støre", channels[0].title)
        assertEquals("7389", channels[0].coverArtId)
        assertEquals("completed", channels[0].status)
        assertEquals("Jonas Gahr Støre fra Arbeiderpartiet er med i dagens partilederutspørring i Hallo P3!", channels[0].description)
        // The second is a channel that failed to refresh.
        assertEquals("3", channels[1].id)
        assertEquals("https://example.com/404", channels[1].url)
        assertEquals("error", channels[1].status)
        assertEquals("Not Found", channels[1].errorMessage)
        assertNull(channels[1].title)
    }

    @Test
    @SpecRequirement("SUB-POD-001")
    fun podcastChannel_responsesPageExample_readsTheChannelWithItsEpisode() {
        // The fragment of Responses/PodcastChannel.md at dfbfccf (OpenSubsonic tab), put in a list.
        val channel = answer(
            "podcasts",
            """{"channel":[{"id":"1","url":"http://downloads.bbc.co.uk/podcasts/fivelive/drkarl/rss.xml",
               "title":"Dr Karl and the Naked Scientist","description":"Dr Chris Smith",
               "coverArt":"pod-1","originalImageUrl":"http://downloads.bbc.co.uk/podcasts/fivelive/drkarl/drkarl.jpg",
               "status":"completed","episode":[{"id":"34","streamId":"523","channelId":"1",
               "title":"Scorpions have re-evolved eyes","description":"This week","publishDate":"2011-02-03T14:46:43",
               "status":"completed","parent":"11","isDir":"false","year":"2011","genre":"Podcast","coverArt":"24",
               "size":"78421341","contentType":"audio/mpeg","suffix":"mp3","duration":"3146","bitRate":"128",
               "path":"Podcast/drkarl/20110203.mp3"}]}]}"""
        ).podcasts!!.channels!![0]

        assertEquals("1", channel.id)
        assertEquals("http://downloads.bbc.co.uk/podcasts/fivelive/drkarl/rss.xml", channel.url)
        assertEquals("pod-1", channel.coverArtId)
        assertEquals("http://downloads.bbc.co.uk/podcasts/fivelive/drkarl/drkarl.jpg", channel.originalImageUrl)
        val episode = channel.episodes!!.single()
        assertEquals("34", episode.id)
        assertEquals("523", episode.streamId)
        assertEquals("1", episode.channelId)
        assertEquals("completed", episode.status)
        // A date without zone is read as UTC.
        assertEquals(at("2011-02-03T14:46:43Z"), episode.publishDate)
        assertEquals(2011, episode.year)
        assertEquals(78421341L, episode.size)
        assertEquals(3146, episode.duration)
        assertEquals(128, episode.bitrate)
        assertFalse(episode.isDir)
    }

    @Test
    fun podcastChannel_minimalAnswer_readsTheRequiredFields() {
        val channel = answer("podcasts", """{"channel":[{"id":"1","url":"https://example.org/feed","status":"new"}]}""")
            .podcasts!!.channels!![0]

        assertEquals("1", channel.id)
        assertEquals("https://example.org/feed", channel.url)
        assertEquals("new", channel.status)
        assertAllNull(
            "title" to channel.title, "description" to channel.description, "coverArtId" to channel.coverArtId,
            "originalImageUrl" to channel.originalImageUrl, "errorMessage" to channel.errorMessage,
            "episodes" to channel.episodes,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun podcastChannel_missingOptionalAndRequiredFields_areNull() {
        val channel = answer("podcasts", """{"channel":[{"id":"1"}]}""").podcasts!!.channels!![0]

        assertEquals("1", channel.id)
        assertAllNull("url" to channel.url, "status" to channel.status, "title" to channel.title)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun podcastChannel_explicitNulls_areReadAsNoValue() {
        val channel = answer(
            "podcasts",
            """{"channel":[{"id":"1","url":null,"title":null,"description":null,"coverArt":null,
               "originalImageUrl":null,"status":null,"errorMessage":null,"episode":null}]}"""
        ).podcasts!!.channels!![0]

        assertEquals("1", channel.id)
        assertAllNull(
            "url" to channel.url, "title" to channel.title, "description" to channel.description,
            "coverArtId" to channel.coverArtId, "originalImageUrl" to channel.originalImageUrl,
            "status" to channel.status, "errorMessage" to channel.errorMessage, "episodes" to channel.episodes,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun podcastChannel_emptyLists_areEmptyResults() {
        assertEmptyList(answer("podcasts", """{"channel":[]}""").podcasts!!.channels)
        assertEmptyList(
            answer("podcasts", """{"channel":[{"id":"1","url":"u","status":"new","episode":[]}]}""")
                .podcasts!!.channels!![0].episodes
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun podcastChannel_missingLists_areEmptyResults() {
        val podcasts = answer("podcasts", "{}").podcasts
        assertNotNull("the empty podcasts element was read as no element", podcasts)
        assertNoEntries(podcasts!!.channels)
        assertNoEntries(
            answer("podcasts", """{"channel":[{"id":"1","url":"u","status":"new"}]}""").podcasts!!.channels!![0].episodes
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun podcastChannel_unknownFields_areIgnored() {
        val channel = answer(
            "podcasts",
            """{"channel":[{"id":"1","url":"u","status":"new","language":"no","futureField":{"a":[1]},"x-vendor":null,
               "episode":[{"id":"e","channelId":"1","status":"new","explicit":true}]}]}"""
        ).podcasts!!.channels!![0]

        assertEquals("1", channel.id)
        assertEquals(listOf("e"), channel.episodes!!.map { it.id })
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun podcastChannel_numbersSentAsStrings_areRead() {
        val channel = answer(
            "podcasts",
            """{"channel":[{"id":17,"url":"u","status":"completed","coverArt":24,
               "episode":[{"id":34,"channelId":17,"status":"completed","year":"2011","size":"78421341","duration":"3146"}]}]}"""
        ).podcasts!!.channels!![0]

        assertEquals("17", channel.id)
        assertEquals("24", channel.coverArtId)
        val episode = channel.episodes!!.single()
        assertEquals("34", episode.id)
        assertEquals("17", episode.channelId)
        assertEquals(78421341L, episode.size)
        assertEquals(3146, episode.duration)
    }

    // ------------------------------------------------------------------ PodcastEpisode

    @Test
    @SpecRequirement("SUB-POD-001", "SUB-RESP-005")
    fun podcastEpisode_specificationExample_readsEveryModelledField() {
        val episode = specExample("getNewestPodcasts").newestPodcasts!!.episodes!!.single()

        assertEquals("7390", episode.id)
        assertEquals("7389", episode.parentId)
        assertFalse(episode.isDir)
        assertEquals("Jonas Gahr Støre", episode.title)
        assertEquals("NRK – Hallo P3", episode.album)
        assertEquals("Podcast", episode.artist)
        assertEquals(2015, episode.year)
        assertEquals("7389", episode.coverArtId)
        assertEquals(41808585L, episode.size)
        assertEquals("audio/mpeg", episode.contentType)
        assertEquals("mp3", episode.suffix)
        assertEquals(2619, episode.duration)
        assertEquals(128, episode.bitrate)
        assertFalse(episode.isVideo)
        assertEquals(at("2015-09-07T20:07:31Z"), episode.created)
        assertEquals("453", episode.artistId)
        assertEquals("podcast", episode.type)
        assertEquals("7410", episode.streamId)
        assertEquals("17", episode.channelId)
        assertEquals("Jonas Gahr Støre fra Arbeiderpartiet er med i dagens partilederutspørring i Hallo P3!", episode.description)
        assertEquals("completed", episode.status)
        assertEquals(at("2015-09-07T15:29:00Z"), episode.publishDate)
    }

    @Test
    @SpecRequirement("SUB-POD-001")
    fun podcastEpisode_minimalAnswer_readsTheRequiredFields() {
        // Required by Responses/PodcastEpisode.md: the Child fields id, isDir, title plus channelId and status.
        val episode = answer(
            "newestPodcasts",
            """{"episode":[{"id":"e1","isDir":false,"title":"Episode","channelId":"1","status":"new"}]}"""
        ).newestPodcasts!!.episodes!![0]

        assertEquals("e1", episode.id)
        assertEquals("Episode", episode.title)
        assertEquals("1", episode.channelId)
        assertEquals("new", episode.status)
        assertAllNull(
            "streamId" to episode.streamId, "description" to episode.description,
            "publishDate" to episode.publishDate, "duration" to episode.duration, "size" to episode.size,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-002", "SUB-POD-001")
    fun podcastEpisode_missingOptionalAndStatus_areNull() {
        // The status is required, a server that leaves it out still gives a readable episode (F-17 is in
        // the adapter that reads it, not in the parse).
        val episode = answer("newestPodcasts", """{"episode":[{"id":"e1","title":"Episode"}]}""")
            .newestPodcasts!!.episodes!![0]

        assertEquals("e1", episode.id)
        assertAllNull("status" to episode.status, "channelId" to episode.channelId, "streamId" to episode.streamId)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun podcastEpisode_explicitNulls_areReadAsNoValue() {
        val episode = answer(
            "newestPodcasts",
            """{"episode":[{"id":"e1","parent":null,"title":null,"album":null,"artist":null,"year":null,"genre":null,
               "coverArt":null,"size":null,"contentType":null,"suffix":null,"duration":null,"bitRate":null,"path":null,
               "created":null,"artistId":null,"type":null,"streamId":null,"channelId":null,"description":null,
               "status":null,"publishDate":null}]}"""
        ).newestPodcasts!!.episodes!![0]

        assertEquals("e1", episode.id)
        assertAllNull(
            "parentId" to episode.parentId, "title" to episode.title, "album" to episode.album,
            "artist" to episode.artist, "year" to episode.year, "genre" to episode.genre,
            "coverArtId" to episode.coverArtId, "size" to episode.size, "contentType" to episode.contentType,
            "suffix" to episode.suffix, "duration" to episode.duration, "bitrate" to episode.bitrate,
            "path" to episode.path, "created" to episode.created, "artistId" to episode.artistId,
            "type" to episode.type, "streamId" to episode.streamId, "channelId" to episode.channelId,
            "description" to episode.description, "status" to episode.status, "publishDate" to episode.publishDate,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "SUB-RESP-007")
    fun podcastEpisode_emptyListAndEmptyDates_areEmptyResults() {
        assertEmptyList(answer("newestPodcasts", """{"episode":[]}""").newestPodcasts!!.episodes)
        val episode = answer(
            "newestPodcasts",
            """{"episode":[{"id":"e1","status":"new","created":"","publishDate":""}]}"""
        ).newestPodcasts!!.episodes!![0]
        assertNull(episode.created)
        assertNull(episode.publishDate)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun podcastEpisode_missingList_isAnEmptyResult() {
        val newest = answer("newestPodcasts", "{}").newestPodcasts
        assertNotNull("the empty newestPodcasts element was read as no element", newest)
        assertNoEntries(newest!!.episodes)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun podcastEpisode_unknownFields_areIgnored() {
        val episode = answer(
            "newestPodcasts",
            """{"episode":[{"id":"e1","status":"new","guid":"x","futureField":{"a":[1,{"b":null}]},"x-vendor":[true]}]}"""
        ).newestPodcasts!!.episodes!![0]

        assertEquals("e1", episode.id)
        assertEquals("new", episode.status)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun podcastEpisode_numbersAndBooleansSentAsStrings_areRead() {
        // The specification's own example writes them as strings; this adds the id and a string boolean.
        val episode = answer(
            "newestPodcasts",
            """{"episode":[{"id":7390,"isDir":"true","isVideo":"true","year":"2015","size":"41808585",
               "duration":"2619","bitRate":"128","channelId":17,"streamId":7410,"status":"completed"}]}"""
        ).newestPodcasts!!.episodes!![0]

        assertEquals("7390", episode.id)
        assertTrue(episode.isDir)
        assertTrue(episode.isVideo)
        assertEquals(2015, episode.year)
        assertEquals(41808585L, episode.size)
        assertEquals(2619, episode.duration)
        assertEquals(128, episode.bitrate)
        assertEquals("17", episode.channelId)
        assertEquals("7410", episode.streamId)
    }

    // ------------------------------------------------------------------ InternetRadioStation

    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-RADIO-002")
    fun internetRadioStation_specificationExample_readsThreeStations() {
        val stations = specExample("getInternetRadioStations").internetRadioStations!!.internetRadioStations!!

        assertEquals(listOf("1", "2", "3"), stations.map { it.id })
        assertEquals("HBR1.com - Dream Factory", stations[0].name)
        assertEquals("http://ubuntu.hbr1.com:19800/ambient.aac", stations[0].streamUrl)
        assertEquals("http://www.hbr1.com/", stations[0].homePageUrl)
        assertEquals("ir-1", stations[0].coverArt)
        assertEquals("http://ubuntu.hbr1.com:19800/trance.ogg", stations[1].streamUrl)
        assertEquals("4ZZZ Community Radio", stations[2].name)
        assertEquals("https://stream.4zzz.org.au:9200/4zzz", stations[2].streamUrl)
        assertEquals("https://4zzzfm.org.au", stations[2].homePageUrl)
        assertEquals("ir-3", stations[2].coverArt)
    }

    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun internetRadioStation_minimalAnswer_readsTheRequiredFields() {
        val station = answer(
            "internetRadioStations",
            """{"internetRadioStation":[{"id":"1","name":"Radio","streamUrl":"https://example.org/live"}]}"""
        ).internetRadioStations!!.internetRadioStations!![0]

        assertEquals("1", station.id)
        assertEquals("Radio", station.name)
        assertEquals("https://example.org/live", station.streamUrl)
        assertAllNull("homePageUrl" to station.homePageUrl, "coverArt" to station.coverArt)
    }

    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-RESP-002")
    fun internetRadioStation_missingOptionalAndStreamUrl_areNull() {
        // `homePageUrl` is optional; `streamUrl` is required, but a server that omits it still gives a
        // readable station (F-17 is in MappingUtil, which reads it).
        val station = answer("internetRadioStations", """{"internetRadioStation":[{"id":"1","name":"Radio"}]}""")
            .internetRadioStations!!.internetRadioStations!![0]

        assertEquals("Radio", station.name)
        assertAllNull("streamUrl" to station.streamUrl, "homePageUrl" to station.homePageUrl, "coverArt" to station.coverArt)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun internetRadioStation_explicitNulls_areReadAsNoValue() {
        val station = answer(
            "internetRadioStations",
            """{"internetRadioStation":[{"id":"1","name":null,"streamUrl":null,"homePageUrl":null,"coverArt":null}]}"""
        ).internetRadioStations!!.internetRadioStations!![0]

        assertEquals("1", station.id)
        assertAllNull(
            "name" to station.name, "streamUrl" to station.streamUrl,
            "homePageUrl" to station.homePageUrl, "coverArt" to station.coverArt,
        )
    }

    @Test
    @SpecRequirement("SUB-RADIO-002", "SUB-RESP-003")
    fun internetRadioStation_emptyList_isAValidAnswer() {
        assertEmptyList(
            answer("internetRadioStations", """{"internetRadioStation":[]}""").internetRadioStations!!.internetRadioStations
        )
    }

    @Test
    @SpecRequirement("SUB-RADIO-002", "SUB-RESP-003")
    fun internetRadioStation_missingList_isAValidAnswer() {
        val stations = answer("internetRadioStations", "{}").internetRadioStations
        assertNotNull("the empty internetRadioStations element was read as no element", stations)
        assertNoEntries(stations!!.internetRadioStations)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun internetRadioStation_unknownFields_areIgnored() {
        val station = answer(
            "internetRadioStations",
            """{"internetRadioStation":[{"id":"1","name":"Radio","streamUrl":"u","genre":"ambient","futureField":{"a":[1]},"x-vendor":null}]}"""
        ).internetRadioStations!!.internetRadioStations!![0]

        assertEquals("Radio", station.name)
    }

    @Test
    @SpecRequirement("SUB-RADIO-001", "SUB-RESP-005")
    fun internetRadioStation_homepageUrlSpelledWithALowerCaseP_isRead() {
        // The write operations spell the parameter `homepageUrl`; some servers answer with that key too.
        val station = answer(
            "internetRadioStations",
            """{"internetRadioStation":[{"id":1,"name":"Radio","streamUrl":"u","homepageUrl":"https://example.org/"}]}"""
        ).internetRadioStations!!.internetRadioStations!![0]

        assertEquals("1", station.id)
        assertEquals("https://example.org/", station.homePageUrl)
    }

    // ------------------------------------------------------------------ Share

    @Test
    @SpecRequirement("SUB-SHARE-001", "SUB-RESP-005")
    fun share_specificationExample_readsTheShareWithoutExpiry() {
        val share = specExample("getShares").shares!!.shares!!.single()

        assertEquals("12", share.id)
        // The fixture holds the placeholder where the specification's example has the share secret.
        assertEquals("http://localhost:8989/share.php?id=12&secret={{secret}}", share.url)
        assertEquals("Forget and Remember (Comfort Fit)", share.description)
        assertEquals("user", share.username)
        assertEquals(at("2023-03-16T04:13:09Z"), share.created)
        assertEquals(0, share.visitCount)
        // `expires` and `lastVisited` are optional and the example sends neither.
        assertNull(share.expires)
        assertNull(share.lastVisited)
        assertEquals(listOf("300000116", "300000121"), share.entries!!.map { it.id })
        assertEquals(listOf("Can I Help U?", "Planetary Picknick"), share.entries!!.map { it.title })
        assertEquals(listOf(103, 358), share.entries!!.map { it.duration })
    }

    @Test
    @SpecRequirement("SUB-SHARE-001")
    fun share_createShareExample_readsTheCreatedShare() {
        val share = specExample("createShare").shares!!.shares!!.single()

        assertEquals("12", share.id)
        assertEquals("http://localhost:8989/share.php?id=12&secret={{secret}}", share.url)
        assertNull(share.expires)
        assertEquals(2, share.entries!!.size)
    }

    @Test
    fun share_minimalAnswer_readsTheRequiredFields() {
        val share = answer(
            "shares",
            """{"share":[{"id":"12","url":"https://example.org/s/12","username":"user",
               "created":"2023-03-16T04:13:09+00:00","visitCount":4}]}"""
        ).shares!!.shares!![0]

        assertEquals("12", share.id)
        assertEquals("https://example.org/s/12", share.url)
        assertEquals("user", share.username)
        assertEquals(at("2023-03-16T04:13:09Z"), share.created)
        assertEquals(4, share.visitCount)
        assertAllNull(
            "description" to share.description, "expires" to share.expires,
            "lastVisited" to share.lastVisited, "entries" to share.entries,
        )
    }

    @Test
    @SpecRequirement("SUB-SHARE-001", "SUB-RESP-002")
    fun share_missingOptionalFields_areNullAndTheCountIsZero() {
        val share = answer("shares", """{"share":[{"id":"12","url":"u"}]}""").shares!!.shares!![0]

        assertEquals("12", share.id)
        assertEquals(0, share.visitCount)
        assertAllNull(
            "expires" to share.expires, "lastVisited" to share.lastVisited, "username" to share.username,
            "created" to share.created, "description" to share.description,
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-002", "SUB-SHARE-001")
    fun share_explicitNulls_areReadAsNoValue() {
        val share = answer(
            "shares",
            """{"share":[{"id":"12","url":null,"description":null,"username":null,"created":null,"expires":null,
               "lastVisited":null,"visitCount":null,"entry":null}]}"""
        ).shares!!.shares!![0]

        assertEquals("12", share.id)
        assertAllNull(
            "url" to share.url, "description" to share.description, "username" to share.username,
            "created" to share.created, "expires" to share.expires, "lastVisited" to share.lastVisited,
            "entries" to share.entries,
        )
        assertEquals(0, share.visitCount)
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "SUB-RESP-007", "SUB-SHARE-001")
    fun share_emptyListsAndEmptyDates_areEmptyResults() {
        // createShare answered with an empty share list is valid (F-17); an empty date means no date.
        assertEmptyList(answer("shares", """{"share":[]}""").shares!!.shares)
        val share = answer(
            "shares",
            """{"share":[{"id":"12","url":"u","expires":"","lastVisited":"","entry":[]}]}"""
        ).shares!!.shares!![0]
        assertNull(share.expires)
        assertNull(share.lastVisited)
        assertEmptyList(share.entries)
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "SUB-SHARE-001")
    fun share_missingLists_areEmptyResults() {
        val shares = answer("shares", "{}").shares
        assertNotNull("the empty shares element was read as no element", shares)
        assertNoEntries(shares!!.shares)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun share_unknownFields_areIgnored() {
        val share = answer(
            "shares",
            """{"share":[{"id":"12","url":"u","visitCount":1,"secret":"x","futureField":{"a":[1]},"x-vendor":null,
               "entry":[{"id":"s1","isDir":false,"title":"Song","extra":1}]}]}"""
        ).shares!!.shares!![0]

        assertEquals("12", share.id)
        assertEquals("Song", share.entries!![0].title)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun share_numbersSentAsStringsAndDatesAsEpochMilliseconds_areRead() {
        val share = answer(
            "shares",
            """{"share":[{"id":12,"url":"u","visitCount":"3","created":1678940000000,"expires":"2030-01-02T03:04:05Z",
               "entry":[{"id":300000116,"isDir":"false","title":"Song","duration":"103"}]}]}"""
        ).shares!!.shares!![0]

        assertEquals("12", share.id)
        assertEquals(3, share.visitCount)
        assertEquals(Date(1678940000000L), share.created)
        assertEquals(at("2030-01-02T03:04:05Z"), share.expires)
        assertEquals("300000116", share.entries!![0].id)
        assertEquals(103, share.entries!![0].duration)
    }

    // ------------------------------------------------------------------ Lyrics (getLyrics)
    // Lyrics has no list of its own: the two list cases do not apply.

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun lyrics_specificationExample_readsArtistTitleAndText() {
        val lyrics = specExample("getLyrics").lyrics!!

        assertEquals("Metallica", lyrics.artist)
        assertEquals("Blitzkrieg", lyrics.title)
        val text = lyrics.value!!
        assertTrue(text.startsWith("Let us have peace, let us have life\n\nLet us escape the cruel night"))
        assertTrue(text.endsWith("Aliens calling\n\nCan we survive the blitzkrieg?"))
        assertTrue("the blank lines are kept", text.contains("deadly sign\n\n\n\nThe day is coming"))
    }

    @Test
    fun lyrics_minimalAnswer_readsOnlyTheText() {
        val lyrics = answer("lyrics", """{"value":"la la"}""").lyrics!!

        assertEquals("la la", lyrics.value)
        assertAllNull("artist" to lyrics.artist, "title" to lyrics.title)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun lyrics_missingOptionalFieldsAndText_areNull() {
        // Servers without lyrics answer an empty element (`"lyrics": {}`).
        val empty = answer("lyrics", "{}").lyrics
        assertNotNull("the empty lyrics element was read as no element", empty)
        assertAllNull("value" to empty!!.value, "artist" to empty.artist, "title" to empty.title)

        val titleOnly = answer("lyrics", """{"title":"T","value":""}""").lyrics!!
        assertEquals("T", titleOnly.title)
        assertEquals("", titleOnly.value)
        assertNull(titleOnly.artist)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun lyrics_explicitNulls_areReadAsNoValue() {
        val lyrics = answer("lyrics", """{"value":null,"artist":null,"title":null}""").lyrics!!

        assertAllNull("value" to lyrics.value, "artist" to lyrics.artist, "title" to lyrics.title)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun lyrics_unknownFields_areIgnored() {
        val lyrics = answer("lyrics", """{"value":"la","artist":"A","source":"web","futureField":{"a":[1]},"x-vendor":null}""").lyrics!!

        assertEquals("la", lyrics.value)
        assertEquals("A", lyrics.artist)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun lyrics_numbersWhereTextIsExpected_areReadAsText() {
        val lyrics = answer("lyrics", """{"value":"la","artist":2112,"title":1984}""").lyrics!!

        assertEquals("2112", lyrics.artist)
        assertEquals("1984", lyrics.title)
    }

    // ------------------------------------------------------------------ LyricsList

    @Test
    @SpecRequirement("OS-LYRICS-001", "OS-LYRICS-002")
    fun lyricsList_specificationExample_readsBothVariants() {
        val variants = specExample("getLyricsBySongId").lyricsList!!.structuredLyrics!!

        assertEquals(2, variants.size)
        assertTrue(variants[0].synced)
        assertFalse(variants[1].synced)
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun lyricsList_minimalAnswer_readsOneVariant() {
        val list = answer(
            "lyricsList",
            """{"structuredLyrics":[{"lang":"und","synced":false,"line":[{"value":"la"}]}]}"""
        ).lyricsList!!

        assertEquals(1, list.structuredLyrics!!.size)
        assertEquals("la", list.structuredLyrics!![0].line!![0].value)
    }

    @Test
    @SpecRequirement("SUB-RESP-002", "OS-LYRICS-001")
    fun lyricsList_noLyrics_isAnElementWithoutVariants() {
        // Navidrome: `"lyricsList": {}`; Gonic: `"structuredLyrics": null` (OPENSUBSONIC_EXTENSIONS.md).
        val navidrome = answer("lyricsList", "{}").lyricsList
        assertNotNull(navidrome)
        assertNoEntries(navidrome!!.structuredLyrics)

        assertNoEntries(answer("lyricsList", """{"structuredLyrics":null}""").lyricsList!!.structuredLyrics)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun lyricsList_explicitNullElement_isNoLyrics() {
        val response = answer("lyricsList", "null")

        assertEquals(ResponseStatus.OK, response.status)
        assertNull(response.lyricsList)
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "OS-LYRICS-001")
    fun lyricsList_emptyList_isAValidAnswer() {
        // LMS: the list is always present, possibly empty.
        assertEmptyList(answer("lyricsList", """{"structuredLyrics":[]}""").lyricsList!!.structuredLyrics)
    }

    @Test
    @SpecRequirement("SUB-RESP-003")
    fun lyricsList_missingElement_isNoLyrics() {
        val response = parse("""{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true}}""")

        assertEquals(ResponseStatus.OK, response.status)
        assertNull(response.lyricsList)
    }

    @Test
    @SpecRequirement("SUB-RESP-006", "OS-LYRICS-001")
    fun lyricsList_enhancedAnswerOfVersion2_isReadAsTheMainVariantWithItsLines() {
        // Shape of Endpoints/getLyricsBySongId.md "Version 2 (enhanced=true)" (shortened): kind, line.end,
        // cueLine and agents are not modelled and must not disturb the fields that are. Cithara does not
        // send `enhanced=true` today, so a server only sends this shape on its own.
        val variants = answer(
            "lyricsList",
            """{"structuredLyrics":[
               {"kind":"main","lang":"ko","synced":true,
                "line":[{"start":2747,"end":6214,"value":"line one"},{"start":6214,"end":9000,"value":"line two"}],
                "cueLine":[{"index":0,"start":2747,"end":6214,"value":"line one","agentId":"lead",
                            "cue":[{"start":2747,"end":3018,"value":"line","byteStart":0,"byteEnd":3}]}],
                "agents":[{"id":"lead","role":"main","name":"Lead Vocal"}]},
               {"kind":"translation","lang":"eng","synced":true,"line":[{"start":2747,"value":"translated"}]}]}"""
        ).lyricsList!!.structuredLyrics!!

        assertEquals(2, variants.size)
        assertEquals("ko", variants[0].lang)
        assertEquals(listOf(2747, 6214), variants[0].line!!.map { it.start })
        assertEquals(listOf("line one", "line two"), variants[0].line!!.map { it.value })
        assertEquals("eng", variants[1].lang)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun lyricsList_numbersAndBooleansSentAsStrings_areRead() {
        val variant = answer(
            "lyricsList",
            """{"structuredLyrics":[{"lang":"eng","offset":"-100","synced":"true","line":[{"start":"2000","value":"la"}]}]}"""
        ).lyricsList!!.structuredLyrics!![0]

        assertEquals(-100, variant.offset)
        assertTrue(variant.synced)
        assertEquals(2000, variant.line!![0].start)
    }

    // ------------------------------------------------------------------ StructuredLyrics

    @Test
    @SpecRequirement("OS-LYRICS-001", "OS-LYRICS-002")
    fun structuredLyrics_specificationExample_readsTheSyncedAndTheUnsyncedVariant() {
        val variants = specExample("getLyricsBySongId").lyricsList!!.structuredLyrics!!

        val synced = variants[0]
        assertEquals("Muse", synced.displayArtist)
        assertEquals("Hysteria", synced.displayTitle)
        assertEquals("eng", synced.lang)
        assertEquals(-100, synced.offset)
        assertTrue(synced.synced)
        assertEquals(3, synced.line!!.size)

        val unsynced = variants[1]
        assertEquals("und", unsynced.lang)
        assertEquals(100, unsynced.offset)
        assertFalse(unsynced.synced)
        assertEquals(3, unsynced.line!!.size)
    }

    @Test
    @SpecRequirement("OS-LYRICS-001")
    fun structuredLyrics_minimalAnswer_readsTheRequiredFields() {
        // Required: lang, synced, line (offset defaults to 0 when not included).
        val variant = answer(
            "lyricsList",
            """{"structuredLyrics":[{"lang":"xxx","synced":true,"line":[{"start":0,"value":"la"}]}]}"""
        ).lyricsList!!.structuredLyrics!![0]

        assertEquals("xxx", variant.lang)
        assertTrue(variant.synced)
        assertEquals(0, variant.offset)
        assertEquals(1, variant.line!!.size)
        assertAllNull("displayArtist" to variant.displayArtist, "displayTitle" to variant.displayTitle)
    }

    @Test
    @SpecRequirement("SUB-RESP-002", "OS-LYRICS-001")
    fun structuredLyrics_missingOptionalFields_takeTheirDefaults() {
        // LMS names the display fields `artist` and `title` (OPENSUBSONIC_EXTENSIONS.md): not read.
        val variant = answer(
            "lyricsList",
            """{"structuredLyrics":[{"lang":"und","artist":"A","title":"T","line":[{"value":"la"}]}]}"""
        ).lyricsList!!.structuredLyrics!![0]

        assertFalse(variant.synced)
        assertEquals(0, variant.offset)
        assertAllNull("displayArtist" to variant.displayArtist, "displayTitle" to variant.displayTitle)
        assertEquals("la", variant.line!![0].value)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun structuredLyrics_explicitNulls_areReadAsNoValue() {
        val variant = answer(
            "lyricsList",
            """{"structuredLyrics":[{"displayArtist":null,"displayTitle":null,"lang":null,"offset":null,
               "synced":null,"line":null}]}"""
        ).lyricsList!!.structuredLyrics!![0]

        assertAllNull(
            "displayArtist" to variant.displayArtist, "displayTitle" to variant.displayTitle,
            "lang" to variant.lang, "line" to variant.line,
        )
        assertEquals(0, variant.offset)
        assertFalse(variant.synced)
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "OS-LYRICS-001")
    fun structuredLyrics_emptyLineList_isAVariantWithoutLines() {
        val variant = answer("lyricsList", """{"structuredLyrics":[{"lang":"und","synced":false,"line":[]}]}""")
            .lyricsList!!.structuredLyrics!![0]

        assertEmptyList(variant.line)
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "OS-LYRICS-001")
    fun structuredLyrics_missingLineList_isAVariantWithoutLines() {
        val variant = answer("lyricsList", """{"structuredLyrics":[{"lang":"und","synced":false}]}""")
            .lyricsList!!.structuredLyrics!![0]

        assertNoEntries(variant.line)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun structuredLyrics_unknownFields_areIgnored() {
        val variant = answer(
            "lyricsList",
            """{"structuredLyrics":[{"lang":"und","synced":false,"kind":"main","source":"embedded",
               "futureField":{"a":[1,{"b":null}]},"x-vendor":[true],"line":[{"value":"la"}]}]}"""
        ).lyricsList!!.structuredLyrics!![0]

        assertEquals("und", variant.lang)
        assertEquals(listOf("la"), variant.line!!.map { it.value })
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun structuredLyrics_offsetAndSyncedSentAsStrings_areRead() {
        val variant = answer(
            "lyricsList",
            """{"structuredLyrics":[{"lang":"und","offset":"100","synced":"false","line":[{"value":"la"}]}]}"""
        ).lyricsList!!.structuredLyrics!![0]

        assertEquals(100, variant.offset)
        assertFalse(variant.synced)
    }

    // ------------------------------------------------------------------ Line

    @Test
    @SpecRequirement("OS-LYRICS-002")
    fun line_specificationExample_readsTheTimedAndTheUntimedLines() {
        val variants = specExample("getLyricsBySongId").lyricsList!!.structuredLyrics!!

        val timed = variants[0].line!!
        assertEquals(listOf(0, 2000, 3001), timed.map { it.start })
        assertEquals(listOf("It's bugging me", "Grating me", "And twisting me around..."), timed.map { it.value })
        // For unsynced lyrics `start` is omitted (Responses/line.md).
        val untimed = variants[1].line!!
        assertEquals(listOf(null, null, null), untimed.map { it.start })
        assertEquals(listOf("It's bugging me", "Grating me", "And twisting me around..."), untimed.map { it.value })
    }

    @Test
    @SpecRequirement("OS-LYRICS-002")
    fun line_minimalAnswer_isTheTextAlone() {
        val line = answer("lyricsList", """{"structuredLyrics":[{"lang":"und","synced":false,"line":[{"value":"la"}]}]}""")
            .lyricsList!!.structuredLyrics!![0].line!![0]

        assertEquals("la", line.value)
        assertNull(line.start)
    }

    @Test
    @SpecRequirement("OS-LYRICS-002")
    fun line_startZeroAndOmittedStart_areDifferent() {
        val lines = answer(
            "lyricsList",
            """{"structuredLyrics":[{"lang":"und","synced":true,"line":[{"start":0,"value":"first"},{"value":"untimed"}]}]}"""
        ).lyricsList!!.structuredLyrics!![0].line!!

        assertEquals(0, lines[0].start)
        assertNull(lines[1].start)
    }

    @Test
    @SpecRequirement("OS-LYRICS-002")
    fun line_explicitNullStart_isReadAsNoStart() {
        val line = answer("lyricsList", """{"structuredLyrics":[{"lang":"und","synced":true,"line":[{"start":null,"value":"la"}]}]}""")
            .lyricsList!!.structuredLyrics!![0].line!![0]

        assertNull(line.start)
        assertEquals("la", line.value)
    }

    @Test
    @SpecRequirement("OS-LYRICS-002", "SUB-RESP-002")
    fun line_missingValue_canBeReadWithoutAnError() {
        val line = answer("lyricsList", """{"structuredLyrics":[{"lang":"und","synced":false,"line":[{"start":1000}]}]}""")
            .lyricsList!!.structuredLyrics!![0].line!![0]

        val read = runCatching { line.value }
        assertTrue("reading the value of a line without text threw ${read.exceptionOrNull()}", read.isSuccess)
    }

    @Test
    @SpecRequirement("OS-LYRICS-002", "SUB-RESP-002")
    fun line_explicitNullValue_canBeReadWithoutAnError() {
        val line = answer("lyricsList", """{"structuredLyrics":[{"lang":"und","synced":false,"line":[{"start":1000,"value":null}]}]}""")
            .lyricsList!!.structuredLyrics!![0].line!![0]

        val read = runCatching { line.value }
        assertTrue("reading the value of a line with a null text threw ${read.exceptionOrNull()}", read.isSuccess)
    }

    @Test
    @SpecRequirement("OS-LYRICS-002")
    fun line_emptyText_isAKeptLine() {
        // An empty line of a song is a valid line: `value` is present and empty.
        val lines = answer(
            "lyricsList",
            """{"structuredLyrics":[{"lang":"und","synced":true,"line":[{"start":1000,"value":""},{"start":2000,"value":"la"}]}]}"""
        ).lyricsList!!.structuredLyrics!![0].line!!

        assertEquals(listOf("", "la"), lines.map { it.value })
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun line_unknownFields_areIgnored() {
        // `end` is an OpenSubsonic songLyrics version 2 field (Responses/line.md).
        val line = answer(
            "lyricsList",
            """{"structuredLyrics":[{"lang":"und","synced":true,"line":[{"start":0,"end":1800,"value":"la","futureField":{"a":[1]},"x-vendor":null}]}]}"""
        ).lyricsList!!.structuredLyrics!![0].line!![0]

        assertEquals(0, line.start)
        assertEquals("la", line.value)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun line_startSentAsAString_isRead() {
        val line = answer("lyricsList", """{"structuredLyrics":[{"lang":"und","synced":true,"line":[{"start":"3001","value":"la"}]}]}""")
            .lyricsList!!.structuredLyrics!![0].line!![0]

        assertEquals(3001, line.start)
    }

    // ------------------------------------------------------------------ OpenSubsonicExtension

    @Test
    @SpecRequirement("OS-EXT-001")
    fun openSubsonicExtension_specificationExample_readsFourExtensions() {
        val extensions = specExample("getOpenSubsonicExtensions").openSubsonicExtensions!!

        assertEquals(listOf("template", "transcodeOffset", "sonicSimilarity", "topSongsByArtistId"), extensions.map { it.name })
        assertEquals(listOf(1, 2), extensions[0].versions)
        assertEquals(listOf(1), extensions[1].versions)
        assertEquals(listOf(1), extensions[2].versions)
        assertEquals(listOf(1), extensions[3].versions)
    }

    @Test
    @SpecRequirement("OS-EXT-001")
    fun openSubsonicExtension_minimalAnswer_readsNameAndVersions() {
        val extension = answer("openSubsonicExtensions", """[{"name":"songLyrics","versions":[1]}]""")
            .openSubsonicExtensions!![0]

        assertEquals("songLyrics", extension.name)
        assertEquals(listOf(1), extension.versions)
    }

    @Test
    @SpecRequirement("SUB-RESP-002", "OS-EXT-003")
    fun openSubsonicExtension_missingNameAndVersions_areNull() {
        // `name` and `versions` are required; an entry without them parses, and F-17 is in the reader
        // of the list (OpenSubsonicExtensionsUtil), not here.
        val extensions = answer("openSubsonicExtensions", """[{"versions":[1]},{"name":"formPost"}]""")
            .openSubsonicExtensions!!

        assertNull(extensions[0].name)
        assertEquals(listOf(1), extensions[0].versions)
        assertEquals("formPost", extensions[1].name)
        assertNull(extensions[1].versions)
    }

    @Test
    @SpecRequirement("SUB-RESP-002", "OS-EXT-003")
    fun openSubsonicExtension_explicitNulls_areReadAsNoValue() {
        val extension = answer("openSubsonicExtensions", """[{"name":null,"versions":null}]""").openSubsonicExtensions!![0]

        assertAllNull("name" to extension.name, "versions" to extension.versions)
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "OS-EXT-003")
    fun openSubsonicExtension_emptyList_isNoExtensions() {
        assertEmptyList(answer("openSubsonicExtensions", "[]").openSubsonicExtensions)
        assertEmptyList(
            answer("openSubsonicExtensions", """[{"name":"x","versions":[]}]""").openSubsonicExtensions!![0].versions
        )
    }

    @Test
    @SpecRequirement("SUB-RESP-003", "OS-EXT-003")
    fun openSubsonicExtension_missingList_isNoExtensions() {
        val response = parse("""{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true}}""")

        assertEquals(ResponseStatus.OK, response.status)
        assertNull(response.openSubsonicExtensions)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun openSubsonicExtension_unknownFields_areIgnored() {
        val extension = answer(
            "openSubsonicExtensions",
            """[{"name":"template","versions":[1,2],"description":"x","futureField":{"a":[1]},"x-vendor":null}]"""
        ).openSubsonicExtensions!![0]

        assertEquals("template", extension.name)
        assertEquals(listOf(1, 2), extension.versions)
    }

    @Test
    @SpecRequirement("SUB-RESP-005")
    fun openSubsonicExtension_versionsSentAsStrings_areRead() {
        val extension = answer("openSubsonicExtensions", """[{"name":"template","versions":["1","2"]}]""")
            .openSubsonicExtensions!![0]

        assertEquals(listOf(1, 2), extension.versions)
    }

    // ------------------------------------------------------------------ Error envelope
    // The error has no list: the two list cases do not apply.

    @Test
    @SpecRequirement("SUB-ERR-001", "SUB-RESP-001")
    fun error_specificationExample_readsTheFailedAnswerWithItsCode() {
        // The error element of Responses/error.md (OpenSubsonic tab) in a failed subsonic-response.
        val response = FixtureLoader.load("spec-dfbfccf/ping/error-mechanism-unsupported.json")
            .let { parse(it.response.body.utf8()) }

        assertEquals(ResponseStatus.FAILED, response.status)
        assertEquals("1.16.1", response.version)
        assertEquals("AwesomeServerName", response.type)
        assertEquals(true, response.openSubsonic)
        assertEquals(42, response.error!!.code)
        assertEquals("Authentication mechanism not supported. Use API keys", response.error!!.message)
    }

    @Test
    @SpecRequirement("SUB-ERR-001")
    fun error_subsonicTabExample_readsCode40() {
        // The error element of the Subsonic tab of Responses/error.md, in a failed answer of the original protocol.
        val response = parse(
            """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":40,"message":"Wrong username or password"}}}"""
        )

        assertEquals(ResponseStatus.FAILED, response.status)
        assertEquals(40, response.error!!.code)
        assertEquals("Wrong username or password", response.error!!.message)
        assertNull(response.type)
        assertNull(response.openSubsonic)
    }

    @Test
    @SpecRequirement("SUB-ERR-001", "SUB-RESP-001")
    fun error_minimalAnswer_isTheCodeAlone() {
        val response = parse("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70}}}""")

        assertEquals(70, response.error!!.code)
        assertNull(response.error!!.message)
    }

    @Test
    @SpecRequirement("SUB-ERR-001", "SUB-RESP-002")
    fun error_missingElementOrCode_isReadAsFailedWithoutACode() {
        val withoutElement = parse("""{"subsonic-response":{"status":"failed","version":"1.16.1"}}""")
        assertEquals(ResponseStatus.FAILED, withoutElement.status)
        assertNull(withoutElement.error)

        val withoutCode = parse("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"message":"boom"}}}""")
        assertNull(withoutCode.error!!.code)
        assertEquals("boom", withoutCode.error!!.message)

        // A body without the wrapper is read as a failure by default (ApiResponse).
        assertEquals(ResponseStatus.FAILED, gson.fromJson("{}", ApiResponse::class.java).subsonicResponse.status)
    }

    @Test
    @SpecRequirement("SUB-RESP-002")
    fun error_explicitNulls_areReadAsNoValue() {
        val withNullError = parse("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":null}}""")
        assertNull(withNullError.error)

        val response = parse("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":null,"message":null}}}""")
        assertNull(response.error!!.code)
        assertNull(response.error!!.message)
    }

    @Test
    @SpecRequirement("SUB-RESP-006")
    fun error_unknownFields_areIgnored() {
        // `helpUrl` is an OpenSubsonic field of the error that the model does not hold; with the other
        // unknown members it must not disturb the code and message.
        val response = parse(
            """{"subsonic-response":{"status":"failed","version":"1.16.1","futureField":{"a":[1]},
               "error":{"code":44,"message":"Invalid API key","helpUrl":"https://example.org/k","detail":{"x":null}}}}"""
        )

        assertEquals(44, response.error!!.code)
        assertEquals("Invalid API key", response.error!!.message)
    }

    @Test
    @SpecRequirement("SUB-RESP-005", "SUB-ERR-001")
    fun error_codeSentAsAString_isRead() {
        val response = parse("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":"40","message":"Wrong"}}}""")

        assertEquals(40, response.error!!.code)
    }
}
