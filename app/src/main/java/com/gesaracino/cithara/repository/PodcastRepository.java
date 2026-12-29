package com.gesaracino.cithara.repository;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.subsonic.models.Podcasts;
import com.gesaracino.cithara.subsonic.models.NewestPodcasts;
import com.gesaracino.cithara.subsonic.capability.ServerOperations;
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.PodcastChannel;
import com.gesaracino.cithara.subsonic.models.PodcastEpisode;
import com.gesaracino.cithara.subsonic.profile.ServerPolicies;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Podcast calls. A server whose API version or documentation says it has no such operation is not asked
 * ({@link OperationCapabilities}): a list call then returns the empty list and an action reports
 * {@link Result.Kind#NOT_SUPPORTED}. No answer of a server is ever read, or remembered, as "not supported".
 * A list is one only when an ok answer holds it: without the container, or with the list sent as
 * {@code null}, the load failed, and {@code {}} is the empty list. Where a server rule says that the server
 * that answered sends its empty list as {@code null} ({@link ServerPolicies#sendsEmptyPodcastListsAsNull}),
 * {@code null} is the empty list too.
 */
public class PodcastRepository {
    private static final String TAG = "PodcastRepository";

    // The operation names as they go on the wire.
    private static final String OP_GET_PODCASTS = ServerOperations.GET_PODCASTS;
    private static final String OP_GET_NEWEST_PODCASTS = ServerOperations.GET_NEWEST_PODCASTS;
    private static final String OP_CREATE_PODCAST_CHANNEL = ServerOperations.CREATE_PODCAST_CHANNEL;
    private static final String OP_DELETE_PODCAST_CHANNEL = ServerOperations.DELETE_PODCAST_CHANNEL;
    private static final String OP_DELETE_PODCAST_EPISODE = ServerOperations.DELETE_PODCAST_EPISODE;
    private static final String OP_DOWNLOAD_PODCAST_EPISODE = ServerOperations.DOWNLOAD_PODCAST_EPISODE;

    private final OperationCapabilities capabilities;

    public PodcastRepository() {
        this(ServerOperations.forActiveServer());
    }

    public PodcastRepository(@NonNull OperationCapabilities capabilities) {
        this.capabilities = capabilities;
    }

    public MutableLiveData<List<PodcastChannel>> getPodcastChannels(boolean includeEpisodes, String channelId) {
        return podcastChannels(includeEpisodes, channelId, new ArrayList<>(), null);
    }

    /**
     * The reporting variant for the Podcast tab and the catalogue (OUX-2.06): the list starts at null and is set
     * only by a usable list; [onOutcome], when not null, gets once, on the main thread, whether there was none
     * ({@code true}: no network, an HTTP error, a status other than ok, no list in the answer) or there was one
     * ({@code false}). A {@link ListOutcome} also learns whether the server answered. The list is set before the
     * outcome is reported.
     */
    public MutableLiveData<List<PodcastChannel>> getPodcastChannels(@Nullable Consumer<Boolean> onOutcome) {
        return getPodcastChannels(false, null, onOutcome);
    }

    /** The reporting variant with all its parameters (the channel page asks for one channel with its episodes). */
    public MutableLiveData<List<PodcastChannel>> getPodcastChannels(boolean includeEpisodes, String channelId, @Nullable Consumer<Boolean> onOutcome) {
        return podcastChannels(includeEpisodes, channelId, null, onOutcome);
    }

    private MutableLiveData<List<PodcastChannel>> podcastChannels(boolean includeEpisodes, String channelId,
                                                                 @Nullable List<PodcastChannel> initial, @Nullable Consumer<Boolean> onOutcome) {
        MutableLiveData<List<PodcastChannel>> livePodcastChannel = new MutableLiveData<>(initial);

        if (!capabilities.allows(OP_GET_PODCASTS)) {
            livePodcastChannel.setValue(new ArrayList<>());
            ListOutcome.report(onOutcome, ListAnswer.LIST, NoListReason.NotAsked.INSTANCE);
            return livePodcastChannel;
        }

        App.getSubsonicClientInstance(false)
                .getPodcastClient()
                .getPodcasts(includeEpisodes, channelId)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        Podcasts container = LoadOutcome.isFailure(response, null) ? null : response.body().getSubsonicResponse().getPodcasts();
                        if (container == null || (container.sentAsNull("channel") && !nullIsEmptyList(response))
                                || (includeEpisodes && episodesSentAsNull(container.getChannels()))) {
                            ListOutcome.report(onOutcome, LoadOutcome.withoutList(response));
                            return;
                        }
                        List<PodcastChannel> channels = container.getChannels();
                        boolean noChannels = channels == null || channels.isEmpty();
                        // The channel page asks for the episodes of one channel: a cached channel without any is as empty.
                        boolean noEpisodes = includeEpisodes && !noChannels && !anyEpisode(channels);
                        if (onOutcome != null && (noChannels || noEpisodes) && LoadOutcome.isFromHttpCache(response)) {
                            // An empty list from the HTTP cache is not the server's answer: no list, no "known empty".
                            ListOutcome.report(onOutcome, ListAnswer.NONE);
                            return;
                        }
                        livePodcastChannel.setValue(channels != null ? channels : new ArrayList<>());
                        LoadOutcome.report(onOutcome, false);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        LoadOutcome.report(onOutcome, true);
                    }
                });

        return livePodcastChannel;
    }

    /** True when the server that sent this answer sends an empty list of channels or newest episodes as {@code null}. */
    private static boolean nullIsEmptyList(@NonNull Response<ApiResponse> response) {
        return ServerPolicies.INSTANCE.sendsEmptyPodcastListsAsNull(response.body().getSubsonicResponse().getType());
    }

    private static boolean episodesSentAsNull(@Nullable List<PodcastChannel> channels) {
        if (channels == null) return false;
        for (PodcastChannel channel : channels) {
            if (channel != null && channel.sentAsNull("episode")) return true;
        }
        return false;
    }

    /**
     * Network-only refresh, scoped to the captured server and epoch (it also serves the pull and a confirmed
     * queued change). [onOutcome] is reported as in {@link #getPodcastChannels(Consumer)}; the list is delivered
     * before it.
     */
    public androidx.lifecycle.LiveData<List<PodcastChannel>> getPodcastChannelsFresh(@Nullable Consumer<Boolean> onOutcome) {
        return com.gesaracino.cithara.library.podcast.PodcastOutboxBridge.refreshChannels(false, null, onOutcome);
    }

    /** One channel with its episodes, network-only, as {@link #getPodcastChannelsFresh}. */
    public androidx.lifecycle.LiveData<List<PodcastChannel>> getPodcastChannelWithEpisodesFresh(String channelId, @Nullable Consumer<Boolean> onOutcome) {
        return com.gesaracino.cithara.library.podcast.PodcastOutboxBridge.refreshChannels(true, channelId, onOutcome);
    }

    /** The newest episodes, network-only, as {@link #getPodcastChannelsFresh}. */
    public androidx.lifecycle.LiveData<List<PodcastEpisode>> getNewestPodcastEpisodesFresh(@Nullable Consumer<Boolean> onOutcome) {
        return com.gesaracino.cithara.library.podcast.PodcastOutboxBridge.refreshNewest(onOutcome);
    }

    public MutableLiveData<List<PodcastEpisode>> getNewestPodcastEpisodes(int count) {
        return newestPodcastEpisodes(count, new ArrayList<>(), null);
    }

    /** The reporting variant, as {@link #getPodcastChannels(Consumer)}: starts at null, reports one outcome. */
    public MutableLiveData<List<PodcastEpisode>> getNewestPodcastEpisodes(int count, @Nullable Consumer<Boolean> onOutcome) {
        return newestPodcastEpisodes(count, null, onOutcome);
    }

    private MutableLiveData<List<PodcastEpisode>> newestPodcastEpisodes(int count,
                                                                       @Nullable List<PodcastEpisode> initial, @Nullable Consumer<Boolean> onOutcome) {
        MutableLiveData<List<PodcastEpisode>> liveNewestPodcastEpisodes = new MutableLiveData<>(initial);

        if (!capabilities.allows(OP_GET_NEWEST_PODCASTS)) {
            liveNewestPodcastEpisodes.setValue(new ArrayList<>());
            ListOutcome.report(onOutcome, ListAnswer.LIST, NoListReason.NotAsked.INSTANCE);
            return liveNewestPodcastEpisodes;
        }

        App.getSubsonicClientInstance(false)
                .getPodcastClient()
                .getNewestPodcasts(count)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        NewestPodcasts container = LoadOutcome.isFailure(response, null) ? null : response.body().getSubsonicResponse().getNewestPodcasts();
                        if (container == null || (container.sentAsNull("episode") && !nullIsEmptyList(response))) {
                            ListOutcome.report(onOutcome, LoadOutcome.withoutList(response));
                            return;
                        }
                        List<PodcastEpisode> episodes = container.getEpisodes();
                        if (onOutcome != null && !anyCompleted(episodes) && LoadOutcome.isFromHttpCache(response)) {
                            // As for the channels: an empty list from the HTTP cache is no answer. The tab shows
                            // only the downloaded ("completed") episodes, so a cached list with none is as empty.
                            ListOutcome.report(onOutcome, ListAnswer.NONE);
                            return;
                        }
                        liveNewestPodcastEpisodes.setValue(episodes != null ? episodes : new ArrayList<>());
                        LoadOutcome.report(onOutcome, false);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        LoadOutcome.report(onOutcome, true);
                    }
                });

        return liveNewestPodcastEpisodes;
    }

    private static boolean anyEpisode(List<PodcastChannel> channels) {
        for (PodcastChannel channel : channels) {
            if (channel != null && channel.getEpisodes() != null && !channel.getEpisodes().isEmpty()) return true;
        }
        return false;
    }

    private static boolean anyCompleted(@Nullable List<PodcastEpisode> episodes) {
        if (episodes == null) return false;
        for (PodcastEpisode episode : episodes) {
            if (episode != null && "completed".equals(episode.getStatus())) return true;
        }
        return false;
    }

    public Call<ApiResponse> refreshPodcasts() {
        return App.getSubsonicClientInstance(false)
                .getPodcastClient()
                .refreshPodcasts();
    }

    /**
     * How the server answered a podcast action, without the wire types: the view model decides what to
     * show. [kind] says what came back; [httpCode] is the HTTP status of the answer (0 for
     * [Kind#NETWORK_ERROR]); [serverMessage] is the body of an HTTP error, null when it is empty or
     * unreadable; [error] is the transport failure.
     */
    public static final class Result {
        public enum Kind {
            /** HTTP 2xx with a body whose status is "ok". */
            OK,
            /** Nothing was sent: the server's API version or documentation says it has no such operation. */
            NOT_SUPPORTED,
            /** HTTP 2xx with a body whose status is not "ok". */
            FAILED_STATUS,
            /** Any other HTTP answer (error status, or 2xx without a body). */
            HTTP_ERROR,
            /** No answer: the request failed on the way. */
            NETWORK_ERROR
        }

        @NonNull
        public final Kind kind;
        public final int httpCode;
        public final String serverMessage;
        public final Throwable error;

        private Result(@NonNull Kind kind, int httpCode, String serverMessage, Throwable error) {
            this.kind = kind;
            this.httpCode = httpCode;
            this.serverMessage = serverMessage;
            this.error = error;
        }
    }

    public interface ResultListener {
        void onResult(@NonNull Result result);
    }

    public void createPodcastChannel(String url, @NonNull ResultListener listener) {
        send(OP_CREATE_PODCAST_CHANNEL, () -> App.getSubsonicClientInstance(false)
                .getPodcastClient()
                .createPodcastChannel(url), listener, false);
    }

    public void deletePodcastChannel(String channelId, @NonNull ResultListener listener) {
        send(OP_DELETE_PODCAST_CHANNEL, () -> App.getSubsonicClientInstance(false)
                .getPodcastClient()
                .deletePodcastChannel(channelId), listener, false);
    }

    public void deletePodcastEpisode(String episodeId, @NonNull ResultListener listener) {
        send(OP_DELETE_PODCAST_EPISODE, () -> App.getSubsonicClientInstance(false)
                .getPodcastClient()
                .deletePodcastEpisode(episodeId), listener, true);
    }

    public void downloadPodcastEpisode(String episodeId, @NonNull ResultListener listener) {
        send(OP_DOWNLOAD_PODCAST_EPISODE, () -> App.getSubsonicClientInstance(false)
                .getPodcastClient()
                .downloadPodcastEpisode(episodeId), listener, true);
    }

    /**
     * Sends [operation] unless the server is known not to have it; then nothing is sent and the
     * listener gets {@link Result.Kind#NOT_SUPPORTED}. The answer is
     * delivered on the main thread in both cases, after the caller returned, as Retrofit delivers it.
     */
    private void send(String operation, Supplier<Call<ApiResponse>> call, ResultListener listener, boolean guardSubsonicResponse) {
        if (!capabilities.allows(operation)) {
            new Handler(Looper.getMainLooper()).post(
                    () -> listener.onResult(new Result(Result.Kind.NOT_SUPPORTED, 501, null, null)));
            return;
        }
        call.get().enqueue(resultCallback(listener, guardSubsonicResponse));
    }

    /**
     * [guardSubsonicResponse]: the answers of the episode actions were always checked for a missing
     * "subsonic-response"; the channel actions read its status without checking.
     */
    private Callback<ApiResponse> resultCallback(ResultListener listener, boolean guardSubsonicResponse) {
        return new Callback<ApiResponse>() {
            @Override
            public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                listener.onResult(classify(response, guardSubsonicResponse));
            }

            @Override
            public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                listener.onResult(new Result(Result.Kind.NETWORK_ERROR, 0, null, t));
            }
        };
    }

    private static Result classify(Response<ApiResponse> response, boolean guardSubsonicResponse) {
        int code = response.code();
        ApiResponse body = response.body();
        if (response.isSuccessful() && body != null) {
            boolean ok = guardSubsonicResponse
                    ? body.getSubsonicResponse() != null && "ok".equals(body.getSubsonicResponse().getStatus())
                    : "ok".equals(body.getSubsonicResponse().getStatus());
            return new Result(ok ? Result.Kind.OK : Result.Kind.FAILED_STATUS, code, null, null);
        }
        return new Result(Result.Kind.HTTP_ERROR, code, readErrorBody(response), null);
    }

    private static String readErrorBody(Response<ApiResponse> response) {
        if (response.errorBody() == null) {
            return null;
        }
        try {
            String serverMsg = response.errorBody().string();
            return serverMsg.isEmpty() ? null : serverMsg;
        } catch (IOException e) {
            Log.e(TAG, "Error reading error body", e);
            return null;
        }
    }
}
