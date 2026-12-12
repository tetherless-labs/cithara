package com.gesaracino.cithara.viewmodel;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.library.rating.RatingItemType;
import com.gesaracino.cithara.library.rating.RatingSubmitter;
import com.gesaracino.cithara.library.rating.RatingSubmission;
import com.gesaracino.cithara.library.rating.RatingState;
import com.gesaracino.cithara.library.rating.RatingTarget;
import com.gesaracino.cithara.repository.RatingAnswer;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/**
 * Ratings for the Rate dialog and the player. What a screen shows is only the stream of
 * {@link #observeRating}, which Room feeds; this class holds no item of its own.
 */
public class RatingViewModel extends AndroidViewModel {
    private final RatingSubmission submitter;

    /** Capture the destination once for a screen; later delivery is fenced to this server epoch. */
    public RatingTarget captureRatingTarget() {
        return submitter.captureTarget();
    }

    /**
     * A screen-scoped observation of the stars to show. A refused rating is not reported here: the
     * activity reports each refused revision once, naming the item, wherever the person is
     * ({@code RatingRefusalPrompt}), so a screen that observes the item adds no second message.
     */
    public LiveData<RatingState> observeRating(RatingTarget target, RatingItemType type, String id) {
        MediatorLiveData<RatingState> output = new MediatorLiveData<>();
        if (target == null) return output;
        LiveData<RatingState> source = submitter.observe(target, type, id);
        output.addSource(source, output::setValue);
        return output;
    }

    /** Submit an edit for a screen's captured item and server. */
    public void rate(RatingTarget target, RatingItemType type, String id, int stars,
                     java.util.function.Consumer<Boolean> result) {
        if (!Objects.equals(target, submitter.captureTarget())) {
            failed(new ApiOutcome.Network(new java.io.IOException()));
            if (result != null) result.accept(false);
            return;
        }
        submitter.submit(target, type, id, stars, saved -> {
            reportSaved(saved);
            if (result != null) result.accept(saved);
        });
    }

    public RatingViewModel(@NonNull Application application) {
        this(application, RatingSubmitter.INSTANCE);
    }

    @VisibleForTesting
    RatingViewModel(@NonNull Application application, RatingSubmission submitter) {
        super(application);
        this.submitter = submitter;
    }

    // The answers wait here until the one observer of the activity takes them: each is shown once,
    // none is lost while the activity is not started (rotation), none comes back when a screen
    // subscribes again. The LiveData only says that something is waiting.
    private final Deque<Integer> failureMessages = new ArrayDeque<>();
    private final MutableLiveData<Integer> failureWaiting = new MutableLiveData<>();

    /** Changes whenever a rating message is waiting: see {@link #takeFailureMessage()}. */
    public LiveData<Integer> getFailureWaiting() {
        return failureWaiting;
    }

    /** The next rating message (a string resource), taken off the queue; 0 when none is waiting. */
    @StringRes
    public int takeFailureMessage() {
        Integer next = failureMessages.poll();
        return next != null ? next : 0;
    }

    private void reportSaved(boolean saved) {
        if (!saved) {
            failed(new ApiOutcome.Network(new java.io.IOException()));
        } else {
            // Online the stars already show the rating: nothing to say. Offline or while a sign-in is needed, say it is kept.
            int message = com.gesaracino.cithara.ui.feedback.QueuedActionText.now(0, R.string.rating_offline_saved);
            if (message == 0) return;
            failureMessages.add(message);
            failureWaiting.setValue(failureMessages.size());
        }
    }

    private void failed(ApiOutcome outcome) {
        int message = RatingAnswer.failureMessage(outcome);
        if (message == 0) return;
        failureMessages.add(message);
        failureWaiting.setValue(failureMessages.size());
    }
}
