package com.gesaracino.cithara.ui.fragment

import android.content.SharedPreferences
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.findNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.LibraryTestData
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.server.LastUsedServer
import com.gesaracino.cithara.util.IncompleteSignInRepair
import com.gesaracino.cithara.viewmodel.LoginViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * BS-000-741 on the real activity: a start on an incomplete sign-in shows the sign-in screen.
 *
 * Robolectric has already run `App.onCreate` when a test sets the settings, so [newProcess] calls the entry point that
 * `App.onCreate` calls; that it does call it is `IncompleteSignInAtProcessStartTest`.
 */
@RunWith(AndroidJUnit4::class)
class IncompleteSignInStartTest : RealScreenTest() {
    private val prefs: SharedPreferences get() = App.getInstance().preferences
    private val restores = ArrayDeque<() -> Unit>()

    @After
    fun putBack() {
        // The activity goes before the database it reads is replaced.
        controller?.pause()?.stop()?.destroy()
        controller = null
        restores.forEach { it() }
        restores.clear()
    }

    @Test
    fun aPasswordAloneShowsTheSignInScreen() = startsOnTheSignInScreenWith("password")

    @Test
    fun aTokenAloneShowsTheSignInScreen() = startsOnTheSignInScreenWith("token")

    @Test
    fun aTokenAndSaltAloneShowTheSignInScreen() = startsOnTheSignInScreenWith("token", "salt")

    @Test
    fun aPasswordTokenAndSaltAloneShowTheSignInScreen() = startsOnTheSignInScreenWith("password", "token", "salt")

    @Test
    fun aSignInWithoutItsUserNameShowsTheSignInScreen() =
        startsOnTheSignInScreenWith("server_id", "server", "password", "token", "salt")

    @Test
    fun aSignInWithoutItsServerAddressShowsTheSignInScreen() =
        startsOnTheSignInScreenWith("user", "password", "token", "salt")

    @Test
    fun aCompleteSignInStillOpensHome() {
        store(*ACCOUNT.toTypedArray())
        val before = account()

        assertEquals("written by the repair", emptyList<String>(), writtenBy { newProcess() })
        answerOnTheMainThread()
        start()

        assertEquals(R.id.homeFragment, destination())
        for (key in listOf("server_id", "server", "user", "password")) assertEquals(key, before[key], account()[key])
    }

    @Test
    fun noSignInShowsTheSignInScreenAndWritesNothing() {
        store()

        val written = writtenBy {
            newProcess()
            start()
        }

        assertEquals(R.id.loginFragment, destination())
        assertEquals(emptyList<String>(), written)
    }

    @Test
    fun whatWasSavedStaysAndTheUserCanSignInAgain() {
        val server = subsonic.server()
        val db = useTheDatabaseOfTheLibrary()
        save(db, server.serverId)
        set(LastUsedServer.KEY, server.serverId)
        val continuous = prefs.all[UNRELATED]
        restores.addFirst { prefs.edit().apply { if (continuous == null) remove(UNRELATED) }.commit() }
        prefs.edit().putBoolean(UNRELATED, true).commit()
        deviceNetwork(false)
        store("server_id", "server", "password", "token", "salt")

        newProcess()
        start()

        assertEquals(R.id.loginFragment, destination())
        io {
            assertNotNull("the saved server", db.serverDao().getById(server.serverId))
            assertNotNull("the download", db.downloadDao().getOne(server.serverId, "so-1"))
            assertEquals("waiting changes", listOf("A change"), db.pendingChangesDao().observeOutbox(server.serverId).first().map { it.payload })
            assertEquals("queued likes", listOf("so-1"), db.pendingChangesDao().observeFavorites(server.serverId).first().map { it.songId })
            assertEquals("the saved queue", listOf("A queued"), db.queueDao().getAllSimple(server.serverId).map { it.title })
        }
        assertTheLibraryIsSaved(db, server.serverId)
        assertEquals(server.serverId, LastUsedServer.inApp().get())
        assertTrue(prefs.getBoolean(UNRELATED, false))

        signIn()

        assertEquals(R.id.homeFragment, destination())
        assertTheLibraryIsSaved(db, server.serverId)
    }

    private fun assertTheLibraryIsSaved(db: AppDatabase, server: String) = io {
        assertEquals("the saved album", "Album al-1", db.libraryAlbumDao().getAlbum(server, "al-1")?.name)
        assertEquals("the saved song", "Song so-1", db.librarySongDao().getSong(server, "so-1")?.title)
    }

