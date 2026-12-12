package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.repository.DirectoryRepository;
import com.gesaracino.cithara.subsonic.models.Indexes;
import com.gesaracino.cithara.subsonic.models.MusicFolder;
import com.gesaracino.cithara.ui.section.SectionState;
import com.gesaracino.cithara.util.IndexUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * The top level of a music folder. The loaded {@link Indexes} of every visited folder is kept per id
 * (see {@link FolderPages}), each id has its own {@link SectionState}.
 */
public class IndexViewModel extends AndroidViewModel {
    private final FolderPages<Indexes> pages;

    private MusicFolder musicFolder;

    public IndexViewModel(@NonNull Application application) {
        this(application, new DirectoryRepository(), NetworkGraph.getOfflineMode().isOfflineLiveData(),
                NetworkGraph.getOfflineMode().currentReconnects());
    }

    @VisibleForTesting
    IndexViewModel(@NonNull Application application, @NonNull DirectoryRepository repository,
                   @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart) {
        super(application);
        pages = new FolderPages<>(isOffline, reconnectsAtStart,
                IndexViewModel::itemsOf,
                (id, onAnswer, onOutcome) -> {
                    MutableLiveData<Indexes> live = repository.getIndexes(id, null, onOutcome);
                    live.observeForever(new Observer<Indexes>() {
                        @Override
                        public void onChanged(Indexes indexes) {
                            live.removeObserver(this);
                            onAnswer.accept(indexes);
                        }
                    });
                });
    }

    /** What the folder holds: its artists and its own songs. Empty means "No content". */
    private static List<Object> itemsOf(Indexes indexes) {
        List<Object> items = new ArrayList<>(IndexUtil.getArtist(indexes));
        if (indexes.getChildren() != null) items.addAll(indexes.getChildren());
        return items;
    }

    /** The indexes of the folder (null: the top of all folders), once loaded; they stay while a later request fails. */
    public LiveData<Indexes> getIndexes(@Nullable String musicFolderId) {
        return pages.data(musicFolderId);
    }

    /** What the page of this folder shows. */
    public LiveData<SectionState> state(@Nullable String musicFolderId) {
        return pages.state(musicFolderId);
    }

    /** Opens the folder: asks the server again unless a request for it is on its way. */
    public void load(@Nullable String musicFolderId) {
        pages.load(musicFolderId);
    }

    /** Feed it every value of {@code OfflineMode.reconnectsLiveData()}. */
    public void onReconnects(long reconnects) {
        pages.onReconnects(reconnects);
    }

    public String getMusicFolderName() {
        return musicFolder != null ? musicFolder.getName() : "";
    }

    public void setMusicFolder(MusicFolder musicFolder) {
        this.musicFolder = musicFolder;
    }
}
