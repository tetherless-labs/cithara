package com.gesaracino.cithara.ui.fragment

import android.content.DialogInterface
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.viewpager2.widget.ViewPager2
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.dialog.RadioEditorDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * What the Radio tab shows after the user discards an edit of a station that another device had changed, when the
 * screen last read the list before that change.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class DiscardedStationEditScreenTest : RealScreenTest() {
    @get:Rule
    val specification = SpecificationRule()

    @Test
    @KnownDeviation(
        specification = "BS-003-014",
        expectedFailureMessage = "^the names on the station rows after Discard " +
            "expected:<\\[Borealis Radio, Meridian Radio]> " +
            "but was:<\\[Aurora Radio, Meridian Radio]>$",
    )
    fun afterDiscardingAnEditOfAStationChangedElsewhereTheRowShowsTheServersValue() {
        // The server's two names. The second station is renamed when the user saves, so that the screen shows when it
        // has the answer of its read made after that; the user never touches it.
        val first = ServerName("Aurora Radio")
        val second = ServerName("Harbour Radio")
        // Opened once the other device has changed the first station.
        val changedElsewhere = CountDownLatch(1).also { latches += it }
        val comparisonAsked = AtomicBoolean()
        val comparisonReads = AtomicInteger()
        val writes = CopyOnWriteArrayList<String>()
        val inner = mock.dispatcher
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val operation = request.requestUrl!!.pathSegments.last().removeSuffix(".view")
                // create, update and delete: the only names that end so.
                if (operation.endsWith("InternetRadioStation")) writes += operation
                if (operation != "getInternetRadioStations") return inner.dispatch(request)
                // Only the comparison made before a change is sent forbids storing the answer; the screen's read does
                // not. It is answered only after the other device's change.
                if (request.headers["Cache-Control"]?.contains("no-store") == true) {
                    comparisonReads.incrementAndGet()
                    comparisonAsked.set(true)
                    changedElsewhere.await(30, TimeUnit.SECONDS)
                }
                return server.ok(
                    ""","internetRadioStations":{"internetRadioStation":[""" +
                        """{"id":"r1","name":"${first.value}","streamUrl":"http://radio.example/1"},""" +
                        """{"id":"r2","name":"${second.value}","streamUrl":"http://radio.example/2"}]}""",
                )
            }
        }
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        openRadioTab()
        runUntil("the two stations of the server are shown") {
            stationRows() == listOf("Aurora Radio", "Harbour Radio")
        }

        // The user edits the first station's name in the real editor and saves.
        stationList()!!.getChildAt(0).performLongClick()
        var editor: AlertDialog? = null
        runUntil("the editor is open") {
            editor = all(activity.supportFragmentManager).filterIsInstance<RadioEditorDialog>()
                .singleOrNull()?.dialog as AlertDialog?
            editor?.isShowing == true
        }
        val dialog = editor!!
        val name = dialog.findViewById<EditText>(R.id.internet_radio_station_name_text_view)!!
        assertEquals("set-up: the editor holds the station", "Aurora Radio", name.text.toString())
        name.setText("Aurora Radio Live")
        second.value = "Meridian Radio"
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()

        // The screen's read after the editor closed has the old value; the comparison is still unanswered.
        runUntil("the editor is closed and the screen has its new answer") {
            !dialog.isShowing && "Meridian Radio" in stationRows()
        }
        runUntil("the comparison reaches the server") { comparisonAsked.get() }
        assertEquals("set-up: the change waits for the comparison", 1, changeStates().size)
        // Now the other device renames the station, and only then the comparison is answered.
        first.value = "Borealis Radio"
        changedElsewhere.countDown()

        runUntil("the change is in conflict") { changeStates() == listOf("conflict") }
        runUntil("the question is on the screen") { shown(R.id.internet_radio_station_conflict_card).size == 1 }
        val row = stationList()!!.getChildAt(0)
        assertEquals("set-up: the row of the question", "Aurora Radio Live", title(row))
        assertEquals(
            "set-up: the question is on the station's row",
            true,
            row.findViewById<View>(R.id.internet_radio_station_conflict_card).isShown,
        )
        val discard = row.findViewById<TextView>(R.id.action_message_primary)
        assertEquals("set-up: the action offered", text(R.string.radio_conflict_discard), discard.text.toString())
        assertEquals("set-up: no station was written", emptyList<String>(), writes.toList())
        assertEquals("set-up: comparisons made", 1, comparisonReads.get())
        quiet()

        discard.performClick()
        runUntil("the waiting change and its question are gone") {
            changeStates().isEmpty() && shown(R.id.internet_radio_station_conflict_card).isEmpty() &&
                "Aurora Radio Live" !in stationRows()
        }
        quiet()

        assertEquals("no waiting change", emptyList<String>(), changeStates())
        assertEquals("no question", 0, shown(R.id.internet_radio_station_conflict_card).size)
        assertEquals(
            "no pending label: the rows show the addresses alone",
            listOf("http://radio.example/1", "http://radio.example/2"),
            shown(R.id.internet_radio_station_subtitle_text_view).map { (it as TextView).text.toString() },
        )
        assertEquals("no station was written on the server", emptyList<String>(), writes.toList())
        // Nothing here asks for a new read of the list, and nothing forbids the app one: only what the rows show counts.
        assertEquals(
            "the names on the station rows after Discard",
            listOf(first.value, second.value),
            stationRows(),
        )
    }

    /** A name the server holds, read on the server's threads. */
    private class ServerName(@Volatile var value: String)

    private fun homePager(): ViewPager2? = all(activity.supportFragmentManager)
        .singleOrNull { it is HomeFragment }?.view?.findViewById(R.id.homeViewPager)

    private fun openRadioTab() {
        runUntil("the Home screen is there") { (homePager()?.adapter?.itemCount ?: 0) > 2 }
        homePager()!!.setCurrentItem(2, false)
    }

    private fun shown(id: Int): List<View> = inWindow(id)

    private fun stationList() = shown(R.id.internet_radio_station_recycler_view).singleOrNull() as RecyclerView?

    private fun title(row: View) =
        row.findViewById<TextView>(R.id.internet_radio_station_title_text_view).text.toString()

    /** The names of the rows of the list of stations; empty while a station of the list has no row on the screen. */
    private fun stationRows(): List<String> {
        val list = stationList() ?: return emptyList()
        if (list.childCount != list.adapter?.itemCount) return emptyList()
        return (0 until list.childCount).map { title(list.getChildAt(it)) }
    }

    private fun changeStates() = runBlocking(Dispatchers.IO) {
        LibraryGraph.database.outboxDao().forServer(subsonic.serverId).map { it.state }
    }

    /**
     * Runs the main looper, its clock included, until [done] holds. The time limit only guards against hanging.
     */
    private fun runUntil(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (true) {
            after(16)
            if (done()) return
            check(System.nanoTime() < deadline) { "Timed out: $what" }
            Thread.yield()
        }
    }
}
