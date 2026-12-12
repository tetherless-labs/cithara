package com.gesaracino.cithara.repository;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.Share;
import com.gesaracino.cithara.subsonic.profile.Capabilities;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome;
import com.gesaracino.cithara.util.Preferences;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Shares. A server that answered "not supported" to an operation (LMS: error 0 "Not implemented",
 * Gonic: error 70 "view not found", Nextcloud Music: error 0 "Requested action ... is not supported")
 * is not asked for it again until the record expires ({@link Capabilities}, EXT-004): a call then gives
 * what a failed call gives, without a request. Screens do not change; only the repeated requests stop.
 */
public class SharingRepository {
    // The operation names as they go on the wire, the keys of the capability records.
    private static final String OP_GET_SHARES = "getShares";
    private static final String OP_CREATE_SHARE = "createShare";
    private static final String OP_UPDATE_SHARE = "updateShare";
    private static final String OP_DELETE_SHARE = "deleteShare";

    @Nullable
    private Capabilities capabilities;

    /** Production: the capabilities of the active server, opened on first use. */
    public SharingRepository() {
    }

    public SharingRepository(@NonNull Capabilities capabilities) {
        this.capabilities = capabilities;
    }

    /**
     * The capabilities, opened on first use so that building the repository needs no profile store.
     * Null when the store cannot be opened: then every operation is sent and none is recorded, as
     * {@link Capabilities} itself does when it cannot read a profile.
     */
    @Nullable
    private synchronized Capabilities capabilities() {
        if (capabilities == null) {
            try {
                capabilities = new Capabilities();
            } catch (RuntimeException e) {
                return null;
            }
        }
        return capabilities;
    }

    private boolean shouldCall(String operation) {
        Capabilities c = capabilities();
        return c == null || c.shouldCall(operation);
    }

    /** Hands the server's answer to the capability records; only "not supported" is recorded. */
    private void record(String operation, Response<ApiResponse> response) {
        Capabilities c = capabilities();
        if (c != null) {
            c.record(operation, ApiOutcomeClassifier.Companion.getDEFAULT().classify(response));
        }
    }

    private static void onMainThread(Runnable action) {
        new Handler(Looper.getMainLooper()).post(action);
    }

    public MutableLiveData<List<Share>> getShares() {
        return loadShares(null, false, false);
    }

    /**
     * Reporting mode: like {@link #getShares()}, except that the LiveData has no initial value, a
     * failure posts nothing, and a successful answer always posts (an empty list when there are no
     * shares). So a caller that already has a list sees nothing change until the server has
     * answered, and keeps its list when the call fails.
     *
     * @param onOutcome called once, on the main thread, when the call ends: true if it failed,
     *                  false if the server answered. May be null.
     */
    public MutableLiveData<List<Share>> getShares(@Nullable Consumer<Boolean> onOutcome) {
        return loadShares(onOutcome, true, false);
    }

    public MutableLiveData<List<Share>> getSharesFresh(@Nullable Consumer<Boolean> onOutcome) {
        return loadShares(onOutcome, true, true);
    }

