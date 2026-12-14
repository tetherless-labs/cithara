package com.gesaracino.cithara.ui.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.gesaracino.cithara.R;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class PodcastEpisodeAdapterOfflineTest {

    @Test
    public void anUnavailableRowIsDimmedAndSaysWhy() {
        Context context = ApplicationProvider.getApplicationContext();
        View row = new View(context);

        PodcastEpisodeAdapter.applyOfflineAvailability(row, "Episode", true);

        assertTrue(row.getAlpha() < 1f);
        assertEquals("Episode, " + context.getString(R.string.song_unavailable_offline), row.getContentDescription().toString());
    }

    @Test
    public void aReboundRowThatCanPlayIsRestored() {
        View row = new View(ApplicationProvider.getApplicationContext());
        PodcastEpisodeAdapter.applyOfflineAvailability(row, "Episode", true);

        PodcastEpisodeAdapter.applyOfflineAvailability(row, "Episode", false);

        assertEquals(1f, row.getAlpha(), 0f);
        assertNull(row.getContentDescription());
    }
}
