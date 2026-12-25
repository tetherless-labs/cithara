package com.gesaracino.cithara.library.remote

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Bookmarks
import com.gesaracino.cithara.subsonic.models.BookmarksDeserializer
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import java.util.Date
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class BookmarkFixtureTest {
    private val gson = GsonBuilder().registerTypeAdapter(Bookmarks::class.java, BookmarksDeserializer())
        .registerTypeAdapter(Date::class.java, EmptyDateTypeAdapter()).setLenient().create()

    @Test fun recordedFiveServerEmptyAndPopulatedAnswersAreValid() = runTest {
        // IDs and positions are taken from each recorded created.json response.
        val created = mapOf(
            "navidrome-0.64.2" to listOf("1E3WP2LSFregm9IdLxb73V" to 90_000L),
            "gonic-0.23.0" to listOf("tr-24" to 90_000L),
            "lms-3.82.0" to listOf("tr-17" to 90_000L),
            "ampache-8.4.0" to listOf("so-24" to 90_000L),
            "nextcloud-music-3.3.1" to listOf("track-25" to 90_000L),
        )
        for ((server, expectedCreated) in created) for (scenario in listOf("before", "created")) {
            val path = "/subsonic/$server/getBookmarks/$scenario.json"
            val json = javaClass.getResourceAsStream(path)!!.bufferedReader().use { it.readText() }
            val body = JsonParser.parseString(json).asJsonObject.getAsJsonObject("response").get("body")
            val parsed = gson.fromJson(body, ApiResponse::class.java)
            val result = LibraryRemoteDataSource(FakeLibraryApi(successCall(parsed))).getBookmarks()
            assertTrue("$path: $result", result is RemoteResult.Success)
            val bookmarks = (result as RemoteResult.Success).value.entries
            val expected = if (scenario == "before") emptyList() else expectedCreated
            assertEquals(path, expected, bookmarks.map { it.entry?.id to it.position })
        }
    }

    @Test fun missingWrapperIsNotAuthoritative() = runTest {
        // An entry without an id no longer fails the list: BookmarkZeroPositionTest.
        for (payload in listOf("", "\"bookmarks\":null")) {
            val comma = if (payload.isEmpty()) "" else ","
            val parsed = gson.fromJson("""{"subsonic-response":{"status":"ok"$comma$payload}}""", ApiResponse::class.java)
            val result = LibraryRemoteDataSource(FakeLibraryApi(successCall(parsed))).getBookmarks()
            assertTrue("$payload: $result", result is RemoteResult.Failure)
        }
    }

    @Test fun invalidShapesAreRejected() {
        for (shape in listOf("null", "3", "[]", "{\"unexpected\":1}", "{\"bookmark\":null}", "{\"bookmark\":3}")) {
            try {
                val body = gson.fromJson("""{"subsonic-response":{"status":"ok","bookmarks":$shape}}""", ApiResponse::class.java)
                // JSON null bypasses Gson's adapter and is rejected by the remote classifier.
                assertNull(body.subsonicResponse.bookmarks)
            } catch (_: com.google.gson.JsonParseException) {
                // A malformed wrapper is rejected before it can become an empty result.
            } catch (_: IllegalStateException) {
                // Gson may surface a type mismatch directly.
            }
        }
    }
}
