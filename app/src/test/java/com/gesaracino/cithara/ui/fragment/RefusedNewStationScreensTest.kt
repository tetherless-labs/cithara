package com.gesaracino.cithara.ui.fragment

import android.content.DialogInterface
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.button.MaterialButtonToggleGroup
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.dialog.RadioEditorDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** What the screens show of a new station that the server has definitively refused. */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class RefusedNewStationScreensTest : RealScreenTest() {
    @get:Rule
    val specification = SpecificationRule()

    @Test
    @KnownDeviation(
        specification = "BS-003-005",
        expectedFailureMessage = "^the stations of the server on the Radio tab " +
            "expected:<\\[Aurora Radio, Meridian Radio]> " +
            "but was:<\\[Aurora Radio, Meridian Radio, Night Owl Radio]>$",
    )
    fun aRefusedNewStationIsAWaitingChangeAndNotAStationOfTheServer() {
        val creations = AtomicInteger()
        val creationSent = CountDownLatch(1).also { latches += it }
        val listReadAgain = CountDownLatch(1).also { latches += it }
        // The second station is renamed on the server after the refusal: its new name on the screen shows that the list
        // there is from a read made after it.
        val renamed = AtomicBoolean()
        server.otherwise = { operation ->
            when (operation) {
                "getInternetRadioStations" -> {
                    val second = if (renamed.get()) "Meridian Radio" else "Harbour Radio"
                    if (renamed.get()) listReadAgain.countDown()
                    server.ok(
                        ""","internetRadioStations":{"internetRadioStation":[""" +
                            """{"id":"r1","name":"Aurora Radio","streamUrl":"http://radio.example/1"},""" +
                            """{"id":"r2","name":"$second","streamUrl":"http://radio.example/2"}]}""",
                    )
                }
                // "Not allowed", inside a successful HTTP answer: a definitive refusal.
                "createInternetRadioStation" -> {
                    creations.incrementAndGet()
                    creationSent.countDown()
                    MockResponse.Builder().addHeader("Content-Type", "application/json")
                        .body(
                            """{"subsonic-response":{"status":"failed","version":"1.16.1",""" +
                                """"error":{"code":50,"message":"Not allowed"}}}""",
                        ).build()
                }
                else -> null
            }
        }
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        openRadioTab()
        runUntil("the two stations of the server are shown") {
            stationRows() == listOf("Aurora Radio", "Harbour Radio")
        }

        // The user adds a station in the editor.
        shown(R.id.internet_radio_station_pre_text_view).single().performClick()
        var editor: AlertDialog? = null
        runUntil("the editor is open") {
            editor = all(activity.supportFragmentManager).filterIsInstance<RadioEditorDialog>()
                .singleOrNull()?.dialog as AlertDialog?
            editor?.isShowing == true
        }
        val dialog = editor!!
        assertEquals(
            "set-up: the station is saved to the server",
            R.id.radio_source_server,
            dialog.findViewById<MaterialButtonToggleGroup>(R.id.radio_source_toggle)!!.checkedButtonId,
        )
        dialog.findViewById<EditText>(R.id.internet_radio_station_name_text_view)!!.setText("Night Owl Radio")
        dialog.findViewById<EditText>(R.id.internet_radio_station_stream_url_text_view)!!
            .setText("http://radio.example/night")
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()

        // The app's outbox sends it, and the server refuses it.
        runUntil("the creation reaches the server") { creationSent.count == 0L }
        runUntil("the change is recorded as refused") { changeStates() == listOf("refused") }
        assertEquals("set-up: creations sent", 1, creations.get())
        runUntil("the editor is closed") { !dialog.isShowing }

        // The user refreshes the list by holding its title.
        renamed.set(true)
        runUntil("the title of the list is shown") { listTitle() != null }
        assertTrue("set-up: the title takes a long press", listTitle()!!.performLongClick())
        runUntil("the list is read again") { listReadAgain.count == 0L }
        runUntil("the new answer is shown") { "Meridian Radio" in stationRows() }

        (activity as MainActivity).openPendingChanges()
        runUntil("the waiting change is shown") { texts(R.id.pending_change_name) == listOf("Night Owl Radio") }
        val state = texts(R.id.pending_change_state).single()
        assertTrue(
            "the waiting change says that it was not accepted: $state",
            state in listOf(text(R.string.pending_change_state_refused), text(R.string.pending_change_state_not_allowed)),
        )
        val discard = shown(R.id.pending_change_discard).single()
        assertTrue("Discard can be used", discard.isEnabled)

        activity.navController.navigateUp()
        runUntil("the Home screen is back") { shown(R.id.pending_change_name).isEmpty() && homePager() != null }
        openRadioTab()
        runUntil("the stations of the server are shown again") {
            stationRows().containsAll(listOf("Aurora Radio", "Meridian Radio"))
        }
        assertEquals("set-up: creations sent", 1, creations.get())
        assertEquals("set-up: the change is still refused", listOf("refused"), changeStates())
        assertEquals(
            "the stations of the server on the Radio tab",
            listOf("Aurora Radio", "Meridian Radio"),
            stationRows(),
        )
    }

    private fun homePager(): ViewPager2? = all(activity.supportFragmentManager)
        .singleOrNull { it is HomeFragment }?.view?.findViewById(R.id.homeViewPager)

    private fun openRadioTab() {
        runUntil("the Home screen is there") { (homePager()?.adapter?.itemCount ?: 0) > 2 }
        homePager()!!.setCurrentItem(2, false)
    }

    private fun shown(id: Int): List<View> = inWindow(id)

    private fun texts(id: Int) = shown(id).map { (it as TextView).text.toString() }

    private fun listTitle(): View? = shown(R.id.internet_radio_station_title_row).singleOrNull()
        ?.findViewById(R.id.internet_radio_station_title_text_view)

    /** The names of the rows of the list of stations; empty while a station of the list has no row on the screen. */
    private fun stationRows(): List<String> {
        val list = shown(R.id.internet_radio_station_recycler_view).singleOrNull() as RecyclerView? ?: return emptyList()
        if (list.childCount != list.adapter?.itemCount) return emptyList()
        return (0 until list.childCount).map {
            list.getChildAt(it).findViewById<TextView>(R.id.internet_radio_station_title_text_view).text.toString()
        }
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
