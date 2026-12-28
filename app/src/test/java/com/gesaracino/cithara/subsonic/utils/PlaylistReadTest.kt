package com.gesaracino.cithara.subsonic.utils

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.contract.FixtureTree
import com.gesaracino.cithara.subsonic.models.PlaylistWithSongs
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

/**
 * The client reads a playlist without a tree of its songs ([JsonMembersAdapterFactory]): the values
 * must be those of the plain parser, and the record of the members sent must be kept.
 */
class PlaylistReadTest {

    private fun builder() = GsonBuilder().registerTypeAdapter(Date::class.java, EmptyDateTypeAdapter()).setLenient()

    private val plain: Gson = builder().create()
    private val client: Gson = builder().registerTypeAdapterFactory(JsonMembersAdapterFactory()).create()

    private fun Gson.playlist(body: String): PlaylistWithSongs? = fromJson(body, ApiResponse::class.java).subsonicResponse.playlist

    private fun answer(members: String) = """{"subsonic-response":{"status":"ok","version":"1.16.1"$members}}"""

    @Test
    fun everyRecordedAnswerHasTheValuesOfThePlainParserAndItsMembersRecorded() {
        var playlists = 0
        var songs = 0
        for (path in FixtureTree.paths().filter { "/getPlaylist/" in it || "/createPlaylist/" in it }) {
            val body = FixtureLoader.load(path).response.body.utf8()
            if (!body.trimStart().startsWith("{")) continue
            val expected = plain.playlist(body)
            val read = client.playlist(body)

            assertEquals(path, plain.toJson(expected), plain.toJson(read))
            if (read == null) continue
            playlists++
            songs += read.entries.orEmpty().size
            val sent = JsonParser.parseString(body).asJsonObject
                .getAsJsonObject("subsonic-response").getAsJsonObject("playlist")
            for (member in listOf("songCount", "entry")) {
                assertEquals("$path: $member sent", sent.has(member), read.jsonMembers!!.wasSent(member))
                assertEquals("$path: $member null", sent.get(member)?.isJsonNull == true, read.sentAsNull(member))
            }
        }
        assertTrue("recorded answers were compared", playlists > 0 && songs > 0)
    }

    @Test
    fun aContainerThatIsNoObjectIsReadAsByThePlainParser() {
        assertNull(client.playlist(answer(""","playlist":null""")))
        assertNotNull(client.playlist(answer(""","playlist":{}""")))
        for (members in listOf(""","playlist":[]""", ""","playlist":"none"""", ""","playlist":{"entry":"none"}""")) {
            val expected = assertThrows(members, JsonParseException::class.java) { plain.playlist(answer(members)) }
            val thrown = assertThrows(members, JsonParseException::class.java) { client.playlist(answer(members)) }
            assertEquals(members, expected.javaClass, thrown.javaClass)
        }
    }
}
