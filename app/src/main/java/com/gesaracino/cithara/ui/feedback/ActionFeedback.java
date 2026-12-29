package com.gesaracino.cithara.ui.feedback;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Resources;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.core.network.NetworkSnapshot;
import com.gesaracino.cithara.service.QueueSnapshot;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.util.DownloadGate;
import com.gesaracino.cithara.util.DownloadRequirements;
import com.gesaracino.cithara.util.DownloadWaitText;
import com.gesaracino.cithara.util.Preferences;
import com.google.android.material.snackbar.Snackbar;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The one answer to an action the user just started from a menu that closes at the tap: a short
 * snackbar over the mini player, on the main activity and not on the sheet that is already gone.
 * When the activity cannot show one (it is closing, it is not the main activity, or its views are
 * released) the text goes out as a toast, without the action. Safe to call from any thread.
 */
public final class ActionFeedback {
    /**
     * How long a snackbar that offers Undo stays: the standard long duration (about 2.75 s) is too
     * short to read the text and reach the action. Every Undo snackbar of the app takes its duration
     * from here, through {@link #durationFor}, {@link #make} or {@link #undo}.
     */
    public static final int UNDO_DURATION_MS = 5000;

    /**
     * How long every other message stays: Material's LENGTH_LONG. The bars that are not a Material
     * Snackbar (the Up next sheet's, in Compose) take it from here to last the same.
     */
    public static final int BAR_DURATION_MS = 2750;

    /**
     * A surface that covers the whole screen while it is open (the Up next sheet) and shows the
     * activity's messages itself, since a snackbar on the activity would be hidden behind it.
     * Called on the main thread; {@code actionLabel} is 0 when there is no action.
     */
    public interface OverlayHost {
        void show(@NonNull CharSequence text, @StringRes int actionLabel, @Nullable Runnable action);
    }

    /** An activity that can hand its messages to an {@link OverlayHost} while one is open. */
    public interface OverlayOwner {
        @Nullable
        OverlayHost getFeedbackOverlay();
    }

    /** A message on screen that can be taken away before its time. */
    public interface Handle {
        /** Takes the message away; nothing when it is gone already. Main thread. */
        void dismiss();
    }

    private static final Handle NO_HANDLE = () -> { };

    private ActionFeedback() {
    }

    /**
     * The action label of every Undo the app offers. Undo messages are shown only through
     * {@link #showUndo} and {@link #undo}, so they share this label and {@link #UNDO_DURATION_MS}.
     */
    @StringRes
    public static final int UNDO_LABEL = R.string.song_bottom_sheet_undo;

    /** The action label of "Open offline" on the server list: it stays as long as Undo, so it can be reached. */
    @StringRes
    public static final int OPEN_OFFLINE_LABEL = R.string.open_offline_action;

    /** The duration of a snackbar whose action is {@code actionLabel} (0 for none): 5 s for Undo, Open offline, Retry (playback failure) and Try again (pull to refresh), long for the rest. */
    public static int durationFor(@StringRes int actionLabel) {
        return actionLabel == UNDO_LABEL || actionLabel == OPEN_OFFLINE_LABEL || actionLabel == R.string.player_error_retry
                || actionLabel == R.string.offline_sheet_try_again
                ? UNDO_DURATION_MS : Snackbar.LENGTH_LONG;
    }

    /** A snackbar for {@code text} whose action, if any, is {@code actionLabel}, with the duration that fits it. */
    @NonNull
    public static Snackbar make(@NonNull View view, @NonNull CharSequence text, @StringRes int actionLabel) {
        return Snackbar.make(view, text, durationFor(actionLabel));
    }

    /**
     * A snackbar on {@code view} that offers Undo ({@link #UNDO_LABEL}, {@link #UNDO_DURATION_MS}) and
     * runs {@code onUndo} when tapped. The caller may still anchor it, then shows it.
     */
    @NonNull
    public static Snackbar undo(@NonNull View view, @StringRes int text, @NonNull View.OnClickListener onUndo) {
        return make(view, view.getResources().getText(text), UNDO_LABEL).setAction(UNDO_LABEL, onUndo);
    }

