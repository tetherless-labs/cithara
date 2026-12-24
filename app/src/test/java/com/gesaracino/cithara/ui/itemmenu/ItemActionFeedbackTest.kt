package com.gesaracino.cithara.ui.itemmenu

import android.app.Activity
import android.content.Context
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.repository.AssetLookup
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import com.gesaracino.cithara.util.AssetLinkOutcome
import com.gesaracino.cithara.util.Preferences
import com.google.android.material.snackbar.Snackbar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast
import java.time.Duration
import java.util.function.BooleanSupplier
import java.util.function.Consumer

/**
 * What the item sheets and the screens that start songs say when the server is needed (OUX-1.07).
 * The sheets need `MainActivity`, so the decisions they all go through ([ServerActions], which the
 * song, album, artist and playlist row sheets, the artist page and Discovery call) are tested here
 * with a fake repository and `OfflineNotice.offlineSource = { true }`: offline an instant mix shows the
 * offline text and calls no repository method; a failure shows one text; every ending says something.
 */
@RunWith(AndroidJUnit4::class)
class ItemActionFeedbackTest {
    @get:org.junit.Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val realSource = OfflineNotice.offlineSource
    private val realConnected = ServerActions.deviceConnectedSource
    private val songs = listOf(Child("a"), Child("b"))

    @Before
    fun online() {
        OfflineNotice.offlineSource = { false }
    }

    @After
    fun restore() {
        OfflineNotice.offlineSource = realSource
        ServerActions.deviceConnectedSource = realConnected
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    }

    private fun offline() {
        OfflineNotice.offlineSource = { true }
    }

    private fun activity(): Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun text(id: Int) = context.getString(id)

    private fun toast() = ShadowToast.getTextOfLatestToast()

    /** A repository that says what was asked of it and ends the way the test scripts. */
    private class FakeMix(private val failed: Boolean?, private val posted: List<Child>?) : ServerActions.Source {
        var calls = 0

        override fun load(onOutcome: Consumer<Boolean>): LiveData<List<Child>> {
            calls++
            val live = MutableLiveData<List<Child>>()
            if (posted != null) live.value = posted
            if (failed != null) onOutcome.accept(failed)
            return live
        }
    }

    // ---- Instant mix (song, album and artist sheets; the artist page's Mix button)

