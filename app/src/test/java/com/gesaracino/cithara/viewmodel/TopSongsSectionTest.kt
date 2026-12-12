package com.gesaracino.cithara.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.Observer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.model.Chronology
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Home's "Your top songs" (TOP-1): the window of each period, and the section over a real
 * in-memory history. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
class TopSongsSectionTest {
    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private lateinit var db: AppDatabase
    private var now = NOW
    private val sourceCalls = CopyOnWriteArrayList<Pair<String, Long>>()
    private val activeQueries = AtomicInteger(0)
    private var server = "server-a"
    private val locale = Locale.getDefault()
    private val zone = TimeZone.getDefault()

    @Before
    fun setUp() {
        db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
    }

    @After
    fun tearDown() {
        db.close()
        Locale.setDefault(locale)
        TimeZone.setDefault(zone)
    }

    private fun section() = TopSongsSection(
        source = { s, since ->
            sourceCalls += s to since
            Counted(db.chronologyDao().getTopSince(s, since))
        },
        server = { server },
        now = { now },
    )

    /** A query that says how many of them are being observed at once. */
    private inner class Counted(inner: LiveData<List<Chronology>>) : MediatorLiveData<List<Chronology>>() {
        init {
            addSource(inner) { value = it }
        }

        override fun onActive() {
            activeQueries.incrementAndGet()
            super.onActive()
        }

        override fun onInactive() {
            super.onInactive()
            activeQueries.decrementAndGet()
        }
    }

    private fun played(id: String, timestamp: Long, on: String = "server-a") =
        db.chronologyDao().savePlay(Chronology(id = id, timestamp = timestamp, server = on))

    private fun daysAgo(days: Long) = NOW - TimeUnit.DAYS.toMillis(days)

    private class Watcher(items: LiveData<List<Chronology>>) {
        val lists = CopyOnWriteArrayList<List<String>>()
        private val observer = Observer<List<Chronology>> { lists += it.map { c -> c.id } }
        private val live = items

        init {
            live.observeForever(observer)
        }

        fun stop() = live.removeObserver(observer)

