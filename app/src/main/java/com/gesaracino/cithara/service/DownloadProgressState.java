package com.gesaracino.cithara.service;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.os.SystemClock;

import androidx.annotation.GuardedBy;
import androidx.core.app.NotificationCompat;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.util.DownloadRequirements;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.Preferences;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Singleton that tracks the progress of the downloads to the download folder (the folder
 * download works, see FolderDownloads) and maintains a single consolidated progress notification.
 *
 * Thread-safe: all public methods may be called from any thread.
 */
@UnstableApi
public final class DownloadProgressState {

    // Fixed notification IDs — the download service uses (1, 2), the folder transfer errors use (1009, 1010)
    public static final int EXTERNAL_PROGRESS_NOTIFICATION_ID = 1012;
    public static final int EXTERNAL_COMPLETE_NOTIFICATION_ID = 1013;

    private static volatile DownloadProgressState instance;

    /** Whether the device has a network; a seam so tests do not depend on the process-wide network state. */
    private static volatile java.util.function.BooleanSupplier deviceConnectedSource = NetworkGraph::isDeviceConnected;

    @androidx.annotation.VisibleForTesting
    public static void setDeviceConnectedSourceForTest(java.util.function.BooleanSupplier source) {
        deviceConnectedSource = source != null ? source : NetworkGraph::isDeviceConnected;
    }

    private final Object lock = new Object();

    @GuardedBy("lock") private int enqueuedCount = 0;
    @GuardedBy("lock") private int completedCount = 0;
    @GuardedBy("lock") private int failedCount = 0;
    @GuardedBy("lock") private int skippedCount = 0;
    @GuardedBy("lock") private int runningCount = 0;

    @GuardedBy("lock") private long batchStartTimeMs = 0;
    @GuardedBy("lock") private long lastBytesTotal = 0;
    @GuardedBy("lock") private long lastSampleMs = 0;
    @GuardedBy("lock") private float currentSpeedBytesPerSec = 0f;

    private volatile String currentTrackTitle = null;

    private DownloadProgressState() {}

    public static DownloadProgressState getInstance() {
        if (instance == null) {
            synchronized (DownloadProgressState.class) {
                if (instance == null) {
                    instance = new DownloadProgressState();
                }
            }
        }
        return instance;
    }

    /**
     * Called once per track when its work is queued. This increments the total expected count so
     * the "X of N" is accurate. Nothing is posted: a queued track may wait for Wi-Fi, and only a
     * transfer that is running is a download ({@link #onTransferStarted}).
     */
    public void onEnqueue(Context context) {
        synchronized (lock) {
            enqueuedCount++;
            if (batchStartTimeMs == 0) {
                batchStartTimeMs = SystemClock.elapsedRealtime();
            }
            // A song that cannot start for lack of the network keeps a notification that says so.
            if (runningCount == 0) postWaitingNotification(context.getApplicationContext());
        }
    }

    /**
     * Called when a transfer starts. The progress notification is shown while at least one is
     * running. After the process was restarted the counts start from zero while queued works
     * survive, so the total grows to cover what has started.
     */
    public void onTransferStarted(Context context, String title) {
        synchronized (lock) {
            runningCount++;
            enqueuedCount = Math.max(enqueuedCount, completedCount + failedCount + skippedCount + runningCount);
            if (batchStartTimeMs == 0) {
                batchStartTimeMs = SystemClock.elapsedRealtime();
            }
            currentTrackTitle = title;
            lastBytesTotal = 0;
            lastSampleMs = SystemClock.elapsedRealtime();
            currentSpeedBytesPerSec = 0f;
            postProgressNotification(context.getApplicationContext());
        }
    }

    /**
     * Called when a transfer stops without being done: it failed in a way that is tried again
     * later, or its work was stopped. The track is queued again, so it stays in the total, and
     * the notification goes away when nothing else is running.
     */
    public void onWaiting(Context context) {
        synchronized (lock) {
            runningCount = Math.max(0, runningCount - 1);
            postProgressNotification(context.getApplicationContext());
        }
    }

    /**
     * Called when every queued download is cancelled ("Delete saved items"): forgets the batch and
     * removes the progress notification.
     */
    public void clear(Context context) {
        synchronized (lock) {
            reset();
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.cancel(EXTERNAL_PROGRESS_NOTIFICATION_ID);
        }
    }

    /**
     * Called when a track finishes downloading successfully.
     */
    public void onSuccess(Context context) {
        synchronized (lock) {
            runningCount = Math.max(0, runningCount - 1);
            completedCount++;
            checkBatchDone(context.getApplicationContext());
        }
    }

    /**
     * Called when a track was already present — counts as a quiet skip, not an error.
     */
    public void onSkipped(Context context) {
        synchronized (lock) {
            runningCount = Math.max(0, runningCount - 1);
            skippedCount++;
            checkBatchDone(context.getApplicationContext());
        }
    }

    /**
     * Called when a track fails to download, for good.
     */
    public void onFailed(Context context) {
        synchronized (lock) {
            runningCount = Math.max(0, runningCount - 1);
            failedCount++;
            checkBatchDone(context.getApplicationContext());
        }
    }

    /**
     * Called periodically during an active download to report byte progress.
     * Updates speed and refreshes the progress notification (throttled internally).
     */
    public void reportBytesProgress(Context context, long bytesDownloadedSoFar) {
        synchronized (lock) {
            long now = SystemClock.elapsedRealtime();
            long elapsed = now - lastSampleMs;
            if (elapsed >= 500) {
                currentSpeedBytesPerSec = (bytesDownloadedSoFar - lastBytesTotal) * 1000f / elapsed;
            }
            lastBytesTotal = bytesDownloadedSoFar;
            lastSampleMs = now;
            postProgressNotification(context.getApplicationContext());
        }
    }