    @Test
    fun offlineAnInstantMixSaysSoAndCallsNoRepositoryMethod() {
        offline()
        val mix = FakeMix(failed = false, posted = songs)
        var started = false

        ServerActions.startMix(activity(), null, mix) { started = true }

        assertEquals(text(R.string.action_needs_server_offline), toast())
        assertEquals(text(R.string.home_mix_offline), toast())
        assertEquals("no request leaves offline", 0, mix.calls)
        assertTrue(!started)
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test
    fun onlineAnInstantMixSaysItIsStartingThenHandsOverTheSongs() {
        val mix = FakeMix(failed = false, posted = songs)
        var handed: List<Child>? = null

        ServerActions.startMix(activity(), null, mix) { handed = it }

        assertEquals(1, mix.calls)
        assertSame(songs, handed)
        assertEquals(text(R.string.bottom_sheet_generating_instant_mix), toast())
    }

    @Test
    fun anInstantMixThatFailedSaysSo() {
        val mix = FakeMix(failed = true, posted = null)
        var started = false

        ServerActions.startMix(activity(), null, mix) { started = true }

        assertEquals(text(R.string.home_mix_failed), toast())
        assertTrue(!started)
    }

    @Test
    fun aFailureThatMadeTheAppOfflineSaysOffline() {
        val mix = object : ServerActions.Source {
            override fun load(onOutcome: Consumer<Boolean>): LiveData<List<Child>> {
                offline() // the reachability check runs before the failure is reported
                onOutcome.accept(true)
                return MutableLiveData()
            }
        }

        ServerActions.startMix(activity(), null, mix) { }

        assertEquals(text(R.string.action_needs_server_offline), toast())
    }

    @Test
    fun anInstantMixAnsweredWithNoSongsSaysNoSongs() {
        ServerActions.startMix(activity(), null, FakeMix(failed = false, posted = emptyList())) { }

        assertEquals(text(R.string.home_mix_no_songs), toast())
    }

    @Test
    fun anInstantMixThatEndsAfterItReturnedIsHandledToo() {
        val live = MutableLiveData<List<Child>>()
        var report: Consumer<Boolean>? = null
        var handed: List<Child>? = null

        ServerActions.startMix(activity(), null, { onOutcome -> report = onOutcome; live }) { handed = it }
        assertNull(handed)

        live.value = songs
        report!!.accept(false)

        assertSame(songs, handed)
    }

    // ---- an instant mix answered after a change of account

    @Test
    fun aMixAnsweredAfterAChangeOfAccountHandsOverNothingAndSaysNothingMore() = signedIn {
        val changes = listOf(
            "another user" to { Preferences.setUser("another-user") },
            "another address" to { Preferences.setServer("http://elsewhere.invalid") },
            "another server" to { serverId = "server-2" },
        )
        val answers = listOf("songs" to (false to songs), "no songs" to (false to emptyList()), "failure" to (true to null))
        val expected = mutableListOf<String>()
        val seen = mutableListOf<String>()

        for ((change, apply) in changes) {
            for ((answer, outcome) in answers) {
                signIn()
                ShadowToast.reset()
                val mix = LateMix()
                var handed = 0
                ServerActions.startMix(activity(), null, mix) { handed++ }

                apply()
                mix.answer(outcome.first, outcome.second)

                expected += "$change, $answer: handed 0, said [${text(R.string.bottom_sheet_generating_instant_mix)}] 1"
                seen += "$change, $answer: handed $handed, said [${toast()}] ${ShadowToast.shownToastCount()}"
            }
        }

        assertEquals(expected.joinToString("\n"), seen.joinToString("\n"))
    }

    @Test
    fun aMixAnsweredLateForTheSameAccountIsHandedOverOnce() = signedIn {
        signIn()
        val mix = LateMix()
        val handed = mutableListOf<List<Child>>()
        ServerActions.startMix(activity(), null, mix) { handed += it }
        assertTrue(handed.isEmpty())

        mix.answer(failed = false, posted = songs)

        assertEquals(listOf(songs), handed)
        assertEquals(1, ShadowToast.shownToastCount())
    }

    /** A mix that is answered when the test says. */
    private class LateMix : ServerActions.Source {
        private val live = MutableLiveData<List<Child>>()
        private var report: Consumer<Boolean>? = null

        override fun load(onOutcome: Consumer<Boolean>): LiveData<List<Child>> {
            report = onOutcome
            return live
        }

        fun answer(failed: Boolean, posted: List<Child>?) {
            if (posted != null) live.value = posted
            report!!.accept(failed)
        }
    }

    private var serverId = "server-1"

    private fun signIn() {
        serverId = "server-1"
        Preferences.setServer("http://library.invalid")
        Preferences.setUser("user")
    }

    /** Runs [body] with [serverId] as the server in use, and puts the address and the user name back. */
    private fun signedIn(body: () -> Unit) {
        val address = Preferences.getServer()
        val user = Preferences.getUser()
        Mockito.mockStatic(ActiveServer::class.java).use { active ->
            active.`when`<String?> { ActiveServer.current() }.thenAnswer { serverId }
            try {
                body()
            } finally {
                Preferences.setServer(address)
                Preferences.setUser(user)
            }
        }
    }

    // ---- where the message goes: inside a sheet that stays open, on the activity otherwise

    private fun attachedSheet(): CoordinatorLayout {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.AppTheme)
        val sheet = CoordinatorLayout(activity)
        activity.setContentView(sheet)
        shadowOf(Looper.getMainLooper()).idle()
        return sheet
    }

