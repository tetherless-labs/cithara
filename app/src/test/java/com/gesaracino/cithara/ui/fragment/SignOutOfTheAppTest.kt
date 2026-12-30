package com.gesaracino.cithara.ui.fragment

import android.content.SharedPreferences
import androidx.media3.session.MediaBrowser
import androidx.navigation.findNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.activity.base.BaseActivity
import com.gesaracino.cithara.util.Preferences
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import java.util.concurrent.atomic.AtomicLong

/**
 * BS-004-005 for the sign-out: the app's own one, `MainActivity.quit`, on the real activity, with a stand-in for the
 * player of the media session. No step of it is repeated here: each test asserts what is left when it has run.
 *
 * Account A is signed in when the activity starts, and B is another account with something saved. The device is offline
 * from then on, so nothing that waits can be sent. What the screens show after a change of server is in
 * `ServerSwitchOnFollowingScreensTest` and `ServerSwitchOnOpenScreensTest`.
 */
@RunWith(AndroidJUnit4::class)
class SignOutOfTheAppTest : RealScreenTest() {
    @get:Rule
    val specification = SpecificationRule()

    private val accountA get() = subsonic.serverId
    private val accountB get() = "${subsonic.serverId}-b"

    /** What the player of the media session holds: it plays while it is to play, is not stopped and has items. */
    private data class Playback(var playWhenReady: Boolean, var stopped: Boolean, var items: Int) {
        val isPlaying get() = playWhenReady && !stopped && items > 0
    }

    private val playback = Playback(playWhenReady = true, stopped = false, items = 3)
    private lateinit var db: AppDatabase

    /** What puts back each thing that the set-up replaced, the last one first. */
    private val restores = ArrayDeque<() -> Unit>()

    @Before
    fun signedInToAccountA() {
        activeServerReadsThisApplication()
        useTheDatabaseOfTheLibrary()
        restores.addFirst { forget(accountA, accountB) }
        start()
        // The activity goes before anything else is put back.
        restores.addFirst {
            controller?.pause()?.stop()?.destroy()
            controller = null
        }
        standInForThePlayer()
        assertTrue("the player is playing before the sign-out", playback.isPlaying)
        deviceNetwork(false)
        quiet()
        assertFalse("the device is offline", NetworkGraph.isDeviceConnected())
        save(accountA, "A")
        save(accountB, "B")
    }

    @After
    fun putBack() {
        val failures = restores.mapNotNull { runCatching(it).exceptionOrNull() }
        restores.clear()
        failures.firstOrNull()?.let { first ->
            failures.drop(1).forEach(first::addSuppressed)
            throw first
        }
    }

    @Test
    fun aSignOutStopsThePlaybackAndKeepsWhatWaitsForItsServer() {
        io {
            db.outboxDao().put(
                OutboxEntry(accountA, "$accountA-change", "r1", "rating", "rating:so-1", "A change", 1L, 0L, 0, "pending"),
            )
        }
        val waiting = waiting(accountA) to waiting(accountB)

        signOutOf(accountA)

        assertFalse("the player is playing after the sign-out", playback.isPlaying)
        // A pause too: a player that was only stopped would play again as soon as it is prepared.
        assertEquals("the player after the sign-out", Playback(playWhenReady = false, stopped = true, items = 0), playback)
        assertEquals("waiting changes of A and of B", waiting, waiting(accountA) to waiting(accountB))
        assertEquals("waiting changes of A", listOf("A change") to listOf("so-1"), waiting(accountA))
        assertEquals("waiting changes of B", emptyList<String>() to listOf("so-1"), waiting(accountB))
    }

    @Test
    fun aSignOutEndsTheLiveSession() {
        // All that the preferences can hold of an account: the sign-in above did not write every one of them.
        Preferences.setToken("a-token")
        Preferences.setSalt("a-salt")
        Preferences.setClientCert("a-certificate")
        Preferences.setCustomHeaders("a-header")
        assertEquals("stored for the account before the sign-out", ACCOUNT_KEYS, storedOfTheAccount())
        assertFalse("the sign-in screen, before the sign-out", signInScreenIsShown())

        signOutOf(accountA)

        assertEquals("the server in use", null, ActiveServer.current())
        assertEquals("still stored for the account", emptyList<String>(), storedOfTheAccount())
        assertTrue("the sign-in screen is shown", signInScreenIsShown())
    }

    @Test
    @KnownDeviation(
        "BS-004-005",
        "^the saved queue of A, back on it after a sign-out expected:<\\[A queued\\]> but was:<\\[\\]>$",
    )
    fun theSavedQueueIsThereAgainAfterSigningOutForAnotherServer() {
        assertEquals("the saved queue of A at the start", listOf("A queued"), savedQueue(accountA))

        signOutOf(accountA)
        signIn(accountB)
        assertEquals("the saved queue of B, never that of A", listOf("B queued"), savedQueue(accountB))
        signOutOf(accountB)
        signIn(accountA)

        assertEquals("the saved queue of A, back on it after a sign-out", listOf("A queued"), savedQueue(accountA))
    }

