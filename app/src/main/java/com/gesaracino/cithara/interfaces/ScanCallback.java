package com.gesaracino.cithara.interfaces;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;

import com.gesaracino.cithara.repository.ActionResult;

@Keep
public interface ScanCallback {
    default void onError(Exception exception) {}

    /**
     * How a scan call that did not succeed ended: FAILED (no usable answer, or an error answer) or
     * NOT_SUPPORTED. Called together with {@link #onError}, which carries a raw message that must
     * not be shown.
     */
    default void onFailed(ActionResult result) {}

    /**
     * {@link #onFailed(ActionResult)} with the Subsonic error code of an error answer, or null when
     * there was none (50 is "user is not authorized": a scan needs an administrator). The
     * repository calls this one; it falls back to the one without a code.
     */
    default void onFailed(ActionResult result, @Nullable Integer errorCode) {
        onFailed(result);
    }

    /** The server accepted {@code startScan} but its answer has no scan status, so there is nothing more to show. */
    default void onRequested() {}

    /**
     * @param count the number of songs the server counts, or null when the answer leaves it out: it is
     *              optional (LMS sends it only while a scan runs, Gonic leaves it out for an empty library).
     */
    default void onSuccess(boolean isScanning, @Nullable Long count) {}
}
