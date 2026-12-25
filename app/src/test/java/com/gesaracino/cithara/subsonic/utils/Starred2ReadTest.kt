package com.gesaracino.cithara.subsonic.utils

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.contract.FixtureTree
import com.gesaracino.cithara.subsonic.models.Bookmarks
import com.gesaracino.cithara.subsonic.models.BookmarksDeserializer
import com.gesaracino.cithara.subsonic.models.Starred2
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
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
 * The client reads `starred2` member by member ([JsonMembersAdapterFactory]): the values must be
 * those of the plain parser, and the record of the members sent must be kept.
 */
class Starred2ReadTest {

    private fun builder() = GsonBuilder()
        .registerTypeAdapter(Date::class.java, EmptyDateTypeAdapter())
        .registerTypeAdapter(Bookmarks::class.java, BookmarksDeserializer())
        .setLenient()

    private val plain: Gson = builder().create()
    private val client: Gson = builder().registerTypeAdapterFactory(JsonMembersAdapterFactory()).create()

    private fun Gson.starred(body: String): Starred2? = fromJson(body, ApiResponse::class.java).subsonicResponse.starred2

    private fun answer(members: String) = """{"subsonic-response":{"status":"ok","version":"1.16.1"$members}}"""

    @Test
    fun everyRecordedAnswerHasTheValuesOfThePlainParserAndItsMembersRecorded() {
        var containers = 0
        var items = 0
        for (path in FixtureTree.paths().filter { "/getStarred2/" in it }) {
            val body = FixtureLoader.load(path).response.body.utf8()
            val expected = plain.starred(body)
            val read = client.starred(body)

            assertEquals(path, plain.toJson(expected), plain.toJson(read))
            if (read == null) continue
            containers++
            items += read.artists.orEmpty().size + read.albums.orEmpty().size + read.songs.orEmpty().size
            val sent: JsonObject = JsonParser.parseString(body).asJsonObject
                .getAsJsonObject("subsonic-response").getAsJsonObject("starred2")
            for (member in listOf("artist", "album", "song")) {
                assertEquals("$path: $member sent", sent.has(member), read.jsonMembers!!.wasSent(member))
                assertEquals("$path: $member null", sent.get(member)?.isJsonNull == true, read.sentAsNull(member))
            }
        }
        assertTrue("recorded answers were compared", containers > 0 && items > 0)
    }

    @Test
    fun aNullMemberIsRecordedAndAnUnknownOneIsSkipped() {
        val read = client.starred(
            answer(""","starred2":{"album":null,"extra":{"a":[1,{"b":null}]},"song":[{"id":"s1","title":"S"}]}"""),
        )!!

        assertTrue(read.sentAsNull("album"))
        assertNull(read.albums)
        assertEquals(listOf("s1"), read.songs!!.map { it.id })
        assertEquals(false, read.sentAsNull("song"))
        assertTrue(read.jsonMembers!!.wasSent("extra"))
        assertEquals(false, read.jsonMembers!!.wasSent("artist"))
        assertNull(read.artists)
    }

    @Test
    fun aContainerThatIsNoObjectIsReadAsByThePlainParser() {
        assertNull(client.starred(answer(""","starred2":null""")))
        assertNotNull(client.starred(answer(""","starred2":{}""")))
        for (members in listOf(""","starred2":[]""", ""","starred2":"none"""", ""","starred2":{"album":"none"}""")) {
            val expected = assertThrows(members, JsonParseException::class.java) { plain.starred(answer(members)) }
            val thrown = assertThrows(members, JsonParseException::class.java) { client.starred(answer(members)) }
            assertEquals(members, expected.javaClass, thrown.javaClass)
        }
    }
}
