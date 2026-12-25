package com.gesaracino.cithara.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;

import com.gesaracino.cithara.repository.ListAnswer;
import com.gesaracino.cithara.repository.ListOutcome;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * The three inputs of the screen state of one podcast list (section 6 of the offline-first architecture): the
 * items shown (null until an answer was delivered), the outcome of the last request (null until it ended, true
 * when it failed, false when the server answered) and the offline mode. Shared by the Podcast tab, the catalogue
 * and the channel page.
 *
 * <p>The answer of an earlier request is dropped once a later request's answer was shown, so a slow cached answer
 * never takes the place of a fresh one; only the newest request records its outcome. Main thread only.
 */
final class PodcastFeed<T> {
    private final MutableLiveData<List<T>> items = new MutableLiveData<>(null);
    private final MutableLiveData<Boolean> failed = new MutableLiveData<>(null);
    // Whether the last request that ended was answered by the server, but without a usable list.
    private final MutableLiveData<Boolean> noList = new MutableLiveData<>(false);
    private final MediatorLiveData<Boolean> knownEmpty = new MediatorLiveData<>();
    private final UnaryOperator<List<T>> shape;
    // The last answer as it came, so a change of what is laid over it (the queued changes) can be shown without a request.
    private List<T> lastAnswer;

    // The number of the request that started last: only its outcome is recorded.
    private int requestNumber;
    // The number of the newest request whose answer was shown: an older one is dropped.
    private int shownRequest;
    // Requests that have not ended.
    private int running;

    /** @param shape what an answer becomes before it is shown (the newest episodes keep the playable ones) */
    PodcastFeed(@NonNull UnaryOperator<List<T>> shape) {
        this.shape = shape;
        // The last answer was an empty one: offline the list says "No content", not "nothing is saved".
        knownEmpty.setValue(false);
        knownEmpty.addSource(items, ignored -> updateKnownEmpty());
        knownEmpty.addSource(failed, ignored -> updateKnownEmpty());
    }

    private void updateKnownEmpty() {
        List<T> shown = items.getValue();
        boolean empty = shown != null && shown.isEmpty() && Boolean.FALSE.equals(failed.getValue());
        if (!Boolean.valueOf(empty).equals(knownEmpty.getValue())) knownEmpty.setValue(empty);
    }

    /**
     * Shows the last answer again through [shape], because what the shape reads changed (a queued podcast change
     * appeared or went). Before any answer only the queued additions show; a list with none stays unknown.
     */
    void reshape() {
        if (lastAnswer != null) {
            items.setValue(shape.apply(lastAnswer));
            return;
        }
        // No answer yet (offline before the first load): what is queued still shows (a queued addition, as data); with
        // nothing queued the list stays unknown, never an empty answer.
        List<T> queued = shape.apply(new java.util.ArrayList<>());
        if (!queued.isEmpty()) items.setValue(queued);
        else if (items.getValue() != null) items.setValue(null);
    }

    /** True when the server answered the last request without a usable list; false for a list and for no answer. */
    LiveData<Boolean> answeredWithoutList() {
        return noList;
    }

    LiveData<List<T>> items() {
        return items;
    }

    SectionStateLiveData state(@NonNull LiveData<Boolean> isOffline) {
        return new SectionStateLiveData(items, failed, isOffline, knownEmpty);
    }

    /** True once the server answered: a screen that answered is not asked again when it is shown. */
    boolean answered() {
        return Boolean.FALSE.equals(failed.getValue());
    }

    boolean busy() {
        return running > 0;
    }

    /** Asks for the list the first time, and again on every call until the server answered, unless a request is on its way. */
    void loadIfNeeded(@NonNull Function<Consumer<Boolean>, LiveData<List<T>>> start) {
        if (answered() || busy()) return;
        request(start, null);
    }

    /** A request that failed is sent again (the app left offline mode); a list that loaded fine is left alone. */
    void retryIfFailed(@NonNull Function<Consumer<Boolean>, LiveData<List<T>>> start) {
        if (!Boolean.TRUE.equals(failed.getValue())) return;
        failed.setValue(null);
        request(start, null);
    }

    /**
     * The user's Retry: one request, none while one is on its way. The list says "Loading…" meanwhile.
     */
    void retry(@NonNull Function<Consumer<Boolean>, LiveData<List<T>>> start) {
        if (busy()) return;
        failed.setValue(null);
        request(start, null);
    }

    /**
     * Sends a request. [start] sends it to the repository, which reports its outcome to the consumer it gets
     * (after delivering the answer). [onEnded], when not null, gets how this request ended, once.
     */
    void request(@NonNull Function<Consumer<Boolean>, LiveData<List<T>>> start, @Nullable Consumer<ListAnswer> onEnded) {
        int number = ++requestNumber;
        running++;
        LiveData<List<T>> answer = start.apply(new ListOutcome(ended -> {
            running--;
            if (number == requestNumber) {
                noList.setValue(ended == ListAnswer.NO_LIST);
                failed.setValue(ended != ListAnswer.LIST);
            }
            if (onEnded != null) onEnded.accept(ended);
        }));
        answer.observeForever(new Observer<List<T>>() {
            @Override
            public void onChanged(List<T> list) {
                if (list == null) return;
                // One answer per request.
                answer.removeObserver(this);
                if (number < shownRequest) return;
                shownRequest = number;
                lastAnswer = list;
                items.setValue(shape.apply(list));
            }
        });
    }
}
