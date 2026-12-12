package com.gesaracino.cithara.util;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.starred.StarredDownloads;
import com.gesaracino.cithara.service.DownloaderManager;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Downloads what is starred on the server and not on the device yet: the starred songs, or every
 * song of the starred albums or artists. Shared by the settings dialogs, the home screen cards
 * and starring an album or artist while its sync is on.
 *
 * The songs come from {@link StarredDownloads} in DOWNLOAD mode: one forced starred revalidation
 * (one getStarred2 per call), then the saved songs of each album or artist, refreshed through the
 * library cache under its freshness rules. There is no request per album or artist beyond that.
 * If the starred revalidation fails, nothing is queued.
 *
 * The work holds only the application context, so it finishes after the dialog or card that
 * started it is gone, and DownloadUtil.downloadMissing skips what is already downloaded or already
 * asked for. A sync that is still waiting on the server when every download is removed queues
 * nothing (see DownloaderManager.getRemovalGeneration). So does one whose server is no longer the
 * active one when the songs are ready.
 *
 * Call on the main thread.
 */
@OptIn(markerClass = UnstableApi.class)
public final class StarredSync {
    private static final String TAG = "StarredSync";

    private StarredSync() {
    }

    // The three below are started by the user (a dialog or the Home row): they say when the songs
    // could not be loaded, and report how many were queued ({@link StarredSyncOutcome#FAILED} when
    // none could be loaded). The automatic syncs further down stay silent.

    public static void syncSongs(Context context) {
        syncSongs(context, queued -> { });
    }

    public static void syncSongs(Context context, IntConsumer onResult) {
        Context appContext = context.getApplicationContext();
        int generation = DownloaderManager.getRemovalGeneration();
        LibraryGraph.getStarredDownloads().starredSongsAsync(StarredDownloads.Mode.DOWNLOAD,
                songs -> queue(appContext, songs, generation, true, onResult));
    }

    public static void syncAlbums(Context context) {
        syncAlbums(context, queued -> { });
    }

    public static void syncAlbums(Context context, IntConsumer onResult) {
        Context appContext = context.getApplicationContext();
        int generation = DownloaderManager.getRemovalGeneration();
        LibraryGraph.getStarredDownloads().starredAlbumSongsAsync(StarredDownloads.Mode.DOWNLOAD,
                songs -> queue(appContext, songs, generation, true, onResult));
    }

    public static void syncArtists(Context context) {
        syncArtists(context, queued -> { });
    }

    public static void syncArtists(Context context, IntConsumer onResult) {
        Context appContext = context.getApplicationContext();
        int generation = DownloaderManager.getRemovalGeneration();
        LibraryGraph.getStarredDownloads().starredArtistSongsAsync(StarredDownloads.Mode.DOWNLOAD,
                songs -> queue(appContext, songs, generation, true, onResult));
    }

    /** One album just starred, while album sync is on. */
    public static void syncAlbum(Context context, String albumId) {
        syncAlbum(context, albumId, false);
    }

    /** @param force true when the server has just confirmed the star: skips the failure cooldown and freshness skip. */
    public static void syncAlbum(Context context, String albumId, boolean force) {
        Context appContext = context.getApplicationContext();
        int generation = DownloaderManager.getRemovalGeneration();
        LibraryGraph.getStarredDownloads().albumSongsAsync(albumId, force, songs -> queue(appContext, songs, generation));
    }

    /** One artist just starred, while artist sync is on. */
    public static void syncArtist(Context context, String artistId) {
        syncArtist(context, artistId, false);
    }

    /** @param force as for {@link #syncAlbum(Context, String, boolean)}. */
    public static void syncArtist(Context context, String artistId, boolean force) {
        Context appContext = context.getApplicationContext();
        int generation = DownloaderManager.getRemovalGeneration();
        LibraryGraph.getStarredDownloads().artistSongsAsync(artistId, force, songs -> queue(appContext, songs, generation));
    }

    /**
     * @param songs      the songs to queue, or null when they could not be loaded (nothing is queued).
     * @param generation {@link DownloaderManager#getRemovalGeneration()} when the sync started.
     */
    private static void queue(Context context, List<Child> songs, int generation) {
        queue(context, songs, generation, false, queued -> { });
    }

    /**
     * @param userStarted true for a sync the user asked for: a list that could not be loaded says so.
     * @param onResult    called on the main thread with the number queued, or {@link StarredSyncOutcome#FAILED}.
     */
    private static void queue(Context context, List<Child> songs, int generation, boolean userStarted, IntConsumer onResult) {
        Handler main = new Handler(Looper.getMainLooper());
        if (songs == null) {
            Log.i(TAG, "The starred songs could not be loaded; queueing nothing");
            main.post(() -> {
                if (userStarted) {
                    Integer text = StarredSyncOutcome.failureText(StarredSyncOutcome.FAILED, OfflineNotice.isOffline(),
                            NetworkGraph.isDeviceConnected(), OfflineNotice.isSignInNeeded());
                    if (text != null) say(context, context.getString(text));
                }
                onResult.accept(StarredSyncOutcome.FAILED);
            });
            return;
        }
        if (songs.isEmpty()) {
            main.post(() -> onResult.accept(0));
            return;
        }
        if (generation != DownloaderManager.getRemovalGeneration()) {
            Log.i(TAG, "Every download was removed during the sync; not queueing " + songs.size() + " songs");
            main.post(() -> onResult.accept(0));
            return;
        }

        DownloadUtil.downloadMissing(context, songs, null, null, queued -> {
            if (queued == DownloadUtil.LOCKED) {
                // Locked after the trial: nothing was queued, and the row stays for after the unlock.
                onResult.accept(0);
                return;
            }
            if (queued > 0) say(context, ActionFeedback.downloadingText(context.getResources(), queued));
            onResult.accept(queued);
        });
    }

    // The one toast of this class: there is no activity here to show a snackbar on.
    private static void say(Context context, String text) {
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show();
    }
}
