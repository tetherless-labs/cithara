package com.gesaracino.cithara.util

import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

/** [MediaRedirects] for what a local server cannot show: the default ports, names of hosts and short values. */
class MediaRedirectsTest {
    private val token = UUID.randomUUID().toString().replace("-", "")

    private fun taken(first: String, location: String, from: String = first) =
        MediaRedirects.follow(first.toHttpUrl(), from.toHttpUrl(), location) != null

    @Test
    fun aDefaultPortWrittenOutOrAnUpperCaseNameIsTheSameOrigin() {
        for ((first, location) in listOf(
            "http://music.example/rest/stream?t=$token" to "http://music.example:80/moved?t=$token",
            "http://music.example:80/rest/stream?t=$token" to "http://music.example/moved?t=$token",
            "https://music.example/rest/stream?t=$token" to "https://music.example:443/moved?t=$token",
            "https://music.example:443/rest/stream?t=$token" to "https://music.example/moved?t=$token",
            "https://music.example/rest/stream?t=$token" to "HTTPS://MUSIC.EXAMPLE/moved?t=$token",
            "https://music.example/rest/stream?t=$token" to "//music.example/moved?t=$token",
        )) {
            assertEquals("$first -> $location".replace(token, "…"), true, taken(first, location))
        }
    }

    @Test
    fun anotherSchemeHostOrPortIsAnotherOrigin() {
        val first = "http://music.example/rest/stream?t=$token"
        for (other in listOf(
            "https://music.example", "http://music.example:443", "http://music.example:8080",
            "http://cdn.music.example", "http://music.example.", "http://other.example",
        )) {
            assertEquals("with the token to $other", false, taken(first, "$other/moved?t=$token"))
            assertEquals("without it to $other", true, taken(first, "$other/moved"))
        }
    }

    @Test
    fun theFirstRequestIsWhatCountsAtEveryStep() {
        val first = "http://music.example/rest/stream?t=$token"
        val hop = "http://cdn.example/hop"
        assertEquals("back to the origin", true, taken(first, "http://music.example/moved?t=$token", from = hop))
        assertEquals("within the hop's origin", false, taken(first, "/again?t=$token", from = hop))
    }

    @Test
    fun aValueShorterThanSixCharactersIsNotLookedFor() {
        assertEquals(true, taken("http://music.example/s?p=enc:&s=abc", "http://other.example/enc/abc"))
        assertEquals(false, taken("http://music.example/s?p=enc:61", "http://other.example/?p=enc:61"))
    }

    @Test
    fun anAddressThatIsNotOfTheWebIsNotTaken() {
        assertEquals(false, taken("http://music.example/s", "ftp://music.example/s"))
    }
}
