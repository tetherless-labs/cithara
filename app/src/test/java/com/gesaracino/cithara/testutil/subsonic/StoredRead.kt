package com.gesaracino.cithara.testutil.subsonic

import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import mockwebserver3.MockResponse
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import retrofit2.Call

/**
 * Every read whose list only the HTTP cache holds: the six of [CachedList] and the two of similar songs, which no pull
 * refreshes. As in [CachedList], the one entry of an answer is named after its mark.
 */
class StoredRead private constructor(
    val operation: String,
    /** The plain read of an opened screen. */
    val call: (Subsonic) -> Call<ApiResponse>,
    /** The read of a pull, or null when the list has none. */
    val pull: ((Subsonic) -> Call<ApiResponse>)?,
    private val members: (String) -> String,
    private val mark: (ApiResponse) -> String?,
) {
    /** A successful answer of this read, as the server sends it. */
    fun answer(mark: String): String = """{"subsonic-response":{"status":"ok","version":"1.16.1",${members(mark)}}}"""

    /** The mark in the answer [server] gets, from the server or from the HTTP cache. */
    fun read(server: Subsonic): String? = call(server).execute().body()?.let { mark(it) }

    /** The mark that a pull of this list gets. Only where [pull] exists. */
    fun pulled(server: Subsonic): String? = pull!!(server).execute().body()?.let { mark(it) }

    /**
     * The mark in the answer that the HTTP cache gives [server] by itself, or null when it gives none (the synthetic 504
     * of `only-if-cached`). The phone has no network, or the server counts as not reachable.
     */
    fun stored(server: Subsonic): String? {
        val response = call(server).execute()
        assertNull("$operation: the answer came from the server", response.raw().networkResponse)
        if (response.code() == 504) return null
        assertEquals(operation, 200, response.code())
        return checkNotNull(response.body()?.let { mark(it) }) { "the stored answer of $operation is not complete" }
    }

    companion object {
        private fun of(list: CachedList) = StoredRead(
            list.operation,
            { list.call(it, refresh = false) },
            { list.call(it, refresh = true) },
            list::members,
            list::mark,
        )

        val ALL: List<StoredRead> = CachedList.values().map { of(it) } + listOf(
            StoredRead(
                "getSimilarSongs",
                { it.browsingClient.getSimilarSongs("s1", 10) },
                null,
                { """"similarSongs":{"song":[{"id":"$it"}]}""" },
                { it.subsonicResponse.similarSongs?.songs?.singleOrNull()?.id },
            ),
            StoredRead(
                "getSimilarSongs2",
                { it.browsingClient.getSimilarSongs2("a1", 10) },
                null,
                { """"similarSongs2":{"song":[{"id":"$it"}]}""" },
                { it.subsonicResponse.similarSongs2?.songs?.singleOrNull()?.id },
            ),
        )

        fun of(operation: String): StoredRead = ALL.single { it.operation == operation }

        /** The answer of the server to a read of [ALL], with [headers] as it sends them. */
        @OptIn(ExperimentalOkHttpApi::class)
        fun response(operation: String, mark: String, headers: List<Pair<String, String>> = emptyList()): MockResponse {
            val response = MockResponse.Builder().addHeader("Content-Type", "application/json").body(of(operation).answer(mark))
            headers.forEach { (name, value) -> response.addHeader(name, value) }
            return response.build()
        }
    }
}
