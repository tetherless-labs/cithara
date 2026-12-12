package com.gesaracino.cithara.model

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The saved Home layout (AOS-12): the Radio stations section was removed, and a layout saved before
 * then still names it. It is read without that entry; nothing else of the layout changes.
 */
class HomeSectorLayoutTest {
    private fun sector(id: String, visible: Boolean = true, order: Int = 1) = HomeSector(id, id, visible, order)

    private fun saved(vararg sectors: HomeSector) = Gson().toJson(sectors.toList())

    private fun ids(layout: List<HomeSector>?) = layout?.map { it.id }

    @Test
    fun aLayoutThatNamesTheRemovedRadioStationsSectionIsReadWithoutIt() {
        val layout = HomeSectorLayout.parse(
            saved(
                sector("HOME_SECTOR_DISCOVERY"),
                sector("HOME_SECTOR_BEST_OF"),
                sector("HOME_SECTOR_RADIO_STATION"),
                sector("HOME_SECTOR_TOP_SONGS", visible = false),
            )
        )

        assertEquals(listOf("HOME_SECTOR_DISCOVERY", "HOME_SECTOR_BEST_OF", "HOME_SECTOR_TOP_SONGS"), ids(layout))
        // What the user switched off stays off.
        assertEquals(false, layout!!.last().isVisible)
    }

    @Test
    fun theEntryIsIgnoredWhetherItWasOnOrOff() {
        for (visible in listOf(true, false)) {
            val layout = HomeSectorLayout.parse(saved(sector("HOME_SECTOR_RADIO_STATION", visible), sector("HOME_SECTOR_SHARED")))

            assertEquals(listOf("HOME_SECTOR_SHARED"), ids(layout))
        }
    }

    @Test
    fun aLayoutWithoutItIsReadAsItIs() {
        val sectors = arrayOf(sector("HOME_SECTOR_DISCOVERY", order = 1), sector("HOME_SECTOR_SHARED", visible = false, order = 15))

        assertEquals(sectors.toList(), HomeSectorLayout.parse(saved(*sectors)))
    }

    @Test
    fun theLayoutTheAppWroteBeforeIsReadFromItsJson() {
        // The text as Gson wrote it for the preferences.
        val json = """[{"id":"HOME_SECTOR_BEST_OF","sectorTitle":"Best of","isVisible":true,"order":3},""" +
            """{"id":"HOME_SECTOR_RADIO_STATION","sectorTitle":"Radio stations","isVisible":true,"order":4},""" +
            """{"id":"HOME_SECTOR_TOP_SONGS","sectorTitle":"Your top songs","isVisible":true,"order":5}]"""

        assertEquals(listOf("HOME_SECTOR_BEST_OF", "HOME_SECTOR_TOP_SONGS"), ids(HomeSectorLayout.parse(json)))
    }

    @Test
    fun noLayoutOrAnUnreadableOneIsNoLayout() {
        assertNull(HomeSectorLayout.parse(null))
        assertNull(HomeSectorLayout.parse("null"))
        assertNull(HomeSectorLayout.parse("not json"))
        assertNull(HomeSectorLayout.parse("""{"id":"HOME_SECTOR_BEST_OF"}"""))
    }

    @Test
    fun anEntryWithoutAnIdNamesNoSectionAndAHoleIsSkipped() {
        val layout = HomeSectorLayout.parse("""[null,{"sectorTitle":"x","isVisible":true,"order":1},{"id":"HOME_SECTOR_SHARED","sectorTitle":"s","isVisible":true,"order":2}]""")

        assertEquals(listOf("HOME_SECTOR_SHARED"), ids(layout))
    }

    @Test
    fun aLayoutThatHeldOnlyTheRemovedSectionIsAnEmptyLayoutNotNoLayout() {
        assertEquals(emptyList<String>(), ids(HomeSectorLayout.parse(saved(sector("HOME_SECTOR_RADIO_STATION")))))
    }
}
