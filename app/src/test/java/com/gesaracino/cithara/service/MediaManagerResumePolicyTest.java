package com.gesaracino.cithara.service;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MediaManagerResumePolicyTest {

    @Test
    public void isResumable_onlyForPodcastAudiobookOrLongTracks() {
        assertTrue(MediaManager.isResumable("podcast", 0));
        assertTrue(MediaManager.isResumable("audiobook", 0));
        assertTrue(MediaManager.isResumable("music", 11L * 60L * 1000L));
        assertFalse(MediaManager.isResumable("music", 3L * 60L * 1000L));
        assertFalse(MediaManager.isResumable("radio", 60L * 60L * 1000L));
    }

    private static final long THREE_MINUTES = 3L * 60L * 1000L;

    @Test
    public void aShortSongWithoutALocalResumePointDeletesNothingOnTheServer() {
        assertFalse(MediaManager.shouldDeleteServerBookmark("music", THREE_MINUTES, false));
    }

    @Test
    public void aResumableItemDeletesItsServerBookmark() {
        assertTrue(MediaManager.shouldDeleteServerBookmark("podcast", 0, false));
        assertTrue(MediaManager.shouldDeleteServerBookmark("audiobook", 0, false));
        assertTrue(MediaManager.shouldDeleteServerBookmark("music", 11L * 60L * 1000L, false));
    }

    @Test
    public void aShortSongWithASyncedResumePointDeletesItsServerBookmark() {
        assertTrue(MediaManager.shouldDeleteServerBookmark("music", THREE_MINUTES, true));
    }

    @Test
    public void radioAndUnknownTypesDeleteNothing() {
        assertFalse(MediaManager.shouldDeleteServerBookmark("radio", 60L * 60L * 1000L, false));
        assertFalse(MediaManager.shouldDeleteServerBookmark("video", THREE_MINUTES, false));
        assertFalse(MediaManager.shouldDeleteServerBookmark(null, 0, false));
        assertFalse(MediaManager.shouldDeleteServerBookmark("something-else", 0, false));
    }
}
