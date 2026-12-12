package com.gesaracino.cithara.subsonic.models

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

/**
 * What a `getIndexes` answer carries: the specification's keys are `shortcut`, `index` and `child`
 * (F-20: the model once read `shortcuts` and `children`, so the songs stored at the root of a
 * folder, which LMS and Nextcloud Music send under `child`, were dropped).
 */
class IndexesParsingTest {
    // The same type adapters and leniency as the init block of RetrofitClient (which needs an App
    // to be built), so the answer goes through the parser the app uses.
    private val gson: Gson = GsonBuilder()
        .registerTypeAdapter(Date::class.java, EmptyDateTypeAdapter())
        .registerTypeAdapter(Bookmarks::class.java, BookmarksDeserializer())
        .setLenient()
        .create()

    private fun indexes(json: String): Indexes? =
        gson.fromJson(json, ApiResponse::class.java).subsonicResponse.indexes

    /**
     * An answer shaped like the example of the OpenSubsonic `getIndexes` page
     * (https://opensubsonic.netlify.app/docs/endpoints/getindexes/, which now redirects to
     * https://opensubsonic.github.io/docs/endpoints/getindexes/): the `indexes` object holds
     * `shortcut` (id and name), `index` groups (a letter and its `artist` list), `child` (media
     * entries with `id`, `parent`, `title`, `isDir`, `album`, `artist`, `track`, `year`, `genre`,
     * `coverArt`, `size`, `contentType`, `suffix`, `duration`, `bitRate`, `path`), `lastModified`
     * and `ignoredArticles`. The values are made up for this test; the keys and nesting are the
     * page's.
     */
    private val specificationExample = """
        {
          "subsonic-response": {
            "status": "ok",
            "version": "1.16.1",
            "type": "AwesomeServerName",
            "serverVersion": "0.1.3 (tag)",
            "openSubsonic": true,
            "indexes": {
              "shortcut": [
                { "id": "11", "name": "Audio books" },
                { "id": "12", "name": "Podcasts" }
              ],
              "index": [
                {
                  "name": "A",
                  "artist": [
                    { "id": "21", "name": "ABBA", "starred": "2021-03-12T10:00:00.000Z" },
                    { "id": "22", "name": "Ace of Base" }
                  ]
                },
                {
                  "name": "B",
                  "artist": [ { "id": "23", "name": "Bob Marley" } ]
                }
              ],
              "child": [
                {
                  "id": "111", "parent": "10", "isDir": false, "title": "Dancing Queen",
                  "album": "Arrival", "artist": "ABBA", "track": 7, "year": 1976, "genre": "Pop",
                  "coverArt": "24", "size": 8421341, "contentType": "audio/mpeg", "suffix": "mp3",
                  "duration": 146, "bitRate": 128, "path": "ABBA/Arrival/Dancing Queen.mp3"
                },
                {
                  "id": "112", "parent": "10", "isDir": false, "title": "Fernando",
                  "album": "Greatest Hits", "artist": "ABBA", "track": 3, "year": 1976, "genre": "Pop",
                  "coverArt": "25", "size": 7200000, "contentType": "audio/mpeg", "suffix": "mp3",
                  "duration": 251, "bitRate": 256, "path": "ABBA/Greatest Hits/Fernando.mp3"
                }
              ],
              "lastModified": 237084870000,
              "ignoredArticles": "The El La Los Las Le Les"
            }
          }
        }
    """.trimIndent()

    @Test
    fun theSpecificationExampleParsesWithItsTwoShortcutsIndexesAndChildren() {
        val indexes = indexes(specificationExample)

        assertNotNull(indexes)
        assertEquals(listOf("11", "12"), indexes!!.shortcuts!!.map { it.id })
        assertEquals(listOf("Audio books", "Podcasts"), indexes.shortcuts!!.map { it.name })

        assertEquals(listOf("A", "B"), indexes.indices!!.map { it.name })
        assertEquals(listOf("ABBA", "Ace of Base"), indexes.indices!![0].artists!!.map { it.name })
        assertEquals(listOf("Bob Marley"), indexes.indices!![1].artists!!.map { it.name })

        assertEquals(listOf("111", "112"), indexes.children!!.map { it.id })
        assertEquals(listOf("Dancing Queen", "Fernando"), indexes.children!!.map { it.title })
        assertTrue(indexes.children!!.none { it.isDir })
        assertEquals(7, indexes.children!![0].track)
        assertEquals("audio/mpeg", indexes.children!![0].contentType)

        assertEquals(237084870000L, indexes.lastModified)
        assertEquals("The El La Los Las Le Les", indexes.ignoredArticles)
    }

    @Test
    fun theJavaGettersCallersUseStillAnswer() {
        val indexes = indexes(specificationExample)!!

        // The names the Java callers compile against (IndexUtil, IndexFragment, Android Auto);
        // Kotlin cannot call a getter of a property by its name, so they are called by reflection.
        fun size(getter: String) = (Indexes::class.java.getMethod(getter).invoke(indexes) as List<*>).size
        assertEquals(2, size("getShortcuts"))
        assertEquals(2, size("getIndices"))
        assertEquals(2, size("getChildren"))
    }

    @Test
    fun anAnswerWithoutShortcutOrChildGivesNullAndNoError() {
        val indexes = indexes(
            """
            {
              "subsonic-response": {
                "status": "ok",
                "version": "1.16.1",
                "indexes": {
                  "ignoredArticles": "",
                  "index": [ { "name": "A", "artist": [ { "id": "21", "name": "ABBA" } ] } ]
                }
              }
            }
            """.trimIndent()
        )

        assertNotNull(indexes)
        assertNull(indexes!!.shortcuts)
        assertNull(indexes.children)
        assertEquals(1, indexes.indices!!.size)
        assertFalse(indexes.indices!![0].artists.isNullOrEmpty())
    }

    @Test
    fun anEmptyIndexesObjectParses() {
        val indexes = indexes("""{"subsonic-response":{"status":"ok","version":"1.16.1","indexes":{}}}""")

        assertNotNull(indexes)
        assertNull(indexes!!.shortcuts)
        assertNull(indexes.indices)
        assertNull(indexes.children)
    }
}
