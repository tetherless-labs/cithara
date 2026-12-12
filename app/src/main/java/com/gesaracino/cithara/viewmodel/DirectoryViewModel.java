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
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.Directory;
import com.gesaracino.cithara.ui.section.SectionState;

import java.util.Collections;

/**
 * The directory pages of the music folders. The loaded {@link Directory} of every visited folder is kept
 * per id (see {@link FolderPages}), so going back shows the parent without a blank page, and each id has
 * its own {@link SectionState}.
 */
public class DirectoryViewModel extends AndroidViewModel {
    private final FolderPages<Directory> pages;

    public DirectoryViewModel(@NonNull Application application) {
        this(application, new DirectoryRepository(), NetworkGraph.getOfflineMode().isOfflineLiveData(),
                NetworkGraph.getOfflineMode().currentReconnects());
    }

    @VisibleForTesting
    DirectoryViewModel(@NonNull Application application, @NonNull DirectoryRepository repository,
                       @NonNull LiveData<Boolean> isOffline, long reconnectsAtStart) {
        super(application);
        pages = new FolderPages<>(isOffline, reconnectsAtStart,
                directory -> directory.getChildren() != null ? directory.getChildren() : Collections.<Child>emptyList(),
                (id, onAnswer, onOutcome) -> {
                    MutableLiveData<Directory> live = repository.getMusicDirectory(id, onOutcome);
                    live.observeForever(new Observer<Directory>() {
                        @Override
                        public void onChanged(Directory directory) {
                            live.removeObserver(this);
                            onAnswer.accept(directory);
                        }
                    });
                });
    }

    /** The directory of the folder, once loaded; it stays while a later request runs or fails. */
    public LiveData<Directory> getDirectory(@Nullable String id) {
        return pages.data(id);
    }

    /** What the page of this folder shows. */
    public LiveData<SectionState> state(@Nullable String id) {
        return pages.state(id);
    }

    /** Opens the folder: asks the server again unless a request for it is on its way. */
    public void load(@Nullable String id) {
        pages.load(id);
    }

    /** Feed it every value of {@code OfflineMode.reconnectsLiveData()}. */
    public void onReconnects(long reconnects) {
        pages.onReconnects(reconnects);
    }
}
