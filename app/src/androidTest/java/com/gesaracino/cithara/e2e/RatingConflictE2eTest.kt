package com.gesaracino.cithara.e2e

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.ProbeProfile
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.e2e.screens.*
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.ui.activity.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call

/** Host-assisted conflict against an isolated synthetic server. The host sets four during the outage. */
@RunWith(AndroidJUnit4::class)
class RatingConflictE2eTest {
    @get:Rule val e2e = E2eRule()
    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val outage by lazy { ServerOutage(e2e.config.server.port) }
    private var songId: String? = null
    private var original: Int? = null
    private val client get() = App.getSubsonicClientInstance(false)
    private fun read(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        val body = response.body()?.subsonicResponse
        check(response.isSuccessful && body?.status == ResponseStatus.OK) { "synthetic server request failed" }
        return body!!
    }
    private fun rating(id: String) = read(client.browsingClient.getSong(id)).song?.userRating ?: 0
    private fun setRating(id: String, stars: Int) { read(client.mediaAnnotationClient.setRating(id, stars)) }

    @After fun cleanup() {
        runCatching { outage.stop() }
        runCatching { scenario?.close() }
        val id = songId
        if (id != null && original != null) runCatching { setRating(id, original!!) }
        if (provisioning.server != null) {
            runCatching { StateReset(provisioning).reset(forgetServerProfile = true) }
            runCatching { provisioning.restore() }
        }
    }

    @Test fun queuedThreeWinsOverHostFourAfterServerReturns() {
        if (InstrumentationRegistry.getArguments().getString("e2eRatingHost") != "true" || !Shell.hasRoot())
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "host rating helper and a rooted emulator are required")
        provisioning.signIn(e2e.config)
        val song = read(client.searchingClient.search3("Closing Shift", 20, 0, 0, 0, 0, 0))
            .searchResult3?.songs?.first { it.title == "Closing Shift" } ?: error("synthetic song missing")
        songId = song.id
        original = rating(song.id)
        setRating(song.id, 2)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown(); HomeRobot().waitForLoaded()
        SearchRobot().open().submit("Closing Shift").waitForTrack("Closing Shift")
        openSongMenu("Closing Shift")
        val dialog = SongMenu.rate()
        Ui.until("the initial rating", Ui.ACTION_TIMEOUT_MS) { dialog.shownStars(scenario!!) == 2 }
        outage.start()
        runBlocking { NetworkGraph.serverReachability.probeNow() }
        Ui.until("the app to detect the server outage", Ui.ACTION_TIMEOUT_MS) { NetworkGraph.offlineMode.current() }
        dialog.setStarsAfterLoad(scenario!!, 2, 3).save()
        awaitMessage(Ui.string(R.string.rating_offline_saved))
        Ui.device.executeShellCommand("settings delete global cithara_e2e_rating_host")
        android.util.Log.i("E2e", "rating-host-four ${song.id}")
        Ui.until("the host to set and read four stars", 120_000) {
            Ui.device.executeShellCommand("settings get global cithara_e2e_rating_host").trim() == "done"
        }
        assertTrue(NetworkGraph.offlineMode.current())
        openSongMenu("Closing Shift")
        val pending = SongMenu.rate()
        Ui.until("the phone to show the queued three stars", Ui.ACTION_TIMEOUT_MS) { pending.shownStars(scenario!!) == 3 }
        pending.cancel()
        outage.stop()
        // Nothing polls while the server is unreachable: this is the user's "Try again".
        runBlocking { NetworkGraph.serverReachability.probeNow(ProbeProfile.USER) }
        Ui.until("the rating outbox to be acknowledged without another request", 120_000) {
            runBlocking { AppDatabase.getInstance().outboxDao().get(provisioning.server!!.serverId, "rating:SONG:${song.id}") == null }
        }
        Ui.device.executeShellCommand("settings delete global cithara_e2e_rating_host")
        android.util.Log.i("E2e", "rating-host-check-three ${song.id}")
        Ui.until("the host to read confirmed three stars", 30_000) {
            Ui.device.executeShellCommand("settings get global cithara_e2e_rating_host").trim() == "confirmed"
        }
        openSongMenu("Closing Shift")
        val confirmed = SongMenu.rate()
        Ui.until("the phone to show the confirmed three stars", Ui.ACTION_TIMEOUT_MS) { confirmed.shownStars(scenario!!) == 3 }
        confirmed.cancel()
    }
}
