package com.gesaracino.cithara.viewmodel;

import android.app.Application;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.repository.PodcastRepository;

public class PodcastChannelEditorViewModel extends AndroidViewModel {
    private static final String TAG = "PodcastChannelEditorViewModel";

    private final PodcastRepository podcastRepository;

    private final MutableLiveData<Boolean> isSuccess = new MutableLiveData<>(false);
    private final MutableLiveData<String> errorMessage = new MutableLiveData<>();

    public PodcastChannelEditorViewModel(@NonNull Application application) {
        super(application);
        podcastRepository = new PodcastRepository();
    }

    public LiveData<Boolean> getIsSuccess() {
        return isSuccess;
    }

    public LiveData<String> getErrorMessage() {
        return errorMessage;
    }

    public void clearError() {
        errorMessage.setValue(null);
    }

    public void createChannel(String url, android.app.Activity activity) {
        errorMessage.setValue(null);
        isSuccess.setValue(false);

        com.gesaracino.cithara.library.podcast.PodcastOutboxBridge.add(url, saved -> {
            if (saved) {
                com.gesaracino.cithara.ui.feedback.ActionFeedback.show(activity, com.gesaracino.cithara.ui.feedback.OfflineNotice.queuedMessage(R.string.podcast_action_pending));
                isSuccess.setValue(true);
            } else {
                com.gesaracino.cithara.ui.feedback.ActionFeedback.show(activity, R.string.podcast_action_failed);
                errorMessage.setValue(getApplication().getString(R.string.podcast_action_failed));
            }
        });
    }

    private void handleHttpError(PodcastRepository.Result result) {
        String errorMsg = getApplication().getString(R.string.error_http_format, result.httpCode);
        if (result.serverMessage != null) {
            errorMsg += " - " + result.serverMessage;
        }
        showError(errorMsg);
    }

    private void showError(String message) {
        Toast.makeText(getApplication(), message, Toast.LENGTH_LONG).show();
        errorMessage.setValue(message);
        Log.e(TAG, "Error shown: " + message);
    }
}