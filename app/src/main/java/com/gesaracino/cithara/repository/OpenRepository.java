package com.gesaracino.cithara.repository;

import androidx.annotation.NonNull;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.LyricsList;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class OpenRepository {
    public MutableLiveData<LyricsList> getLyricsBySongId(String id) {
        return getLyricsBySongId(id, null);
    }

    /**
     * As {@link #getLyricsBySongId(String)}; {@code onEnded} gets the list (null when the answer had
     * none) and whether the request failed, when it ends and before the value is posted.
     */
    public MutableLiveData<LyricsList> getLyricsBySongId(String id, @androidx.annotation.Nullable java.util.function.BiConsumer<LyricsList, Boolean> onEnded) {
        MutableLiveData<LyricsList> lyricsList = new MutableLiveData<>();

        App.getSubsonicClientInstance(false)
                .getOpenClient()
                .getLyricsBySongId(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        // An answer without a list is posted as null, so the caller can fall back to getLyrics.
                        boolean hasList = response.isSuccessful() && response.body() != null
                                && response.body().getSubsonicResponse() != null
                                && response.body().getSubsonicResponse().getLyricsList() != null;
                        LyricsList list = hasList ? response.body().getSubsonicResponse().getLyricsList() : null;
                        if (onEnded != null) onEnded.accept(list, LoadOutcome.isHttpFailureUnlessNotSupported(response, null));
                        lyricsList.setValue(list);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        // A failed call is "nothing" as well: the caller tries getLyrics.
                        if (onEnded != null) onEnded.accept(null, true);
                        lyricsList.setValue(null);
                    }
                });

        return lyricsList;
    }
}
