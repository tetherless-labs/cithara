package com.gesaracino.cithara.service

import com.gesaracino.cithara.util.ConstantsAA
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoRootLayoutTest {
    // Same order as allFunctions in MediaBrowserTree.buildTree and aa_tab_titles
    private val all = listOf(
        ConstantsAA.HOME_ID,            // 0
        ConstantsAA.LAST_PLAYED_ID,     // 1
        ConstantsAA.ALBUMS_ID,          // 2
        ConstantsAA.ARTISTS_ID,         // 3
        ConstantsAA.PLAYLIST_ID,        // 4
        ConstantsAA.PODCAST_ID,         // 5
        ConstantsAA.RADIO_ID,           // 6
        ConstantsAA.FOLDER_ID,          // 7
        ConstantsAA.MOST_PLAYED_ID,     // 8
        ConstantsAA.RECENTLY_ADDED_ID,  // 9
        ConstantsAA.MADE_FOR_YOU_ID,    // 10
        ConstantsAA.STARRED_BUNDLE_ID,  // 11
        ConstantsAA.TRACKS_ID,          // 12
        ConstantsAA.GENRES_ID           // 13
    )

    private fun compute(tabs: List<Int>, limit: Int = 4) = AutoRootLayout.compute(all, tabs, limit)

    @Test fun defaultTabsAreUnchanged() {
        val layout = compute(listOf(0, 1, 2, 3))

        assertEquals(
            listOf(ConstantsAA.HOME_ID, ConstantsAA.LAST_PLAYED_ID, ConstantsAA.ALBUMS_ID, ConstantsAA.ARTISTS_ID),
            layout.rootIds
        )
        assertTrue(layout.homeIsHome)
        assertEquals(
            listOf(
                ConstantsAA.DOWNLOADED_ID,
                ConstantsAA.PLAYLIST_ID,
                ConstantsAA.PODCAST_ID,
                ConstantsAA.RADIO_ID,
                ConstantsAA.FOLDER_ID,
                ConstantsAA.MOST_PLAYED_ID,
                ConstantsAA.RECENTLY_ADDED_ID,
                ConstantsAA.MADE_FOR_YOU_ID,
                ConstantsAA.STARRED_BUNDLE_ID,
                ConstantsAA.TRACKS_ID,
                ConstantsAA.GENRES_ID,
                // Artists is a tab, so the albums by artist close the list
                ConstantsAA.ARTISTS_BY_ALBUMS_ID
            ),
            layout.homeIds
        )
    }

    @Test fun fourTabsWithoutHomeLetMoreReplaceTheFourth() {
        // Recent, Albums, Playlists, Genres
        val layout = compute(listOf(1, 2, 4, 13))

        assertEquals(
            listOf(ConstantsAA.LAST_PLAYED_ID, ConstantsAA.ALBUMS_ID, ConstantsAA.PLAYLIST_ID, ConstantsAA.HOME_ID),
            layout.rootIds
        )
        assertFalse(layout.homeIsHome)
        // Downloads first, the dropped fourth tab is listed like any other section
        assertEquals(ConstantsAA.DOWNLOADED_ID, layout.homeIds.first())
        assertTrue(ConstantsAA.GENRES_ID in layout.homeIds)
        assertFalse(ConstantsAA.HOME_ID in layout.homeIds)
        assertFalse(ConstantsAA.PLAYLIST_ID in layout.homeIds)
    }

    @Test fun everySectionIsReachableWhateverTheTabs() {
        val layout = compute(listOf(1, 2, 4, 13))
        val reachable = layout.rootIds.toSet() + layout.homeIds.toSet()

        assertTrue(reachable.containsAll(all))
        assertTrue(ConstantsAA.DOWNLOADED_ID in reachable)
    }

    @Test fun twoTabsWithoutHomeGetMoreAppended() {
        val layout = compute(listOf(2, 3, -1, -1))

        assertEquals(
            listOf(ConstantsAA.ALBUMS_ID, ConstantsAA.ARTISTS_ID, ConstantsAA.HOME_ID),
            layout.rootIds
        )
        assertFalse(layout.homeIsHome)
        assertFalse(ConstantsAA.ALBUMS_ID in layout.homeIds)
        assertFalse(ConstantsAA.ARTISTS_ID in layout.homeIds)
        assertTrue(ConstantsAA.LAST_PLAYED_ID in layout.homeIds)
    }

    @Test fun duplicatesAndEmptySlotsAreIgnored() {
        val layout = compute(listOf(2, -1, 2, 3))

        // 2 once, 3 once: two tabs, so More is appended
        assertEquals(
            listOf(ConstantsAA.ALBUMS_ID, ConstantsAA.ARTISTS_ID, ConstantsAA.HOME_ID),
            layout.rootIds
        )
    }

    @Test fun duplicatesDoNotMakeTheTabsFillTheLimit() {
        // Four slots but only three distinct tabs: More is appended, nothing is replaced
        val layout = compute(listOf(1, 2, 1, 4))

        assertEquals(
            listOf(ConstantsAA.LAST_PLAYED_ID, ConstantsAA.ALBUMS_ID, ConstantsAA.PLAYLIST_ID, ConstantsAA.HOME_ID),
            layout.rootIds
        )
        assertFalse(ConstantsAA.PLAYLIST_ID in layout.homeIds)
    }

    @Test fun outOfRangeIndexesAreIgnored() {
        val layout = compute(listOf(99, 2, -5, -1))

        assertEquals(listOf(ConstantsAA.ALBUMS_ID, ConstantsAA.HOME_ID), layout.rootIds)
    }

    @Test fun noTabAtAllShowsHomeOnly() {
        val layout = compute(listOf(-1, -1, -1, -1))

        assertEquals(listOf(ConstantsAA.HOME_ID), layout.rootIds)
        assertTrue(layout.homeIsHome)
        assertEquals(ConstantsAA.DOWNLOADED_ID, layout.homeIds.first())
        assertFalse(ConstantsAA.HOME_ID in layout.homeIds)
        assertTrue(layout.homeIds.containsAll(all.filter { it != ConstantsAA.HOME_ID }))
    }

    @Test fun homeChosenSecondIsTitledMoreWithNoExtraEntry() {
        val layout = compute(listOf(1, 0, 2, 3))

        assertEquals(
            listOf(ConstantsAA.LAST_PLAYED_ID, ConstantsAA.HOME_ID, ConstantsAA.ALBUMS_ID, ConstantsAA.ARTISTS_ID),
            layout.rootIds
        )
        assertFalse(layout.homeIsHome)
        assertEquals(1, layout.rootIds.count { it == ConstantsAA.HOME_ID })
    }

    @Test fun homeChosenInAFullSetDoesNotReplaceAnyTab() {
        val layout = compute(listOf(1, 2, 3, 0))

        assertEquals(4, layout.rootIds.size)
        assertEquals(ConstantsAA.HOME_ID, layout.rootIds.last())
        assertFalse(layout.homeIsHome)
    }

    @Test fun albumsByArtistFollowArtistsWhenArtistsIsInMore() {
        val layout = compute(listOf(1, 2, -1, -1))
        val homeIds = layout.homeIds

        assertEquals(ConstantsAA.ARTISTS_BY_ALBUMS_ID, homeIds[homeIds.indexOf(ConstantsAA.ARTISTS_ID) + 1])
        assertEquals(1, homeIds.count { it == ConstantsAA.ARTISTS_BY_ALBUMS_ID })
    }

    @Test fun albumsByArtistCloseTheListWhenArtistsIsATab() {
        val layout = compute(listOf(1, 2, 3, -1))

        assertEquals(ConstantsAA.ARTISTS_BY_ALBUMS_ID, layout.homeIds.last())
        assertFalse(ConstantsAA.ARTISTS_ID in layout.homeIds)
    }

    @Test fun albumsByArtistFollowTheDroppedArtistsTab() {
        // Artists is the fourth tab and More takes its place
        val layout = compute(listOf(1, 2, 4, 3))
        val homeIds = layout.homeIds

        assertEquals(ConstantsAA.ARTISTS_BY_ALBUMS_ID, homeIds[homeIds.indexOf(ConstantsAA.ARTISTS_ID) + 1])
    }

    @Test fun smallerLimitFromTheCarIsHonoured() {
        // The car accepts three children: More replaces the third tab
        val layout = compute(listOf(1, 2, 4, 13), limit = 3)

        assertEquals(
            listOf(ConstantsAA.LAST_PLAYED_ID, ConstantsAA.ALBUMS_ID, ConstantsAA.HOME_ID),
            layout.rootIds
        )
        assertTrue(ConstantsAA.PLAYLIST_ID in layout.homeIds)
        assertTrue(ConstantsAA.GENRES_ID in layout.homeIds)
    }

    @Test fun homeBeyondTheLimitIsReplacedByMoreAndTheCutTabGoesInside() {
        // Recent, Albums, Artists, Home with a limit of 3: the car would never show Home
        val layout = compute(listOf(1, 2, 3, 0), limit = 3)

        assertEquals(
            listOf(ConstantsAA.LAST_PLAYED_ID, ConstantsAA.ALBUMS_ID, ConstantsAA.HOME_ID),
            layout.rootIds
        )
        assertFalse(layout.homeIsHome)
        assertTrue(ConstantsAA.ARTISTS_ID in layout.homeIds)
        assertFalse(ConstantsAA.HOME_ID in layout.homeIds)
    }

    @Test fun tabsCutByTheLimitAreListedInsideHome() {
        val layout = compute(listOf(0, 1, 2, 3), limit = 2)

        assertEquals(listOf(ConstantsAA.HOME_ID, ConstantsAA.LAST_PLAYED_ID), layout.rootIds)
        assertTrue(layout.homeIsHome)
        assertTrue(ConstantsAA.ALBUMS_ID in layout.homeIds)
        assertTrue(ConstantsAA.ARTISTS_ID in layout.homeIds)
        assertFalse(ConstantsAA.LAST_PLAYED_ID in layout.homeIds)
    }

    @Test fun rootNeverExceedsTheLimitAndAlwaysHasHome() {
        val tabSets = listOf(
            listOf(0, 1, 2, 3), listOf(1, 2, 3, 0), listOf(1, 0, 2, 3), listOf(1, 2, 4, 13),
            listOf(2, 3, -1, -1), listOf(-1, -1, -1, -1), listOf(13, 12, 11, 10)
        )
        for (tabs in tabSets) {
            for (limit in 1..6) {
                val layout = compute(tabs, limit)
                assertTrue("$tabs/$limit", layout.rootIds.size <= limit)
                assertTrue("$tabs/$limit", ConstantsAA.HOME_ID in layout.rootIds)
                val reachable = layout.rootIds.toSet() + layout.homeIds.toSet()
                assertTrue("$tabs/$limit", reachable.containsAll(all))
            }
        }
    }

    @Test fun nonPositiveLimitMeansFour() {
        assertEquals(compute(listOf(1, 2, 4, 13), 4), compute(listOf(1, 2, 4, 13), 0))
        assertEquals(compute(listOf(1, 2, 4, 13), 4), compute(listOf(1, 2, 4, 13), -7))
    }

    @Test fun biggerLimitKeepsAllFourTabsAndAppendsMore() {
        val layout = compute(listOf(1, 2, 4, 13), limit = 6)

        assertEquals(
            listOf(
                ConstantsAA.LAST_PLAYED_ID, ConstantsAA.ALBUMS_ID, ConstantsAA.PLAYLIST_ID,
                ConstantsAA.GENRES_ID, ConstantsAA.HOME_ID
            ),
            layout.rootIds
        )
    }
}
