package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.repository.RadioRepository;
import com.gesaracino.cithara.subsonic.models.InternetRadioStation;

public class RadioEditorViewModel extends AndroidViewModel {
    private static final String TAG = "RadioEditorViewModel";

    /** What the last write asked for: the message shown when it succeeds names it. */
    public enum Change { ADDED, UPDATED, DELETED }

    private final RadioRepository radioRepository;
    private InternetRadioStation toEdit;
    private boolean isLocal = false;
    private boolean writePending = false;
    /** A save of the dialog has been sent and not answered: another tap on Save is ignored until it is. */
    private boolean saveInFlight = false;
    private Change lastChange = Change.UPDATED;

    private final MutableLiveData<Boolean> isSuccess = new MutableLiveData<>(false);
    private final MutableLiveData<String> errorMessage = new MutableLiveData<>();

    public RadioEditorViewModel(@NonNull Application application) {
        this(application, new RadioRepository());
    }

    @androidx.annotation.VisibleForTesting
    public RadioEditorViewModel(@NonNull Application application, @NonNull RadioRepository radioRepository) {
        super(application);
        this.radioRepository = radioRepository;
    }

    public LiveData<Boolean> getIsSuccess() { return isSuccess; }
    public LiveData<String> getErrorMessage() { return errorMessage; }
    public boolean isWritePending() { return writePending; }
    public Change getLastChange() { return lastChange; }

    /**
     * The message for a write that succeeded: the station was added, updated or deleted, or, when
     * {@code pending}, the change (or the deletion) waits on this device for the server. Pure.
     */
    @StringRes
    public static int successMessage(@NonNull Change change, boolean pending) {
        if (pending) {
            return change == Change.DELETED ? R.string.radio_pending_delete : R.string.radio_pending_saved;
        }
        switch (change) {
            case ADDED:
                return R.string.radio_editor_dialog_added;
            case DELETED:
                return R.string.radio_editor_dialog_deleted;
            case UPDATED:
            default:
                return R.string.radio_editor_dialog_updated;
        }
    }

    public void clearError() {
        errorMessage.setValue(null);
    }

    public InternetRadioStation getRadioToEdit() {
        return toEdit;
    }

    public void setRadioToEdit(InternetRadioStation internetRadioStation) {
        this.toEdit = internetRadioStation;
        this.isLocal = internetRadioStation != null && radioRepository.isLocalStation(internetRadioStation.getId());
    }

    public boolean isLocal() {
        return isLocal;
    }

    public void setLocal(boolean local) {
        isLocal = local;
    }

    public boolean isEditing() {
        return toEdit != null;
    }

    public void createRadio(String name, String streamURL, String homepageURL, String coverArtUrl) {
        if (saveInFlight) return;
        errorMessage.setValue(null);
        isSuccess.setValue(false);
        writePending = false;
        lastChange = Change.ADDED;

        if (isLocal) {
            createLocalRadio(name, streamURL, homepageURL, coverArtUrl);
        } else {
            createServerRadio(name, streamURL, homepageURL);
        }
    }

    private void createLocalRadio(String name, String streamURL, String homepageURL, String coverArtUrl) {
        saveInFlight = true;
        radioRepository.createLocalStation(name, streamURL, homepageURL, coverArtUrl, () -> {
            saveInFlight = false;
            isSuccess.setValue(true);
        });
    }

    private void createServerRadio(String name, String streamURL, String homepageURL) {
        saveInFlight = true;
        radioRepository.createInternetRadioStation(name, streamURL, homepageURL, this::showWriteResult);
    }

    public void updateRadio(String name, String streamURL, String homepageURL, String coverArtUrl) {
        if (toEdit == null || toEdit.getId() == null || saveInFlight) return;

        errorMessage.setValue(null);
        isSuccess.setValue(false);
        writePending = false;
        lastChange = Change.UPDATED;

        if (isLocal) {
            updateLocalRadio(name, streamURL, homepageURL, coverArtUrl);
        } else if (serverOwnerIsCurrent()) {
            updateServerRadio(name, streamURL, homepageURL);
        } else {
            errorMessage.setValue(getApplication().getString(R.string.radio_pending_stale_server));
        }
    }

