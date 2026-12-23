package com.gesaracino.cithara.cast

import android.net.Uri
import android.os.Bundle
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.SignedInAccount
import com.gesaracino.cithara.service.HandOverName
import com.gesaracino.cithara.util.Preferences
import com.google.android.gms.cast.MediaQueueItem
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito

/**
 * What a Cast receiver is sent with an item and repeats: the name of the hand-over in the content id, and what the item
 * is in the custom data.
 */
@RunWith(AndroidJUnit4::class)
@UnstableApi
class CastMediaItemConverterTest {
    private val now = HandOverName("name-now")
    private val converter = CastMediaItemConverter { now }
    private val plain = DefaultMediaItemConverter()
    private val server = "6f1c2a90-0000-4000-8000-000000000001"
    private lateinit var activeServer: MockedStatic<ActiveServer>

    @Before
    fun setUp() {
        activeServer = Mockito.mockStatic(ActiveServer::class.java)
        onServer(server)
        signIn()
    }

    @After
    fun tearDown() {
        activeServer.close()
        App.getInstance().preferences.edit().clear().commit()
        App.getSubsonicClientInstance(true)
    }

    /** The account in use, which the cover address is also built with: the client is made again, and after the test. */
    private fun signIn() {
        Preferences.setServer("https://music.example.invalid")
        Preferences.setUser("alice")
        Preferences.setPassword("correct-horse")
        App.getSubsonicClientInstance(true)
    }

    private fun onServer(id: String?) {
        activeServer.`when`<String?> { ActiveServer.current() }.thenReturn(id)
    }

