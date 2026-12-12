package com.gesaracino.cithara.util;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.OptIn;
import androidx.documentfile.provider.DocumentFile;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.model.Download;
import com.gesaracino.cithara.repository.DownloadRepository;
import com.gesaracino.cithara.service.DownloaderManager;

import java.util.HashSet;
import java.util.Set;

/** Deletes what Cithara has downloaded, from wherever the download storage keeps it now. */
@OptIn(markerClass = UnstableApi.class)
public final class DownloadDeletion {
    private DownloadDeletion() {
    }

    /** What {@link #deleteAll(boolean, Steps)} does, one call each, so a test can watch the order. */
    interface Steps {
        /** Cancels every queued or running download to the folder. */
        void cancelFolderDownloads();

        /** Removes everything the download manager holds, in the app's own storage. */
        void removeInternalDownloads();

        /** Counts the removal, so a sync that started before it queues nothing after it. */
        void markAllRemoved();

        /** Deletes the files of the folder that the download table tracks. */
        void deleteTrackedFiles();

        /** Deletes every row of the download table, also the ones whose file is already gone. */
        void deleteAllRows();

        /** Rebuilds what the readers know of the folder. */
        void refreshCaches();
    }

    /**
     * Deletes every download. First every queued or running download to the folder is cancelled,
     * so none starts after the files are gone, whichever storage is in use now (the storage may be
     * about to change). In the app's own storage that is everything the download manager holds.
     * In a download folder it is the files Cithara put there (the folder may hold other music,
     * which is left alone) and every row of the download table. Blocks, so call it off the main
     * thread.
     */
    public static void deleteAll(Context context) {
        String directoryUri = Preferences.getDownloadDirectoryUri();
        deleteAll(directoryUri != null, new Steps() {
            @Override
            public void cancelFolderDownloads() {
                FolderDownloads.cancelAll(context);
            }

            @Override
            public void removeInternalDownloads() {
                DownloadUtil.getDownloadTracker(context).removeAll();
            }

            @Override
            public void markAllRemoved() {
                DownloaderManager.markAllRemoved();
            }

            @Override
            public void deleteTrackedFiles() {
                DocumentFile directory = DocumentFile.fromTreeUri(context, Uri.parse(directoryUri));
                if (directory == null || !directory.canWrite()) return;

                Set<String> trackedFiles = new HashSet<>();
                // Every server's rows: "Delete saved items" is device-wide.
                for (Download download : new DownloadRepository().getAllDownloadsOfEveryServer()) {
                    if (download.getDownloadUri() != null) {
                        trackedFiles.add(download.getDownloadUri());
                    }
                }

                for (DocumentFile file : directory.listFiles()) {
                    if (trackedFiles.contains(file.getUri().toString())) {
                        file.delete();
                    }
                }
            }

            @Override
            public void deleteAllRows() {
                new DownloadRepository().deleteAll();
            }

            @Override
            public void refreshCaches() {
                ExternalAudioReader.refreshCache();
                ExternalDownloadMetadataStore.clear();
            }
        });
    }

    static void deleteAll(boolean folder, Steps steps) {
        // Counted first: a sync that asks the server meanwhile must not queue songs after this.
        if (folder) steps.markAllRemoved();
        steps.cancelFolderDownloads();

        if (!folder) {
            steps.removeInternalDownloads();
            return;
        }

        steps.deleteTrackedFiles();
        steps.deleteAllRows();
        steps.refreshCaches();
    }
}