    private fun barText(sheet: CoordinatorLayout): String {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val bar = (0 until sheet.childCount).map { sheet.getChildAt(it) }.single { it is Snackbar.SnackbarLayout }
        return bar.findViewById<android.widget.TextView>(com.google.android.material.R.id.snackbar_text).text.toString()
    }

    @Test
    fun aSheetThatStaysOpenShowsTheOfflineTextInsideItAndNotOnTheActivity() {
        offline()
        val sheet = attachedSheet()
        val mix = FakeMix(failed = false, posted = songs)

        ServerActions.startMix(sheet.context as Activity, sheet, mix) { }

        assertEquals(text(R.string.action_needs_server_offline), barText(sheet))
        assertEquals(0, mix.calls)
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun aSheetThatStaysOpenShowsTheFailureInsideIt() {
        val sheet = attachedSheet()

        ServerActions.startMix(sheet.context as Activity, sheet, FakeMix(failed = true, posted = null)) { }

        assertEquals(text(R.string.home_mix_failed), barText(sheet))
    }

    // ---- songs that may be saved (album and artist sheets, playlist row, artist page)

    @Test
    fun withNoSongsToGiveTheActionSaysTheOfflineSentenceOfflineAndTheLoadFailureOtherwise() {
        var ran = false
        val loader = ServerActions.Loader { _, onFailed -> onFailed.run() }

        offline()
        ServerActions.withSongs(activity(), null, loader) { ran = true }
        assertEquals(text(R.string.action_needs_server_offline), toast())

        OfflineNotice.offlineSource = { false }
        ServerActions.withSongs(activity(), null, loader) { ran = true }
        assertEquals(text(R.string.action_load_songs_failed), toast())

        assertTrue(!ran)
        assertEquals(2, ShadowToast.shownToastCount())
    }

    @Test
    fun anAnswerWithNoSongsAlsoSaysSomething() {
        ServerActions.withSongs(activity(), null, { onSongs, _ -> onSongs.accept(emptyList()) }) { throw AssertionError("nothing to do") }

        assertEquals(text(R.string.action_load_songs_failed), toast())
    }

    @Test
    fun theSongsReachTheActionOnceAndSayNothingElse() {
        var handed = 0
        ServerActions.withSongs(activity(), null, { onSongs, onFailed -> onSongs.accept(songs); onFailed.run() }) { handed++ }

        assertEquals(1, handed)
        assertNull("a late failure after the songs says nothing", ShadowToast.getLatestToast())
    }

    @Test
    fun aFailureIsSaidOnceEvenIfTheLoaderEndsTwice() {
        ServerActions.withSongs(activity(), null, { _, onFailed -> onFailed.run(); onFailed.run() }) { }

        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test
    fun songsFromTheServerOnlyAskNothingOffline() {
        offline()
        val source = FakeMix(failed = false, posted = songs)
        var ran = false

        ServerActions.withServerSongs(activity(), null, source) { ran = true }

        assertEquals(text(R.string.action_needs_server_offline), toast())
        assertEquals(0, source.calls)
        assertTrue(!ran)
    }

    @Test
    fun songsFromTheServerOnlyReachTheActionOnline() {
        var handed: List<Child>? = null

        ServerActions.withServerSongs(activity(), null, FakeMix(failed = false, posted = songs)) { handed = it }
        assertSame(songs, handed)

        ServerActions.withServerSongs(activity(), null, FakeMix(failed = true, posted = null)) { throw AssertionError("failed") }
        assertEquals(text(R.string.action_load_songs_failed), toast())
    }

    // ---- offline with a network (the server is unreachable): no request, the saved songs at once

    private class CountingLoader(private val songs: List<Child>?) : ServerActions.Loader {
        var calls = 0

        override fun load(onSongs: Consumer<List<Child>>, onFailed: Runnable) {
            calls++
            if (songs != null) onSongs.accept(songs) else onFailed.run()
        }
    }

    @Test
    fun offlineWithANetworkASavedCopyReachesTheActionAndTheServerLoaderIsNeverCalled() {
        offline()
        ServerActions.deviceConnectedSource = BooleanSupplier { true }
        val server = CountingLoader(listOf(Child("from-server")))
        val saved = CountingLoader(songs)
        var handed: List<Child>? = null

        ServerActions.withSongs(activity(), null, server, saved) { handed = it }

        assertSame(songs, handed)
        assertEquals(0, server.calls)
        assertEquals(1, saved.calls)
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun offlineWithANetworkAndNoSavedCopySaysTheOfflineSentenceAtOnceAndAsksNoServer() {
        offline()
        ServerActions.deviceConnectedSource = BooleanSupplier { true }
        val server = CountingLoader(songs)

        ServerActions.withSongs(activity(), null, server, CountingLoader(null)) { throw AssertionError("none saved") }
        assertEquals(text(R.string.action_needs_server_offline), toast())

        ServerActions.withSongs(activity(), null, server, null) { throw AssertionError("no saved source") }
        assertEquals(text(R.string.action_needs_server_offline), toast())

        assertEquals(0, server.calls)
        assertEquals(2, ShadowToast.shownToastCount())
    }

    @Test
    fun offlineWithNoNetworkTheServerLoaderRunsAsBefore() {
        offline()
        ServerActions.deviceConnectedSource = BooleanSupplier { false }
        val server = CountingLoader(songs)
        val saved = CountingLoader(listOf(Child("saved")))
        var handed: List<Child>? = null

        ServerActions.withSongs(activity(), null, server, saved) { handed = it }

        assertSame(songs, handed)
        assertEquals(1, server.calls)
        assertEquals(0, saved.calls)
    }

    @Test
    fun onlineTheServerLoaderRunsAsBeforeWhateverTheNetworkSays() {
        val saved = CountingLoader(listOf(Child("saved")))
        for (connected in listOf(true, false)) {
            ServerActions.deviceConnectedSource = BooleanSupplier { connected }
            val server = CountingLoader(songs)
            var handed: List<Child>? = null

            ServerActions.withSongs(activity(), null, server, saved) { handed = it }

            assertSame(songs, handed)
            assertEquals(1, server.calls)
        }
        assertEquals(0, saved.calls)
    }

    @Test
    fun aSheetThatStaysOpenShowsAFailedLoadInsideIt() {
        val sheet = attachedSheet()

        ServerActions.withSongs(sheet.context as Activity, sheet, { _, onFailed -> onFailed.run() }) { }

        assertEquals(text(R.string.action_load_songs_failed), barText(sheet))
        assertNull(ShadowToast.getLatestToast())
    }

    // ---- Go to album (song sheet): opens the page with the id whenever the album is not gone

    @Test
    fun goToAlbumOpensTheFoundAlbumAndTheIdAloneWhenNothingCouldBeAsked() {
        val found = AlbumID3(id = "al1", name = "Found")

        assertSame(found, AssetLinkOutcome.albumToOpen(AssetLookup.found(found), "al1", "Name"))

        val fromId = AssetLinkOutcome.albumToOpen(AssetLookup.unreachable(), "al1", "Name")
        assertEquals("al1", fromId!!.id)
        assertEquals("Name", fromId.name)
    }

    @Test
    fun goToAlbumRefusesAnAlbumThatIsGoneAndOneWithNoId() {
        assertNull(AssetLinkOutcome.albumToOpen(AssetLookup.notFound(), "al1", "Name"))
        assertNull(AssetLinkOutcome.albumToOpen(AssetLookup.unreachable(), null, "Name"))
        assertNull(AssetLinkOutcome.albumToOpen(AssetLookup.unreachable(), "", "Name"))
    }
}