    @GuardedBy("lock")
    private void checkBatchDone(Context context) {
        int doneCount = completedCount + failedCount + skippedCount;
        if (doneCount >= enqueuedCount && enqueuedCount > 0) {
            postFinalNotification(context);
            reset();
        } else {
            postProgressNotification(context);
        }
    }

    @GuardedBy("lock")
    private void postProgressNotification(Context context) {
        int doneCount = completedCount + failedCount + skippedCount;
        int total = enqueuedCount;

        // Only a running transfer is a download. Songs that wait for the network keep a waiting
        // notification; songs that wait for a retry have none.
        if (runningCount == 0 || total == 0) {
            if (total > 0 && postWaitingNotification(context)) return;
            NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            manager.cancel(EXTERNAL_PROGRESS_NOTIFICATION_ID);
            return;
        }

        String contentTitle = currentTrackTitle != null
                ? context.getString(R.string.notification_downloading_title, currentTrackTitle)
                : context.getString(R.string.notification_downloading);

        String contentText;
        if (total > 0) {
            contentText = context.getString(R.string.notification_download_progress_format, doneCount, total);
            contentText += currentSpeedBytesPerSec > 0f
                    ? " • " + formatSpeed(currentSpeedBytesPerSec)
                    : " • ? KB/s";
        } else {
            contentText = context.getString(R.string.notification_processing);
        }

        Notification notification = new NotificationCompat.Builder(context, DownloadUtil.DOWNLOAD_NOTIFICATION_CHANNEL_ID)
                .setContentTitle(contentTitle)
                .setContentText(contentText)
                .setSmallIcon(R.drawable.ic_stat_cithara)
                .setProgress(total, doneCount, false)
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .build();

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(EXTERNAL_PROGRESS_NOTIFICATION_ID, notification);
    }

    /**
     * Posts "Waiting for network" or "Waiting for Wi-Fi" in the place of the progress notification
     * while the songs queued here cannot start for that reason, the same one the Media3
     * notification gives. Returns false, posting nothing, when the network is not what they wait for.
     */
    @GuardedBy("lock")
    private boolean postWaitingNotification(Context context) {
        DownloadRequirements.Wait wait = DownloadRequirements.waitFor(
                !deviceConnectedSource.getAsBoolean(), Preferences.isDownloadWifiOnly(), isActiveNetworkMetered(context));
        if (wait == DownloadRequirements.Wait.NONE) return false;

        int doneCount = completedCount + failedCount + skippedCount;
        Notification notification = new NotificationCompat.Builder(context, DownloadUtil.DOWNLOAD_NOTIFICATION_CHANNEL_ID)
                .setContentTitle(context.getString(R.string.notification_downloads_waiting))
                .setContentText(context.getString(wait == DownloadRequirements.Wait.WIFI
                        ? R.string.notification_waiting_for_wifi
                        : R.string.notification_waiting_for_network))
                .setSmallIcon(R.drawable.ic_stat_cithara)
                .setProgress(enqueuedCount, doneCount, false)
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .build();
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(EXTERNAL_PROGRESS_NOTIFICATION_ID, notification);
        return true;
    }

    private static boolean isActiveNetworkMetered(Context context) {
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        return manager != null && manager.isActiveNetworkMetered();
    }

    @GuardedBy("lock")
    private void postFinalNotification(Context context) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);

        // Cancel the progress notification
        nm.cancel(EXTERNAL_PROGRESS_NOTIFICATION_ID);

        // Build final summary
        StringBuilder title = new StringBuilder();
        StringBuilder detail = new StringBuilder();

        if (completedCount > 0 && failedCount == 0) {
            title.append(context.getString(R.string.notification_downloads_complete));
            detail.append(context.getResources().getQuantityString(
                    R.plurals.notification_tracks_saved, completedCount, completedCount));
        } else if (completedCount > 0) {
            title.append(context.getString(R.string.notification_downloads_complete));
            detail.append(context.getString(R.string.notification_download_mixed_saved, completedCount, failedCount));
        } else if (failedCount > 0) {
            title.append(context.getString(R.string.notification_download_failed));
            detail.append(context.getResources().getQuantityString(
                    R.plurals.notification_tracks_failed, failedCount, failedCount));
        } else {
            // Only skipped — silently dismiss the progress notification, no final notification needed
            return;
        }

        Notification notification = new NotificationCompat.Builder(context, DownloadUtil.DOWNLOAD_NOTIFICATION_CHANNEL_ID)
                .setContentTitle(title.toString())
                .setContentText(detail.toString())
                .setSmallIcon(R.drawable.ic_stat_cithara)
                .setOngoing(false)
                .setAutoCancel(false)   // stays until user swipes it away
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setOnlyAlertOnce(true)
                .build();

        nm.notify(EXTERNAL_COMPLETE_NOTIFICATION_ID, notification);
    }

    @GuardedBy("lock")
    private void reset() {
        enqueuedCount = 0;
        completedCount = 0;
        failedCount = 0;
        skippedCount = 0;
        runningCount = 0;
        batchStartTimeMs = 0;
        lastBytesTotal = 0;
        lastSampleMs = SystemClock.elapsedRealtime();
        currentSpeedBytesPerSec = 0f;
        currentTrackTitle = null;
    }

    private static String formatSpeed(float bytesPerSec) {
        if (bytesPerSec >= 1_000_000f) {
            return String.format(Locale.US, "%.1f MB/s", bytesPerSec / 1_000_000f);
        } else if (bytesPerSec >= 1_000f) {
            return String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1_000f);
        } else {
            return String.format(Locale.US, "%.0f B/s", bytesPerSec);
        }
    }
}