    /** Shows {@code text} with Undo ({@link #UNDO_LABEL}, {@link #UNDO_DURATION_MS}), as {@link #show}. */
    public static void showUndo(@Nullable Activity activity, @NonNull CharSequence text, @NonNull Runnable onUndo) {
        dispatch(activity, text, UNDO_LABEL, onUndo);
    }

    /** Shows {@code text} with Undo ({@link #UNDO_LABEL}, {@link #UNDO_DURATION_MS}), as {@link #show}. */
    public static void showUndo(@Nullable Activity activity, @StringRes int text, @NonNull Runnable onUndo) {
        if (activity == null) return;
        dispatch(activity, activity.getString(text), UNDO_LABEL, onUndo);
    }

    /**
     * "Queue replaced" after a screen replaced the queue: with Undo when there is a queue of songs to put
     * back ({@code onUndo} gets it), alone when the queue held a radio station or a podcast episode.
     * Nothing for a replacement that is not announced.
     */
    public static void queueReplaced(@Nullable Activity activity, @NonNull QueueSnapshot.Replacement replacement,
                                     @NonNull Consumer<QueueSnapshot> onUndo) {
        if (!replacement.isAnnounced()) return;
        QueueSnapshot undo = replacement.getUndo();
        if (undo != null) {
            showUndo(activity, R.string.action_feedback_queue_replaced, () -> onUndo.accept(undo));
        } else {
            show(activity, R.string.action_feedback_queue_replaced);
        }
    }

    public static void show(@Nullable Activity activity, @NonNull CharSequence text) {
        dispatch(activity, text, 0, null);
    }

    public static void show(@Nullable Activity activity, @NonNull CharSequence text, @StringRes int actionLabel, @NonNull Runnable action) {
        dispatch(activity, text, actionLabel, action);
    }

    public static void show(@Nullable Activity activity, @StringRes int text) {
        if (activity == null) return;
        dispatch(activity, activity.getString(text), 0, null);
    }

    public static void show(@Nullable Activity activity, @StringRes int text, @StringRes int actionLabel, @NonNull Runnable action) {
        if (activity == null) return;
        dispatch(activity, activity.getString(text), actionLabel, action);
    }

    /**
     * A message for a sheet or menu that stays open over the screen ({@code inSheet} is any of its
     * views): the app's bar on the sheet's own window, since one on the activity would be hidden
     * behind it. Once the sheet is gone (a message that comes late) it goes on the activity, as
     * {@link #show(Activity, CharSequence)}. Main thread.
     */
    public static void showInSheet(@NonNull View inSheet, @NonNull CharSequence text) {
        if (inSheet.isAttachedToWindow()) {
            make(inSheet, text, 0).show();
        } else {
            show(activityOf(inSheet.getContext()), text);
        }
    }

    public static void showInSheet(@NonNull View inSheet, @StringRes int text) {
        showInSheet(inSheet, inSheet.getResources().getText(text));
    }

    /**
     * An action that needs the server did not get its answer: the offline sentence
     * ({@code action_needs_server_offline}) while the app is offline, {@code failedText} otherwise.
     * Read when the failure is known, so a failure that made the app offline says so. For a menu
     * that is already closed: the message goes on the activity.
     */
    public static void serverActionFailed(@Nullable Activity activity, @StringRes int failedText) {
        show(activity, serverActionText(failedText));
    }

    /** As {@link #serverActionFailed(Activity, int)}, inside the sheet that stays open ({@code inSheet} is any of its views). */
    public static void serverActionFailed(@NonNull View inSheet, @StringRes int failedText) {
        showInSheet(inSheet, serverActionText(failedText));
    }

    /**
     * For an action with no saved copy to fall back on: offline, says so on {@code activity} and
     * returns true, and the caller sends nothing. Online it does nothing and returns false.
     */
    public static boolean blockedOffline(@Nullable Activity activity) {
        if (!OfflineNotice.isOffline()) return false;
        show(activity, R.string.action_needs_server_offline);
        return true;
    }

