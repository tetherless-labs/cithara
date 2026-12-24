package com.gesaracino.cithara.ui.itemmenu;

import android.app.Activity;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.LiveData;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.server.SignedInAccount;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * What an item action that needs the server tells the user: it plays or queues its songs, or it says
 * why it cannot, once. Never nothing.
 *
 * <ul>
 *   <li>An action with no saved copy to fall back on (instant mix, the Discovery shuffle) asks first
 *       whether the app is offline: then it says so and sends nothing.</li>
 *   <li>An action whose songs may be saved (an album's, an artist's or a playlist's): online, and
 *       offline with no network at all, it sends its request, which falls back to the saved songs;
 *       offline with a network (the server is unreachable) it sends nothing and reads the saved
 *       songs at once. With none it says why: the offline sentence when the app is offline by then,
 *       the generic failure text otherwise.</li>
 * </ul>
 *
 * A message goes inside the sheet when {@code inSheet} is given (a sheet that stays open until the
 * answer), and on the activity when it is null (a sheet that closed at the tap, or a screen).
 * Main thread.
 */
public final class ServerActions {
    private ServerActions() {
    }

    /** Whether the phone has a network. Tests replace it, since the real one needs the application. */
    @VisibleForTesting
    static volatile BooleanSupplier deviceConnectedSource = NetworkGraph::isDeviceConnected;

    /** A request for songs that reports its outcome: the repositories' reporting overloads. */
    public interface Source {
        /**
         * Starts the request. The list is posted before {@code onOutcome} is called, once, with
         * whether the request failed (false for an answer with no songs).
         */
        LiveData<List<Child>> load(@NonNull Consumer<Boolean> onOutcome);
    }

    /** A load of songs that ends in one of two ways: the songs, or none to give. */
    public interface Loader {
        void load(@NonNull Consumer<List<Child>> onSongs, @NonNull Runnable onFailed);
    }

    /** The {@link Loader} of a reporting request: a failure is "none to give". */
    @NonNull
    public static Loader loader(@NonNull Source source) {
        return (onSongs, onFailed) -> run(source, (failed, songs) -> {
            if (failed) onFailed.run();
            else onSongs.accept(songs);
        });
    }

    /**
     * An instant mix: offline it says so and sends nothing; online it says it is generating, then
     * hands the songs to {@code onSongs}, or says "no songs for this mix" or why it failed.
     */
    public static void startMix(@NonNull Activity activity, @Nullable View inSheet, @NonNull Source source,
                                @NonNull Consumer<List<Child>> onSongs) {
        if (blockedOffline(activity, inSheet)) return;
        say(activity, inSheet, R.string.bottom_sheet_generating_instant_mix);
        // An answer that arrives after a change of account is for the account that asked, and is dropped.
        SignedInAccount askedBy = SignedInAccount.Companion.current();
        run(source, (failed, songs) -> {
            if (!SignedInAccount.isInUse(askedBy)) return;
            if (failed) {
                failed(activity, inSheet, R.string.home_mix_failed);
            } else if (songs.isEmpty()) {
                say(activity, inSheet, R.string.home_mix_no_songs);
            } else {
                onSongs.accept(songs);
            }
        });
    }

    /**
     * Songs from the server only (no saved copy): offline it says so and sends nothing; online it
     * hands the songs to {@code action}, or says why there are none.
     */
    public static void withServerSongs(@NonNull Activity activity, @Nullable View inSheet, @NonNull Source source,
                                       @NonNull Consumer<List<Child>> action) {
        if (blockedOffline(activity, inSheet)) return;
        withSongs(activity, inSheet, loader(source), action);
    }

    /**
     * Songs that may be saved: sends the request and hands the songs to {@code action}, or says
     * why there are none ({@code R.string.action_load_songs_failed}, or the offline sentence).
     * {@code action} runs only for a non-empty list, and at most once.
     */
    public static void withSongs(@NonNull Activity activity, @Nullable View inSheet, @NonNull Loader loader,
                                 @NonNull Consumer<List<Child>> action) {
        loadSongs(activity, inSheet, loader, action);
    }

    /**
     * As {@link #withSongs(Activity, View, Loader, Consumer)}, but when the app is offline while the
     * phone has a network (the server is unreachable) no request is sent: {@code savedOnly}, which
     * reads the phone's copy, stands in for {@code loader}, and a null {@code savedOnly} (no saved
     * copy exists for this action) says the offline sentence at once. With no network at all
     * (airplane mode) {@code loader} runs, since its request stays on the phone anyway, and online
     * it runs as always.
     */
    public static void withSongs(@NonNull Activity activity, @Nullable View inSheet, @NonNull Loader loader,
                                 @Nullable Loader savedOnly, @NonNull Consumer<List<Child>> action) {
        Loader chosen = loader;
        if (OfflineNotice.isOffline() && deviceConnectedSource.getAsBoolean()) {
            chosen = savedOnly != null ? savedOnly : (onSongs, onFailed) -> onFailed.run();
        }
        loadSongs(activity, inSheet, chosen, action);
    }

    private static void loadSongs(Activity activity, @Nullable View inSheet, Loader loader,
                                  Consumer<List<Child>> action) {
        AtomicBoolean ended = new AtomicBoolean();
        Runnable onFailed = () -> {
            if (!ended.getAndSet(true)) failed(activity, inSheet, R.string.action_load_songs_failed);
        };
        loader.load(songs -> {
            if (songs == null || songs.isEmpty()) {
                onFailed.run();
            } else if (!ended.getAndSet(true)) {
                action.accept(songs);
            }
        }, onFailed);
    }

    /** Runs a reporting request and calls {@code done} once with whether it failed and the songs it posted (none when it failed). */
    static void run(@NonNull Source source, @NonNull BiConsumer<Boolean, List<Child>> done) {
        AtomicReference<LiveData<List<Child>>> live = new AtomicReference<>();
        AtomicReference<Boolean> early = new AtomicReference<>(); // the request ended before it returned
        LiveData<List<Child>> started = source.load(failed -> {
            LiveData<List<Child>> answered = live.get();
            if (answered == null) early.set(failed);
            else done.accept(failed, songsOf(answered));
        });
        live.set(started);
        Boolean endedEarly = early.get();
        if (endedEarly != null) done.accept(endedEarly, songsOf(started));
    }

    @NonNull
    private static List<Child> songsOf(@NonNull LiveData<List<Child>> live) {
        List<Child> songs = live.getValue();
        return songs != null ? songs : Collections.emptyList();
    }

    private static boolean blockedOffline(Activity activity, @Nullable View inSheet) {
        return inSheet != null ? ActionFeedback.blockedOffline(inSheet) : ActionFeedback.blockedOffline(activity);
    }

    private static void say(Activity activity, @Nullable View inSheet, @StringRes int text) {
        if (inSheet != null) ActionFeedback.showInSheet(inSheet, text);
        else ActionFeedback.show(activity, text);
    }

    private static void failed(Activity activity, @Nullable View inSheet, @StringRes int failedText) {
        if (inSheet != null) ActionFeedback.serverActionFailed(inSheet, failedText);
        else ActionFeedback.serverActionFailed(activity, failedText);
    }
}
