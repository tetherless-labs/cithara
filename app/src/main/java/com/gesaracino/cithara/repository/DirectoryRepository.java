package com.gesaracino.cithara.repository;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.Directory;
import com.gesaracino.cithara.subsonic.models.Indexes;
import com.gesaracino.cithara.subsonic.models.MusicFolder;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class DirectoryRepository {
    private static final String TAG = "DirectoryRepository";

    public MutableLiveData<List<MusicFolder>> getMusicFolders() {
        return loadMusicFolders(false, null, false);
    }

    /**
     * Reporting mode: like {@link #getMusicFolders()}, except that a failed call posts nothing (so
     * a caller keeps the list it has) and a valid answer always posts, an empty list when the
     * server sent no folders.
     *
     * @param onOutcome called once, on the main thread, when the call ends: true if it failed
     *                  (transport, non-2xx, no body, no envelope, status other than ok), false if
     *                  the server answered (also with an empty list). May be null.
     */
    public MutableLiveData<List<MusicFolder>> getMusicFolders(@Nullable Consumer<Boolean> onOutcome) {
        return getMusicFolders(false, onOutcome);
    }

    /**
     * As {@link #getMusicFolders(Consumer)}; with {@code fromServer} (a pull) only an answer of the server counts,
     * one of the HTTP cache is a failure.
     */
    public MutableLiveData<List<MusicFolder>> getMusicFolders(boolean fromServer, @Nullable Consumer<Boolean> onOutcome) {
        return loadMusicFolders(fromServer, onOutcome, true);
    }

    private MutableLiveData<List<MusicFolder>> loadMusicFolders(boolean fromServer, @Nullable Consumer<Boolean> onOutcome, boolean reporting) {
        MutableLiveData<List<MusicFolder>> liveMusicFolders = new MutableLiveData<>();

        com.gesaracino.cithara.subsonic.api.browsing.BrowsingClient client = App.getSubsonicClientInstance(false).getBrowsingClient();
        (fromServer ? client.getMusicFoldersForRefresh() : client.getMusicFolders())
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (LoadOutcome.missedServer(response, fromServer)) {
                            // nothing is posted: the caller keeps what it has
                            LoadOutcome.report(onOutcome, true);
                            return;
                        }
                        if (reporting && LoadOutcome.isFailure(response, null)) {
                            // nothing is posted: the caller keeps what it has
                        } else if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getMusicFolders() != null) {
                            liveMusicFolders.setValue(response.body().getSubsonicResponse().getMusicFolders().getMusicFolders());
                        } else if (reporting) {
                            liveMusicFolders.setValue(new ArrayList<>());
                        }
                        LoadOutcome.report(onOutcome, response, null);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        LoadOutcome.report(onOutcome, null, t);
                    }
                });

        return liveMusicFolders;
    }

    public MutableLiveData<Indexes> getIndexes(String musicFolderId, Long ifModifiedSince) {
        MutableLiveData<Indexes> liveIndexes = new MutableLiveData<>();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getIndexes(musicFolderId, ifModifiedSince)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getIndexes() != null) {
                            liveIndexes.setValue(response.body().getSubsonicResponse().getIndexes());
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {

                    }
                });

        return liveIndexes;
    }

    /**
     * Reporting mode of {@link #getIndexes(String, Long)}: a failed call posts nothing (the caller
     * keeps what it has), a valid answer always posts (an empty {@link Indexes} when the server
     * sent none).
     *
     * @param onOutcome called once, on the main thread, after the answer was posted: true if the
     *                  call failed, false if the server answered. May be null.
     */
    public MutableLiveData<Indexes> getIndexes(String musicFolderId, Long ifModifiedSince, @Nullable Consumer<Boolean> onOutcome) {
        MutableLiveData<Indexes> liveIndexes = new MutableLiveData<>();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getIndexes(musicFolderId, ifModifiedSince)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (!LoadOutcome.isFailure(response, null)) {
                            Indexes indexes = response.body().getSubsonicResponse().getIndexes();
                            liveIndexes.setValue(indexes != null ? indexes : new Indexes());
                        }
                        LoadOutcome.report(onOutcome, response, null);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        LoadOutcome.report(onOutcome, null, t);
                    }
                });

        return liveIndexes;
    }

    /**
     * Reporting mode of {@link #getMusicDirectory(String)}, with the same rules as
     * {@link #getIndexes(String, Long, Consumer)} (an empty {@link Directory} for an answer
     * without one).
     */
    public MutableLiveData<Directory> getMusicDirectory(String id, @Nullable Consumer<Boolean> onOutcome) {
        MutableLiveData<Directory> liveMusicDirectory = new MutableLiveData<>();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getMusicDirectory(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (!LoadOutcome.isFailure(response, null)) {
                            Directory directory = response.body().getSubsonicResponse().getDirectory();
                            liveMusicDirectory.setValue(directory != null ? directory : new Directory());
                        }
                        LoadOutcome.report(onOutcome, response, null);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        LoadOutcome.report(onOutcome, null, t);
                    }
                });

        return liveMusicDirectory;
    }

    /**
     * One directory for a caller that only wants the answer (the folder collection): {@code onResult}
     * is called once, on the main thread, with the directory, or with null when the call failed.
     */
    public void fetchMusicDirectory(String id, Consumer<Directory> onResult) {
        MutableLiveData<Directory> live = getMusicDirectory(id, failed -> {
            if (failed) onResult.accept(null);
        });
        live.observeForever(new androidx.lifecycle.Observer<Directory>() {
            @Override
            public void onChanged(Directory directory) {
                live.removeObserver(this);
                onResult.accept(directory);
            }
        });
    }

    public MutableLiveData<Directory> getMusicDirectory(String id) {
        MutableLiveData<Directory> liveMusicDirectory = new MutableLiveData<>();

        App.getSubsonicClientInstance(false)
                .getBrowsingClient()
                .getMusicDirectory(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getDirectory() != null) {
                            liveMusicDirectory.setValue(response.body().getSubsonicResponse().getDirectory());
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        t.printStackTrace();
                    }
                });

        return liveMusicDirectory;
    }
}
