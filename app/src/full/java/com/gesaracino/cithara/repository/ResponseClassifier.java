package com.gesaracino.cithara.repository;

import androidx.annotation.Nullable;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.LibraryResult;
import androidx.media3.session.SessionError;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.util.AppLocale;
import com.gesaracino.cithara.subsonic.SubsonicApiException;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.models.Error;
import com.gesaracino.cithara.subsonic.models.ResponseStatus;
import com.gesaracino.cithara.subsonic.models.SubsonicResponse;
import com.google.common.collect.ImmutableList;

import retrofit2.Response;

/**
 * Tells a Subsonic answer that has nothing in it from one that failed. Subsonic says "nothing"
 * (no starred songs, no playlists, no podcasts) by leaving the list out of a successful answer,
 * so a missing list is an empty result, not an error.
 */
@UnstableApi
public final class ResponseClassifier {
    private ResponseClassifier() {
    }

    /**
     * @return null when the server answered successfully (HTTP success, body present, status "ok"),
     * otherwise the error: {@link SessionError#ERROR_SESSION_AUTHENTICATION_EXPIRED} when the server
     * refused the credentials, {@link SessionError#ERROR_IO} for any other failure
     */
    @Nullable
    public static SessionError classify(@Nullable Response<ApiResponse> response) {
        if (response == null) {
            return new SessionError(SessionError.ERROR_IO, "No response");
        }
        if (!response.isSuccessful()) {
            return new SessionError(SessionError.ERROR_IO, "HTTP " + response.code());
        }
        ApiResponse body = response.body();
        if (body == null) {
            return new SessionError(SessionError.ERROR_IO, "Empty response body");
        }

        SubsonicResponse subsonicResponse;
        try {
            subsonicResponse = body.getSubsonicResponse();
        } catch (RuntimeException e) {
            // a body without "subsonic-response" has no usable answer
            return new SessionError(SessionError.ERROR_IO, "No subsonic-response in the body");
        }
        if (subsonicResponse == null) {
            return new SessionError(SessionError.ERROR_IO, "No subsonic-response in the body");
        }

        if (ResponseStatus.OK.equals(subsonicResponse.getStatus())) {
            return null;
        }

        Error error = subsonicResponse.getError();
        Integer code = error != null ? error.getCode() : null;
        String message = error != null && error.getMessage() != null ? error.getMessage() : "Subsonic request failed";
        if (code != null && isAuthenticationFailure(code)) {
            // A server that refuses the way of signing in says nothing about the password: say so
            if (isMethodRefused(code)) {
                message = AppLocale.INSTANCE.localized(App.getContext()).getString(R.string.signin_token_refused);
            }
            return new SessionError(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, message);
        }
        return new SessionError(SessionError.ERROR_IO, message);
    }

    /** The error of a successful answer without the list it was asked for, where that list may not be read as empty. */
    public static SessionError missingList() {
        return new SessionError(SessionError.ERROR_IO, "No list in the answer");
    }

    private static final String NO_PODCAST_LIST = "No podcast list in the answer";

    /** The server answered the podcast request without a list: the car's message row says so. */
    public static SessionError missingPodcastList() {
        return new SessionError(SessionError.ERROR_IO, NO_PODCAST_LIST);
    }

    public static boolean isMissingPodcastList(@Nullable SessionError error) {
        return error != null && NO_PODCAST_LIST.equals(error.message);
    }

    /**
     * The result for a list the answer did not carry: empty when the server answered successfully,
     * an error otherwise.
     */
    public static LibraryResult<ImmutableList<MediaItem>> emptyOrError(@Nullable Response<ApiResponse> response) {
        SessionError error = classify(response);
        if (error != null) {
            return LibraryResult.ofError(error);
        }
        return LibraryResult.ofItemList(ImmutableList.of(), null);
    }

    // Subsonic error codes 40, 41, 42 and 44 mean the sign-in is not accepted: wrong user or password,
    // token authentication or the method not supported, invalid API key. 43 (several methods sent) is
    // a client error that no sign-in cures.
    static boolean isAuthenticationFailure(int subsonicErrorCode) {
        return subsonicErrorCode >= SubsonicApiException.WRONG_CREDENTIALS
                && subsonicErrorCode <= SubsonicApiException.INVALID_API_KEY
                && subsonicErrorCode != SubsonicApiException.MULTIPLE_METHODS;
    }

    private static boolean isMethodRefused(int subsonicErrorCode) {
        return subsonicErrorCode == SubsonicApiException.TOKEN_NOT_SUPPORTED
                || subsonicErrorCode == SubsonicApiException.METHOD_NOT_SUPPORTED;
    }
}
