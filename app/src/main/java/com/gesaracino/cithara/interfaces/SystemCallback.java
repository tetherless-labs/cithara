package com.gesaracino.cithara.interfaces;

import androidx.annotation.Keep;

@Keep
public interface SystemCallback {
    default void onError(Exception exception) {}
    default void onSuccess(String password, String token, String salt) {}

    // The ping answer also names the server software, when it says so. Defaults to the short
    // form, so a caller that does not care behaves as it did before.
    default void onSuccess(String password, String token, String salt, String serverType, String serverVersion) {
        onSuccess(password, token, salt);
    }

    // The request failed at the transport. Defaults to onError, so a caller that does not care
    // which of the two happened behaves as it did before.
    default void onNetworkFailure(Exception exception) {
        onError(exception);
    }
}
