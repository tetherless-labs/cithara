package com.gesaracino.cithara.repository;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.interfaces.ScanCallback;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.capability.ServerOperations;
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities;

import retrofit2.Call;
import retrofit2.Callback;

/**
 * Library scan. A server whose API version or documentation says it has no such operation is not asked
 * ({@link OperationCapabilities}): the callback then gets an error without a message, and no request is
 * sent. No answer of a server is ever read, or remembered, as "not supported".
 */
public class ScanRepository {
    // The operation names as they go on the wire.
    private static final String OP_START_SCAN = ServerOperations.START_SCAN;
    private static final String OP_GET_SCAN_STATUS = ServerOperations.GET_SCAN_STATUS;

    @Nullable
    private OperationCapabilities capabilities;

    /** Production: the capabilities of the active server, opened on first use. */
    public ScanRepository() {
    }

    public ScanRepository(@NonNull OperationCapabilities capabilities) {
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

    public void startScan(ScanCallback callback) {
        if (skipped(OP_START_SCAN, callback)) return;

        App.getSubsonicClientInstance(false)
                .getMediaLibraryScanningClient()
                .startScan()
                .enqueue(callbackFor(OP_START_SCAN, callback));
    }

    public void getScanStatus(ScanCallback callback) {
        if (skipped(OP_GET_SCAN_STATUS, callback)) return;

        App.getSubsonicClientInstance(false)
                .getMediaLibraryScanningClient()
                .getScanStatus()
                .enqueue(callbackFor(OP_GET_SCAN_STATUS, callback));
    }

    /**
     * True when the server is known to have no {@code operation}: nothing is sent and the callback gets
     * an error (no message), on the main thread after the caller returned, as an answer is delivered.
     */
    private boolean skipped(String operation, ScanCallback callback) {
        OperationCapabilities c = capabilities();
        if (c == null || c.allows(operation)) return false;
        new Handler(Looper.getMainLooper()).post(() -> {
            callback.onFailed(ActionResult.NOT_SUPPORTED);
            callback.onError(new Exception((String) null));
        });
        return true;
    }

    /** The Subsonic error code of an answer that carries an error, or null. */
    @Nullable
    private static Integer errorCodeOf(retrofit2.Response<ApiResponse> response) {
        ApiResponse body = response.body();
        if (body == null || body.getSubsonicResponse() == null || body.getSubsonicResponse().getError() == null) return null;
        return body.getSubsonicResponse().getError().getCode();
    }

    private Callback<ApiResponse> callbackFor(String operation, ScanCallback callback) {
        return new Callback<ApiResponse>() {
            @Override
            public void onResponse(@NonNull Call<ApiResponse> call, @NonNull retrofit2.Response<ApiResponse> response) {
                ActionResult result = ActionResults.of(response, null);
                if (result == ActionResult.FAILED) {
                    callback.onFailed(result, errorCodeOf(response));
                }
                if (response.isSuccessful() && response.body() != null && response.body().getSubsonicResponse() != null) {
                    if (response.body().getSubsonicResponse().getError() != null) {
                        callback.onError(new Exception(response.body().getSubsonicResponse().getError().getMessage()));
                    } else if (response.body().getSubsonicResponse().getScanStatus() != null) {
                        callback.onSuccess(response.body().getSubsonicResponse().getScanStatus().isScanning(), response.body().getSubsonicResponse().getScanStatus().getCount());
                    } else if (result == ActionResult.DONE && OP_START_SCAN.equals(operation)) {
                        // An OK answer with no scan status (Ampache's stub): the scan was asked for, and that is all that is known.
                        callback.onRequested();
                    }
                }
            }

            @Override
            public void onFailure(@NonNull Call<ApiResponse> call, @NonNull Throwable t) {
                callback.onFailed(ActionResults.of(null, t));
                callback.onError(new Exception(t.getMessage()));
            }
        };
    }
}
