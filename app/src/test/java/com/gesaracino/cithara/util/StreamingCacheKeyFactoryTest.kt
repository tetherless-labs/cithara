package com.gesaracino.cithara.util

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * FU-38: the key of the streaming cache is `server|id|bitrate|format|timeOffset` for every stream
 * address, whatever key an outer cache layer has put on the request (Media3's outer read-only
 * `CacheDataSource` of the player's chain sets `DataSpec.key` to the whole address), and it holds
 * no credential.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class StreamingCacheKeyFactoryTest {

    @get:Rule
    val subsonic = SubsonicClientRule.forUrl("http://music.example.test:4533")

    private val factory = StreamingCacheKeyFactory()
    private val server: String get() = Preferences.getServerId().orEmpty()

    @Before
    fun signIn() {
        subsonic.signIn()
    }

    private fun stream(id: String, extra: String = ""): Uri =
        Uri.parse("http://music.example.test:4533/rest/stream?u=alice&t=0123456789abcdef0123456789abcdef&s=saltvalue&v=1.16.1&c=Cithara$extra&id=$id")

    @Test
    fun aStreamIsKeyedByServerSongAndTranscodeWithNoKeyOnTheRequest() {
        val uri = stream("song-1", "&maxBitRate=192&format=mp3&timeOffset=30")

        assertEquals("$server|song-1|192|mp3|30", factory.buildCacheKey(DataSpec.Builder().setUri(uri).build()))
    }

    @Test
    fun theKeyAnOuterCacheLayerPutsOnTheRequestIsIgnored() {
        val uri = stream("song-1", "&maxBitRate=192&format=mp3")
        // What Media3's CacheDataSource does before it opens its upstream: its own key (the address) on the request.
        val passedDown = DataSpec.Builder().setUri(uri).setKey(uri.toString()).build()

        assertEquals("$server|song-1|192|mp3|", factory.buildCacheKey(passedDown))
        assertEquals(factory.buildCacheKey(DataSpec.Builder().setUri(uri).build()), factory.buildCacheKey(passedDown))
    }

    @Test
    fun aNewSignInOrTheOtherServerAddressGivesTheSameKey() {
        val first = stream("song-1", "&maxBitRate=0&format=raw")
        val second = Uri.parse("https://other.example.test/rest/stream?u=alice&t=ffffffffffffffffffffffffffffffff&s=another&v=1.16.1&c=Cithara&maxBitRate=0&format=raw&id=song-1")

        assertEquals(
            factory.buildCacheKey(DataSpec.Builder().setUri(first).setKey(first.toString()).build()),
            factory.buildCacheKey(DataSpec.Builder().setUri(second).setKey(second.toString()).build()),
        )
    }

    @Test
    fun theKeyHoldsNoCredentialNorAddress() {
        val uri = Uri.parse("http://music.example.test:4533/rest/stream?u=alice&p=enc%3A70617373&t=0123456789abcdef0123456789abcdef&s=saltvalue&apiKey=k-123&v=1.16.1&c=Cithara&maxBitRate=128&format=opus&id=song-1")

        val key = factory.buildCacheKey(DataSpec.Builder().setUri(uri).setKey(uri.toString()).build())

        assertEquals("$server|song-1|128|opus|", key)
        for (secret in listOf("alice", "70617373", "0123456789abcdef", "saltvalue", "k-123", "music.example.test", "http", "t=", "s=", "p=", "apiKey")) {
            assertFalse("the key holds $secret", key.contains(secret))
        }
    }

    @Test
    fun anAddressWithoutAnIdKeepsTheAddressAsItsKey() {
        val uri = Uri.parse("https://radio.example.test/live.mp3?token=x")

        assertEquals(uri.toString(), factory.buildCacheKey(DataSpec.Builder().setUri(uri).build()))
        assertEquals(uri.toString(), factory.buildCacheKey(DataSpec.Builder().setUri(uri).setKey(uri.toString()).build()))
    }

    @Test
    fun anOpaqueAFileAndAContentUriKeepTheirOwnText() {
        for (text in listOf("mailto:someone@example.test", "file:///storage/emulated/0/Music/a.mp3", "content://media/external/audio/media/12")) {
            val uri = Uri.parse(text)

            assertEquals(text, factory.buildCacheKey(DataSpec.Builder().setUri(uri).build()))
            assertEquals(text, factory.buildCacheKey(DataSpec.Builder().setUri(uri).setKey(text).build()))
        }
    }

    @Test
    fun anIdOnAFileAddressIsNotAStream() {
        val uri = Uri.parse("file:///storage/emulated/0/Music/a.mp3?id=song-1")

        assertEquals(uri.toString(), factory.buildCacheKey(DataSpec.Builder().setUri(uri).build()))
    }
}
