package com.gesaracino.cithara.ui.offline

import android.view.LayoutInflater
import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.MutableLiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.ServerProblem
import com.google.android.material.chip.Chip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/**
 * The reusable status chip on the real `view_offline_status_chip` layout, following a status of
 * the test's own (the process-wide feed is the same debounced status in the app), and what a
 * screen reader is told when the status changes.
 */
@RunWith(AndroidJUnit4::class)
class OfflineStatusChipTest {
    private lateinit var activity: FragmentActivity
    private lateinit var chip: Chip
    private val status = MutableLiveData<ConnectionStatus?>(null)
    private val name = MutableLiveData<String?>("Home")
    private val seen = mutableListOf<ConnectionStatus?>()

    private val unreachable = ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT)
    private val problem = ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503))

    @Before
    fun host() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        activity = controller.setup().get()
        chip = LayoutInflater.from(activity).inflate(R.layout.view_offline_status_chip, null) as Chip
    }

    private fun bind(hidden: Int = View.GONE, inToolbar: Boolean = false) =
        OfflineStatusChip.bind(
            chip, activity, activity.supportFragmentManager, name, hidden, inToolbar,
            { seen += it }, status,
        )

    // ---- visibility, text, description

    @Test
    fun onlineHidesTheChip() {
        bind()
        status.value = null
        assertEquals(View.GONE, chip.visibility)
    }

    @Test
    fun aPageThatMustNotMoveKeepsTheChipInvisibleNotGone() {
        bind(hidden = View.INVISIBLE)
        status.value = unreachable
        assertEquals(View.VISIBLE, chip.visibility)
        status.value = null
        assertEquals(View.INVISIBLE, chip.visibility)
    }

    @Test
    fun unreachableShowsOfflineWithTheServerName() {
        bind()
        status.value = unreachable
        assertEquals(View.VISIBLE, chip.visibility)
        assertEquals("Offline · Home", chip.text.toString())
        assertEquals("Offline. Show details", chip.contentDescription.toString())
    }

    @Test
    fun aServerProblemAndSignInNeededHaveTheirOwnWords() {
        bind()
        status.value = problem
        assertEquals("Server problem · Home", chip.text.toString())
        assertEquals("Server problem. Show details", chip.contentDescription.toString())
        status.value = ConnectionStatus.SignInNeeded
        assertEquals("Sign in needed · Home", chip.text.toString())
        assertEquals("Sign in needed. Show details", chip.contentDescription.toString())
    }

    @Test
    fun withoutAServerNameTheStateAloneShows() {
        name.value = null
        bind()
        status.value = ConnectionStatus.NoNetwork
        assertEquals("Offline", chip.text.toString())
    }

    @Test
    fun theNameFollowsTheServerTable() {
        bind()
        status.value = unreachable
        name.value = "Work"
        assertEquals("Offline · Work", chip.text.toString())
    }

    @Test
    fun aPageChipHasA48dpTouchTargetAndTheToolbarChipKeepsItsSize() {
        bind()
        assertTrue(chip.shouldEnsureMinTouchTargetSize())
        val toolbarChip = LayoutInflater.from(activity).inflate(R.layout.view_offline_status_chip, null) as Chip
        OfflineStatusChip.bind(toolbarChip, activity, activity.supportFragmentManager, name, View.INVISIBLE, true, null, status)
        assertFalse(toolbarChip.shouldEnsureMinTouchTargetSize())
    }

    @Test
    fun theToolbarDecidesItsOwnVisibilityAndIsToldTheStatus() {
        bind(hidden = View.INVISIBLE, inToolbar = true)
        chip.visibility = View.INVISIBLE
        status.value = unreachable
        assertEquals("the toolbar shows it", View.INVISIBLE, chip.visibility)
        assertEquals("Offline · Home", chip.text.toString())
        assertEquals(listOf<ConnectionStatus?>(null, unreachable), seen)
    }

    @Test
    fun aTapOpensTheDetailsSheetOnce() {
        val saved = OfflineDetailsSheet.environment
        try {
            val live = MutableLiveData<ConnectionStatus>(unreachable)
            OfflineDetailsSheet.environment = OfflineDetailsSheet.Companion.Environment(
                offline = { true },
                status = { unreachable },
                statusChanges = { live },
                snapshotChanges = { MutableLiveData(null) },
                lastReachedAtMillis = { null },
                libraryUpdatedAtMillis = { null },
                probe = { },
                serverAddress = { "https://music.example.org" },
                countUnsent = { done -> done(0) },
                signOut = { },
                signIn = { },
            )
            bind()
            status.value = unreachable
            chip.performClick()
            activity.supportFragmentManager.executePendingTransactions()
            chip.performClick()
            activity.supportFragmentManager.executePendingTransactions()
            val sheets = activity.supportFragmentManager.fragments.filterIsInstance<OfflineDetailsSheet>()
            assertEquals(1, sheets.size)
        } finally {
            OfflineDetailsSheet.environment = saved
        }
    }

    // ---- announcements

    private fun announcements(vararg values: ConnectionStatus?): List<Int> {
        val announcer = OfflineStatusAnnouncer { "server-a" }
        return values.map { announcer.onStatus(it) }.filter { it != 0 }
    }

    @Test
    fun offlineThenHiddenSpeaksBackOnlineOnce() {
        assertEquals(
            listOf(R.string.offline_announcement, R.string.back_online),
            announcements(null, unreachable, null, null),
        )
    }

    @Test
    fun offlineThenOnlineSpeaksBackOnline() {
        assertEquals(
            listOf(R.string.offline_announcement, R.string.back_online),
            announcements(null, ConnectionStatus.NoNetwork, ConnectionStatus.Online),
        )
    }

    @Test
    fun aFirstValueOfOfflineThenHiddenSpeaksBackOnline() {
        assertEquals(listOf(R.string.back_online), announcements(unreachable, null))
    }

    @Test
    fun aFirstValueOfHiddenSaysNothing() {
        assertEquals(emptyList<Int>(), announcements(null))
        assertEquals(emptyList<Int>(), announcements(ConnectionStatus.Online))
    }

    @Test
    fun serverProblemOrSignInNeededThenHiddenIsSilent() {
        assertEquals(listOf(R.string.problem_announcement), announcements(null, problem, null))
        assertEquals(
            listOf(R.string.sign_in_announcement),
            announcements(null, ConnectionStatus.SignInNeeded, ConnectionStatus.Online),
        )
    }

    @Test
    fun offlineThenServerProblemThenHiddenAnnouncesTheProblemAndThenIsSilent() {
        assertEquals(
            listOf(R.string.offline_announcement, R.string.problem_announcement),
            announcements(null, unreachable, problem, null),
        )
    }

    @Test
    fun aServerSwitchWhileOfflineIsNotAReturn() {
        var server = "server-a"
        val announcer = OfflineStatusAnnouncer { server }
        assertEquals(0, announcer.onStatus(null))
        assertEquals(R.string.offline_announcement, announcer.onStatus(unreachable))
        server = "server-b"
        assertEquals(0, announcer.onStatus(null))
        // The new server then goes offline and comes back: that is a return.
        assertEquals(R.string.offline_announcement, announcer.onStatus(unreachable))
        assertEquals(R.string.back_online, announcer.onStatus(null))
    }

    @Test
    fun aSecondReturnIsSpokenAgain() {
        assertEquals(
            listOf(
                R.string.offline_announcement, R.string.back_online,
                R.string.offline_announcement, R.string.back_online,
            ),
            announcements(null, unreachable, null, unreachable, null),
        )
    }

    @Test
    fun theFirstValueIsNeverAnnounced() {
        assertEquals(emptyList<Int>(), announcements(unreachable))
        assertEquals(emptyList<Int>(), announcements(null, null))
    }

    @Test
    fun eachChangeIsAnnouncedOnce() {
        assertEquals(
            listOf(
                R.string.offline_announcement,
                R.string.problem_announcement,
                R.string.sign_in_announcement,
            ),
            announcements(null, unreachable, problem, ConnectionStatus.SignInNeeded, null),
        )
    }

    @Test
    fun aChangeThatKeepsTheSameWordsIsNotAnnouncedAgain() {
        assertEquals(
            listOf(R.string.offline_announcement),
            announcements(null, ConnectionStatus.NoNetwork, unreachable, ConnectionStatus.NoNetwork),
        )
    }

    @Test
    fun anUnchangedValueIsNotAnnouncedAgain() {
        assertEquals(listOf(R.string.offline_announcement), announcements(null, unreachable, unreachable, unreachable))
    }

    @Test
    fun theWordsAreTheSpokenOnes() {
        assertEquals("Offline", activity.getString(R.string.offline_announcement))
        assertEquals("Back online", activity.getString(R.string.back_online))
        assertEquals("Server problem", activity.getString(R.string.problem_announcement))
        assertEquals("Sign in needed", activity.getString(R.string.sign_in_announcement))
    }

    @Test
    fun attachedToTheActivityItAnnouncesOnceAndANewActivityStartsFromTheCurrentValue() {
        val spoken = mutableListOf<Int>()
        OfflineStatusAnnouncer.attach(activity, status, { "server-a" }) { spoken += it }
        status.value = null
        status.value = unreachable
        assertEquals(listOf(R.string.offline_announcement), spoken)

        // A rotation: the new activity attaches while offline and says nothing, then follows.
        val rotated = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val spokenAfter = mutableListOf<Int>()
        OfflineStatusAnnouncer.attach(rotated, status, { "server-a" }) { spokenAfter += it }
        assertEquals(emptyList<Int>(), spokenAfter)
        status.value = null
        assertEquals("the baseline was Offline, so the return is spoken", listOf(R.string.back_online), spokenAfter)
        spokenAfter.clear()
        status.value = problem
        assertEquals(listOf(R.string.problem_announcement), spokenAfter)
    }
}
