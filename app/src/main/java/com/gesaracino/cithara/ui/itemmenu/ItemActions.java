package com.gesaracino.cithara.ui.itemmenu;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.LifecycleOwner;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.dialog.PlaylistChooserDialog;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.LegacyActionMessages;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.ExternalAudioReader;
import com.gesaracino.cithara.util.MappingUtil;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.viewmodel.AlbumBottomSheetViewModel;
import com.gesaracino.cithara.viewmodel.HomeViewModel;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.List;

/**
 * What an item does when it is picked in a menu, whether the menu is the item's bottom sheet or the
 * overflow menu of its page. Both menus offer the same actions, so the logic lives here once.
 */
@UnstableApi
public final class ItemActions {
    private ItemActions() {
    }

    /** Downloads the songs, to the app's cache or to the folder the user chose. */
    public static void download(@NonNull Activity activity, @NonNull List<Child> songs) {
        if (com.gesaracino.cithara.util.LockedPrompt.downloadBlocked()) return;
        DownloadUtil.download(activity, songs, null, null);
        ActionFeedback.downloading(activity, songs.size());
    }

    /** Removes the downloads of the songs, from the app's cache or from the folder the user chose. */
    public static void removeDownloads(@NonNull Activity activity, @NonNull List<Child> songs) {
        DownloadUtil.removeDownloads(activity, songs);
    }

    /** Which of the songs are downloaded: {@code anyDownloaded} shows Remove download, {@code allDownloaded} hides Download. */
    public static final class DownloadState {
        public final boolean anyDownloaded;
        public final boolean allDownloaded;

        DownloadState(boolean anyDownloaded, boolean allDownloaded) {
            this.anyDownloaded = anyDownloaded;
            this.allDownloaded = allDownloaded;
        }
    }

    @NonNull
    public static DownloadState downloadState(@NonNull Activity activity, @Nullable List<Child> songs) {
        if (songs == null || songs.isEmpty()) return new DownloadState(false, false);

        if (Preferences.getDownloadDirectoryUri() == null) {
            List<MediaItem> mediaItems = MappingUtil.mapDownloads(songs);
            boolean downloaded = mediaItems != null && !mediaItems.isEmpty()
                    && DownloadUtil.getDownloadTracker(activity).areDownloaded(mediaItems);
            return new DownloadState(downloaded, downloaded);
        }

        return new DownloadState(
                songs.stream().anyMatch(song -> ExternalAudioReader.getUri(song) != null),
                songs.stream().allMatch(song -> ExternalAudioReader.getUri(song) != null));
    }

    /** Opens the playlist chooser for the songs. */
    public static void addToPlaylist(@NonNull FragmentActivity activity, @NonNull List<Child> songs) {
        Bundle bundle = new Bundle();
        bundle.putParcelableArrayList(Constants.TRACKS_OBJECT, new ArrayList<>(songs));

        PlaylistChooserDialog dialog = new PlaylistChooserDialog();
        dialog.setArguments(bundle);
        dialog.show(activity.getSupportFragmentManager(), null);
    }

    /**
     * Starts a queue with an instant mix (of an album, an artist or a song), or says why it cannot:
     * offline at once and with no request, "no songs for this mix", or that it failed
     * ({@link ServerActions#startMix}). {@code inSheet} is a view of the sheet that stays open until the
     * mix starts (the messages go inside it), or null for a screen; {@code onStarted} runs when the queue
     * started. {@code filterRated} applies the minimum star rating to the mix (every mix
     * does; callers pass true).
     */
    public static void instantMix(@NonNull MainActivity activity, @Nullable View inSheet,
                                  @NonNull ServerActions.Source source, boolean filterRated, @Nullable Runnable onStarted) {
        ListenableFuture<MediaBrowser> browser = activity.getMediaBrowserListenableFuture();
        if (browser == null) return;

        ServerActions.startMix(activity, inSheet, source, songs -> {
            List<Child> media = new ArrayList<>(songs);
            if (filterRated) MusicUtil.ratingFilter(media);

            MediaManager.startQueue(browser, media, 0);
            activity.setBottomSheetInPeek(true);
            if (onStarted != null) onStarted.run();
        });
    }

    /**
     * Creates a share link for the album and puts it on the clipboard.
     *
     * @param onDone called once the share is answered, with or without a link
     */
    public static void shareAlbum(@NonNull FragmentActivity activity, @NonNull LifecycleOwner owner,
                                  @NonNull AlbumBottomSheetViewModel viewModel, @NonNull HomeViewModel homeViewModel,
                                  @Nullable Runnable onDone) {
        java.util.concurrent.atomic.AtomicReference<com.gesaracino.cithara.repository.ActionResult> outcome = new java.util.concurrent.atomic.AtomicReference<>();
        viewModel.shareAlbum(outcome::set).observe(owner, sharedAlbum -> {
            if (sharedAlbum != null) {
                ClipboardManager clipboardManager = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                clipboardManager.setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.app_name), sharedAlbum.getUrl()));
                homeViewModel.refreshSharesAfterWrite(activity);
            } else {
                ActionFeedback.show(activity, LegacyActionMessages.shareText(outcome.get()));
            }
            if (onDone != null) onDone.run();
        });
    }
}