    private void updateLocalRadio(String name, String streamURL, String homepageURL, String coverArtUrl) {
        saveInFlight = true;
        radioRepository.updateLocalStation(toEdit.getId(), name, streamURL, homepageURL, coverArtUrl, () -> {
            saveInFlight = false;
            isSuccess.setValue(true);
        });
    }

    private void updateServerRadio(String name, String streamURL, String homepageURL) {
        saveInFlight = true;
        radioRepository.updateInternetRadioStation(serverOperationKey(), name, streamURL, homepageURL, this::showWriteResult);
    }

    public void deleteRadio() {
        if (toEdit == null || toEdit.getId() == null) return;

        errorMessage.setValue(null);
        isSuccess.setValue(false);
        writePending = false;
        lastChange = Change.DELETED;

        if (isLocal) {
            deleteLocalRadio();
        } else if (serverOwnerIsCurrent()) {
            deleteServerRadio();
        } else {
            errorMessage.setValue(getApplication().getString(R.string.radio_pending_stale_server));
        }
    }

    private void deleteLocalRadio() {
        radioRepository.deleteLocalStation(toEdit.getId(), () -> isSuccess.setValue(true));
    }

    private void deleteServerRadio() {
        radioRepository.deleteInternetRadioStation(serverOperationKey(), this::showWriteResult);
    }

    private String serverOperationKey() {
        return toEdit.getPendingKey() != null ? toEdit.getPendingKey() : toEdit.getId();
    }

    private boolean serverOwnerIsCurrent() {
        if (toEdit == null || toEdit.getOwnerServerId() == null || toEdit.getOwnerEpoch() == null) return false;
        return toEdit.getOwnerServerId().equals(com.gesaracino.cithara.library.server.ActiveServer.current()) &&
                toEdit.getOwnerEpoch() == com.gesaracino.cithara.library.LibraryGraph.getServerChangeCounter().current(toEdit.getOwnerServerId());
    }

    private boolean candidateResolutionPending;

    public void resolvePendingCandidate() {
        if (candidateResolutionPending) return;
        if (!serverOwnerIsCurrent() || toEdit.getPendingRevision() == null || toEdit.getId() == null) {
            errorMessage.setValue(getApplication().getString(R.string.radio_pending_stale_server));
            return;
        }
        candidateResolutionPending = true;
        lastChange = Change.UPDATED;
        com.gesaracino.cithara.library.radio.RadioOutboxBridge.resolve(toEdit.getOwnerServerId(), toEdit.getOwnerEpoch(),
                serverOperationKey(), toEdit.getPendingRevision(), resolved -> {
                    candidateResolutionPending = false;
                    if (resolved) { writePending = true; isSuccess.setValue(true); }
                    else errorMessage.setValue(getApplication().getString(R.string.radio_pending_resolution_failed));
                });
    }

    private void showWriteResult(@NonNull RadioRepository.WriteResult result) {
        saveInFlight = false;
        switch (result.getKind()) {
            case OK:
                isSuccess.setValue(true);
                break;
            case PENDING:
                writePending = true;
                isSuccess.setValue(true);
                break;
            case NOT_SUPPORTED:
                // A new station can still be kept on this device ("Save to: Local"); an edit has nothing to fall back on.
                errorMessage.setValue(getApplication().getString(isEditing()
                        ? R.string.radio_dialog_not_supported_edit : R.string.radio_dialog_not_supported_add));
                break;
            case SERVER_MESSAGE:
                errorMessage.setValue(result.getMessage());
                break;
            case SERVER_ERROR_UNKNOWN:
                errorMessage.setValue(getApplication().getString(R.string.error_server_unknown));
                break;
            case HTTP_ERROR:
                errorMessage.setValue(getApplication().getString(R.string.error_http_format, result.getHttpCode()));
                break;
            case NETWORK_ERROR:
                errorMessage.setValue(getApplication().getString(R.string.error_network_format, result.getMessage()));
                break;
            case NO_ANSWER:
            default:
                break;
        }
    }
}