    /** As {@link #blockedOffline(Activity)}, inside the sheet that stays open. */
    public static boolean blockedOffline(@NonNull View inSheet) {
        if (!OfflineNotice.isOffline()) return false;
        showInSheet(inSheet, R.string.action_needs_server_offline);
        return true;
    }

    @StringRes
    static int serverActionText(@StringRes int failedText) {
        return OfflineNotice.isOffline() ? R.string.action_needs_server_offline : failedText;
    }

    @Nullable
    private static Activity activityOf(@Nullable Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    /** "Added 3 songs to the queue", or "3 songs will play next" when they go right after the current one. */
    public static void queued(@Nullable Activity activity, int count, boolean playNext) {
        if (activity == null || count <= 0) return;
        show(activity, queuedText(activity.getResources(), count, playNext));
    }

    /**
     * "Downloading 3 songs", for the number of songs actually handed to the download. It is only
     * called for downloads the user started, so it is also where the notification permission is
     * asked for the first time (the progress notification needs it).
     */
    public static void downloading(@Nullable Activity activity, int count) {
        if (activity == null || count <= 0) return;
        show(activity, downloadingText(activity.getResources(), count));
        NotificationPermission.maybeAskForDownloads(activity);
    }

    /** Where "offline" comes from for a download. Tests replace it. */
    @VisibleForTesting
    static volatile BooleanSupplier downloadOfflineSource = OfflineNotice::isOffline;

    /** Whether "Download only on Wi-Fi" is on. Tests replace it. */
    @VisibleForTesting
    static volatile BooleanSupplier downloadWifiOnlySource = Preferences::isDownloadWifiOnly;

    /** Whether the network in use is metered. Tests replace it. */
    @VisibleForTesting
    static volatile BooleanSupplier downloadMeteredSource = () -> {
        NetworkSnapshot snapshot = NetworkGraph.getNetworkSnapshot().getValue();
        return snapshot != null && snapshot.getMetered();
    };

    /** Whether the server refuses the saved sign-in while the app is not offline. Tests replace it. */
    @VisibleForTesting
    static volatile BooleanSupplier downloadSignInSource = OfflineNotice::isSignInNeeded;

    /** Whether the phone has a network (offline with it means the server is away). Tests replace it. */
    @VisibleForTesting
    static volatile BooleanSupplier downloadDeviceConnectedSource = NetworkGraph::isDeviceConnected;

    /**
     * What a download the user started says, for the songs handed to either back-end (Media3 or the
     * chosen folder): "Downloading 3 songs" when it can run now, or that the songs are queued and
     * what they wait for, true of the connection status (NEW-06): the network when the phone has
     * none, the server when the phone has a network and the server does not answer, the sign-in
     * when the server refuses it, Wi-Fi when "Download only on Wi-Fi" is on over a metered network.
     */
    @NonNull
    public static String downloadingText(@NonNull Resources resources, int count) {
        int plural;
        try {
            boolean offline = downloadOfflineSource.getAsBoolean();
            boolean signInNeeded = downloadSignInSource.getAsBoolean();
            DownloadRequirements.Wait wait = DownloadGate.waitFor(
                    offline, signInNeeded,
                    downloadWifiOnlySource.getAsBoolean(),
                    downloadMeteredSource.getAsBoolean());
            plural = DownloadWaitText.queued(wait, offline, offline && downloadDeviceConnectedSource.getAsBoolean(), signInNeeded);
        } catch (RuntimeException e) {
            plural = R.plurals.songs_download_started; // no application yet: say what a download says
        }
        return resources.getQuantityString(plural, count, count);
    }

    static String queuedText(@NonNull Resources resources, int count, boolean playNext) {
        return resources.getQuantityString(playNext ? R.plurals.action_feedback_play_next : R.plurals.action_feedback_added_to_queue, count, count);
    }

    /** What happened to a message shown with {@link #showTracked}. Main thread. */
    public interface Tracking {
        /** The message is on screen. */
        void onShown();

        /** It is gone: {@code replaced} when another message took its place before its time. */
        void onDismissed(boolean replaced);
    }

    /**
     * Shows {@code text} like {@link #show(Activity, CharSequence, int, Runnable)} and reports what happens to it,
     * for the messages that must be read ({@link AttentionMessagePresenter}). False, with nothing shown and no
     * toast, when the activity cannot show a bar. Main thread.
     */
    @OptIn(markerClass = UnstableApi.class)
    static boolean showTracked(@NonNull Activity activity, @NonNull CharSequence text, @StringRes int actionLabel,
                               @Nullable Runnable action, @NonNull Tracking tracking) {
        if (activity instanceof OverlayOwner) {
            OverlayHost overlay = ((OverlayOwner) activity).getFeedbackOverlay();
            if (overlay != null) {
                overlay.show(text, action != null ? actionLabel : 0, action);
                tracking.onShown();
                new Handler(Looper.getMainLooper()).postDelayed(() -> tracking.onDismissed(false), BAR_DURATION_MS);
                return true;
            }
        }
        if (!canShowSnackbar(activity)) return false;
        MainActivity main = (MainActivity) activity;
        Snackbar snackbar = make(main.bind.playerBottomSheet, text, action != null ? actionLabel : 0)
                .setAnchorView(main.getSnackbarAnchor());
        if (action != null && actionLabel != 0) {
            snackbar.setAction(actionLabel, v -> action.run());
        }
        snackbar.addCallback(new com.google.android.material.snackbar.BaseTransientBottomBar.BaseCallback<Snackbar>() {
            @Override
            public void onShown(Snackbar bar) {
                tracking.onShown();
            }

            @Override
            public void onDismissed(Snackbar bar, int event) {
                tracking.onDismissed(event == DISMISS_EVENT_CONSECUTIVE);
            }
        });
        snackbar.show();
        return true;
    }

    /**
     * A connection notice ("Playback saved for sync"): shown at once, or after the attention
     * messages that are on screen or waiting, which it must not replace. Main thread.
     */
    @OptIn(markerClass = UnstableApi.class)
    public static void showStatus(@Nullable Activity activity, @StringRes int text) {
        if (activity == null) return;
        CharSequence message = activity.getString(text);
        if (activity instanceof MainActivity && ((MainActivity) activity).deferStatus(message)) return;
        show(activity, message);
    }

    private static void dispatch(@Nullable Activity activity, @NonNull CharSequence text, @StringRes int actionLabel, @Nullable Runnable action) {
        dispatch(activity, text, actionLabel, action, null);
    }

    /**
     * As {@link #show(Activity, CharSequence, int, Runnable)}, and returns a handle that takes the message
     * away: for a message that stops being true while it is on screen. Main thread. The handle of a message
     * on the Up next sheet's bar or of a toast does nothing: they go by themselves.
     */
    @NonNull
    public static Handle showWithHandle(@Nullable Activity activity, @NonNull CharSequence text, @StringRes int actionLabel,
                                        @Nullable Runnable action) {
        if (activity == null) return NO_HANDLE;
        return showOnMain(activity, text, actionLabel, action, null, false);
    }

    /**
     * As {@link #showWithHandle(Activity, CharSequence, int, Runnable)}, and runs {@code onGone} once the message is gone:
     * tapped, timed out, replaced or dismissed. A message that cannot be followed (the Up next sheet's bar, a toast) runs
     * it at once. Its bar has as many lines as the text needs, not Material's two, and in multi-window mode it takes no
     * account of the system's gesture area. Main thread.
     */
    @NonNull
    public static Handle showWithHandle(@NonNull Activity activity, @NonNull CharSequence text, @StringRes int actionLabel,
                                        @Nullable Runnable action, @NonNull Runnable onGone) {
        boolean overlaid = activity instanceof OverlayOwner && ((OverlayOwner) activity).getFeedbackOverlay() != null;
        boolean followed = !overlaid && canShowSnackbar(activity);
        Handle handle = showOnMain(activity, text, actionLabel, action, followed ? new UndoBarWatcher() {
            @Override
            public void onPending() {
            }

            @Override
            public void onShown(long durationMillis) {
            }

            @Override
            public void onGone() {
                onGone.run();
            }
        } : null, true);
        if (!followed) onGone.run();
        return handle;
    }

    private static void dispatch(@Nullable Activity activity, @NonNull CharSequence text, @StringRes int actionLabel,
                                 @Nullable Runnable action, @Nullable UndoBarWatcher watcher) {
        if (activity == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showOnMain(activity, text, actionLabel, action, watcher, false);
        } else {
            new Handler(Looper.getMainLooper()).post(() -> showOnMain(activity, text, actionLabel, action, watcher, false));
        }
    }

    /**
     * Follows an Undo bar that must stay usable for as long as it is there (a deleted playlist that was never
     * sent). Called on the main thread, and only when the bar is a Material snackbar: not for a toast or the
     * Up next sheet's bar.
     */
    public interface UndoBarWatcher {
        /** The bar is about to be queued or shown; its duration is not known yet. */
        void onPending();

        /**
         * The bar is on screen for {@code durationMillis}: what Material itself uses, stretched by the accessibility
         * settings (API 29+), or {@link Snackbar#LENGTH_INDEFINITE} when it stays until dismissed.
         */
        void onShown(long durationMillis);

        /** The bar is gone (tapped, timed out, replaced, or its window closed). */
        void onGone();
    }

    /** Shows {@code text} with Undo as {@link #showUndo(Activity, CharSequence, Runnable)}, and reports the bar to {@code watcher}. */
    public static void showUndo(@Nullable Activity activity, @NonNull CharSequence text, @NonNull Runnable onUndo,
                                @NonNull UndoBarWatcher watcher) {
        dispatch(activity, text, UNDO_LABEL, onUndo, watcher);
    }

    public static void showUndo(@Nullable Activity activity, @StringRes int text, @NonNull Runnable onUndo,
                                @NonNull UndoBarWatcher watcher) {
        if (activity == null) return;
        dispatch(activity, activity.getString(text), UNDO_LABEL, onUndo, watcher);
    }

    @OptIn(markerClass = UnstableApi.class)
    private static Handle showOnMain(@NonNull Activity activity, @NonNull CharSequence text, @StringRes int actionLabel,
                                   @Nullable Runnable action, @Nullable UndoBarWatcher watcher, boolean wholeText) {
        // A sheet over the whole screen shows the message itself (OverlayHost).
        if (activity instanceof OverlayOwner) {
            OverlayHost overlay = ((OverlayOwner) activity).getFeedbackOverlay();
            if (overlay != null) {
                overlay.show(text, action != null ? actionLabel : 0, action);
                return NO_HANDLE;
            }
        }
        if (canShowSnackbar(activity)) {
            MainActivity main = (MainActivity) activity;
            Snackbar snackbar = make(main.bind.playerBottomSheet, text, action != null ? actionLabel : 0)
                    .setAnchorView(main.getSnackbarAnchor());
            if (action != null && actionLabel != 0) {
                snackbar.setAction(actionLabel, v -> action.run());
            }
            if (wholeText) {
                snackbar.setTextMaxLines(Integer.MAX_VALUE);
                // Material measures its bar against the gesture area by its place on the screen and the height of the
                // window: in a window that starts further down, that pushes the bar out of it.
                if (activity.isInMultiWindowMode()) snackbar.setGestureInsetBottomIgnored(true);
            }
            if (watcher != null) {
                watcher.onPending();
                snackbar.addCallback(new com.google.android.material.snackbar.BaseTransientBottomBar.BaseCallback<Snackbar>() {
                    @Override
                    public void onShown(Snackbar bar) {
                        watcher.onShown(bar.getDuration());
                    }

                    @Override
                    public void onDismissed(Snackbar bar, int event) {
                        watcher.onGone();
                    }
                });
            }
            snackbar.show();
            return snackbar::dismiss;
        }
        Toast.makeText(activity.getApplicationContext(), text, Toast.LENGTH_SHORT).show();
        return NO_HANDLE;
    }

    @OptIn(markerClass = UnstableApi.class)
    static boolean canShowSnackbar(@NonNull Activity activity) {
        return activity instanceof MainActivity
                && !activity.isFinishing()
                && !activity.isDestroyed()
                && ((MainActivity) activity).bind != null;
    }
}
