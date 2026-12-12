package com.gesaracino.cithara.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;

import com.gesaracino.cithara.subsonic.models.Child;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The undo of a removal: where the songs land in the player and in the saved queue. */
@RunWith(RobolectricTestRunner.class)
public class MediaManagerInsertTest {
    private static List<Child> songs() {
        List<Child> list = new ArrayList<>();
        Child first = new Child("s1");
        first.setTitle("First");
        Child second = new Child("s2");
        second.setTitle("Second");
        list.add(first);
        list.add(second);
        return list;
    }

    private static MediaManager.QueueTarget target(Player player) {
        return new MediaManager.QueueTarget() {
            @Override
            public Player livePlayer() {
                return player;
            }

            @Override
            public void requestPlayNextFixup(int insertPos, int count, int targetCount) {
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static List<MediaItem> added(Player player, int expectedIndex) {
        ArgumentCaptor<List<MediaItem>> items = ArgumentCaptor.forClass(List.class);
        verify(player).addMediaItems(org.mockito.ArgumentMatchers.eq(expectedIndex), items.capture());
        return items.getValue();
    }

    @Test
    public void songsLandAtTheIndexInThePlayerAndTheSavedQueue() {
        Player player = mock(Player.class);
        when(player.getMediaItemCount()).thenReturn(6);
        List<Integer> databaseIndexes = new ArrayList<>();

        MediaManager.insert(target(player), songs(), 3, (items, at) -> databaseIndexes.add(at));

        List<MediaItem> mapped = added(player, 3);
        assertEquals(2, mapped.size());
        assertEquals("s1", mapped.get(0).mediaId);
        assertEquals("s2", mapped.get(1).mediaId);
        assertEquals(Collections.singletonList(3), databaseIndexes);
    }

    @Test
    public void anIndexPastTheEndIsClampedToTheQueueSize() {
        Player player = mock(Player.class);
        when(player.getMediaItemCount()).thenReturn(2);
        List<Integer> databaseIndexes = new ArrayList<>();

        MediaManager.insert(target(player), songs(), 9, (items, at) -> databaseIndexes.add(at));

        added(player, 2);
        assertEquals(Collections.singletonList(2), databaseIndexes);
    }

    @Test
    public void aNegativeIndexIsClampedToTheStart() {
        Player player = mock(Player.class);
        when(player.getMediaItemCount()).thenReturn(4);
        List<Integer> databaseIndexes = new ArrayList<>();

        MediaManager.insert(target(player), songs(), -3, (items, at) -> databaseIndexes.add(at));

        added(player, 0);
        assertEquals(Collections.singletonList(0), databaseIndexes);
    }

    @Test
    public void aTargetThatIsGoneDropsTheSongs() {
        List<Integer> databaseIndexes = new ArrayList<>();

        MediaManager.insert(target(null), songs(), 1, (items, at) -> databaseIndexes.add(at));

        assertTrue(databaseIndexes.isEmpty());
    }

    @Test
    public void noSongsChangeNothing() {
        Player player = mock(Player.class);
        when(player.getMediaItemCount()).thenReturn(4);
        List<Integer> databaseIndexes = new ArrayList<>();

        MediaManager.insert(target(player), new ArrayList<>(), 1, (items, at) -> databaseIndexes.add(at));

        verify(player, never()).addMediaItems(anyInt(), anyList());
        assertTrue(databaseIndexes.isEmpty());
    }
}
