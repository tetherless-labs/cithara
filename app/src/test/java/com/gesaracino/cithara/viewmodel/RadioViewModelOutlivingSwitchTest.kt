@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.content.SharedPreferences
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.repository.RadioRepository
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * A record for no behavioural specification: what a radio view model shows when it is kept over a switch of server. It
 * is no obligation, because the app cannot reach that state. The app switches server only through a sign-out
 * (`MainActivity.quit`), which clears the view model store of the main screen, where the radio view model lives, and no
 * view model saves state over a new process. What the radio tab shows after a switch is tested in
 * [ServerSwitchOnFollowingScreensTest]. Only the set-up is asserted; what is shown after the switch is printed.
 */
@RunWith(AndroidJUnit4::class)
class RadioViewModelOutlivingSwitchTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = A)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val offlineMode = OfflineModeState()
    private lateinit var db: AppDatabase
    private var databaseBefore: AppDatabase? = null
    private var activeServerBefore: String? = null

    private val instance get() = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }

    /** `ActiveServer` reads the preferences of the Application of the first test that touched it, in the whole JVM. */
    private val activeServerPreferences: SharedPreferences by lazy {
        val observer = (ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>).value as ServerIdObserver
        ServerIdObserver::class.java.getDeclaredField("prefs").apply { isAccessible = true }.get(observer) as SharedPreferences
    }

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        ActiveServer.current()
        activeServerBefore = activeServerPreferences.getString(Preferences.SERVER_ID, null)
        // The library graph keeps the database it met first: that must not be the one of this test.
        LibraryGraph.database
        db = TestDatabases.inMemory(application)
        databaseBefore = instance.get(null) as AppDatabase?
        instance.set(null, db)
        runBlocking(Dispatchers.IO) {
            for ((server, mark) in listOf(A to "A", B to "B")) {
                db.internetRadioStationDao().insert(InternetRadioStationCache("st-1", "$mark station", serverId = server))
            }
        }
        switchTo(A)
        offlineMode.establish(online = false)
    }

    @After
    fun tearDown() {
        shadowOf(Looper.getMainLooper()).idle()
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, activeServerBefore).commit()
        offlineMode.restore()
        instance.set(null, databaseBefore)
        db.close()
        mock.shutdown()
    }

    @Test
    fun whatARadioViewModelKeptOverASwitchShows() {
        val model = RadioViewModel(application, RadioRepository(), MutableLiveData(true), 0L)
        val counts = LibraryGraph.serverChangeCounter.counts
        model.onServerChanges(counts.value)
        val stations = model.internetRadioStations
        val watcher = Observer<List<InternetRadioStation>?> { }
        stations.observeForever(watcher)
        model.loadInternetRadioStations()
        await { stations.value?.map { it.name } == listOf("A station") }
        assertEquals(listOf("A station"), stations.value?.map { it.name })

        switchTo(B)
        model.onServerChanges(counts.value)
        model.loadInternetRadioStations()
        // A read of the saved stations of B, made for this check, ends after any the switch started.
        var ofB = false
        RadioRepository().readSavedStations { ofB = true }
        await { ofB }

        println("A radio view model kept over a switch shows on server B: ${stations.value?.map { it.name }}")
        stations.removeObserver(watcher)
    }

    private fun switchTo(server: String) {
        App.getInstance().preferences.edit().putString(Preferences.SERVER_ID, server).commit()
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, server).commit()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Waits for [condition]; it gives up after a time, and the test goes on with what is there. */
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
    }

    private companion object {
        const val A = "switch-kept-a"
        const val B = "switch-kept-b"
    }
}
