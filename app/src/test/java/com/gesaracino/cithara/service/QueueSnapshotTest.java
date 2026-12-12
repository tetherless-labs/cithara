package com.gesaracino.cithara.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.os.Bundle;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * "Queue replaced · Undo": the snapshot is taken only when a queue of songs that is not empty is about
 * to be replaced by different songs, and it gives back the songs, the current one, its position and
 * whether it was playing.
 */
@RunWith(RobolectricTestRunner.class)
public class QueueSnapshotTest {
    private static MediaItem song(String id) {
        return new MediaItem.Builder().setMediaId(id).build();
    }

    private static MediaItem ofType(String id, String type) {
        Bundle extras = new Bundle();
        extras.putString("type", type);
        return new MediaItem.Builder().setMediaId(id)
                .setMediaMetadata(new MediaMetadata.Builder().setExtras(extras).build()).build();
    }

    private static List<MediaItem> songs(String... ids) {
        List<MediaItem> list = new ArrayList<>();
        for (String id : ids) list.add(song(id));
        return list;
    }

    private static Player playerWith(List<MediaItem> items, int index, long position, boolean playWhenReady) {
        Player player = mock(Player.class);
        when(player.getMediaItemCount()).thenReturn(items.size());
        for (int i = 0; i < items.size(); i++) when(player.getMediaItemAt(i)).thenReturn(items.get(i));
        when(player.getCurrentMediaItemIndex()).thenReturn(index);
        when(player.getCurrentPosition()).thenReturn(position);
        when(player.getPlayWhenReady()).thenReturn(playWhenReady);
        return player;
    }

    @Test
    public void aNonEmptyDifferentQueueIsKeptWithItsStateAtThatMoment() {
        List<MediaItem> old = songs("a", "b", "c");
        Player player = playerWith(old, 1, 42_000L, true);

        QueueSnapshot snapshot = QueueSnapshot.captureBeforeReplacing(player, songs("x", "y"));

        assertNotNull(snapshot);
        assertEquals(old, snapshot.items);
        assertEquals(1, snapshot.index);
        assertEquals(42_000L, snapshot.positionMs);
        assertTrue(snapshot.playWhenReady);
    }

    @Test
    public void aPausedQueueIsKeptPaused() {
        QueueSnapshot snapshot = QueueSnapshot.captureBeforeReplacing(playerWith(songs("a", "b"), 0, 5L, false), songs("x"));

        assertNotNull(snapshot);
        assertFalse(snapshot.playWhenReady);
    }

    @Test
    public void anEmptyQueueIsNotKept() {
        assertNull(QueueSnapshot.captureBeforeReplacing(playerWith(Collections.emptyList(), C.INDEX_UNSET, 0L, false), songs("x")));
    }

    @Test
    public void theSameSongsInTheSameOrderAreNotKept() {
        Player player = playerWith(songs("a", "b", "c"), 2, 1_000L, true);

        assertNull(QueueSnapshot.captureBeforeReplacing(player, songs("a", "b", "c")));
    }

    @Test
    public void theSameSongsInAnotherOrderAreKept() {
        Player player = playerWith(songs("a", "b", "c"), 0, 0L, true);

        assertNotNull(QueueSnapshot.captureBeforeReplacing(player, songs("c", "b", "a")));
    }

    @Test
    public void aLongerOrShorterQueueWithTheSameStartIsKept() {
        Player player = playerWith(songs("a", "b"), 0, 0L, true);

        assertNotNull(QueueSnapshot.captureBeforeReplacing(player, songs("a")));
        assertNotNull(QueueSnapshot.captureBeforeReplacing(player, songs("a", "b", "c")));
    }

    @Test
    public void aRadioStationReplacingSongsKeepsTheSongs() {
        List<MediaItem> old = songs("a", "b");
        QueueSnapshot snapshot = QueueSnapshot.captureBeforeReplacing(
                playerWith(old, 1, 7_000L, true), Collections.singletonList(ofType("r", "radio")));

        assertNotNull(snapshot);
        assertEquals(old, snapshot.items);
        assertEquals(1, snapshot.index);
        assertEquals(7_000L, snapshot.positionMs);
    }

    @Test
    public void aPodcastEpisodeReplacingSongsKeepsTheSongs() {
        List<MediaItem> old = songs("a", "b", "c");
        QueueSnapshot snapshot = QueueSnapshot.captureBeforeReplacing(
                playerWith(old, 2, 0L, false), Collections.singletonList(ofType("p", "podcast")));

        assertNotNull(snapshot);
        assertEquals(old, snapshot.items);
        assertFalse(snapshot.playWhenReady);
    }

    @Test
    public void aRadioStationOrAPodcastIsNotAQueueToGoBackTo() {
        assertNull(QueueSnapshot.captureBeforeReplacing(
                playerWith(Collections.singletonList(ofType("r", "radio")), 0, 0L, true), songs("x")));
        assertNull(QueueSnapshot.captureBeforeReplacing(
                playerWith(Arrays.asList(song("a"), ofType("p", "podcast")), 0, 0L, true), songs("x")));
    }

    // ---- decideReplacement: how the replacement is announced

    @Test
    public void aStationReplacedBySongsIsAnnouncedWithoutUndo() {
        QueueSnapshot.Replacement replacement = QueueSnapshot.decideReplacement(
                playerWith(Collections.singletonList(ofType("r", "radio")), 0, 0L, true), songs("x", "y"));

        assertTrue(replacement.isAnnounced());
        assertNull(replacement.getUndo());
    }

    @Test
    public void anEpisodeReplacedByAStationIsAnnouncedWithoutUndo() {
        QueueSnapshot.Replacement replacement = QueueSnapshot.decideReplacement(
                playerWith(Collections.singletonList(ofType("p", "podcast")), 0, 12_000L, true),
                Collections.singletonList(ofType("r", "radio")));

        assertTrue(replacement.isAnnounced());
        assertNull(replacement.getUndo());
    }

