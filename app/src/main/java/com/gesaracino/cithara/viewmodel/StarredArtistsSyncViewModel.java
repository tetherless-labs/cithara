package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.starred.StarredDownloads;
import com.gesaracino.cithara.subsonic.models.Child;

import java.util.List;

/**
 * The songs of all starred artists, for Home's "starred artists to sync" card. Every call asks
 * {@link StarredDownloads} (COUNT mode: Room after a TTL-aware revalidation, no request per
 * artist within the TTLs); a call made while a run is in flight joins it, so runs never overlap.
 * Nothing is observed here, so there is nothing to remove. This object is never cleared (Home
 * creates it with new), so it holds no scope either.
 */
public class StarredArtistsSyncViewModel extends AndroidViewModel {
    private final MutableLiveData<List<Child>> starredArtistSongs = new MutableLiveData<>(null);

    public StarredArtistsSyncViewModel(@NonNull Application application) {
        super(application);
    }

    /**
     * The same LiveData on every call. Each call starts a run, or joins the one in flight, and
     * posts its list. A run that could not load posts nothing.
     */
    public LiveData<List<Child>> getAllStarredArtistSongs() {
        LibraryGraph.getStarredDownloads().starredArtistSongsAsync(StarredDownloads.Mode.COUNT, songs -> {
            if (songs != null) starredArtistSongs.postValue(songs);
        });
        return starredArtistSongs;
    }
}
