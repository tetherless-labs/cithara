package com.gesaracino.cithara.repository;

import androidx.annotation.Nullable;

import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.ResponseStatus;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier;
import com.gesaracino.cithara.subsonic.utils.JsonMembersAware;

import java.util.function.Consumer;
import java.util.function.Function;

import retrofit2.Response;

/**
 * The failure signal of the Library and Home tab loads (artists, genres, playlists, music
 * folders, songs, starred items, albums by year, decades, shares).
 *
 * Those repository methods return a LiveData that stays empty when the call fails, so a caller
 * cannot tell "failed" from "still loading". The overloads that take a {@code Consumer<Boolean>}
 * report one outcome per call through {@link #report}: {@code true} when the load failed,
 * {@code false} when the server answered, even with an empty list. It touches no Android API.
 */
final class LoadOutcome {
    private LoadOutcome() {
    }

    /**
     * True for a transport failure ({@code failure} is set), no response, a non-2xx response, an
     * empty body, no Subsonic envelope, or {@code status != ok}.
     */
    static boolean isFailure(@Nullable Response<ApiResponse> response, @Nullable Throwable failure) {
        if (failure != null || response == null) return true;
        if (!response.isSuccessful() || response.body() == null) return true;
        SubsonicResponse subsonic = response.body().getSubsonicResponse();
        return subsonic == null || !ResponseStatus.OK.equals(subsonic.getStatus());
    }

    /**
     * True when the server answered that it does not have the operation at all ({@link
     * ApiOutcome.NotSupported}: HTTP 501, or a 404 with no Subsonic answer, or a known error
     * message). That is an answer: the server has nothing of this kind to give. Never true for a
     * transport failure, and no other failed answer counts.
     */
    static boolean isNotSupported(@Nullable Response<ApiResponse> response, @Nullable Throwable failure) {
        return failure == null && response != null
                && ApiOutcomeClassifier.Companion.getDEFAULT().classify(response) instanceof ApiOutcome.NotSupported;
    }

    /**
     * Like {@link #isFailure}, except that a server that does not have the operation
     * ({@link #isNotSupported}) answered with nothing: it is not a failure. Not for an answer that
     * replaces a saved copy: see {@link #savable}.
     */
    static boolean isFailureUnlessNotSupported(@Nullable Response<ApiResponse> response, @Nullable Throwable failure) {
        return isFailure(response, failure) && !isNotSupported(response, failure);
    }

    /**
     * Failure judged by the HTTP status only: a transport failure, no response, or a non-2xx status
     * that is not "not supported". An HTTP 2xx answer is an answer whatever its Subsonic envelope says
     * (an error 70 included). For the lyrics request, where "nothing" is never a failure.
     */
    static boolean isHttpFailureUnlessNotSupported(@Nullable Response<ApiResponse> response, @Nullable Throwable failure) {
        if (failure != null || response == null) return true;
        return !response.isSuccessful() && !isNotSupported(response, null);
    }

    /**
     * True when {@code response} is an ok answer that the HTTP cache served and the network did not
     * (offline, only-if-cached). An answer from the HTTP cache never counts as "the server has
     * none": a list that was empty when it was cached says nothing about now. For the podcast
     * loads, which treat such an answer as no answer (OUX-2.06).
     */
    static boolean isFromHttpCache(@Nullable Response<ApiResponse> response) {
        return response != null
                && response.raw().networkResponse() == null
                && response.raw().cacheResponse() != null;
    }

    /**
     * The container of an answer that may replace a saved copy (artist information, top songs, album
     * notes), or null when it may not: only a live ok answer ({@link #isFailure} false and not
     * {@link #isFromHttpCache}; a revalidated one is live) that holds the container says anything.
     * An empty container is an answer with nothing. A missing route or "not supported" is not one,
     * and neither is {@code listMember} sent as {@code null}.
     *
     * @param listMember the name of the list in the container, or null when it holds none
     */
    @Nullable
    static <T> T savable(@Nullable Response<ApiResponse> response, Function<SubsonicResponse, T> container,
                         @Nullable String listMember) {
        if (isFailure(response, null) || isFromHttpCache(response)) return null;
        T found = container.apply(response.body().getSubsonicResponse());
        if (listMember != null && found instanceof JsonMembersAware && ((JsonMembersAware) found).sentAsNull(listMember)) {
            return null;
        }
        return found;
    }

    /** Reports {@code failed} to {@code listener}, if there is one. */
    static void report(@Nullable Consumer<Boolean> listener, boolean failed) {
        if (listener != null) listener.accept(failed);
    }

    /** Reports the outcome of a call to {@code listener}, if there is one. */
    static void report(@Nullable Consumer<Boolean> listener, @Nullable Response<ApiResponse> response, @Nullable Throwable failure) {
        if (listener != null) listener.accept(isFailure(response, failure));
    }
}
