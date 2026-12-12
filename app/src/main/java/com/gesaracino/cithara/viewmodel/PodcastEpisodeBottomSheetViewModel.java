package com.gesaracino.cithara.viewmodel;

import android.app.Activity;
import android.app.Application;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.repository.PodcastRepository;
import com.gesaracino.cithara.subsonic.models.PodcastEpisode;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;

public class PodcastEpisodeBottomSheetViewModel extends AndroidViewModel {
    private static final String TAG = "PodcastEpisodeBottomSheetViewModel";

    private final PodcastRepository podcastRepository;

    private PodcastEpisode podcastEpisode;

    public PodcastEpisodeBottomSheetViewModel(@NonNull Application application) {
        super(application);

        podcastRepository = new PodcastRepository();
    }

    public PodcastEpisode getPodcastEpisode() {
        return podcastEpisode;
    }

    public void setPodcastEpisode(PodcastEpisode podcast) {
        this.podcastEpisode = podcast;
    }

    /** [activity] is the screen the answer is shown on; the sheet that asked is already gone. */
    public void deletePodcastEpisode(Activity activity) {
        if (podcastEpisode != null && podcastEpisode.getId() != null) {
            String channelId = podcastEpisode.getChannelId() != null ? podcastEpisode.getChannelId() : podcastEpisode.getParentId();
            com.gesaracino.cithara.library.podcast.PodcastOutboxBridge.removeEpisode(channelId, podcastEpisode.getId(), saved ->
                    ActionFeedback.show(activity, saved ? com.gesaracino.cithara.ui.feedback.OfflineNotice.queuedMessage(R.string.podcast_action_pending) : R.string.podcast_action_failed));
        }
    }
}