    /** The app's own sign-out, from the account that is in use, and what it still has to write. */
    private fun signOutOf(account: String) {
        assertEquals("the server in use, which the sign-out leaves", account, ActiveServer.current())
        activity.quit()
        QueueRepository.awaitWrites()
        quiet()
    }

    /** What the sign-in screen stores for an account. */
    private fun signIn(account: String) {
        Preferences.setServerId(account)
        Preferences.setServer(subsonic.server().address)
        Preferences.setUser("user of $account")
        Preferences.setPassword(SubsonicClientRule.DEFAULT_PASSWORD)
        idle()
    }

    private fun storedOfTheAccount() = ACCOUNT_KEYS.filter { App.getInstance().preferences.getString(it, null) != null }

    private fun signInScreenIsShown(): Boolean {
        val destination = activity.findNavController(R.id.nav_host_fragment).currentDestination?.id
        return destination == R.id.loginFragment &&
            all(activity.supportFragmentManager).any { it is LoginFragment && it.view?.isShown == true }
    }

    // ---- what the set-up replaces

    /**
     * `ActiveServer` reads the preferences of the application of the first test that touched it, in the whole JVM. In the
     * app they are the ones a sign-out clears: it reads this application's ones until the test ends.
     */
    private fun activeServerReadsThisApplication() {
        val observer = (ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>).value as ServerIdObserver
        fun field(name: String) = ServerIdObserver::class.java.getDeclaredField(name).apply { isAccessible = true }
        val before = field("prefs").get(observer) as SharedPreferences
        val own = App.getInstance().preferences
        if (before === own) return
        val listener = field("listener").get(observer) as SharedPreferences.OnSharedPreferenceChangeListener
        @Suppress("UNCHECKED_CAST")
        val published = field("_serverId").get(observer) as MutableStateFlow<String?>
        fun read(preferences: SharedPreferences) {
            field("prefs").set(observer, preferences)
            published.value = preferences.getString(Preferences.SERVER_ID, null)
        }
        restores.addFirst {
            own.unregisterOnSharedPreferenceChangeListener(listener)
            read(before)
        }
        own.registerOnSharedPreferenceChangeListener(listener)
        read(own)
    }

    /** In the app there is one database; a test before this one can have left the repositories another one. */
    private fun useTheDatabaseOfTheLibrary() {
        val instance = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }
        db = LibraryGraph.database
        val before = instance.get(null)
        restores.addFirst { instance.set(null, before) }
        instance.set(null, db)
    }

    /** No media session runs in this process: the activity gets a player that is playing, with items in its queue. */
    private fun standInForThePlayer() {
        val browser = mock(MediaBrowser::class.java)
        `when`(browser.isPlaying).thenAnswer { playback.isPlaying }
        doAnswer { playback.playWhenReady = false }.`when`(browser).pause()
        doAnswer { playback.stopped = true }.`when`(browser).stop()
        doAnswer { playback.items = 0 }.`when`(browser).clearMediaItems()
        val future = BaseActivity::class.java.getDeclaredField("mediaBrowserListenableFuture").apply { isAccessible = true }
        val owner = activity
        val before = future.get(owner)
        restores.addFirst { future.set(owner, before) }
        future.set(owner, Futures.immediateFuture(browser))
    }

    // ---- what one account saved

    private fun save(server: String, mark: String) = io {
        db.queueDao().insert(
            Queue(Child("so-1").apply { title = "$mark queued" }).apply {
                serverId = server
                trackOrder = 0
                lastPlay = 1L
            },
        )
        // The time of a queued like is its key: each one needs its own.
        db.favoriteDao().insert(Favorite(likeTimes.incrementAndGet(), "so-1", null, null, true, server))
    }

    private fun savedQueue(server: String) = io { db.queueDao().getAllSimple(server).map { it.title } }

    /** The changes of [server] that wait: the queued ones by their content, the likes by their song. */
    private fun waiting(server: String) = io {
        db.pendingChangesDao().observeOutbox(server).first().map { it.payload } to
            db.pendingChangesDao().observeFavorites(server).first().map { it.songId }
    }

    /** Takes the rows of these accounts out of the database, which the tests after this one use too. */
    private fun forget(vararg servers: String) {
        QueueRepository.awaitWrites()
        io {
            for (server in servers) {
                db.queueDao().deleteAll(server)
                db.serverMutationDao().invalidateWork(server)
                db.pendingChangesDao().observeFavorites(server).first().forEach { db.favoriteDao().delete(it) }
            }
        }
    }

    private fun <T> io(work: suspend () -> T): T = runBlocking(Dispatchers.IO) { work() }

    private companion object {
        /** The preferences that hold the server, the user, the address and the sign-in data of the account in use. */
        val ACCOUNT_KEYS = listOf(
            Preferences.SERVER_ID, "server", "user", "password", "token", "salt", "client_cert", "custom_headers",
        )

        val likeTimes = AtomicLong(4_005_000_000L)
    }
}
