package com.gesaracino.cithara.repository;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.subsonic.models.Shares;
import com.gesaracino.cithara.subsonic.capability.ServerOperations;
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.Share;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome;
import com.gesaracino.cithara.util.Preferences;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Shares. A server whose API version or documentation says it has no such operation is not asked
 * ({@link OperationCapabilities}): a call then gives what it gives without shares, without a request. No
 * answer of a server is ever read, or remembered, as "not supported". A list is one only when an ok answer
 * holds it: without the container, or with the list sent as {@code null}, the load failed, and {@code {}}
 * is the empty list. An empty list of the HTTP cache is no answer.
 */
public class SharingRepository {
    // The operation names as they go on the wire.
    private static final String OP_GET_SHARES = ServerOperations.GET_SHARES;
    private static final String OP_CREATE_SHARE = ServerOperations.CREATE_SHARE;
    private static final String OP_UPDATE_SHARE = ServerOperations.UPDATE_SHARE;
    private static final String OP_DELETE_SHARE = ServerOperations.DELETE_SHARE;

    @Nullable
    private OperationCapabilities capabilities;

    /** Production: the capabilities of the active server, opened on first use. */
    public SharingRepository() {
    }

    public SharingRepository(@NonNull OperationCapabilities capabilities) {
        this.capabilities = capabilities;
    }

    /**
     * The capabilities, opened on first use so that building the repository needs no profile store.
     * Null when the store cannot be opened: then every operation is sent.
     */
    @Nullable
    private synchronized OperationCapabilities capabilities() {
        if (capabilities == null) {
            try {
                capabilities = ServerOperations.forActiveServer();
            } catch (RuntimeException e) {
                return null;
            }
        }
        return capabilities;
    }

    private boolean allows(String operation) {
        OperationCapabilities c = capabilities();
        return c == null || c.allows(operation);
    }

    private static void onMainThread(Runnable action) {
        new Handler(Looper.getMainLooper()).post(action);
    }

    public MutableLiveData<List<Share>> getShares() {
        return loadShares(null, false, false);
    }

    /**
     * Reporting mode: like {@link #getShares()}, except that the LiveData has no initial value, a
     * failure posts nothing, and a list always posts (an empty one when there are no shares). So a
     * caller that already has a list sees nothing change until the server has sent one, and keeps its
     * list when the load fails.
     *
     * @param onOutcome called once, on the main thread, when the call ends: true if there was no list,
     *                  false if there was. A {@link ListOutcome} also learns whether the server answered.
     *                  May be null.
     */
    public MutableLiveData<List<Share>> getShares(@Nullable Consumer<Boolean> onOutcome) {
        return loadShares(onOutcome, true, false);
    }

    /**
     * As {@link #getShares(Consumer)}, for a read that must come from the server (a pull, a Retry, a read after a
     * change): an answer of the HTTP cache is no answer, and the cache keeps the server's for offline reads.
     */
    public MutableLiveData<List<Share>> getSharesForRefresh(@Nullable Consumer<Boolean> onOutcome) {
        return loadShares(onOutcome, true, true);
    }

    private MutableLiveData<List<Share>> loadShares(@Nullable Consumer<Boolean> onOutcome, boolean reporting, boolean fromServer) {
        MutableLiveData<List<Share>> shares = reporting ? new MutableLiveData<>() : new MutableLiveData<>(new ArrayList<>());

        if (!allows(OP_GET_SHARES)) {
            // A server documented as not having shares has none to give: in reporting mode that is an
            // empty list, then "not failed". Delivered after the caller returned, on the main thread, as
            // an answer is.
            if (reporting) {
                onMainThread(() -> {
                    shares.setValue(new ArrayList<>());
                    ListOutcome.report(onOutcome, ListAnswer.LIST, NoListReason.NotAsked.INSTANCE);
                });
            }
            return shares;
        }

        com.gesaracino.cithara.subsonic.api.sharing.SharingClient client = App.getSubsonicClientInstance(false).getSharingClient();
        (fromServer ? client.getSharesForRefresh() : client.getShares())
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        List<Share> list = usableShares(response, fromServer);
                        if (list == null) {
                            ListOutcome.report(onOutcome, LoadOutcome.withoutList(response), NoListReason.CacheOnly.INSTANCE);
                            return;
                        }
                        if (reporting && list.isEmpty() && LoadOutcome.isFromHttpCache(response)) {
                            // An empty list from the HTTP cache is not the server's answer, as for the podcasts.
                            ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.CacheOnly.INSTANCE);
                            return;
                        }
                        shares.setValue(list);
                        LoadOutcome.report(onOutcome, false);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        LoadOutcome.report(onOutcome, null, t);
                    }
                });

        return shares;
    }

    /** The share list of an ok answer (a live one for a read from the server), or null when it holds none. */
    @Nullable
    private static List<Share> usableShares(@NonNull Response<ApiResponse> response, boolean fromServer) {
        if (LoadOutcome.isFailure(response, null)) return null;
        if (fromServer && (response.raw().networkResponse() == null || response.raw().cacheResponse() != null)) return null;
        Shares container = response.body().getSubsonicResponse().getShares();
        if (container == null || container.sentAsNull("share")) return null;
        return container.getShares() == null ? new ArrayList<>() : container.getShares();
    }

    public MutableLiveData<Share> createShare(String id, String description, Long expires) {
        return createShare(id, description, expires, null);
    }

    /**
     * As {@link #createShare(String, String, Long)}, and reports how the call ended, once, just
     * before the share is posted (null when there is none): DONE with a share, NOT_SUPPORTED when the
     * server is known to have no shares (nothing is sent), FAILED for no answer, an error answer, or an
     * answer with no share in it. Main thread.
     */
    public MutableLiveData<Share> createShare(String id, String description, Long expires, @Nullable Consumer<ActionResult> onOutcome) {
        MutableLiveData<Share> share = new MutableLiveData<>();

        if (!allows(OP_CREATE_SHARE)) {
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
        if (!allows(OP_UPDATE_SHARE)) {
            onMainThread(() -> onSuccess.accept(false));
            return;
        }

        App.getSubsonicClientInstance(Preferences.getServer())
                .getSharingClient()
                .updateShare(id, description, expires)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        onSuccess.accept(RatingAnswer.outcome(response) instanceof ApiOutcome.Ok);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        onSuccess.accept(false);
                    }
                });
    }

    public void deleteShare(String id, @NonNull Consumer<Boolean> onSuccess) {
        if (!allows(OP_DELETE_SHARE)) {
            onMainThread(() -> onSuccess.accept(false));
            return;
        }

        App.getSubsonicClientInstance(false)
                .getSharingClient()
                .deleteShare(id)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        onSuccess.accept(RatingAnswer.outcome(response) instanceof ApiOutcome.Ok);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        onSuccess.accept(false);
                    }
                });
    }
}
