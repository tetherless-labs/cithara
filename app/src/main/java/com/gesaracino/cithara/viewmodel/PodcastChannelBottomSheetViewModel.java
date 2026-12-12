package com.gesaracino.cithara.viewmodel;

import android.app.Activity;
import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.repository.PodcastRepository;
import com.gesaracino.cithara.subsonic.models.PodcastChannel;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;

public class PodcastChannelBottomSheetViewModel extends AndroidViewModel {
    private static final String TAG = "PodcastChannelBottomSheetViewModel";
    private final PodcastRepository podcastRepository;

    private PodcastChannel podcastChannel;

    public PodcastChannelBottomSheetViewModel(@NonNull Application application) {
        super(application);

        podcastRepository = new PodcastRepository();
    }

    public PodcastChannel getPodcastChannel() {
        return podcastChannel;
    }

    public void setPodcastChannel(PodcastChannel podcastChannel) {
        this.podcastChannel = podcastChannel;
    }

    /** [activity] is the screen the answer is shown on; the sheet that asked is already gone. */
    public void deletePodcastChannel(Activity activity) {
        if (podcastChannel != null && podcastChannel.getId() != null) {
            com.gesaracino.cithara.library.podcast.PodcastOutboxBridge.removeChannel(podcastChannel.getId(), saved ->
                    ActionFeedback.show(activity, saved ? com.gesaracino.cithara.ui.feedback.OfflineNotice.queuedMessage(R.string.podcast_action_pending) : R.string.podcast_action_failed));
        }
    }

    private void handleHttpError(Activity activity, PodcastRepository.Result result) {
        String errorMsg = getApplication().getString(R.string.error_http_format, result.httpCode);
        if (result.serverMessage != null) {
            errorMsg += " - " + result.serverMessage;
        }

        ActionFeedback.show(activity, errorMsg);
    }

}
