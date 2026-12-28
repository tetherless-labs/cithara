package com.gesaracino.cithara.repository;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.Directory;
import com.gesaracino.cithara.subsonic.models.Indexes;
import com.gesaracino.cithara.subsonic.models.MusicFolder;
import com.gesaracino.cithara.subsonic.models.MusicFolders;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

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
     *                  the server answered (also with an empty list). A {@link ListOutcome} also hears
     *                  why no answer came. May be null.
     */
    public MutableLiveData<List<MusicFolder>> getMusicFolders(@Nullable Consumer<Boolean> onOutcome) {
        return getMusicFolders(false, onOutcome);
    }

    /**
     * As {@link #getMusicFolders(Consumer)}; with {@code fromServer} (a pull) only an answer of the server counts,
     * one of the HTTP cache is a failure, and so is an
     * ok answer without the folder list, which posts nothing.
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
                            ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.CacheOnly.INSTANCE);
                            return;
                        }
                        if (fromServer) {
                            // A pull: an answer without the list is not a success, and nothing is posted.
                            MusicFolders folders = LoadOutcome.isFailure(response, null)
                                    ? null : response.body().getSubsonicResponse().getMusicFolders();
                            if (folders == null) {
                                ListOutcome.report(onOutcome, ListAnswer.NO_LIST);
                                return;
                            }
                            List<MusicFolder> list = folders.getMusicFolders();
                            liveMusicFolders.setValue(list != null ? list : new ArrayList<>());
                            ListOutcome.report(onOutcome, ListAnswer.LIST);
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
                        ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.of(t));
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
     * A pull's read of {@code getIndexes}: only an answer of the server counts. Its indexes are posted, then
     * {@code onOutcome} hears how it ended; anything else posts nothing.
     */
    public LiveData<Indexes> getIndexesFromServer(String musicFolderId, @Nullable Consumer<Boolean> onOutcome) {
        return fromServer(App.getSubsonicClientInstance(false).getBrowsingClient().getIndexesForRefresh(musicFolderId, null),
                SubsonicResponse::getIndexes, onOutcome);
    }

    /** As {@link #getIndexesFromServer}, for one directory. Error 70 says that the server no longer has it. */
    public LiveData<Directory> getMusicDirectoryFromServer(String id, @Nullable Consumer<Boolean> onOutcome) {
        return fromServer(App.getSubsonicClientInstance(false).getBrowsingClient().getMusicDirectoryForRefresh(id),
                SubsonicResponse::getDirectory, onOutcome);
    }

    private <T> LiveData<T> fromServer(Call<ApiResponse> call, Function<SubsonicResponse, T> content,
                                       @Nullable Consumer<Boolean> onOutcome) {
        MutableLiveData<T> live = new MutableLiveData<>();
        call.enqueue(new Callback<ApiResponse>() {
            @Override
            public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                T found = LoadOutcome.isFailure(response, null) || LoadOutcome.missedServer(response, true)
                        ? null : content.apply(response.body().getSubsonicResponse());
                if (found == null) {
                    LoadOutcome.reportNoItem(onOutcome, response);
                    return;
                }
                live.setValue(found);
                ListOutcome.report(onOutcome, ListAnswer.LIST);
            }

            @Override
            public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.of(t));
            }
        });
        return live;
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
