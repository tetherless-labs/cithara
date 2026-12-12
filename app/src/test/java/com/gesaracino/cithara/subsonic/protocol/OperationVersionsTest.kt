package com.gesaracino.cithara.subsonic.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * EXT-006 (F-22, SUB-REQ-003). The table of operations and the Subsonic version that introduced them,
 * and the numeric comparison with the version a server reports. Pure JVM.
 */
class OperationVersionsTest {

    @Test
    fun theTableHoldsTheFiftyFourSubsonicOperationsOfTheSpecification() {
        assertEquals(54, OperationVersions.size)
    }

    @Test
    fun knownOperationsCarryTheVersionTheSpecificationGives() {
        assertEquals("1.0.0", OperationVersions.introducedIn("ping"))
        assertEquals("1.9.0", OperationVersions.introducedIn("getInternetRadioStations"))
        assertEquals("1.16.0", OperationVersions.introducedIn("createInternetRadioStation"))
        assertEquals("1.16.0", OperationVersions.introducedIn("updateInternetRadioStation"))
        assertEquals("1.16.0", OperationVersions.introducedIn("deleteInternetRadioStation"))
        assertEquals("1.15.0", OperationVersions.introducedIn("startScan"))
        assertEquals("1.13.0", OperationVersions.introducedIn("getNewestPodcasts"))
    }

    @Test
    fun openSubsonicOnlyOperationsAreNotInTheTable() {
        assertNull(OperationVersions.introducedIn("getOpenSubsonicExtensions"))
        assertNull(OperationVersions.introducedIn("getLyricsBySongId"))
        assertTrue(OperationVersions.isAvailable("getOpenSubsonicExtensions", "1.0.0"))
        assertTrue(OperationVersions.isAvailable("getLyricsBySongId", "1.0.0"))
    }

    @Test
    fun everyTableEntryIsAReadableVersion() {
        // A version that did not parse would silently never block; every entry must.
        assertTrue(OperationVersions.size > 0)
        for (operation in listOf("ping", "getGenres", "getTopSongs", "createInternetRadioStation", "getScanStatus", "getCoverArt")) {
            val version = OperationVersions.introducedIn(operation)
            assertEquals(operation, 3, OperationVersions.parse(version)?.size)
        }
    }

    @Test
    fun aServerBelowTheIntroducingVersionDoesNotHaveTheOperation() {
        assertFalse(OperationVersions.isAvailable("createInternetRadioStation", "1.15.0"))
        assertFalse(OperationVersions.isAvailable("createInternetRadioStation", "1.15.9"))
        assertFalse(OperationVersions.isAvailable("createInternetRadioStation", "1.2.0"))
        assertFalse(OperationVersions.isAvailable("createInternetRadioStation", "0.9.9"))
        assertFalse(OperationVersions.isAvailable("startScan", "1.14.0"))
    }

    @Test
    fun aServerAtOrAboveTheIntroducingVersionHasTheOperation() {
        assertTrue(OperationVersions.isAvailable("createInternetRadioStation", "1.16.0"))
        assertTrue(OperationVersions.isAvailable("createInternetRadioStation", "1.16.1"))
        assertTrue(OperationVersions.isAvailable("createInternetRadioStation", "1.17.0"))
        assertTrue(OperationVersions.isAvailable("createInternetRadioStation", "2.0.0"))
        assertTrue(OperationVersions.isAvailable("ping", "1.0.0"))
    }

    @Test
    fun componentsAreComparedAsNumbersNotAsText() {
        assertTrue(OperationVersions.isAvailable("getNewestPodcasts", "1.13.0"))
        assertFalse(OperationVersions.isAvailable("getNewestPodcasts", "1.9.0"))
        assertFalse(OperationVersions.isAvailable("getNewestPodcasts", "1.10.0"))
        assertTrue(OperationVersions.isAvailable("getGenres", "1.10.0"))
        assertFalse(OperationVersions.isAvailable("getGenres", "1.8.9"))
        assertTrue(OperationVersions.isAvailable("getNewestPodcasts", "1.100.0"))
    }

    @Test
    fun aMissingComponentCountsAsZero() {
        assertTrue(OperationVersions.isAvailable("createInternetRadioStation", "1.16"))
        assertFalse(OperationVersions.isAvailable("createInternetRadioStation", "1.15"))
        assertTrue(OperationVersions.isAvailable("createInternetRadioStation", "2"))
        assertFalse(OperationVersions.isAvailable("createInternetRadioStation", "1"))
        assertTrue(OperationVersions.isAvailable("createInternetRadioStation", "1.16.0.0"))
        assertTrue(OperationVersions.isAvailable("createInternetRadioStation", " 1.16.1 "))
    }

    @Test
    fun suffixesAfterTheNumbersAreIgnored() {
        assertTrue(OperationVersions.isAvailable("createInternetRadioStation", "1.16.1-beta"))
        assertFalse(OperationVersions.isAvailable("createInternetRadioStation", "1.15.0-rc1"))
        assertEquals(listOf(1, 16, 1), OperationVersions.parse("1.16.1-beta"))
        assertEquals(listOf(1), OperationVersions.parse("1.x"))
    }

    @Test
    fun anUnknownOrUnreadableServerVersionNeverBlocks() {
        for (version in listOf(null, "", "   ", "unknown", "v1.16.0", ".", "x.y", "-1.0.0", "99999999999.0.0")) {
            assertTrue("'$version'", OperationVersions.isAvailable("createInternetRadioStation", version))
        }
    }

    @Test
    fun anOperationNotInTheTableIsNeverBlocked() {
        assertTrue(OperationVersions.isAvailable("someFutureOperation", "1.0.0"))
        assertTrue(OperationVersions.isAvailable("", "1.0.0"))
        // Names are case sensitive and carry no ".view": the caller normalises them.
        assertTrue(OperationVersions.isAvailable("createinternetradiostation", "1.0.0"))
        assertTrue(OperationVersions.isAvailable("createInternetRadioStation.view", "1.0.0"))
    }

    @Test
    fun theFiveSupportedServersReportingOneSixteenOneKeepEveryOperation() {
        val every = listOf(
            "ping", "getMusicFolders", "getIndexes", "getMusicDirectory", "getGenres", "getArtists", "getArtist",
            "getAlbum", "getSong", "getArtistInfo2", "getAlbumInfo2", "getSimilarSongs", "getSimilarSongs2",
            "getTopSongs", "getAlbumList2", "getRandomSongs", "getSongsByGenre", "getStarred2", "search3",
            "getPlaylists", "getPlaylist", "createPlaylist", "updatePlaylist", "deletePlaylist", "star", "unstar",
            "setRating", "scrobble", "getBookmarks", "createBookmark", "deleteBookmark", "getPlayQueue",
            "savePlayQueue", "getPodcasts", "getNewestPodcasts", "refreshPodcasts", "createPodcastChannel",
            "deletePodcastChannel", "deletePodcastEpisode", "downloadPodcastEpisode", "getInternetRadioStations",
            "createInternetRadioStation", "updateInternetRadioStation", "deleteInternetRadioStation", "getShares",
            "createShare", "updateShare", "deleteShare", "startScan", "getScanStatus", "getLyrics", "stream",
            "download", "getCoverArt",
        )
        assertEquals(OperationVersions.size, every.size)
        for (operation in every) {
            assertTrue(operation, OperationVersions.isAvailable(operation, "1.16.1"))
        }
    }
}
