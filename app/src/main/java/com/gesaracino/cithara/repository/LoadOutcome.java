package com.gesaracino.cithara.repository;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence;
import com.gesaracino.cithara.subsonic.capability.AnswerEvidenceClassifier;
import com.gesaracino.cithara.subsonic.models.ResponseStatus;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;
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

    /** Failure judged by the HTTP status only: a transport failure, no response, or a non-2xx status. An HTTP 2xx answer
     * is an answer whatever its Subsonic envelope says (an error 70 included). For the lyrics request, where "nothing"
     * is never a failure.
     */
    static boolean isHttpFailure(@Nullable Response<ApiResponse> response, @Nullable Throwable failure) {
        return failure != null || response == null || !response.isSuccessful();
    }

    /**
     * How a list load whose answer held no usable list ended: {@link ListAnswer#NO_LIST} when the server answered now,
     * {@link ListAnswer#NONE} when the HTTP cache answered or could not.
     */
    static ListAnswer withoutList(@NonNull Response<ApiResponse> response) {
        return AnswerEvidenceClassifier.INSTANCE.classify(response) instanceof AnswerEvidence.CacheOnly ? ListAnswer.NONE : ListAnswer.NO_LIST;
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
     * True when a read that had to ask the server ({@code fromServer}) got no answer from it: only the HTTP cache
     * answered, or could not (a device without a network). Such a read failed, whatever its status says.
     */
    static boolean missedServer(@NonNull Response<ApiResponse> response, boolean fromServer) {
        return fromServer && response.raw().networkResponse() == null;
    }

    /**
     * The container of an answer that may replace a saved copy (artist information, top songs, album
     * notes), or null when it may not: only a live ok answer ({@link #isFailure} false and not
     * {@link #isFromHttpCache}; a revalidated one is live) that holds the container says anything.
     * An empty container is an answer with nothing. An error or a missing route is not one, and neither is
     * {@code listMember} sent as {@code null}.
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

    /**
     * Reports that an answer about one item held nothing usable, and why, to a listener that asks
     * ({@link ListOutcome}); any other is told "failed". For a read that only an answer of the server satisfies.
     */
    static void reportNoItem(@Nullable Consumer<Boolean> listener, @NonNull Response<ApiResponse> response) {
        if (listener == null) return;
        SubsonicResponse subsonic = response.body() != null ? response.body().getSubsonicResponse() : null;
        if (subsonic != null && subsonic.getError() != null && Integer.valueOf(70).equals(subsonic.getError().getCode())) {
            ListOutcome.report(listener, ListAnswer.NONE, NoListReason.Gone.INSTANCE);
        } else if (missedServer(response, true)) {
            ListOutcome.report(listener, ListAnswer.NONE, NoListReason.CacheOnly.INSTANCE);
        } else {
            ListOutcome.report(listener, ListAnswer.NO_LIST);
        }
    }

    /** Reports {@code failed} to {@code listener}, if there is one. */
    static void report(@Nullable Consumer<Boolean> listener, boolean failed) {
        if (listener != null) listener.accept(failed);
    }

    /** Reports the outcome of a call to {@code listener}, if there is one. */
    static void report(@Nullable Consumer<Boolean> listener, @Nullable Response<ApiResponse> response, @Nullable Throwable failure) {
        report(listener, response, failure, false);
    }

    /**
     * The same, with why there is no list for a listener that asks ({@link ListOutcome}). {@code fromServer} is true
     * for a read that only an answer of the server satisfies.
     */
    static void report(@Nullable Consumer<Boolean> listener, @Nullable Response<ApiResponse> response, @Nullable Throwable failure,
                       boolean fromServer) {
        if (listener == null) return;
        if (failure != null) {
            ListOutcome.report(listener, ListAnswer.NONE, NoListReason.of(failure));
        } else if (response != null && missedServer(response, fromServer)) {
            ListOutcome.report(listener, ListAnswer.NONE, NoListReason.CacheOnly.INSTANCE);
        } else {
            ListOutcome.report(listener, isFailure(response, null) ? ListAnswer.NO_LIST : ListAnswer.LIST);
        }
    }
}