        fun last(): List<String>? = lists.lastOrNull()
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!condition()) {
            assertTrue("timed out waiting for $what", System.nanoTime() < deadline)
            Thread.sleep(20)
        }
    }

    // ---- The window

    private fun days(since: Long, now: Long) = TimeUnit.MILLISECONDS.toDays(now - since)

    private fun at(locale: Locale, year: Int, month: Int, day: Int): Long {
        Locale.setDefault(locale)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        return Calendar.getInstance(TimeZone.getTimeZone("UTC"), locale).apply {
            clear()
            set(year, month, day, 12, 0, 0)
        }.timeInMillis
    }

    private fun assertWindowsAt(now: Long) {
        assertEquals(7L, days(TopSongsSection.since(now, TopSongsSection.PERIOD_WEEK), now))
        assertEquals(30L, days(TopSongsSection.since(now, TopSongsSection.PERIOD_MONTH), now))
        assertEquals(365L, days(TopSongsSection.since(now, TopSongsSection.PERIOD_YEAR), now))
        // Exact, not rounded down.
        assertEquals(now - 7 * 86_400_000L, TopSongsSection.since(now, TopSongsSection.PERIOD_WEEK))
    }

    @Test
    fun theWindowsInEnglishOnTheTurnOfTheYear() {
        // Week 1 of 2027 in en_US: the calendar's WEEK_OF_YEAR minus 1 gave 371 days.
        assertWindowsAt(at(Locale.US, 2026, Calendar.DECEMBER, 30))
    }

    @Test
    fun theWindowsInItalianOnTheTurnOfTheYear() {
        // Week 53 in it_IT: the calendar's WEEK_OF_YEAR minus 1 gave a negative window.
        assertWindowsAt(at(Locale.ITALY, 2027, Calendar.JANUARY, 2))
    }

    @Test
    fun theWindowsOnANormalDay() {
        assertWindowsAt(at(Locale.US, 2026, Calendar.NOVEMBER, 30))
        assertWindowsAt(at(Locale.ITALY, 2026, Calendar.NOVEMBER, 30))
    }

    @Test
    fun anUnknownPeriodIsTheWeek() {
        assertEquals(TopSongsSection.since(NOW, TopSongsSection.PERIOD_WEEK), TopSongsSection.since(NOW, 99))
    }

    // ---- The section

    @Test
    fun itStartsOnTheWeek() {
        val section = section()

        assertEquals(TopSongsSection.PERIOD_WEEK, section.period.value)
        assertEquals(daysAgo(7), section.since)
    }

    @Test
    fun aPlaySavedWhileHomeIsOpenAppearsWithoutAskingAgain() {
        played("old-enough", daysAgo(3))
        val section = section()
        val watcher = Watcher(section.items)
        try {
            waitUntil("the first list") { watcher.last() == listOf("old-enough") }
            val calls = sourceCalls.size

            played("just-now", NOW + 5_000)

            waitUntil("the new list") { watcher.last()?.contains("just-now") == true }
            assertEquals(listOf("just-now", "old-enough"), watcher.last())
            // The same query delivered it: the window was not asked for again.
            assertEquals(calls, sourceCalls.size)
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun pickingTheYearAfterTheWeekLeavesTheYearsListEvenAfterAPlay() {
        played("this-week", daysAgo(2))
        played("this-month", daysAgo(20))
        played("this-year", daysAgo(200))
        played("too-old", daysAgo(400))
        val section = section()
        val watcher = Watcher(section.items)
        try {
            waitUntil("the week") { watcher.last() == listOf("this-week") }

            section.setPeriod(TopSongsSection.PERIOD_YEAR)
            waitUntil("the year") { watcher.last() == listOf("this-week", "this-month", "this-year") }

            played("new-play", NOW + 1_000)
            waitUntil("the new play") { watcher.last()?.contains("new-play") == true }
            // The year's list with the new play: no list of the week overwrites it.
            assertEquals(listOf("new-play", "this-week", "this-month", "this-year"), watcher.last())
            Thread.sleep(300)
            assertEquals(listOf("new-play", "this-week", "this-month", "this-year"), watcher.last())
            assertEquals(TopSongsSection.PERIOD_YEAR, section.period.value)
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun pickingAPeriodTwiceLeavesOneQuery() {
        played("t1", daysAgo(2))
        val section = section()
        val watcher = Watcher(section.items)
        try {
            waitUntil("the first list") { watcher.last() != null }
            assertEquals(1, activeQueries.get())

            section.setPeriod(TopSongsSection.PERIOD_MONTH)
            section.setPeriod(TopSongsSection.PERIOD_MONTH)
            section.setPeriod(TopSongsSection.PERIOD_YEAR)
            section.setPeriod(TopSongsSection.PERIOD_YEAR)
            waitUntil("the year") { sourceCalls.last().second == daysAgo(365) && watcher.last() != null }

            assertEquals(1, activeQueries.get())
        } finally {
            watcher.stop()
        }
        assertEquals(0, activeQueries.get())
    }

    @Test
    fun noQueryRunsWhileNobodyObserves() {
        val section = section()

        section.setPeriod(TopSongsSection.PERIOD_MONTH)
        section.refresh()

        assertEquals(0, activeQueries.get())
    }

    @Test
    fun aRefreshMovesTheWindowToNow() {
        val section = section()
        val watcher = Watcher(section.items)
        try {
            waitUntil("the first list") { watcher.last() != null }
            assertEquals(daysAgo(7), section.since)

            now = NOW + TimeUnit.DAYS.toMillis(3)
            section.refresh()

            assertEquals(daysAgo(4), section.since)
            waitUntil("the query of the new window") { sourceCalls.last().second == daysAgo(4) }
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun aRefreshDropsAPlayThatFellOutOfTheWeek() {
        played("six-days-ago", daysAgo(6))
        val section = section()
        val watcher = Watcher(section.items)
        try {
            waitUntil("the first list") { watcher.last() == listOf("six-days-ago") }

            now = NOW + TimeUnit.DAYS.toMillis(3)
            section.refresh()

            waitUntil("the list of the moved window") { watcher.last() == emptyList<String>() }
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun reloadTakesTheActiveServerAgain() {
        played("mine", daysAgo(1), on = "server-a")
        played("theirs", daysAgo(1), on = "server-b")
        val section = section()
        val watcher = Watcher(section.items)
        try {
            waitUntil("the first server") { watcher.last() == listOf("mine") }

            server = "server-b"
            section.reload()

            waitUntil("the second server") { watcher.last() == listOf("theirs") }
        } finally {
            watcher.stop()
        }
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
    }
}
