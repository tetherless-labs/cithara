package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.interfaces.ScanCallback;
import com.gesaracino.cithara.repository.ActionResult;
import com.gesaracino.cithara.repository.DirectoryRepository;
import com.gesaracino.cithara.repository.ScanRepository;
import com.gesaracino.cithara.subsonic.models.MusicFolder;

import java.util.List;

public class SettingViewModel extends AndroidViewModel {
    private static final String TAG = "SettingViewModel";

    private final ScanRepository scanRepository;
    private final DirectoryRepository directoryRepository;

    private final MutableLiveData<List<MusicFolder>> musicFolders = new MutableLiveData<>(null);

    public SettingViewModel(@NonNull Application application) {
        super(application);

        scanRepository = new ScanRepository();
        directoryRepository = new DirectoryRepository();
    }

    /** How many libraries the server has, from the list already loaded; null until one was. Never starts a load. */
    public Integer getKnownMusicFolderCount() {
        List<MusicFolder> folders = musicFolders.getValue();
        if (folders == null) return null;
        int count = 0;
        for (MusicFolder folder : folders) {
            if (folder.getId() != null) count++;
        }
        return count;
    }

    public LiveData<List<MusicFolder>> getMusicFolders(LifecycleOwner owner) {
        if (musicFolders.getValue() == null) {
            directoryRepository.getMusicFolders().observe(owner, musicFolders::postValue);
        }

        return musicFolders;
    }

    /**
     * Asks for the folder list again when it never loaded (a screen opened offline); with a list
     * there is nothing to do. Called when the app is back online.
     */
    public void reloadMusicFoldersIfMissing(LifecycleOwner owner) {
        if (musicFolders.getValue() == null) {
            directoryRepository.getMusicFolders().observe(owner, musicFolders::postValue);
        }
    }

    public void launchScan(ScanCallback callback) {
        scanRepository.startScan(new ScanCallback() {
            @Override
            public void onError(Exception exception) {
                callback.onError(exception);
            }

            @Override
            public void onFailed(ActionResult result) {
                callback.onFailed(result);
            }

            @Override
            public void onFailed(ActionResult result, @Nullable Integer errorCode) {
                callback.onFailed(result, errorCode);
            }

            @Override
            public void onRequested() {
                callback.onRequested();
            }

            @Override
            public void onSuccess(boolean isScanning, @Nullable Long count) {
                callback.onSuccess(isScanning, count);
            }
        });
    }

    public void getScanStatus(ScanCallback callback) {
        scanRepository.getScanStatus(new ScanCallback() {
            @Override
            public void onError(Exception exception) {
                callback.onError(exception);
            }

            @Override
            public void onFailed(ActionResult result) {
                callback.onFailed(result);
            }

            @Override
            public void onFailed(ActionResult result, @Nullable Integer errorCode) {
                callback.onFailed(result, errorCode);
            }

            @Override
            public void onSuccess(boolean isScanning, @Nullable Long count) {
                callback.onSuccess(isScanning, count);
            }
        });
    }
}
