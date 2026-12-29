package com.gesaracino.cithara.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.AutomotiveRepository
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.library.LibraryWork
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.server.EditedServerSession
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.ConstantsAA
import com.gesaracino.cithara.util.MappingUtil
import com.gesaracino.cithara.util.Preferences
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.android.controller.ServiceController
import org.robolectric.shadows.ShadowLooper
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The car sends back the id of a tapped row, and two servers can use the same ids: a tap plays only from a list that the
 * server and library in use have shown and that holds the song, the newest one, and a late answer of another server
 * changes nothing (004-3).
 *
 * SIMULATED verification: the session callback and the real playback service under Robolectric against two local fake
 * servers. No car and no head unit.
 */
@kotlin.OptIn(ExperimentalOkHttpApi::class)
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class CarListsOfTheServerInUseTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val one = FakeServer("One")
    private val two = FakeServer("Two")

    /** Only for what it sets up and restores: the network online, the preferences, the HTTP cache and the client. */
    @get:Rule
    val subsonic = SubsonicClientRule({ one.address })

    private val observerDelegate =
        ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }.get(null)!!
    private val observer = observerDelegate.javaClass.getDeclaredField("_value").apply { isAccessible = true }
    private var processObserver: Any? = null

    private val secret = UUID.randomUUID().toString()
    private val notices = mutableListOf<SessionError>()
    private val session by lazy {
        mock<MediaSession> {
            on { sendError(any<SessionError>()) }.then { notices += it.getArgument<SessionError>(0); Unit }
        }
    }
    private val repository by lazy { AutomotiveRepository() }
    private val callback by lazy {
        MediaLibrarySessionCallback(
            context, mock(), repository,
            CarBrowseInputs(
                isSignedIn = { true }, isDeviceConnected = { true }, serverName = { "s" },
                openAppIntent = { mock<PendingIntent>() }, executor = MoreExecutors.directExecutor(),
                mainExecutor = MoreExecutors.directExecutor(), isServerUnreachable = { false },
            ),
        )
    }
    private val services = mutableListOf<ServiceController<MediaService>>()
    private val controllers = mutableListOf<MediaController>()
    private lateinit var availability: MockedStatic<GoogleApiAvailability>

    private lateinit var first: Server
    private lateinit var second: Server
    private lateinit var secondAccountOfFirst: Server

    @Before
    fun setUp() {
        // No Cast in this process: the service builds its phone player only.
        val api = mock<GoogleApiAvailability> { on { isGooglePlayServicesAvailable(any()) } doReturn ConnectionResult.SERVICE_MISSING }
        availability = Mockito.mockStatic(GoogleApiAvailability::class.java)
        availability.`when`<GoogleApiAvailability> { GoogleApiAvailability.getInstance() }.thenReturn(api)
        one.start()
        two.start()
        observeThisTestsPreferences()
        first = Server("car-one", "one", "car-user-one", secret, one.address, 0, false, null)
        second = Server("car-two", "two", "car-user-two", secret, two.address, 0, false, null)
        secondAccountOfFirst = Server("car-one-b", "one b", "car-user-one-b", secret, one.address, 0, false, null)
        io {
            LibraryGraph.database.clearAllTables()
            listOf(first, second, secondAccountOfFirst).forEach { LibraryGraph.database.serverDao().insertNew(it) }
        }
        repository.deleteMetadata()
        awaitRows(0)
        use(first)
    }

    @After
    fun tearDown() {
        one.hold.values.forEach { it.countDown() }
        two.hold.values.forEach { it.countDown() }
        controllers.forEach { it.release() }
        services.forEach { runCatching { it.destroy() } }
        try {
            repository.deleteMetadata()
            ShadowLooper.idleMainLooper()
            LibraryWork.end()
        } finally {
            // a static mock left open would fail every test after this one
            availability.close()
            MediaServiceExtensionRegistry.handler = null
            (observer.get(observerDelegate) as ServerIdObserver).close()
            observer.set(observerDelegate, processObserver)
            one.stop()
            two.stop()
            // A request that found its server gone leaves the process offline.
            OfflineModeState().forgetServer()
        }
    }

    // ---- a switch of server or account

    @Test
    fun aSongOfTheOldServersListIsNotPlayedAfterASwitch() {
        shows(ONE_LIST)
        use(second)

        assertRefused(tap("42"))
    }

    @Test
    fun theNewServersOwnListIsPlayedForAnIdBothServersUse() {
        shows(ONE_LIST)
        use(second)
        shows(SECOND_LIST)

        assertPlays(tap("42"), "Two p2 song 50 @Two id=50", "Two p2 song 42 @Two id=42", start = 1)
    }

    @Test
    fun aSongOfAnotherAccountOfTheSameServerIsNotPlayed() {
        shows(ONE_LIST)
        use(secondAccountOfFirst)

        assertRefused(tap("42"))
    }

    @Test
    fun theListKeptInMemoryIsNotPlayedAfterASwitch() {
        val shown = shows(ONE_LIST)
        use(second)

        // A Media3 controller sends the row back with its extras, with or without the address the list gave it.
        assertRefused(set(shown[1]))
        notices.clear()
        assertRefused(set(withoutAddress(shown[1])))
    }

    @Test
    fun theTableIsEmptiedWhenTheServerInUseChanges() {
        service()
        shows(ONE_LIST)
        assertEquals(3, rows())

        use(second)

        awaitRows(0)
        shows(SECOND_LIST)
        assertPlays(tap("42"), "Two p2 song 50 @Two id=50", "Two p2 song 42 @Two id=42", start = 1)
    }

    // ---- an edit of the entry in use

    @Test
    fun anEditToAnotherLibraryEndsTheListsOfTheEntry() {
        service()
        val shown = shows(ONE_LIST)

        edit(first.copy(username = "car-user-one-edited"))

        awaitRows(0)
        assertRefused(tap("42"))
        notices.clear()
        assertRefused(set(withoutAddress(shown[1])))
    }

    @Test
    fun anEditThatKeepsTheLibraryKeepsItsLists() {
        service()
        shows(ONE_LIST)

        edit(first.copy(password = UUID.randomUUID().toString()))

        assertPlays(tap("42"), *ONE_ITEMS, start = 1)
        assertEquals(3, rows())
    }

    // ---- late answers

    @Test
    fun aLateAnswerOfTheOldServerChangesNothing() {
        val answer = one.holds("p1")
        val pending = browse(ConstantsAA.PLAYLIST_ID + "p1")
        one.awaitAsked("p1")

        use(second)
        val shown = shows(SECOND_LIST)
        // Another list of the same server with the song, newer than the browsed one; a search keeps no list in memory.
        searches("Two found song 42")
        answer.countDown()
        await(pending)

        assertPlays(set(withoutAddress(shown[1])), "Two p2 song 50 @Two id=50", "Two p2 song 42 @Two id=42", start = 1)
        assertPlays(tap("42"), "Two found song 42 @Two id=42")
        assertEquals("rows of the old server's list", 0, rows("One %"))
    }

    @Test
    fun aListAnsweredAfterTheServiceEndedIsNotKept() {
        val ended = service()
        val answer = one.holds("p1")
        val pending = browse(ConstantsAA.PLAYLIST_ID + "p1")
        one.awaitAsked("p1")

        end(ended)
        answer.countDown()
        await(pending)

        // The tap reads the table after the late answer was dealt with.
        assertRefused(tap("42"))
        assertEquals(0, rows())
    }

    @Test
    fun aRecreatedServiceStartsWithNoList() {
        val ended = service()
        val shown = shows(ONE_LIST)

        end(ended)
        service()

        awaitRows(0)
        assertRefused(tap("42"))
        notices.clear()
        assertRefused(set(withoutAddress(shown[1])))
        shows(ONE_LIST)
        assertPlays(tap("42"), *ONE_ITEMS, start = 1)
    }

    // ---- which list

    @Test
    fun theNewestListWithTheSongIsPlayedFromTheSong() {
        shows(ONE_LIST)
        shows(SECOND_LIST)

        assertPlays(tap("42"), "One p2 song 50 @One id=50", "One p2 song 42 @One id=42", start = 1)
    }

    @Test
    fun theListKeptInMemoryIsUsedOnlyWhenItHoldsTheSong() {
        val shown = shows(ONE_LIST)
        shows("p3")

        assertPlays(set(withoutAddress(shown[1])), *ONE_ITEMS, start = 1)
    }

    @Test
    fun theSavedQueueStartsAtTheSongTheCarStartsAt() {
        shows(SECOND_LIST)

        await(tap("42"))
        awaitThat("the tapped song of the saved queue") { savedStart() == Triple(listOf("50", "42"), "42", 0L) }

        await(callback.onSetMediaItems(session, mock(), MappingUtil.mapMediaItems(listOf(song("41", "One"), song("42", "One"))), 1, 5))
        awaitThat("the song and position the car asked for") { savedStart() == Triple(listOf("41", "42"), "42", 5L) }
    }

    /** The saved queue: its songs, the one to come back to and the position in it. */
    private fun savedStart(): Triple<List<String>, String, Long>? = io {
        val rows = LibraryGraph.database.queueDao().getAllSimple(ActiveServer.current()!!)
        rows.filter { it.lastPlay > 0 }.maxByOrNull { it.lastPlay }?.let { last -> Triple(rows.map { it.id }, last.id, last.playingChanged) }
    }

    // ---- a tap that cannot be resolved

    @Test
    fun aTapWithNothingKnownFailsAndSaysSo() {
        assertRefused(tap("99"))
        notices.clear()
        assertRefused(callback.onAddMediaItems(session, mock(), listOf(idOnly("99"))))
    }

    @Test
    fun aTapWithNothingKnownLeavesTheRunningQueueAlone() {
        val running = service().get().onGetSession(mock()) as MediaSession
        val player = running.player
        player.setMediaItems(listOf(onThePhone("A"), onThePhone("B")), 1, 0)
        player.playWhenReady = true
        ShadowLooper.idleMainLooper()
        val told = mutableListOf<String>()
        val controller = controller(running, told)

        controller.setMediaItems(listOf(idOnly("99")))
        // Commands of one controller are handled in order: once this one is applied, the selection has been dealt with.
        controller.repeatMode = Player.REPEAT_MODE_ALL
        awaitThat("the next command") { player.repeatMode == Player.REPEAT_MODE_ALL }

        assertEquals(listOf("A", "B"), (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId })
        assertEquals(1, player.currentMediaItemIndex)
        assertTrue(player.playWhenReady)
        awaitThat("the notice") { told.isNotEmpty() }
        assertEquals(listOf(cannotPlay()), told)
    }

    // ---- items that bring their own address

    @Test
    fun anAddressOfAnotherServerIsNotPlayed() {
        val ofFirst = MappingUtil.mapMediaItems(listOf(song("41", "One"), song("42", "One")))
        use(second)

        assertRefused(set(ofFirst[0]))
        notices.clear()
        assertRefused(callback.onAddMediaItems(session, mock(), ofFirst))
    }

    @Test
    fun itemsOfTheServerInUseAndFilesOnThePhoneArePlayedAsTheyCome() {
        val streamed = MappingUtil.mapMediaItems(listOf(song("41", "One"), song("42", "One")))
        val local = onThePhone("A")

        val played = await(callback.onSetMediaItems(session, mock(), streamed + local, 1, 5))

        assertEquals(streamed + local, played.mediaItems)
        assertEquals(1, played.startIndex)
    }

    @Test
    fun aDownloadKeepsTheAddressItWasStoredWith() {
        // Stored before the address of the entry was edited.
        val stored = "http://old.example.invalid/rest/download?u=car-user-one&id=7"
        io {
            LibraryGraph.database.downloadDao().insert(Download(song("7", "One"), first.serverId).apply { downloadUri = stored; downloadState = 1 })
        }
        forgetCachedDownloads()
        val item = MediaItem.Builder().setMediaId("7").setUri(stored).build()

        assertEquals(listOf(item), await(set(item)).mediaItems)
    }

    // ---- radio stations and artist mixes

    @Test
    fun aStationByIdNeedsAListOfTheServerInUse() {
        shows(RADIO)
        use(second)
        saveQueue("kept")

        assertRefused(tap("ir-1"))
        assertEquals("the saved queue", listOf("kept"), savedQueue())

        shows(RADIO)
        val played = await(tap("ir-1"))
        assertEquals(listOf("${two.address}/radio/ir-1"), played.mediaItems.map { it.localConfiguration?.uri.toString() })
    }

    @Test
    fun aStationTheServerInUseDoesNotListIsNotPlayed() {
        shows(RADIO)
        saveQueue("kept")

        assertRefused(tap("ir-9"))
        assertEquals("the saved queue", listOf("kept"), savedQueue())
    }

    @Test
    fun aStationAnsweredAfterASwitchIsNotPlayed() {
        shows(RADIO)
        val answer = one.holds("radio")
        val pending = tap("ir-1")
        one.awaitAsked("radio")

        use(second)
        answer.countDown()

        assertRefused(pending)
    }

    @Test
    fun aStationThatBringsItsAddressIsAskedAsBefore() {
        val station = shows(RADIO).first()
        use(second)

        val played = await(set(station))

        assertEquals(listOf("${two.address}/radio/ir-1"), played.mediaItems.map { it.localConfiguration?.uri.toString() })
    }

    @Test
    fun aStationWithItsAddressAnsweredAfterASwitchIsNotPlayed() = lateStationWithItsAddressAfter { use(second) }

    @Test
    fun aStationWithItsAddressAnsweredAfterAnotherUserIsNotPlayed() =
        lateStationWithItsAddressAfter { edit(first.copy(username = "car-user-one-edited")) }

    @Test
    fun aStationWithItsAddressAnsweredLateForTheSameAccountPlays() {
        val station = shows(RADIO).first()
        val answer = one.holds("radio")
        val pending = set(station)
        one.awaitAsked("radio")

        answer.countDown()

        assertEquals(listOf("${one.address}/radio/ir-1"), await(pending).mediaItems.map { it.localConfiguration?.uri.toString() })
    }

    private fun lateStationWithItsAddressAfter(change: () -> Unit) {
        val station = shows(RADIO).first()
        val answer = one.holds("radio")
        val pending = set(station)
        one.awaitAsked("radio")

        change()
        saveQueue("kept")
        answer.countDown()

        assertRefused(pending)
        assertEquals("the saved queue", listOf("kept"), savedQueue())
    }

    @Test
    fun anArtistMixNeedsAListOfTheServerInUse() {
        shows(ONE_LIST)
        use(second)
        val mix = idOnly(ConstantsAA.INSTANTMIX_SOURCE + "[12]ar1")

        assertRefused(set(mix), context.getString(R.string.home_mix_failed))
        assertEquals("requests to the server in use", emptyList<String>(), two.mixRequests())

        shows(ARTIST)
        val played = await(set(mix))
        assertEquals(1, played.mediaItems.size)
        // the mix opens with a song of one of the artist's albums, picked at random
        assertTrue(describe(played.mediaItems).single().let { it.startsWith("Two al") && it.contains("@Two") })
    }

    @Test
    fun anArtistMixAnsweredAfterASwitchIsNotPlayed() {
        shows(ARTIST)
        val answer = one.holds("ar1")
        val pending = set(idOnly(ConstantsAA.INSTANTMIX_SOURCE + "[12]ar1"))
        one.awaitAsked("ar1")

        use(second)
        answer.countDown()

        assertRefused(pending)
    }

    // ---- answers and mix builds that are still on their way at a switch

    @Test
    fun aVoiceRequestAnsweredAfterASwitchIsNotPlayed() {
        val answer = one.holds("search3")
        val voice = MediaItem.Builder().setMediaId("")
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery("found").build())
            .build()
        val pending = set(voice)
        one.awaitAsked("search3")

        use(second)
        answer.countDown()

        assertRefused(pending)
    }

    @Test
    fun aMadeForYouAnsweredAfterASwitchIsNotPlayed() {
        val answer = one.holds("getAlbumList2")
        val pending = set(idOnly(ConstantsAA.MADE_FOR_YOU_SOURCE + "[15]" + ConstantsAA.QUICKMIX_ID))
        one.awaitAsked("getAlbumList2")

        use(second)
        answer.countDown()

        assertRefused(pending)
    }

    @Test
    fun anInstantMixBeingBuiltStopsAtASwitch() =
        stopsAt({ use(second) }, instantMix(count = 4), "al1", "al2")

    @Test
    fun anInstantMixBeingBuiltStopsAtAnEditToAnotherLibrary() =
        stopsAt({ edit(first.copy(username = "car-user-one-edited")) }, instantMix(count = 4), "al1", "al2", next = false)

    @Test
    fun aMadeForYouStopsBeforeTheNextAlbum() =
        stopsAt({ use(second) }, madeForYou(ConstantsAA.QUICKMIX_ID, count = 4), "al1", "al2")

    @Test
    fun aMadeForYouStopsBeforeItAsksForAnArtist() =
        stopsAt({ use(second) }, madeForYou(ConstantsAA.MYMIX_ID, count = 4), "getStarred2")

    @Test
    fun aMadeForYouStopsBeforeItAsksForAnArtistsAlbum() =
        stopsAt({ use(second) }, madeForYou(ConstantsAA.MYMIX_ID, count = 4), "ar1")

    @Test
    fun aDiscoveryMixStopsBeforeItAsksForSimilarSongs() =
        stopsAt({ use(second) }, madeForYou(ConstantsAA.DISCOVERYMIX_ID, count = 4), "al1", "al2")

    @Test
    fun aMadeForYouCompletedByALateAnswerIsNotAddedToTheQueue() =
        stopsAt({ use(second) }, madeForYou(ConstantsAA.QUICKMIX_ID, count = 1), "al1", "al2")

    @Test
    fun aLateRandomFallbackIsNotAddedToTheQueue() {
        one.nothingPlayedYet = true
        stopsAt({ use(second) }, madeForYou(ConstantsAA.MYMIX_ID, count = 4), "getRandomSongs")
    }

    @Test
    fun aMadeForYouStopsBeforeItAsksForRandomSongs() {
        one.nothingPlayedYet = true
        stopsAt({ use(second) }, madeForYou(ConstantsAA.MYMIX_ID, count = 4), "getStarred2")
    }

    // ---- a mix opener that stays in the queue

    @Test
    fun aMixOpenerIsContinuedWhileItsServerIsInUse() {
        val running = running()
        running.playsMixOpener()

        running.reportsTracks()

        awaitThat("the mix") { !isRunning(repository.instantMixBuilder) && running.added.isNotEmpty() }
        assertSongsOf(one, running.added)
    }

    @Test
    fun aMixOpenerOfTheOtherServerIsNotContinued() {
        val running = running()
        running.playsMixOpener()
        use(second)
        two.asked.clear()

        running.reportsTracks()

        assertNotNull("the handler waits for the next mix", MediaServiceExtensionRegistry.handler)
        assertTrue("a mix is being built", !isRunning(repository.instantMixBuilder))
        assertEquals("requests to the server in use", emptyList<String>(), two.mixRequests())
        assertEquals("added to the queue", emptyList<String>(), describe(running.added))

        running.playsMixOpener()
        running.reportsTracks()

        awaitThat("the next mix") { !isRunning(repository.instantMixBuilder) && running.added.isNotEmpty() }
        assertSongsOf(two, running.added)
    }

    // ---- the app's own screens

    @Test
    fun theAppsOwnUndoGivesTheQueueOfTheOtherServerBackAsItWas() {
        val running = service().get().onGetSession(mock()) as MediaSession
        val player = running.player
        player.setMediaItems(MappingUtil.mapMediaItems(listOf(song("1", "One"), song("2", "One"))), 1, 0)
        ShadowLooper.idleMainLooper()
        val browser = await(MediaBrowser.Builder(context, running.token).buildAsync()).also { controllers += it }
        awaitThat("the queue") { browser.mediaItemCount == 2 }
        val undo = QueueSnapshot.captureBeforeReplacing(browser, emptyList())!!
        use(second)
        player.setMediaItems(listOf(onThePhone("X")))
        ShadowLooper.idleMainLooper()

        MediaManager.restoreQueue(Futures.immediateFuture(browser), undo)

        awaitThat("the queue put back") { player.mediaItemCount == 2 }
        assertEquals(
            listOf("One song 1 @One id=1", "One song 2 @One id=2"),
            describe((0 until player.mediaItemCount).map { player.getMediaItemAt(it) }),
        )
        assertEquals(1, player.currentMediaItemIndex)
    }

    // ---- what the tests do

    /** The playback service: the player it gives the session, and its own listeners on the player under it. */
    private class Running(val player: Player, val added: List<MediaItem>, private val listeners: List<Player.Listener>) {
        /** What Media3 calls once the current item is prepared. */
        fun reportsTracks() {
            listeners.forEach { it.onTracksChanged(Tracks.EMPTY) }
            ShadowLooper.idleMainLooper()
        }
    }

    /**
     * Under Robolectric the server's answers arrive off the main thread, where the phone's player refuses to be
     * touched: once the service listens to it, a stand-in takes what the service adds to its queue.
     */
    private fun running(): Running {
        val service = service().get()
        val player = (service.onGetSession(mock()) as MediaSession).player
        val phone = (player as CarErrorTextPlayer).wrapped
        val added = CopyOnWriteArrayList<MediaItem>()
        val queue = object : ForwardingPlayer(phone) {
            override fun getCurrentMediaItemIndex() = C.INDEX_UNSET
            override fun getMediaItemCount() = 0
            override fun addMediaItems(mediaItems: List<MediaItem>) {
                added += mediaItems
            }
        }
        val listeners = serviceListenersOn(phone)
        BaseMediaService::class.java.getDeclaredField("currentPlayer").apply { isAccessible = true }.set(service, queue)
        return Running(player, added, listeners)
    }

    /** The car asks for an artist mix of the server in use, and its first song is put on the player. */
    private fun Running.playsMixOpener() {
        shows(ARTIST)
        val answer = await(set(idOnly(ConstantsAA.INSTANTMIX_SOURCE + "[4]ar1")))
        player.setMediaItems(answer.mediaItems)
        ShadowLooper.idleMainLooper()
    }

    private fun assertSongsOf(server: FakeServer, added: List<MediaItem>) {
        val items = describe(added)
        assertTrue("songs of one server $items", items.all { it.startsWith("${server.label} ") && "@${server.label}" in it })
    }

    private fun serviceListenersOn(player: Player): List<Player.Listener> {
        val field = generateSequence<Class<*>>(player.javaClass) { it.superclass }
            .firstNotNullOf { type -> type.declaredFields.firstOrNull { it.name == "listeners" } }
        val set = field.apply { isAccessible = true }.get(player)
        val holders = set.javaClass.getDeclaredField("listeners").apply { isAccessible = true }.get(set) as Iterable<*>
        return holders.map { h -> h!!.javaClass.getDeclaredField("listener").apply { isAccessible = true }.get(h) as Player.Listener }
            .filter { it.javaClass.name.contains("BaseMediaService") }
    }

    /** A mix the service builds in the background after its first song, and whether it is still being built. */
    private class Build(val start: (MediaManager.QueueTarget) -> Unit, val running: () -> Boolean)

    private fun instantMix(count: Int) = Build(
        { repository.instantMixBuilder.buildAndEnqueue("ar1", "first", count, it) },
        { isRunning(repository.instantMixBuilder) },
    )

    private fun madeForYou(type: String, count: Int) = Build(
        { repository.madeForYouBuilder.buildAndEnqueue(type, "first", count, it) },
        { isRunning(repository.madeForYouBuilder) },
    )

    private fun isRunning(builder: Any) =
        (builder.javaClass.getDeclaredField("isRunning").apply { isAccessible = true }.get(builder) as AtomicBoolean).get()

    /**
     * The first server holds its answer for [held] while [switch] happens: the build asks nothing more for what
     * it had, adds nothing, and ends; with [next], the same mix then builds from the second server.
     */
    private fun stopsAt(switch: () -> Unit, build: Build, vararg held: String, next: Boolean = true) {
        val added = mutableListOf<MediaItem>()
        val player = mock<Player> {
            on { currentMediaItemIndex } doReturn C.INDEX_UNSET
            on { addMediaItems(any<List<MediaItem>>()) }.then { added += it.getArgument<List<MediaItem>>(0); Unit }
        }
        val queue = object : MediaManager.QueueTarget {
            override fun livePlayer() = player
            override fun requestPlayNextFixup(insertPos: Int, count: Int, targetCount: Int) = Unit
        }
        val answer = one.holds(*held)
        build.start(queue)
        one.awaitAsked(held.first())

        switch()
        val asked = one.mixRequests()
        two.asked.clear()
        answer.countDown()

        awaitThat("the end of the build") { !build.running() }
        assertEquals("added to the queue", emptyList<String>(), describe(added))
        assertEquals("requests to the other server", emptyList<String>(), two.mixRequests())
        if (!next) {
            // the entry in use now names another account at the same address
            assertEquals("further requests", asked, one.mixRequests())
            return
        }
        build.start(queue)
        awaitThat("the next mix") { !build.running() && added.isNotEmpty() }
        assertTrue("songs of the server in use only ${describe(added)}", describe(added).all { it.startsWith("Two ") && "@Two" in it })
    }

    private fun use(server: Server) {
        Preferences.setToken(null)
        Preferences.setSalt(null)
        Preferences.setServerId(server.serverId)
        Preferences.setServer(server.address)
        Preferences.setUser(server.username)
        Preferences.setPassword(server.password)
        App.getSubsonicClientInstance(true)
        ShadowLooper.idleMainLooper()
    }

    /** The save of the server form for the entry in use. */
    private fun edit(server: Server) {
        io { ServerRepository.UpdateThreadSafe(LibraryGraph.database.serverDao(), server).run() }
        EditedServerSession.applyIfSignedIn(server)
        ShadowLooper.idleMainLooper()
    }

    private fun browse(id: String) = callback.onGetChildren(mock(), mock(), id, 0, Int.MAX_VALUE, null)

    /** The car shows a list, and the list is stored. Returns its rows. */
    private fun shows(list: String): List<MediaItem> {
        val id = when (list) {
            RADIO -> ConstantsAA.RADIO_ID
            ARTIST -> ConstantsAA.ARTIST_ID + "ar1"
            else -> ConstantsAA.PLAYLIST_ID + list
        }
        val result = await(browse(id))
        assertEquals(LibraryResult.RESULT_SUCCESS, result.resultCode)
        val rows = result.value!!
        // an artist's albums are not songs: nothing of it goes to the table
        if (list != ARTIST) rows.forEach { row -> awaitThat("the row is stored") { rows(row.mediaMetadata.title.toString()) > 0 } }
        return rows
    }

    private fun searches(title: String) {
        await(callback.onGetSearchResult(mock(), mock(), "found", 0, Int.MAX_VALUE, null))
        awaitThat("the search is stored") { rows(title) > 0 }
    }

    private fun idOnly(id: String) = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setIsBrowsable(false).setIsPlayable(true).build()).build()

    private fun withoutAddress(item: MediaItem) = MediaItem.Builder().setMediaId(item.mediaId)
        .setMediaMetadata(item.mediaMetadata)
        .setRequestMetadata(item.requestMetadata.buildUpon().setMediaUri(null).build())
        .build()

    private fun onThePhone(id: String) = MediaItem.Builder().setMediaId(id).setUri("file:///nonexistent/$id.mp3")
        .setMediaMetadata(MediaMetadata.Builder().setTitle(id).setExtras(Bundle().apply { putString("type", Constants.MEDIA_TYPE_MUSIC) }).build())
        .build()

    private fun set(item: MediaItem) = callback.onSetMediaItems(session, mock(), listOf(item), C.INDEX_UNSET, C.TIME_UNSET)

    /** The car sends back the media id alone. */
    private fun tap(id: String) = set(idOnly(id))

    private fun describe(items: List<MediaItem>) = items.map { item ->
        val uri: Uri? = item.localConfiguration?.uri
        val of = when (uri?.port) {
            one.port -> one.label
            two.port -> two.label
            else -> "nowhere"
        }
        "${item.mediaMetadata.title} @$of id=${uri?.getQueryParameter("id")}"
    }

    private fun assertPlays(future: ListenableFuture<MediaSession.MediaItemsWithStartPosition>, vararg expected: String, start: Int = 0) {
        val played = await(future)
        assertEquals(expected.toList(), describe(played.mediaItems))
        // the service starts at the index the first item carries
        assertEquals(start, played.mediaItems.first().mediaMetadata.extras?.getInt(Constants.AA_START_INDEX, 0) ?: 0)
    }

    /** A failed request, which Media3 ignores, so that what plays goes on; the driver is told once. */
    private fun cannotPlay() = context.getString(R.string.player_error_with_reason, context.getString(R.string.player_error_other))

    private fun assertRefused(future: ListenableFuture<*>, text: String = cannotPlay()) {
        val outcome = runCatching { await(future) }
        val played = outcome.getOrNull()?.let { result ->
            when (result) {
                is MediaSession.MediaItemsWithStartPosition -> describe(result.mediaItems)
                is List<*> -> describe(result.filterIsInstance<MediaItem>())
                else -> listOf(result.toString())
            }
        }
        assertTrue("a failed request, not the queue $played", outcome.exceptionOrNull() is ExecutionException)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(text), notices.map { it.message })
    }

    private fun <T> await(future: ListenableFuture<T>): T {
        awaitThat("the answer") { future.isDone }
        return future.get()
    }

    private fun awaitThat(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            ShadowLooper.idleMainLooper()
            if (condition()) return
            check(System.nanoTime() < deadline) { "timed out waiting for $what" }
            Thread.sleep(5)
        }
    }

    private fun <T> io(block: suspend () -> T): T = runBlocking(Dispatchers.IO) { block() }

    private fun rows(title: String = "%"): Int = io {
        LibraryGraph.database.query("SELECT COUNT(*) FROM session_media_item WHERE title LIKE ?", arrayOf<Any?>(title)).use {
            it.moveToFirst()
            it.getInt(0)
        }
    }

    private fun awaitRows(count: Int) = awaitThat("$count stored rows") { rows() == count }

    private fun saveQueue(id: String) {
        val repository = com.gesaracino.cithara.repository.QueueRepository()
        repository.insertAll(listOf(song(id, "kept")), true, 0)
        awaitThat("the saved queue") { savedQueue() == listOf(id) }
    }

    private fun savedQueue(): List<String> = io { LibraryGraph.database.queueDao().getAllSimple(ActiveServer.current()!!).map { it.id } }

    private fun service(): ServiceController<MediaService> =
        Robolectric.buildService(MediaService::class.java).also {
            services += it
            LibraryWork.withItsThreads { it.create() } // the service reads the saved queue on a thread of its own
            ShadowLooper.idleMainLooper()
        }

    private fun end(service: ServiceController<MediaService>) {
        service.destroy()
        services -= service
        ShadowLooper.idleMainLooper()
    }

    private fun controller(session: MediaSession, told: MutableList<String>): MediaController {
        val connecting = MediaController.Builder(context, session.token)
            .setListener(object : MediaController.Listener {
                override fun onError(controller: MediaController, sessionError: SessionError) {
                    told += sessionError.message
                }
            })
            .buildAsync()
        return await(connecting).also { controllers += it }
    }

    /**
     * The process-wide observer of the server in use holds the preferences of the first test's application; this test's
     * replaces it, as in a running app where there is one. What the app started once per process goes on listening to the
     * first one, so it is put back for the tests after this.
     */
    private fun observeThisTestsPreferences() {
        ActiveServer.current()
        processObserver = observer.get(observerDelegate)
        observer.set(observerDelegate, ServerIdObserver(PreferenceManager.getDefaultSharedPreferences(App.getContext())))
    }

    private fun forgetCachedDownloads() {
        MappingUtil::class.java.getDeclaredField("cachedDownloads").apply { isAccessible = true }.set(null, null)
    }

    private fun song(id: String, list: String) = Child(id).apply {
        title = "$list song $id"
        artist = "artist"
        album = "album"
        duration = 100
    }

    /** A server with the same ids as the other one, whose titles say which it is and which list a song came from. */
    @kotlin.OptIn(ExperimentalOkHttpApi::class)
    private class FakeServer(val label: String) {
        private val server = MockWebServer()
        val asked = CopyOnWriteArrayList<String>()

        /** Without what the app asks a server on its own, when it sees fit. */
        fun mixRequests() = asked.filter { it in MIX_REQUESTS }

        val hold = java.util.concurrent.ConcurrentHashMap<String, CountDownLatch>()
        private val received = java.util.concurrent.ConcurrentHashMap<String, CountDownLatch>()
        private val lists = mapOf("p1" to listOf("41", "42", "43"), "p2" to listOf("50", "42"), "p3" to listOf("60", "61"))

        // More songs than the longest mix of a test takes: with too few, the app asks a hundred times before it gives up.
        private val albums = mapOf("al1" to (100..109).map { "$it" }, "al2" to (110..119).map { "$it" })
        var port = 0
            private set
        val address get() = "http://127.0.0.1:$port"

        fun start() {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
            }
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            port = server.port
        }

        fun stop() = server.shutdown()

        /** No history and no favourites: a mix has nothing to start from. */
        var nothingPlayedYet = false

        /** The answers for [what] wait until the returned latch is counted down. */
        fun holds(vararg what: String): CountDownLatch {
            val asked = CountDownLatch(1)
            val answer = CountDownLatch(1)
            what.forEach { received[it] = asked; hold[it] = answer }
            return answer
        }

        fun awaitAsked(what: String) = assertTrue("$label was asked for $what", received[what]!!.await(10, TimeUnit.SECONDS))

        private fun answer(request: RecordedRequest): MockResponse {
            val url = request.requestUrl!!
            val operation = url.encodedPath.substringAfterLast('/')
            val id = url.queryParameter("id").orEmpty()
            asked += operation
            val what = if (operation == "getInternetRadioStations") "radio" else id.ifEmpty { operation }
            received[what]?.countDown()
            hold[what]?.await(20, TimeUnit.SECONDS)
            val content = when (operation) {
                "getPlaylist" -> ""","playlist":{"id":"$id","name":"$id","entry":[${songs(id, lists[id].orEmpty())}]}"""
                "getAlbum" -> ""","album":{"id":"$id","name":"$id","song":[${songs(id, albums[id].orEmpty())}]}"""
                "getArtist" -> ""","artist":{"id":"$id","name":"$id","album":[{"id":"al1","name":"al1","songCount":40},{"id":"al2","name":"al2","songCount":40}]}"""
                "getInternetRadioStations" -> ""","internetRadioStations":{"internetRadioStation":[{"id":"ir-1","name":"$label station 1","streamUrl":"$address/radio/ir-1"},{"id":"ir-2","name":"$label station 2","streamUrl":"$address/radio/ir-2"}]}"""
                "search3" -> ""","searchResult3":{"song":[${songs("found", listOf("42"))}]}"""
                "getAlbumList2" -> ""","albumList2":{"album":[${if (nothingPlayedYet) "" else ALBUMS}]}"""
                "getStarred2" -> ""","starred2":{"artist":[${if (nothingPlayedYet) "" else """{"id":"ar1","name":"ar1"}"""}]}"""
                "getRandomSongs" -> ""","randomSongs":{"song":[${songs("random", listOf("80", "81"))}]}"""
                else -> ""
            }
            return MockResponse.Builder()
                .addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$content}}""")
                .build()
        }

        private fun songs(list: String, ids: List<String>) = ids.joinToString(",") {
            """{"id":"$it","title":"$label $list song $it","artist":"artist","album":"album","isDir":false,"type":"music","duration":100}"""
        }
    }

    private companion object {
        const val ALBUMS = """{"id":"al1","name":"al1"},{"id":"al2","name":"al2"}"""
        val MIX_REQUESTS = setOf("getAlbum", "getArtist", "getSimilarSongs", "getAlbumList2", "getStarred2", "getRandomSongs")
        const val ONE_LIST = "p1"
        const val SECOND_LIST = "p2"
        const val RADIO = "radio"
        const val ARTIST = "artist"
        val ONE_ITEMS = arrayOf("One p1 song 41 @One id=41", "One p1 song 42 @One id=42", "One p1 song 43 @One id=43")
    }
}