    private fun item(id: String, name: HandOverName? = null) = MediaItem.Builder()
        .setMediaId(id).setUri("https://example.invalid/stream?id=42").setMimeType("audio/mpeg").setTag(name)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle("Song").setArtist("Artist")
                .setArtworkUri(Uri.parse("https://example.invalid/cover/al-1"))
                .setExtras(Bundle().apply { putString("type", "music") })
                .build(),
        )
        .build()

    /** As it comes back from a receiver: written as JSON, and read again. */
    private fun overTheWire(queueItem: MediaQueueItem) = MediaQueueItem.Builder(queueItem.toJson()).build()

    private fun roundTrip(item: MediaItem, reader: CastMediaItemConverter = converter): MediaItem =
        reader.toMediaItem(overTheWire(converter.toMediaQueueItem(item)))

    private fun nameOf(item: MediaItem) = item.localConfiguration?.tag

    @Test
    fun theNameIsSentBeforeTheMediaId_andTheMediaIdIsRestored() {
        assertEquals("cithara:name-now/s-1", converter.toMediaQueueItem(item("s-1", now)).media!!.contentId)
        val back = roundTrip(item("s-1", now))
        assertEquals("s-1", back.mediaId)
        assertEquals(now, nameOf(back))
    }

    @Test
    fun anItemAddedWithoutAName_isSentWithTheCurrentOne() {
        assertEquals(now, nameOf(roundTrip(item("s-1"))))
    }

    @Test
    fun anItemOfAnEarlierHandOver_keepsItsOwnName_alsoForAnotherConverter() {
        val earlier = HandOverName("name-before")
        assertEquals(earlier, nameOf(roundTrip(item("s-1", earlier))))
        assertEquals(earlier, nameOf(roundTrip(item("s-1", earlier), reader = CastMediaItemConverter())))
    }

    @Test
    fun theContentUrlArtworkAndCustomData_areAsWithoutAName() {
        val named = converter.toMediaQueueItem(item("s-1", now)).media!!
        val without = plain.toMediaQueueItem(item("s-1")).media!!
        assertEquals(without.contentUrl, named.contentUrl)
        assertEquals(without.contentType, named.contentType)
        assertNotNull(named.metadata!!.images.single().url)
        assertEquals(without.metadata!!.images.map { it.url }, named.metadata!!.images.map { it.url })
        // Media3's own entries, unchanged and with no key beyond these, and the one entry of the app's own.
        val custom = JSONObject(named.customData.toString())
        val description = custom.remove("cithara") as JSONObject
        assertEquals(without.customData.toString(), custom.toString())
        assertEquals(setOf("mediaItem"), keys(custom))
        assertEquals(setOf("mediaId", "title", "uri", "mimeType"), keys(custom.getJSONObject("mediaItem")))
        assertEquals(setOf("type", "duration", "check"), keys(description))
    }

    @Test
    fun aReceiverThatDropsTheCustomData_stillGivesTheMediaIdAndTheName() {
        val json = converter.toMediaQueueItem(item("s-1", now)).toJson()
        json.getJSONObject("media").remove("customData")
        val back = converter.toMediaItem(MediaQueueItem.Builder(json).build())
        assertEquals("s-1", back.mediaId)
        assertEquals(now, nameOf(back))
    }

    @Test
    fun anItemFromAnotherSender_isReadAsBefore() {
        // Another app, or an older version of this one, sends the media id alone.
        for (id in listOf("s-1", "https://example.invalid/a.mp3", "cithara:no-separator", "cithara:/empty-name")) {
            val queueItem = overTheWire(plain.toMediaQueueItem(item(id)))
            val back = converter.toMediaItem(queueItem)
            assertEquals(plain.toMediaItem(queueItem), back)
            assertEquals(id, back.mediaId)
            assertNull(nameOf(back))
        }
    }

    @Test
    fun anItemWithNoMediaId_isSentAsBefore() {
        val sent = converter.toMediaQueueItem(item("", now))
        assertEquals(plain.toMediaQueueItem(item("")).toJson().toString(), sent.toJson().toString())
        assertNull(nameOf(converter.toMediaItem(overTheWire(sent))))
    }

    @Test
    fun aMediaIdWithTheSeparatorOrSpecialCharacters_comesBackExactly() {
        val ids = listOf("a/b", "/", "trailing/", "cithara:x/y", " spaces ", "q?x=1&y=%2F#z", "\"quoted\" \\ \n", "ü-ß-€-🎵", "ir-12")
        for (id in ids) {
            val back = roundTrip(item(id, now))
            assertEquals(id, back.mediaId)
            assertEquals(now, nameOf(back))
        }
    }

    // ---- what the item is

    private fun keys(json: JSONObject) = json.keys().asSequence().toSet()

    private val stream = "https://music.example.invalid/rest/stream?u=alice&t=0f9a&s=pepper&id=s-1"
    private val file = "/storage/emulated/0/Music/Song.flac"

    private fun cover(id: String) = Uri.parse("content://com.gesaracino.cithara.albumart.provider/albumArt/$id")

    /** An item as the app builds it, with more extras than may be sent. */
    private fun appItem(type: String = "music", artist: String? = "Artist", artwork: Uri? = cover("al-1"), mime: String? = "audio") =
        MediaItem.Builder().setMediaId("s-1").setUri(stream).setMimeType(mime).setTag(now)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle("Song").setArtist(artist).setAlbumTitle("Album").setArtworkUri(artwork)
                    .setExtras(Bundle().apply {
                        putString("id", "s-1"); putString("type", type); putInt("duration", 321)
                        putString("title", "Song"); putString("artist", artist); putString("albumId", "album-1")
                        putString("coverArtId", "al-1"); putString("uri", stream); putString("path", file)
                    })
                    .build(),
            )
            .build()

    private fun valuesOf(item: MediaItem): Map<String, Any?>? {
        val extras = item.mediaMetadata.extras ?: return null
        @Suppress("DEPRECATION")
        return extras.keySet().associateWith { extras.get(it) }
    }

    @Test
    fun theTypeAndDurationArriveAndAreRestored_withTheTitleAndTheCoverTheReceiverRepeats() {
        val sent = converter.toMediaQueueItem(appItem()).media!!
        val description = sent.customData!!.getJSONObject("cithara")
        assertEquals("music", description.get("type"))
        assertEquals(321, description.get("duration"))
        // Media3 sends no artist or album for the content type the app gives its items: none is made up.
        assertEquals(
            mapOf<String, Any?>(
                "id" to "s-1", "type" to "music", "duration" to 321,
                "title" to "Song", "artist" to null, "album" to null, "coverArtId" to "al-1",
            ),
            valuesOf(roundTrip(appItem())),
        )
    }

    @Test
    fun whenTheReceiverRepeatsTheArtistAndAlbum_theyAreRestored() {
        val back = valuesOf(roundTrip(appItem(mime = "audio/mpeg")))!!
        assertEquals("Artist", back["artist"])
        assertEquals("Album", back["album"])
    }

    @Test
    fun theItemSentIsDeclaredAsBefore() {
        for (mime in listOf("audio", "audio/mpeg", null)) {
            val item = appItem(mime = mime)
            val named = converter.toMediaQueueItem(item).media!!
            val before = plain.toMediaQueueItem(item.buildUpon().setMediaId("cithara:name-now/s-1").build()).media!!
            assertEquals("$mime", before.contentType, named.contentType)
            assertEquals("$mime", before.metadata!!.mediaType, named.metadata!!.mediaType)
            assertEquals("$mime", before.metadata!!.keySet(), named.metadata!!.keySet())
        }
    }

    /** JSON with the keys sorted and the cover's sign-in values, made anew for each client, left out. */
    private fun canonical(value: Any?): String = when (value) {
        is JSONObject -> keys(value).sorted().joinToString(",", "{", "}") { "$it:${canonical(value.get(it))}" }
        is org.json.JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
        else -> value.toString().replace(Regex("([?&][st]=)[^&]*"), "$1*")
    }

    /** The messages were recorded from the version that changed the default converter's item in place. */
    @Test
    fun whatIsSentToTheReceiver_isUnchanged() {
        val live = appItem("radio", mime = null).buildUpon()
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(5_000).build()).build()
        val noExtras = appItem(mime = "audio/mpeg").let {
            it.buildUpon().setMediaMetadata(it.mediaMetadata.buildUpon().setExtras(null).build()).build()
        }
        val sent = listOf(appItem(), appItem(mime = "audio/mpeg"), live, noExtras)
            .map { canonical(converter.toMediaQueueItem(it).toJson()) }
        assertEquals(GOLDEN, sent)
    }

    @Test
    fun theAccountAHandOverNameHolds_isNoPartOfItsTextOrEquality() {
        val account = SignedInAccount.current()!!
        val named = HandOverName("name", account)
        assertEquals("name", named.toString())
        assertEquals(HandOverName("name"), named)
        assertEquals(HandOverName("name").hashCode(), named.hashCode())
        assertEquals("SignedInAccount($server)", account.toString())
    }

    @Test
    fun aRestoredItemIsRestoredAgainAfterAnotherRoundTrip() {
        val once = roundTrip(appItem())
        assertNotNull(valuesOf(once))
        assertEquals(valuesOf(once), valuesOf(roundTrip(once)))
    }

    @Test
    fun aStationKeepsItsNameAndAServerCover_butNoIdForACoverOnlyThePhoneHolds() {
        // A station has no content type, so only its title comes back; before the stream names a song that is its name.
        val local = roundTrip(appItem("radio", artist = null, artwork = cover("rl_st-1"), mime = null))
        assertEquals("radio", local.mediaMetadata.extras!!.getString("type"))
        assertEquals("Song", local.mediaMetadata.extras!!.getString("stationName"))
        assertNull(local.mediaMetadata.extras!!.getString("coverArtId"))

        // Once the stream named a song, the station's name is the artist line.
        val named = roundTrip(appItem("radio", artist = "Station", artwork = cover("ir_aHR0cA"), mime = "audio/mpeg"))
        assertEquals("Station", named.mediaMetadata.extras!!.getString("stationName"))
        assertEquals("ir_aHR0cA", named.mediaMetadata.extras!!.getString("coverArtId"))

        for (other in listOf(null, Uri.parse("https://example.invalid/logo.png"), Uri.parse("data:image/png;base64,AA"))) {
            val back = roundTrip(appItem(artwork = other))
            assertEquals("music", back.mediaMetadata.extras!!.getString("type"))
            assertNull(back.mediaMetadata.extras!!.getString("coverArtId"))
        }
    }

    @Test
    fun theDescriptionHoldsNoAddressAccountSecretOrServerId() {
        val description = converter.toMediaQueueItem(appItem()).media!!.customData!!.getJSONObject("cithara")
        val text = description.toString()
        for (secret in listOf(server, "alice", "correct-horse", "0f9a", "pepper", "example", "://", "storage", "album-1")) {
            assertFalse("$secret in $text", text.contains(secret))
        }
        assertEquals(setOf("type", "duration", "check"), keys(description))
        // The first 16 bytes of the HMAC, in hexadecimal.
        assertTrue(description.getString("check"), Regex("[0-9a-f]{32}").matches(description.getString("check")))
    }

    @Test
    fun aMissingWronglyTypedOrAlteredDescription_restoresNothing_andKeepsTheName() {
        val changes = mapOf<String, (JSONObject) -> Unit>(
            "no custom data" to { media -> media.remove("customData") },
            "no entry" to { media -> media.getJSONObject("customData").remove("cithara") },
            "entry not an object" to { media -> media.getJSONObject("customData").put("cithara", "music") },
            "no type" to { media -> description(media).remove("type") },
            "no duration" to { media -> description(media).remove("duration") },
            "no check" to { media -> description(media).remove("check") },
            "type a number" to { media -> description(media).put("type", 1) },
            "duration a text" to { media -> description(media).put("duration", "321") },
            "duration a fraction" to { media -> description(media).put("duration", 321.5) },
            "check a number" to { media -> description(media).put("check", 0) },
            "other type" to { media -> description(media).put("type", "podcast") },
            "other duration" to { media -> description(media).put("duration", 900) },
            "other check" to { media -> description(media).put("check", "0".repeat(32)) },
            "shortened check" to { media -> description(media).put("check", description(media).getString("check").take(16)) },
            "other media id" to { media -> media.put("contentId", "cithara:name-now/s-2") },
            "other hand-over name" to { media -> media.put("contentId", "cithara:name-then/s-1") },
        )
        for ((case, change) in changes) {
            val json = converter.toMediaQueueItem(appItem()).toJson()
            val media = json.getJSONObject("media")
            change(media)
            val back = converter.toMediaItem(MediaQueueItem.Builder(json).build())
            assertNull(case, back.mediaMetadata.extras)
            val (name, id) = media.getString("contentId").removePrefix("cithara:").split("/")
            assertEquals(case, id, back.mediaId)
            assertEquals(case, HandOverName(name), nameOf(back))
        }
    }

    private fun description(media: JSONObject) = media.getJSONObject("customData").getJSONObject("cithara")

    @Test
    fun anotherServerOrInstallation_orNoActiveServer_restoresNothing() {
        val sent = overTheWire(converter.toMediaQueueItem(appItem()))
        for (other in listOf("6f1c2a90-0000-4000-8000-000000000002", "", null)) {
            onServer(other)
            val back = converter.toMediaItem(sent)
            assertNull("$other", back.mediaMetadata.extras)
            assertEquals("s-1", back.mediaId)
            assertEquals(now, nameOf(back))
        }
        onServer(server)
        assertEquals("music", converter.toMediaItem(sent).mediaMetadata.extras!!.getString("type"))
    }

    /** A server entry keeps its id when its address or user is edited, so both are part of what is checked. */
    @Test
    fun anotherUserOrAddressUnderTheSameServerEntry_restoresNothing() {
        val sent = overTheWire(converter.toMediaQueueItem(appItem()))
        val changes = mapOf<String, () -> Unit>(
            "other user" to { Preferences.setUser("bob") },
            "other address" to { Preferences.setServer("https://other.example.invalid") },
            "no user" to { Preferences.setUser(null) },
            "no address" to { Preferences.setServer(null) },
        )
        for ((case, change) in changes) {
            change()
            val back = converter.toMediaItem(sent)
            assertNull(case, back.mediaMetadata.extras)
            assertEquals(case, "s-1", back.mediaId)
            assertEquals(case, now, nameOf(back))
            signIn()
        }
        assertNotNull(converter.toMediaItem(sent).mediaMetadata.extras)
    }

    @Test
    fun withNoUserOrAddress_noDescriptionIsSent() {
        for (change in listOf({ Preferences.setUser(null) }, { Preferences.setServer(null) })) {
            change()
            assertFalse(converter.toMediaQueueItem(appItem()).media!!.customData!!.has("cithara"))
            signIn()
        }
    }

    /** The password changes without the account changing: what was sent before still restores. */
    @Test
    fun aChangedPassword_stillRestores() {
        val sent = overTheWire(converter.toMediaQueueItem(appItem()))
        Preferences.setPassword("another-password")
        App.getSubsonicClientInstance(true)
        assertEquals("music", converter.toMediaItem(sent).mediaMetadata.extras!!.getString("type"))
    }

    @Test
    fun withNoActiveServerOrNoType_noDescriptionIsSent() {
        val noType = appItem().let { item ->
            item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(Bundle()).build()).build()
        }
        assertFalse(converter.toMediaQueueItem(noType).media!!.customData!!.has("cithara"))
        for (none in listOf(null, "")) {
            onServer(none)
            assertFalse(converter.toMediaQueueItem(appItem()).media!!.customData!!.has("cithara"))
        }
    }

    @Test
    fun aDescriptionOnAnItemWithoutAName_restoresNothing() {
        val json = converter.toMediaQueueItem(appItem()).toJson()
        json.getJSONObject("media").put("contentId", "s-1")
        val back = converter.toMediaItem(MediaQueueItem.Builder(json).build())
        assertNull(back.mediaMetadata.extras)
        assertNull(nameOf(back))
    }

    private companion object {
        val GOLDEN = listOf(
            """{autoplay:true,media:{contentId:cithara:name-now/s-1,contentType:audio,contentUrl:https://music.example.invalid/rest/stream?u=alice&t=*&s=*&id=s-1,customData:{cithara:{check:fbed119a5ae50cc8978ba7dc2fb62f07,duration:321,type:music},mediaItem:{mediaId:s-1,mimeType:audio,title:Song,uri:https://music.example.invalid/rest/stream?u=alice&t=*&s=*&id=s-1}},duration:null,metadata:{images:[{height:0,url:https://music.example.invalid/rest/getCoverArt?u=alice&s=*&t=*&v=1.16.1&c=Cithara&size=500&id=al-1,width:0}],metadataType:1,title:Song},streamType:NONE},preloadTime:0.0}""",
            """{autoplay:true,media:{contentId:cithara:name-now/s-1,contentType:audio/mpeg,contentUrl:https://music.example.invalid/rest/stream?u=alice&t=*&s=*&id=s-1,customData:{cithara:{check:fbed119a5ae50cc8978ba7dc2fb62f07,duration:321,type:music},mediaItem:{mediaId:s-1,mimeType:audio/mpeg,title:Song,uri:https://music.example.invalid/rest/stream?u=alice&t=*&s=*&id=s-1}},duration:null,metadata:{albumName:Album,artist:Artist,images:[{height:0,url:https://music.example.invalid/rest/getCoverArt?u=alice&s=*&t=*&v=1.16.1&c=Cithara&size=500&id=al-1,width:0}],metadataType:3,title:Song},streamType:NONE},preloadTime:0.0}""",
            """{autoplay:true,media:{contentId:cithara:name-now/s-1,contentUrl:https://music.example.invalid/rest/stream?u=alice&t=*&s=*&id=s-1,customData:{cithara:{check:99bf265818080fe4e6b1f496380478a0,duration:321,type:radio},mediaItem:{m3-liveConfiguration:{m3-targetOffsetMs:5000},mediaId:s-1,title:Song,uri:https://music.example.invalid/rest/stream?u=alice&t=*&s=*&id=s-1}},duration:null,metadata:{images:[{height:0,url:https://music.example.invalid/rest/getCoverArt?u=alice&s=*&t=*&v=1.16.1&c=Cithara&size=500&id=al-1,width:0}],metadataType:1,title:Song},streamType:LIVE},preloadTime:0.0}""",
            """{autoplay:true,media:{contentId:cithara:name-now/s-1,contentType:audio/mpeg,contentUrl:https://music.example.invalid/rest/stream?u=alice&t=*&s=*&id=s-1,customData:{mediaItem:{mediaId:s-1,mimeType:audio/mpeg,title:Song,uri:https://music.example.invalid/rest/stream?u=alice&t=*&s=*&id=s-1}},duration:null,metadata:{albumName:Album,artist:Artist,images:[{height:0,url:https://music.example.invalid/rest/getCoverArt?u=alice&s=*&t=*&v=1.16.1&c=Cithara&size=500&id=al-1,width:0}],metadataType:3,title:Song},streamType:NONE},preloadTime:0.0}""",
        )
    }
}