    /** What the sign-in screen does once the server has accepted: it stores the sign-in and says it succeeded. */
    private fun signIn() {
        val screen = all(activity.supportFragmentManager).filterIsInstance<LoginFragment>().single()
        LoginFragment::class.java.getDeclaredMethod("saveServerPreference", Server::class.java).apply { isAccessible = true }
            .invoke(screen, subsonic.server())
        answerOnTheMainThread()
        ViewModelProvider(activity)[LoginViewModel::class.java].setLoginSucceeded(true)
        quiet()
    }

    private fun startsOnTheSignInScreenWith(vararg kept: String) {
        store(*kept)

        newProcess()
        start()

        assertEquals(R.id.loginFragment, destination())
        assertEquals(emptyMap<String, Any?>(), account())
    }

    /** What a new process starts from: no client yet, and the repair that `App.onCreate` runs. */
    private fun newProcess() {
        App::class.java.getDeclaredField("subsonic").apply { isAccessible = true }.set(null, null)
        IncompleteSignInRepair.runIfNeeded(prefs)
        forgetTheServerInUse()
    }

    /**
     * `ActiveServer` reads the preferences of the application of the first test that touched it, in the whole JVM. In the
     * app they are the ones the repair wrote: they are given the same server id.
     */
    private fun forgetTheServerInUse() {
        val observer = (ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>).value as ServerIdObserver
        val read = ServerIdObserver::class.java.getDeclaredField("prefs").apply { isAccessible = true }
            .get(observer) as SharedPreferences
        if (read !== prefs) read.edit().putString("server_id", prefs.getString("server_id", null)).commit()
    }

    private fun store(vararg kept: String) {
        val values = mapOf(
            "server_id" to subsonic.serverId, "server" to subsonic.server().address, "user" to subsonic.user,
            "password" to subsonic.password, "token" to "a-token", "salt" to "a-salt",
        )
        prefs.edit().apply { ACCOUNT.forEach { if (it in kept) putString(it, values[it]) else remove(it) } }.commit()
        idle()
    }

    private fun account() = prefs.all.filterKeys { it in ACCOUNT }

    private fun writtenBy(work: () -> Unit): List<String> {
        val written = mutableListOf<String>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key in ACCOUNT) written += key!! }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            work()
            idle()
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
        return written
    }

    private fun set(key: String, value: String) {
        val before = prefs.getString(key, null)
        restores.addFirst { prefs.edit().putString(key, before).commit() }
        prefs.edit().putString(key, value).commit()
    }

    private fun destination() = activity.findNavController(R.id.nav_host_fragment).currentDestination?.id

    /** In the app there is one database; a test before this one can have left the repositories another one. */
    private fun useTheDatabaseOfTheLibrary(): AppDatabase {
        val instance = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val db = LibraryGraph.database
        val before = instance.get(null)
        restores.addLast { instance.set(null, before) }
        instance.set(null, db)
        return db
    }

    private fun save(db: AppDatabase, server: String) {
        restores.addFirst {
            QueueRepository.awaitWrites()
            io {
                db.queueDao().deleteAll(server)
                db.downloadDao().delete(server, "so-1")
                db.libraryMaintenanceDao().deleteSongs(server)
                db.libraryMaintenanceDao().deleteAlbums(server)
                db.serverMutationDao().invalidateWork(server)
                db.pendingChangesDao().observeFavorites(server).first().forEach { db.favoriteDao().delete(it) }
            }
        }
        io {
            db.libraryAlbumDao().upsertAlbums(listOf(LibraryTestData.album(server, "al-1")))
            db.librarySongDao().upsertSongs(listOf(LibraryTestData.song(server, "so-1", "al-1")))
            db.queueDao().insert(
                Queue(Child("so-1").apply { title = "A queued" }).apply {
                    serverId = server
                    trackOrder = 0
                    lastPlay = 1L
                },
            )
            db.downloadDao().insert(Download("so-1", serverId = server))
            db.outboxDao().put(OutboxEntry(server, "$server-change", "r1", "rating", "rating:so-1", "A change", 1L, 0L, 0, "pending"))
            db.favoriteDao().insert(Favorite(4_077_000_000L, "so-1", null, null, true, server))
        }
    }

    private fun <T> io(work: suspend () -> T): T = runBlocking(Dispatchers.IO) { work() }

    private companion object {
        val ACCOUNT = listOf("server_id", "server", "user", "password", "token", "salt")
        const val UNRELATED = "continuous_play"
    }
}
