@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.playlist

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What a rename, a song addition and a song removal send about the visibility of a playlist. The server here keeps the
 * visibility when a write does not name one, as most servers do; another device may change it at any time.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistRenameVisibilityTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val specification = SpecificationRule()

    @Volatile private var serverName = "Old"
    @Volatile private var serverPublic = false
    /** The server does not allow this account to change the visibility. */
    @Volatile private var refuseVisibility = false
    @Volatile private var refuseName = false
    /** Another device makes the playlist private right after the app has read it, before the app's write arrives. */
    @Volatile private var madePrivateAfterTheRead = false
    private val songs = CopyOnWriteArrayList(listOf("s1", "s2"))
    /** The `name` and the `public` values of every updatePlaylist request. */
    private val writes = CopyOnWriteArrayList<Pair<String?, List<String?>>>()

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when (url.pathSegments.last()) {
                    "getPlaylist" -> {
                        val entries = songs.joinToString(",") { """{"id":"$it","title":"$it"}""" }
                        json(""","playlist":{"id":"p1","name":"$serverName","songCount":${songs.size},"public":$serverPublic,"entry":[$entries]}""")
                            .also { if (madePrivateAfterTheRead) serverPublic = false }
                    }
                    "updatePlaylist" -> {
                        val sent = url.queryParameterValues("public")
                        writes += url.queryParameter("name") to sent
                        if ((refuseVisibility && sent.isNotEmpty() && (sent.last() == "true") != serverPublic) ||
                            (refuseName && url.queryParameter("name") != null)) {
                            return MockResponse.Builder().addHeader("Content-Type", "application/json").body(
                                """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":50,"message":"no"}}}""")
                                .build()
                        }
                        url.queryParameter("name")?.let { serverName = it }
                        url.queryParameterValues("songIndexToRemove").forEach { songs.removeAt(it!!.toInt()) }
                        url.queryParameterValues("songIdToAdd").forEach { songs.add(it!!) }
                        sent.lastOrNull()?.let { serverPublic = it == "true" }
                        json("")
                    }
                    else -> json("")
                }
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        mock.shutdown()
    }

    @Test
    @KnownDeviation("BS-000-713",
        "^the rename sent public=\\[true\\] and the playlist made private on another device is public=true$")
    fun aRenameSendsTheNameAloneAndNeverTheVisibility() {
        // The phone knows the playlist as public; another device then made it private.
        rename(loadedAs = true, serverNow = false)
        assertTrue("the rename sent public=${writes.single().second} and the playlist made private on another device is public=$serverPublic",
            writes.single().second.isEmpty() && !serverPublic)
    }

    @Test
    @KnownDeviation("BS-000-713", "^after a refused change to private the rename sent public=\\[true\\]$")
    fun aRenameAfterARefusedVisibilityChangeSendsTheNameAlone() = withPhone(loadedAs = true) { database, changes, outbox ->
        serverPublic = true
        refuseVisibility = true
        check(outbox.enqueue(SERVER, changes.current(SERVER), "p1", null, false, null)) { "set-up: not queued" }
        outbox.run(SERVER)
        val refused = database.outboxDao().forKey(SERVER, PlaylistMetadataOutbox.key("p1")).single()
        check(refused.state == "refused" && writes.size == 1) { "set-up: ${refused.state}, $writes" }
        check(outbox.discard(refused, changes.current(SERVER))) { "set-up: not discarded" }
        check(outbox.enqueue(SERVER, changes.current(SERVER), "p1", "New", null, null)) { "set-up: not queued" }
        outbox.run(SERVER)
        check(writes.size == 2 && serverName == "New") { "set-up: the rename was not delivered: $writes" }
        assertTrue("after a refused change to private the rename sent public=${writes.last().second}", writes.last().second.isEmpty())
    }

    @Test fun aRenameOfAPlaylistThePhoneKnowsAsPrivateSendsNoVisibility() {
        // Another device made it public meanwhile.
        rename(loadedAs = false, serverNow = true)
        assertEquals(listOf("New" to emptyList<String?>()), writes.toList())
        assertEquals(true, serverPublic)
    }

    @Test fun aRenameOfAPlaylistNeverLoadedSendsNoVisibility() {
        rename(loadedAs = null, serverNow = true)
        assertEquals(listOf("New" to emptyList<String?>()), writes.toList())
        assertEquals(true, serverPublic)
    }

    @Test
    @KnownDeviation("BS-000-713", "^after Retry of the refused rename, of a playlist the phone knows as private, " +
        "it sent public=\\[true\\]$")
    fun aRetriedRenameDoesNotReplayTheVisibilityThePlaylistHadWhenItWasQueued() = withPhone(loadedAs = true) { database, changes, outbox ->
        serverPublic = true
        refuseName = true
        check(outbox.enqueue(SERVER, changes.current(SERVER), "p1", "New", null, null)) { "set-up: not queued" }
        outbox.run(SERVER)
        val refused = database.outboxDao().forKey(SERVER, PlaylistMetadataOutbox.key("p1")).single()
        check(refused.state == "refused") { "set-up: ${refused.state}" }
        // Another device made it private, and the phone has loaded it since.
        serverPublic = false
        refuseName = false
        PlaylistDetailStore(database).save(SERVER, Playlist("p1", "Old").apply { isUniversal = false; songCount = 2 }, listOf(Child("s1"), Child("s2")))
        check(database.playlistDao().getAllSync(SERVER).single().isUniversal == false) { "set-up: the phone does not know it" }
        check(outbox.retry(refused, changes.current(SERVER))) { "set-up: not retried" }
        outbox.run(SERVER)
        check(writes.size == 2 && serverName == "New") { "set-up: the rename was not delivered: $writes" }
        assertTrue("after Retry of the refused rename, of a playlist the phone knows as private, it sent public=${writes.last().second}",
            writes.last().second.isEmpty())
    }

    @Test fun aSongAdditionKeepsAPlaylistPrivateThatAnotherDeviceMadePrivate() = assertStaysPrivate(::add, listOf("s1", "s2", "s3"))

    @Test fun aSongRemovalKeepsAPlaylistPrivateThatAnotherDeviceMadePrivate() = assertStaysPrivate(::remove, listOf("s1"))

    @Test
    @KnownDeviation("BS-000-713", "^the addition sent public=\\[true\\] and the playlist made private while it was on its way " +
        "is public=true$")
    fun aSongAdditionNeverMakesAPlaylistPublicThatIsMadePrivateWhileItIsSent() {
        editWhilePrivacyChanges(::add, listOf("s1", "s2", "s3"))
        assertTrue("the addition sent public=${writes.single().second} and the playlist made private while it was on its way " +
            "is public=$serverPublic", writes.single().second.isEmpty() && !serverPublic)
    }

    @Test
    @KnownDeviation("BS-000-713", "^the removal sent public=\\[true\\] and the playlist made private while it was on its way " +
        "is public=true$")
    fun aSongRemovalNeverMakesAPlaylistPublicThatIsMadePrivateWhileItIsSent() {
        editWhilePrivacyChanges(::remove, listOf("s1"))
        assertTrue("the removal sent public=${writes.single().second} and the playlist made private while it was on its way " +
            "is public=$serverPublic", writes.single().second.isEmpty() && !serverPublic)
    }

    @Test fun aSongChangeAfterARefusedChangeToPublicSendsNoVisibility() {
        for ((edit, wanted) in listOf(::add to listOf("s1", "s2", "s3"), ::remove to listOf("s1"))) {
            songs.clear()
            songs.addAll(listOf("s1", "s2"))
            writes.clear()
            withPhone(loadedAs = false) { database, changes, outbox ->
                serverPublic = false
                refuseVisibility = true
                check(outbox.enqueue(SERVER, changes.current(SERVER), "p1", null, true, null)) { "set-up: not queued" }
                outbox.run(SERVER)
                val refused = database.outboxDao().forKey(SERVER, PlaylistMetadataOutbox.key("p1")).single()
                check(refused.state == "refused") { "set-up: ${refused.state}" }
                check(edit(changes, outbox)) { "set-up: not queued" }
                // The refused change holds the order: the song change goes out once it is discarded.
                check(outbox.discard(refused, changes.current(SERVER))) { "set-up: not discarded" }
                outbox.run(SERVER)
                assertEquals(wanted, songs.toList())
                assertEquals("only the refused change named a visibility", listOf(listOf("true"), emptyList()), writes.map { it.second })
                assertEquals(false, serverPublic)
            }
        }
    }

    private suspend fun add(changes: ServerChangeCounter, outbox: PlaylistMetadataOutbox) = outbox.enqueueTracks(SERVER,
        changes.current(SERVER), "p1", "append", listOf(Child("s1"), Child("s2")), null, listOf(Child("s3")), null)

    private suspend fun remove(changes: ServerChangeCounter, outbox: PlaylistMetadataOutbox) = outbox.enqueueTracks(SERVER,
        changes.current(SERVER), "p1", "remove", listOf(Child("s1"), Child("s2")), listOf(Child("s1")), emptyList(), 1)

    /** The phone knows the playlist as public; another device made it private before the song change is delivered. */
    private fun assertStaysPrivate(edit: suspend (ServerChangeCounter, PlaylistMetadataOutbox) -> Boolean, wanted: List<String>) =
        withPhone(loadedAs = true) { _, changes, outbox ->
            serverPublic = false
            check(edit(changes, outbox)) { "set-up: not queued" }
            outbox.run(SERVER)
            assertEquals(wanted, songs.toList())
            assertEquals(listOf(emptyList<String?>()), writes.map { it.second })
            assertEquals(false, serverPublic)
        }

    private fun editWhilePrivacyChanges(edit: suspend (ServerChangeCounter, PlaylistMetadataOutbox) -> Boolean, wanted: List<String>) =
        withPhone(loadedAs = true) { _, changes, outbox ->
            serverPublic = true
            madePrivateAfterTheRead = true
            check(edit(changes, outbox)) { "set-up: not queued" }
            outbox.run(SERVER)
            check(writes.size == 1 && songs.toList() == wanted) { "set-up: the songs were not delivered: $writes, $songs" }
        }

    /** Renames the playlist the phone loaded as public or private ([loadedAs]; null: never loaded) and delivers it. */
    private fun rename(loadedAs: Boolean?, serverNow: Boolean) = withPhone(loadedAs) { _, changes, outbox ->
        serverPublic = serverNow
        check(outbox.enqueue(SERVER, changes.current(SERVER), "p1", "New", null, null)) { "set-up: not queued" }
        outbox.run(SERVER)
        check(writes.map { it.first } == listOf("New") && serverName == "New") { "set-up: the rename was not delivered: $writes" }
    }

    private fun withPhone(loadedAs: Boolean?, block: suspend (AppDatabase, ServerChangeCounter, PlaylistMetadataOutbox) -> Unit) {
        val database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        try {
            database.serverDao().insertNew(Server(SERVER, SERVER, "synthetic", "synthetic",
                mock.url("/").toString().trimEnd('/'), 0, false, null))
            database.playlistDao().insertIfAbsentFor(SERVER, Playlist("p1", "Old"))
            if (loadedAs != null) {
                PlaylistDetailStore(database).save(SERVER, Playlist("p1", "Old").apply { isUniversal = loadedAs; songCount = 2 },
                    listOf(Child("s1"), Child("s2")))
            }
            val changes = ServerChangeCounter()
            val outbox = PlaylistMetadataOutbox(database, changes, PlaylistRevision(),
                OutboxWriteClient(LibraryRemoteDataSourceFactory(database.serverDao())), {}, { _, _ -> }) { 1_000L }
            runBlocking { block(database, changes, outbox) }
        } finally {
            database.close()
        }
    }

    private fun json(extra: String) = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}""").build()

    private companion object {
        const val SERVER = "a"
    }
}
