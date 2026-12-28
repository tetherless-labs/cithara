package com.gesaracino.cithara.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;

import com.gesaracino.cithara.repository.ListAnswer;
import com.gesaracino.cithara.repository.ListOutcome;
import com.gesaracino.cithara.repository.NoListReason;
import com.gesaracino.cithara.ui.section.SectionStateLiveData;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * The three inputs of the screen state of one podcast list (section 6 of the offline-first architecture): the
 * items shown (null until an answer was delivered), the outcome of the last request (null until it ended, true
 * when it failed, false when the server answered) and the offline mode. Shared by the Podcast tab, the catalogue
 * and the channel page.
 *
 * <p>The answer of an earlier request is dropped once a later request's answer was shown, so a slow cached answer
 * never takes the place of a fresh one; only the newest request records its outcome. A <em>fresh</em> request asks the
 * server itself (a Retry, a read after a change, a pull). A pull's part waits for the newest fresh request, and from
 * then on an answer of a request older than that one is not shown. Should that fresh request bring no list while no
 * answer is shown yet, an older one is shown after all when it comes, unless it was sent before a change. An answer
 * asked for under another account is not shown. Main thread only.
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
    // Requests that have not ended, without those sent before the newest fresh one: that one takes their place.
    private int running;
    // The number of the newest fresh request, whether it runs and for which account and server it was sent.
    private int freshNumber;
    private boolean freshRunning;
    private Object freshScope;
    // Answers of requests older than this one are not shown: a pull replaced them.
    private int replacedBelow;
    // The number of the newest request that was sent because the list changed.
    private int changedNumber;
    // Who the requests are sent for.
    private final Supplier<Object> scope;
    // The pulls that wait for the newest fresh request.
    private final List<Consumer<PullEnd>> waiting = new ArrayList<>();

    /** @param shape what an answer becomes before it is shown (the newest episodes keep the playable ones) */
    PodcastFeed(@NonNull UnaryOperator<List<T>> shape) {
        this(shape, () -> null);
    }

    /** @param scope who a request is sent for: a pull joins only a fresh request of the same one */
    PodcastFeed(@NonNull UnaryOperator<List<T>> shape, @NonNull Supplier<Object> scope) {
        this.shape = shape;
        this.scope = scope;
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

    /** True while a request is on its way that no fresh one has taken the place of. */
    boolean busy() {
        return running > 0;
    }

    /** True when the last request that ended got no list; null until one ended. */
    LiveData<Boolean> failedState() {
        return failed;
    }

    /** Asks for the list the first time, and again on every call until the server answered, unless a request is on its way. */
    void loadIfNeeded(@NonNull Function<Consumer<Boolean>, LiveData<List<T>>> start) {
        if (answered() || busy()) return;
        request(start, false);
    }

    /** A new visit of the screen: asks again, unless a request is on its way. */
    void load(@NonNull Function<Consumer<Boolean>, LiveData<List<T>>> start) {
        if (!busy()) request(start, false);
    }

    /** A request that failed is sent again (the app left offline mode); a list that loaded fine is left alone. */
    void retryIfFailed(@NonNull Function<Consumer<Boolean>, LiveData<List<T>>> start) {
        if (!Boolean.TRUE.equals(failed.getValue())) return;
        failed.setValue(null);
        request(start, false);
    }

    /** A fresh request that is sent whatever runs: the list changed. */
    void fresh(@NonNull Function<Consumer<Boolean>, LiveData<List<T>>> start) {
        changedNumber = requestNumber + 1;
        // An answer asked for before this change is not shown, also if this request brings no list.
        replacedBelow = changedNumber;
        request(start, true);
    }

    /**
     * A pull's part: joins the fresh request that runs, else sends one. {@code onEnded} gets, once, how the newest
     * fresh request ended; a request sent meanwhile takes the place of the one joined.
     */
    void pull(@NonNull Function<Consumer<Boolean>, LiveData<List<T>>> start, @NonNull Consumer<PullEnd> onEnded) {
        waiting.add(onEnded);
        if (freshRunning && Objects.equals(freshScope, scope.get())) {
            replacedBelow = freshNumber;
            return;
        }
        request(start, true);
    }

    /**
     * Sends a request. [start] sends it to the repository, which reports its outcome to the consumer it gets
     * (after delivering the answer).
     */
    private void request(@NonNull Function<Consumer<Boolean>, LiveData<List<T>>> start, boolean fresh) {
        int number = ++requestNumber;
        running = fresh ? 1 : running + 1;
        Object sentFor = scope.get();
        if (fresh) {
            freshNumber = number;
            freshRunning = true;
            freshScope = sentFor;
            // While a pull waits, this one is what it waits for.
            if (!waiting.isEmpty()) replacedBelow = number;
        }
        NoListReason[] why = new NoListReason[1];
        LiveData<List<T>> answer = start.apply(new ListOutcome(reason -> why[0] = reason, ended -> {
            if (number >= freshNumber) running--;
            if (number == requestNumber) {
                noList.setValue(ended == ListAnswer.NO_LIST);
                failed.setValue(ended != ListAnswer.LIST);
            }
            if (fresh && number == freshNumber) {
                freshRunning = false;
                // It brought no list and none is shown: an older one is better than nothing, back to the last change.
                if (ended != ListAnswer.LIST && lastAnswer == null) replacedBelow = Math.min(replacedBelow, changedNumber);
                List<Consumer<PullEnd>> told = new ArrayList<>(waiting);
                waiting.clear();
                for (Consumer<PullEnd> pull : told) pull.accept(PullControllerKt.pullEndOf(ended, why[0]));
            }
        }));
        answer.observeForever(new Observer<List<T>>() {
            @Override
            public void onChanged(List<T> list) {
                if (list == null) return;
                // One answer per request.
                answer.removeObserver(this);
                if (number < shownRequest || number < replacedBelow || !Objects.equals(sentFor, scope.get())) return;
                shownRequest = number;
                lastAnswer = list;
                items.setValue(shape.apply(list));
            }
        });
    }
}
