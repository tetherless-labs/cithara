package com.gesaracino.cithara.viewmodel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import android.app.Application;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.gesaracino.cithara.repository.PlaylistRepository;
import com.gesaracino.cithara.repository.SharingRepository;
import com.gesaracino.cithara.subsonic.models.Child;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * When the editor asks "Discard changes?". The editor's adapter edits the very list this view
 * model holds, so the tests edit that list the way the fragment does.
 */
public class PlaylistEditorViewModelTest {
    @Rule
    public InstantTaskExecutorRule instantTaskExecutorRule = new InstantTaskExecutorRule();

    private PlaylistEditorViewModel viewModel;

    private static List<Child> songs(String... ids) {
        List<Child> list = new ArrayList<>();
        for (String id : ids) list.add(new Child(id));
        return list;
    }

    private static List<String> idsOf(List<Child> songs) {
        List<String> ids = new ArrayList<>();
        for (Child song : songs) ids.add(song.getId());
        return ids;
    }

    @Before
    public void setUp() {
        viewModel = new PlaylistEditorViewModel(mock(Application.class), mock(PlaylistRepository.class), mock(SharingRepository.class));
    }

    @Test
    public void nothingToDiscardBeforeTheListLoads() {
        assertFalse(viewModel.hasUnsavedChanges());
    }

    @Test
    public void nothingToDiscardWhenNothingWasEdited() {
        viewModel.loadSongsForTest(songs("a", "b", "c"));

        assertFalse(viewModel.hasUnsavedChanges());
    }

    @Test
    public void aRemovalIsAnUnsavedChange() {
        viewModel.loadSongsForTest(songs("a", "b", "c"));

        viewModel.removeFromPlaylistSongLiveList(1);

        assertTrue(viewModel.hasUnsavedChanges());
    }

    @Test
    public void undoingTheRemovalLeavesNothingToDiscard() {
        viewModel.loadSongsForTest(songs("a", "b", "c"));

        Child removed = viewModel.removeFromPlaylistSongLiveList(1);
        assertTrue(viewModel.hasUnsavedChanges());
        viewModel.restoreToPlaylistSongLiveList(1, removed);

        assertFalse(viewModel.hasUnsavedChanges());
    }

    @Test
    public void undoingAtAnotherPlaceStillCountsAsAChange() {
        viewModel.loadSongsForTest(songs("a", "b", "c"));

        Child removed = viewModel.removeFromPlaylistSongLiveList(0);
        viewModel.restoreToPlaylistSongLiveList(2, removed);

        assertEquals(Arrays.asList("b", "c", "a"), idsOf(viewModel.getPlaylistSongLiveList().getValue()));
        assertTrue(viewModel.hasUnsavedChanges());
    }

    @Test
    public void aMoveDoneInPlaceOnTheSharedListIsAnUnsavedChange() {
        viewModel.loadSongsForTest(songs("a", "b", "c"));

        // What PlaylistEditorFragment.onMove does to adapter.getItems().
        List<Child> items = viewModel.getPlaylistSongLiveList().getValue();
        items.add(2, items.remove(0));

        assertTrue(viewModel.hasUnsavedChanges());
    }

    @Test
    public void movingARowBackIsNotAChange() {
        viewModel.loadSongsForTest(songs("a", "b", "c"));

        List<Child> items = viewModel.getPlaylistSongLiveList().getValue();
        items.add(2, items.remove(0));
        items.add(0, items.remove(2));

        assertFalse(viewModel.hasUnsavedChanges());
    }
}