    @Test
    public void aStationReplacedByAnotherStationOrAnEpisodeIsAnnouncedWithoutUndo() {
        Player player = playerWith(Collections.singletonList(ofType("r1", "radio")), 0, 0L, true);

        assertTrue(QueueSnapshot.decideReplacement(player, Collections.singletonList(ofType("r2", "radio"))).isAnnounced());
        QueueSnapshot.Replacement toEpisode = QueueSnapshot.decideReplacement(player, Collections.singletonList(ofType("p", "podcast")));
        assertTrue(toEpisode.isAnnounced());
        assertNull(toEpisode.getUndo());
    }

    @Test
    public void aQueueThatMixesSongsWithAnEpisodeIsAnnouncedWithoutUndo() {
        QueueSnapshot.Replacement replacement = QueueSnapshot.decideReplacement(
                playerWith(Arrays.asList(song("a"), ofType("p", "podcast")), 0, 0L, true), songs("x"));

        assertTrue(replacement.isAnnounced());
        assertNull(replacement.getUndo());
    }

    @Test
    public void aQueueOfSongsReplacedByDifferentItemsIsAnnouncedWithUndoAsBefore() {
        List<MediaItem> old = songs("a", "b");
        Player player = playerWith(old, 1, 9_000L, true);

        QueueSnapshot.Replacement bySongs = QueueSnapshot.decideReplacement(player, songs("x"));
        assertTrue(bySongs.isAnnounced());
        assertNotNull(bySongs.getUndo());
        assertEquals(old, bySongs.getUndo().items);
        assertEquals(1, bySongs.getUndo().index);
        assertEquals(9_000L, bySongs.getUndo().positionMs);

        QueueSnapshot.Replacement byStation = QueueSnapshot.decideReplacement(player, Collections.singletonList(ofType("r", "radio")));
        assertTrue(byStation.isAnnounced());
        assertNotNull(byStation.getUndo());
    }

    @Test
    public void theSameItemsAreNotAnnounced() {
        // Tapping the station or the episode that is already the queue says nothing.
        assertFalse(QueueSnapshot.decideReplacement(
                playerWith(Collections.singletonList(ofType("r", "radio")), 0, 0L, true),
                Collections.singletonList(ofType("r", "radio"))).isAnnounced());
        assertFalse(QueueSnapshot.decideReplacement(
                playerWith(Collections.singletonList(ofType("p", "podcast")), 0, 0L, true),
                Collections.singletonList(ofType("p", "podcast"))).isAnnounced());
        assertFalse(QueueSnapshot.decideReplacement(
                playerWith(songs("a", "b"), 0, 0L, true), songs("a", "b")).isAnnounced());
    }

    @Test
    public void anEmptyQueueIsNotAnnounced() {
        QueueSnapshot.Replacement replacement = QueueSnapshot.decideReplacement(
                playerWith(Collections.emptyList(), C.INDEX_UNSET, 0L, false), Collections.singletonList(ofType("r", "radio")));

        assertFalse(replacement.isAnnounced());
        assertNull(replacement.getUndo());
    }

    @Test
    public void anUnknownCurrentItemFallsBackToTheFirstAndANegativePositionToZero() {
        QueueSnapshot snapshot = QueueSnapshot.captureBeforeReplacing(
                playerWith(songs("a", "b"), C.INDEX_UNSET, C.TIME_UNSET, true), songs("x"));

        assertNotNull(snapshot);
        assertEquals(0, snapshot.index);
        assertEquals(0L, snapshot.positionMs);
    }

    @Test
    public void undoPutsTheSongsTheCurrentOneItsPositionAndThePlayStateBack() {
        QueueSnapshot snapshot = QueueSnapshot.captureBeforeReplacing(playerWith(songs("a", "b", "c"), 2, 90_000L, false), songs("x"));
        Player now = mock(Player.class);
        List<MediaItem> items = songs("a", "b", "c");

        MediaManager.restoreOnPlayer(now, items, snapshot);

        InOrder order = inOrder(now);
        order.verify(now).setMediaItems(items, 2, 90_000L);
        order.verify(now).prepare();
        order.verify(now).setPlayWhenReady(false);
        verify(now, never()).play();
    }

    @Test
    public void undoOfAPlayingQueueKeepsItPlaying() {
        QueueSnapshot snapshot = QueueSnapshot.captureBeforeReplacing(playerWith(songs("a", "b"), 0, 3_000L, true), songs("x"));
        Player now = mock(Player.class);

        MediaManager.restoreOnPlayer(now, songs("a", "b"), snapshot);

        verify(now).setPlayWhenReady(true);
    }

    @Test
    public void undoWithSongsThatCouldNotBeMappedStartsFromTheLastOneLeftAtItsStart() {
        QueueSnapshot snapshot = QueueSnapshot.captureBeforeReplacing(playerWith(songs("a", "b", "c"), 2, 90_000L, true), songs("x"));
        Player now = mock(Player.class);
        List<MediaItem> fewer = songs("a", "b");

        MediaManager.restoreOnPlayer(now, fewer, snapshot);

        verify(now).setMediaItems(fewer, 1, 0L);
    }

    @Test
    public void undoWithNothingLeftDoesNothing() {
        QueueSnapshot snapshot = QueueSnapshot.captureBeforeReplacing(playerWith(songs("a"), 0, 0L, true), songs("x"));
        Player now = mock(Player.class);

        MediaManager.restoreOnPlayer(now, Collections.emptyList(), snapshot);

        verify(now, never()).setMediaItems(org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyLong());
    }
}
