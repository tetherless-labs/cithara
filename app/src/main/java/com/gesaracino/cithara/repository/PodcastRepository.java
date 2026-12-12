package com.gesaracino.cithara.repository;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.PodcastChannel;
import com.gesaracino.cithara.subsonic.models.PodcastEpisode;
import com.gesaracino.cithara.subsonic.profile.Capabilities;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Podcast calls. A server that answered "not supported" to an operation (Navidrome: HTTP 501) is not
 * asked for it again until the record expires ({@link Capabilities}, EXT-003): a list call then
 * returns the empty list a failed call gives, an action reports {@link Result.Kind#NOT_SUPPORTED}, and
 * no request is sent. The screens do not change; only the repeated requests stop.
 */
public class PodcastRepository {
    private static final String TAG = "PodcastRepository";

    // The operation names as they go on the wire, the keys of the capability records.
    private static final String OP_GET_PODCASTS = "getPodcasts";
    private static final String OP_GET_NEWEST_PODCASTS = "getNewestPodcasts";
    private static final String OP_CREATE_PODCAST_CHANNEL = "createPodcastChannel";
    private static final String OP_DELETE_PODCAST_CHANNEL = "deletePodcastChannel";
    private static final String OP_DELETE_PODCAST_EPISODE = "deletePodcastEpisode";
    private static final String OP_DOWNLOAD_PODCAST_EPISODE = "downloadPodcastEpisode";

    private final Capabilities capabilities;

    public PodcastRepository() {
        this(new Capabilities());
    }

    public PodcastRepository(@NonNull Capabilities capabilities) {
        this.capabilities = capabilities;
    }

    public MutableLiveData<List<PodcastChannel>> getPodcastChannels(boolean includeEpisodes, String channelId) {
        return getPodcastChannels(includeEpisodes, channelId, false);
    }

    /**
     * [retryIfNotSupported]: the user asked for a refresh, so a record that the server does not
     * support this operation is dropped and the request is sent (a transient 501 from a proxy must
     * not hide podcasts for 7 days).
     */
    public MutableLiveData<List<PodcastChannel>> getPodcastChannels(boolean includeEpisodes, String channelId, boolean retryIfNotSupported) {
        return podcastChannels(includeEpisodes, channelId, retryIfNotSupported, new ArrayList<>(), null);
    }

    /**
     * The reporting variant for the Podcast tab and the catalogue (OUX-2.06): the list starts at null and is set
     * only by an answer; [onOutcome], when not null, gets once, on the main thread, whether the request failed
     * ({@code true}: no network, an HTTP error, a status other than ok) or the server answered ({@code false}).
     * A server that does not have the operation (HTTP 501, or a record of it) answered with nothing: the list is
     * empty and the outcome is {@code false}, as {@link LoadOutcome#isFailureUnlessNotSupported} says. The list
     * is set before the outcome is reported.
     */
    public MutableLiveData<List<PodcastChannel>> getPodcastChannels(@Nullable Consumer<Boolean> onOutcome) {
        return getPodcastChannels(false, null, false, onOutcome);
    }

    /** The reporting variant with all its parameters (the channel page asks for one channel with its episodes). */
    public MutableLiveData<List<PodcastChannel>> getPodcastChannels(boolean includeEpisodes, String channelId, boolean retryIfNotSupported, @Nullable Consumer<Boolean> onOutcome) {
        return podcastChannels(includeEpisodes, channelId, retryIfNotSupported, null, onOutcome);
    }

    private MutableLiveData<List<PodcastChannel>> podcastChannels(boolean includeEpisodes, String channelId, boolean retryIfNotSupported,
                                                                 @Nullable List<PodcastChannel> initial, @Nullable Consumer<Boolean> onOutcome) {
        MutableLiveData<List<PodcastChannel>> livePodcastChannel = new MutableLiveData<>(initial);

        if (retryIfNotSupported) {
            capabilities.forget(OP_GET_PODCASTS);
        }
        if (!capabilities.shouldCall(OP_GET_PODCASTS)) {
            livePodcastChannel.setValue(new ArrayList<>());
            LoadOutcome.report(onOutcome, false);
            return livePodcastChannel;
        }

        App.getSubsonicClientInstance(false)
                .getPodcastClient()
                .getPodcasts(includeEpisodes, channelId)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        capabilities.record(OP_GET_PODCASTS, ApiOutcomeClassifier.Companion.getDEFAULT().classify(response));
                        boolean failed = LoadOutcome.isFailureUnlessNotSupported(response, null);
                        if (!failed) {
                            // An ok answer without a list is the server's empty list; so is "not supported".
                            List<PodcastChannel> channels = null;
                            if (!LoadOutcome.isFailure(response, null) && response.body().getSubsonicResponse().getPodcasts() != null) {
                                channels = response.body().getSubsonicResponse().getPodcasts().getChannels();
                            }
                            boolean noChannels = channels == null || channels.isEmpty();
                            // The channel page asks for the episodes of one channel: a cached channel without any is as empty.
                            boolean noEpisodes = includeEpisodes && !noChannels && !anyEpisode(channels);
                            if (onOutcome != null && (noChannels || noEpisodes) && LoadOutcome.isFromHttpCache(response)) {
                                // An empty list from the HTTP cache is not the server's answer: no list, no "known empty".
                                LoadOutcome.report(onOutcome, true);
                                return;
                            }
                            livePodcastChannel.setValue(channels != null ? channels : new ArrayList<>());
                        }
                        LoadOutcome.report(onOutcome, failed);
                    }

                    @Override
                    public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                        LoadOutcome.report(onOutcome, true);
                    }
                });

        return livePodcastChannel;
    }

    /**
     * Network-only refresh, scoped to the captured server and epoch (it also serves the pull and a confirmed
     * queued change). [onOutcome] is reported as in {@link #getPodcastChannels(Consumer)}; the list is delivered
     * before it. [retryIfNotSupported]: the user asked, so a record that the server does not have the operation
     * is dropped first.
     */
    public androidx.lifecycle.LiveData<List<PodcastChannel>> getPodcastChannelsFresh(boolean retryIfNotSupported, @Nullable Consumer<Boolean> onOutcome) {
        return com.gesaracino.cithara.library.podcast.PodcastOutboxBridge.refreshChannels(retryIfNotSupported, false, null, onOutcome);
    }

    /** One channel with its episodes, network-only, as {@link #getPodcastChannelsFresh}. */
    public androidx.lifecycle.LiveData<List<PodcastChannel>> getPodcastChannelWithEpisodesFresh(String channelId, @Nullable Consumer<Boolean> onOutcome) {
        return com.gesaracino.cithara.library.podcast.PodcastOutboxBridge.refreshChannels(false, true, channelId, onOutcome);
    }

    /** The newest episodes, network-only, as {@link #getPodcastChannelsFresh}. */
    public androidx.lifecycle.LiveData<List<PodcastEpisode>> getNewestPodcastEpisodesFresh(boolean retryIfNotSupported, @Nullable Consumer<Boolean> onOutcome) {
        return com.gesaracino.cithara.library.podcast.PodcastOutboxBridge.refreshNewest(retryIfNotSupported, onOutcome);
    }

    public MutableLiveData<List<PodcastEpisode>> getNewestPodcastEpisodes(int count) {
        return getNewestPodcastEpisodes(count, false);
    }

    /** [retryIfNotSupported]: as in {@link #getPodcastChannels(boolean, String, boolean)}. */
    public MutableLiveData<List<PodcastEpisode>> getNewestPodcastEpisodes(int count, boolean retryIfNotSupported) {
        return newestPodcastEpisodes(count, retryIfNotSupported, new ArrayList<>(), null);
    }

    /** The reporting variant, as {@link #getPodcastChannels(Consumer)}: starts at null, reports one outcome. */
    public MutableLiveData<List<PodcastEpisode>> getNewestPodcastEpisodes(int count, @Nullable Consumer<Boolean> onOutcome) {
        return newestPodcastEpisodes(count, false, null, onOutcome);
    }

    private MutableLiveData<List<PodcastEpisode>> newestPodcastEpisodes(int count, boolean retryIfNotSupported,
                                                                       @Nullable List<PodcastEpisode> initial, @Nullable Consumer<Boolean> onOutcome) {
        MutableLiveData<List<PodcastEpisode>> liveNewestPodcastEpisodes = new MutableLiveData<>(initial);

        if (retryIfNotSupported) {
            capabilities.forget(OP_GET_NEWEST_PODCASTS);
        }
        if (!capabilities.shouldCall(OP_GET_NEWEST_PODCASTS)) {
            liveNewestPodcastEpisodes.setValue(new ArrayList<>());
            LoadOutcome.report(onOutcome, false);
            return liveNewestPodcastEpisodes;
        }

        App.getSubsonicClientInstance(false)
                .getPodcastClient()
                .getNewestPodcasts(count)
                .enqueue(new Callback<ApiResponse>() {
                    @Override
                    public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                        capabilities.record(OP_GET_NEWEST_PODCASTS, ApiOutcomeClassifier.Companion.getDEFAULT().classify(response));
                        boolean failed = LoadOutcome.isFailureUnlessNotSupported(response, null);
                        if (!failed) {
                            List<PodcastEpisode> episodes = null;
                            if (!LoadOutcome.isFailure(response, null) && response.body().getSubsonicResponse().getNewestPodcasts() != null) {
                                episodes = response.body().getSubsonicResponse().getNewestPodcasts().getEpisodes();
                            }
                            if (onOutcome != null && !anyCompleted(episodes) && LoadOutcome.isFromHttpCache(response)) {
                                // As for the channels: an empty list from the HTTP cache is no answer. The tab shows
                                // only the downloaded ("completed") episodes, so a cached list with none is as empty.
                                LoadOutcome.report(onOutcome, true);
                                return;
                            }
                            liveNewestPodcastEpisodes.setValue(episodes != null ? episodes : new ArrayList<>());
                        }
                        LoadOutcome.report(onOutcome, failed);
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
            /** HTTP 501: Navidrome answers it for podcasts when they are off. */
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
     * Sends [operation] unless the server is recorded as not supporting it; then nothing is sent and
     * the listener gets {@link Result.Kind#NOT_SUPPORTED}, as an HTTP 501 gives. The answer is
     * delivered on the main thread in both cases, after the caller returned, as Retrofit delivers it.
     */
    private void send(String operation, Supplier<Call<ApiResponse>> call, ResultListener listener, boolean guardSubsonicResponse) {
        if (!capabilities.shouldCall(operation)) {
            new Handler(Looper.getMainLooper()).post(
                    () -> listener.onResult(new Result(Result.Kind.NOT_SUPPORTED, 501, null, null)));
            return;
        }
        call.get().enqueue(resultCallback(operation, listener, guardSubsonicResponse));
    }

    /**
     * [guardSubsonicResponse]: the answers of the episode actions were always checked for a missing
     * "subsonic-response"; the channel actions read its status without checking.
     */
    private Callback<ApiResponse> resultCallback(String operation, ResultListener listener, boolean guardSubsonicResponse) {
        return new Callback<ApiResponse>() {
            @Override
            public void onResponse(@NonNull Call<ApiResponse> call, @NonNull Response<ApiResponse> response) {
                capabilities.record(operation, ApiOutcomeClassifier.Companion.getDEFAULT().classify(response));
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
        if (code == 501) {
            return new Result(Result.Kind.NOT_SUPPORTED, code, null, null);
        }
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