    private MutableLiveData<List<Share>> loadShares(@Nullable Consumer<Boolean> onOutcome, boolean reporting, boolean fresh) {
        MutableLiveData<List<Share>> shares = reporting ? new MutableLiveData<>() : new MutableLiveData<>(new ArrayList<>());

        if (!shouldCall(OP_GET_SHARES)) {
            // A server recorded as not having shares has none to give: in reporting mode that is an
            // empty answer (an empty list, then "not failed"), never a failure. Delivered after the
            // caller returned, on the main thread, as an answer is.
            if (reporting) {
                onMainThread(() -> {
                    shares.setValue(new ArrayList<>());
                    if (onOutcome != null) onOutcome.accept(false);
                });
            }
            return shares;
        }

        com.gesaracino.cithara.subsonic.api.sharing.SharingClient client = App.getSubsonicClientInstance(false).getSharingClient();
        (fresh ? client.getSharesFresh() : client.getShares())
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        record(OP_GET_SHARES, response);
                        if (reporting && LoadOutcome.isNotSupported(response, null)) {
                            // Not supported: an empty answer, as a recorded one gives.
                            shares.setValue(new ArrayList<>());
                            if (onOutcome != null) onOutcome.accept(false);
                            return;
                        }
                        if (fresh && (!(ApiOutcomeClassifier.Companion.getDEFAULT().classify(response) instanceof ApiOutcome.Ok)
                                || response.raw().networkResponse() == null || response.raw().cacheResponse() != null)) {
                            if (onOutcome != null) onOutcome.accept(true);
                            return;
                        }
                        if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse().getShares() != null && response.body().getSubsonicResponse().getShares().getShares() != null) {
                            shares.setValue(response.body().getSubsonicResponse().getShares().getShares());
                        }
                        if (reporting && shares.getValue() == null && !LoadOutcome.isFailure(response, null)) {
                            shares.setValue(new ArrayList<>());
                        }
                        LoadOutcome.report(onOutcome, response, null);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        LoadOutcome.report(onOutcome, null, t);
                    }
                });

        return shares;
    }

    public MutableLiveData<Share> createShare(String id, String description, Long expires) {
        return createShare(id, description, expires, null);
    }

    /**
     * As {@link #createShare(String, String, Long)}, and reports how the call ended, once, just
     * before the share is posted (null when there is none): DONE with a share, NOT_SUPPORTED for an
     * answer that says the server does not have it (or a recorded one, with no request), FAILED
     * for no answer, an error answer, or an answer with no share in it. Main thread.
     */
    public MutableLiveData<Share> createShare(String id, String description, Long expires, @Nullable Consumer<ActionResult> onOutcome) {
        MutableLiveData<Share> share = new MutableLiveData<>();

        if (!shouldCall(OP_CREATE_SHARE)) {
            // What a failed call gives: null, after the caller returned, on the main thread.
            onMainThread(() -> {
                if (onOutcome != null) onOutcome.accept(ActionResult.NOT_SUPPORTED);
                share.setValue(null);
            });
            return share;
        }

        App.getSubsonicClientInstance(Preferences.getServer())
                .getSharingClient()
                .createShare(id, description, expires)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        record(OP_CREATE_SHARE, response);
                        Share created = response.isSuccessful() ? firstShareOf(response.body()) : null;
                        if (onOutcome != null) onOutcome.accept(createOutcome(response, created));
                        share.setValue(created);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        if (onOutcome != null) onOutcome.accept(ActionResults.of(null, t));
                        share.setValue(null);
                    }
                });

        return share;
    }

    /** A good answer with no share in it did not create one: it is a failure, not "empty". */
    static ActionResult createOutcome(@NonNull Response<ApiResponse> response, @Nullable Share created) {
        ActionResult result = ActionResults.of(response, null);
        return result == ActionResult.DONE && created == null ? ActionResult.FAILED : result;
    }

    /** The share a createShare answer carries, or null when it carries none (a missing or empty list). */
    @Nullable
    static Share firstShareOf(@Nullable ApiResponse body) {
        if (body == null || body.getSubsonicResponse().getShares() == null) return null;

        List<Share> list = body.getSubsonicResponse().getShares().getShares();
        return list != null && !list.isEmpty() ? list.get(0) : null;
    }

    public void updateShare(String id, String description, Long expires, @NonNull Consumer<Boolean> onSuccess) {
        if (!shouldCall(OP_UPDATE_SHARE)) {
            onMainThread(() -> onSuccess.accept(false));
            return;
        }

        App.getSubsonicClientInstance(Preferences.getServer())
                .getSharingClient()
                .updateShare(id, description, expires)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        record(OP_UPDATE_SHARE, response);
                        onSuccess.accept(RatingAnswer.outcome(response) instanceof ApiOutcome.Ok);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        onSuccess.accept(false);
                    }
                });
    }

    public void deleteShare(String id, @NonNull Consumer<Boolean> onSuccess) {
        if (!shouldCall(OP_DELETE_SHARE)) {
            onMainThread(() -> onSuccess.accept(false));
            return;
        }

        App.getSubsonicClientInstance(false)
                .getSharingClient()
                .deleteShare(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        record(OP_DELETE_SHARE, response);
                        onSuccess.accept(RatingAnswer.outcome(response) instanceof ApiOutcome.Ok);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        onSuccess.accept(false);
                    }
                });
    }
}
