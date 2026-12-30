package com.gesaracino.cithara.util

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.service.DownloadHarness
import com.gesaracino.cithara.testutil.network.OfflineModeState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * BS-011-001: a download runs in a network that reaches the music server but has no internet. The download manager is
 * the one the app builds, with the network requirement the app gives it: the test sets none.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class DownloadWithoutInternetTest {
    private val x = DownloadHarness()
    private val host by lazy { x.host("host") }
    private val connectivity by lazy { x.context.getSystemService(ConnectivityManager::class.java) }
    private var networkBefore: NetworkCapabilities? = null

    @Before
    fun setUp() {
        OfflineModeState().establish(online = true)
        x.setUp()
        val entry = x.server("S", host.address)
        x.insert(entry)
        x.signIn(entry)

        // A Wi-Fi that Android could not validate, as a home network without internet is.
        networkBefore = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        val wifi = ShadowNetworkCapabilities.newInstance()
        shadowOf(wifi).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(wifi).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, wifi)
        assertNotEquals(
            "the set-up: for the download library this network does not meet a network requirement",
            0,
            Requirements(Requirements.NETWORK).getNotMetRequirements(x.context),
        )
    }

    @After
    fun tearDown() {
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, networkBefore)
        x.tearDown()
        OfflineModeState().establish(online = true)
    }

    @Test
    fun theDownloadManagerOfTheAppDownloadsInANetworkWithoutInternet() {
        x.manager.resumeDownloads()

        assertDownloads("s1")
    }

    /** The app's own hold on the manager, which decides what a download waits for, lets it run there too. */
    @Test
    fun theHoldOfTheAppLetsItRunInANetworkWithoutInternet() {
        x.manager.pauseDownloads()
        DownloadGate.refresh(x.context)
        x.until("the hold is applied") { !x.manager.downloadsPaused }

        assertDownloads("s1")
    }

    private fun assertDownloads(song: String) {
        x.download("S", song)
        x.idle()

        assertEquals(
            "held back: requirements not met ${x.manager.notMetRequirements}",
            Download.STATE_COMPLETED,
            x.state("S", song),
        )
        assertEquals("sent to the server", listOf(song), x.seen.map { it.id })
    }
}
