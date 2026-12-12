package com.gesaracino.cithara.viewmodel;

import android.app.Application;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.documentfile.provider.DocumentFile;

import com.gesaracino.cithara.model.Download;
import com.gesaracino.cithara.model.DownloadStack;
import com.gesaracino.cithara.repository.DownloadRepository;
import com.gesaracino.cithara.service.DownloaderManager;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.util.ExternalAudioReader;
import com.gesaracino.cithara.util.Preferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public class DownloadViewModel extends AndroidViewModel {
    private static final String TAG = "DownloadViewModel";

    private final DownloadRepository downloadRepository;

    private final MutableLiveData<List<Child>> downloadedTrackSample = new MutableLiveData<>(null);
    private final MutableLiveData<ArrayList<DownloadStack>> viewStack = new MutableLiveData<>(null);
    private final MutableLiveData<Integer> refreshResult = new MutableLiveData<>();

    public DownloadViewModel(@NonNull Application application) {
        super(application);

        downloadRepository = new DownloadRepository();

        initViewStack(new DownloadStack(Preferences.getDefaultDownloadViewType(), null));
    }

    public LiveData<List<Child>> getDownloadedTracks(LifecycleOwner owner) {
        downloadRepository.getLiveDownload().observe(owner, downloads -> downloadedTrackSample.postValue(downloads.stream().map(download -> (Child) download).collect(Collectors.toList())));
        return downloadedTrackSample;
    }

    /**
     * The "Waiting" group: the active server's queued songs, following the rows, and which of them
     * failed (they stay queued, in state 0, and are sent again): it redraws when a download fails or restarts.
     */
    @OptIn(markerClass = UnstableApi.class)
    public LiveData<DownloadWaitingGroup.State> getWaitingGroup() {
        LiveData<List<Download>> rows = downloadRepository.getLiveWaiting();
        MediatorLiveData<DownloadWaitingGroup.State> group = new MediatorLiveData<>();
        Runnable update = () -> {
            List<Download> waiting = rows.getValue();
            String server = downloadRepository.activeServer();
            Set<String> failed = server == null ? Collections.emptySet() : DownloaderManager.failedSongIds(server);
            group.setValue(DownloadWaitingGroup.of(waiting == null ? null : new ArrayList<Child>(waiting), failed));
        };
        group.addSource(rows, ignored -> update.run());
        group.addSource(DownloaderManager.failedChanges(), ignored -> update.run());
        return group;
    }

    public LiveData<ArrayList<DownloadStack>> getViewStack() {
        return viewStack;
    }

    public LiveData<Integer> getRefreshResult() {
        return refreshResult;
    }

    public void initViewStack(DownloadStack level) {
        ArrayList<DownloadStack> stack = new ArrayList<>();
        stack.add(level);
        viewStack.setValue(stack);
    }

    public void pushViewStack(DownloadStack level) {
        ArrayList<DownloadStack> stack = viewStack.getValue();
        stack.add(level);
        viewStack.setValue(stack);
    }

    public void popViewStack() {
        ArrayList<DownloadStack> stack = viewStack.getValue();
        stack.remove(stack.size() - 1);
        viewStack.setValue(stack);
    }

    public void refreshExternalDownloads() {
        new Thread(() -> {
            String directoryUri = Preferences.getDownloadDirectoryUri();
            // The refresh button is hidden without a folder, so this is only a late tap.
            if (directoryUri == null) {
                return;
            }

            List<Download> downloads = downloadRepository.getAllDownloads();
            if (downloads == null || downloads.isEmpty()) {
                refreshResult.postValue(0);
                return;
            }

            ArrayList<Download> toRemove = new ArrayList<>();

            for (Download download : downloads) {
                String uriString = download.getDownloadUri();
                if (uriString == null || uriString.isEmpty()) {
                    continue;
                }

                Uri uri = Uri.parse(uriString);
                if (uri.getScheme() == null || !uri.getScheme().equalsIgnoreCase("content")) {
                    continue;
                }

                DocumentFile file;
                try {
                    file = DocumentFile.fromSingleUri(getApplication(), uri);
                } catch (SecurityException exception) {
                    file = null;
                }

                if (file == null || !file.exists()) {
                    toRemove.add(download);
                }
            }

            if (!toRemove.isEmpty()) {
                ArrayList<String> ids = new ArrayList<>();
                for (Download download : toRemove) {
                    ids.add(download.getId());
                    ExternalAudioReader.removeMetadata(download);
                }

                // All of them are rows of the server that was active when the list was read.
                downloadRepository.delete(toRemove.get(0).getServerId(), ids);
                ExternalAudioReader.refreshCache();
                refreshResult.postValue(ids.size());
            } else {
                refreshResult.postValue(0);
            }
        }).start();
    }
}
