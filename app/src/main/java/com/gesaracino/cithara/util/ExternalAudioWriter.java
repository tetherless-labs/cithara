package com.gesaracino.cithara.util;

import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.webkit.MimeTypeMap;

import androidx.core.app.NotificationCompat;
import androidx.documentfile.provider.DocumentFile;
import androidx.media3.common.MediaItem;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.diagnostics.ServerLog;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.library.server.ServerIdentity;
import com.gesaracino.cithara.model.Download;
import com.gesaracino.cithara.model.Server;
import com.gesaracino.cithara.repository.DownloadRepository;
import com.gesaracino.cithara.repository.ServerRepository;
import com.gesaracino.cithara.service.DownloadProgressState;
import com.gesaracino.cithara.subsonic.media.MediaAnswerCheck;
import com.gesaracino.cithara.subsonic.models.Child;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.Normalizer;
import java.util.Locale;
import java.util.function.BooleanSupplier;

import androidx.media3.common.util.UnstableApi;

/**
 * Copies one song into the download folder. The queue, the network requirement and the retries
 * are the work of {@link FolderDownloads}; this is the transfer itself.
 */
@UnstableApi
public class ExternalAudioWriter {

    private static final String TAG = "ExternalAudioWriter";

    /**
     * Whether the song's folder download work is enqueued, blocked or running, also after the
     * process was restarted. Asks WorkManager, so it blocks: call it off the main thread.
     */
    public static boolean isPending(String mediaId) {
        String server = ActiveServer.current();
        return server != null && FolderDownloads.pendingSongIds(App.getContext(), server).contains(mediaId);
    }

    private static final int BUFFER_SIZE = 8192;
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 60_000;

    // One-off error notification IDs — distinct from Path A (1, 2) and Path B (1012, 1013)
    private static final int NO_FOLDER_NOTIFICATION_ID = 1010;
    private static final int FOLDER_ERROR_NOTIFICATION_ID = 1009;

    private ExternalAudioWriter() {
    }

    private static String sanitizeFileName(String name) {
        String sanitized = name.replaceAll("[\\/:*?\\\"<>|]", "_");
        sanitized = sanitized.replaceAll("\\s+", " ").trim();
        return sanitized;
    }

    private static String normalizeForComparison(String name) {
        String s = sanitizeFileName(name);
        s = Normalizer.normalize(s, Normalizer.Form.NFKD);
        s = s.replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
        return s.toLowerCase(Locale.ROOT);
    }

    private static DocumentFile findFile(DocumentFile dir, String fileName) {
        String normalized = normalizeForComparison(fileName);
        for (DocumentFile file : dir.listFiles()) {
            if (file.isDirectory()) continue;
            String existing = file.getName();
            if (existing != null && normalizeForComparison(existing).equals(normalized)) {
                return file;
            }
        }
        return null;
    }

    /** False when the address is not of the saved entry's address and user, or when there is no entry to read. */
    private static boolean isOfSavedEntry(String serverId, Uri address) {
        try {
            Server entry = new ServerRepository().getSavedEntry(serverId);
            return entry != null && ServerIdentity.isMediaAddressOf(address.toString(), entry.getAddress(), entry.getUsername());
        } catch (RuntimeException e) {
            Log.w(TAG, "Saved server not read: " + e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Copies the song into the download folder and records it in the download table. Blocks, so
     * call it off the main thread. Keeps the folder's file naming, the check for a file already
     * there and the size record the folder index trusts. It says how it ended and leaves what
     * to do about that, and the progress counts, to the caller.
     *
     * @param serverId the server the row is recorded for: the one that was active when the download
     *                 was enqueued, which the worker can outlive.
     * @param stopped asked between blocks of the copy: true stops the transfer, which removes the partial file.
     */
    public static FolderTransferOutcome transfer(Context context, String serverId, Child child, String playlistId, String playlistName, BooleanSupplier stopped) {
        return transfer(context, serverId, ActiveServer::current, child, playlistId, playlistName, stopped);
    }

    /** For tests: also says how the active server is read. */
    @androidx.annotation.VisibleForTesting
    public static FolderTransferOutcome transfer(Context context, String serverId, java.util.function.Supplier<String> activeServer, Child child, String playlistId, String playlistName, BooleanSupplier stopped) {
        // The address and the connection below are the active server's. After a switch, the song id
        // would name another server's song, and the row would be recorded as this server's.
        if (serverId == null || !serverId.equals(activeServer.get())) {
            Log.w(TAG, "Not transferring song " + child.getId() + ": its server is not the active one, will retry");
            return FolderTransferOutcome.RETRY;
        }

        MediaItem mediaItem = MappingUtil.mapDownload(child);
        String fallbackName = child.getTitle() != null ? child.getTitle() : child.getId();

        String uriString = Preferences.getDownloadDirectoryUri();
        if (uriString == null) {
            notifyUnavailable(context);
            return FolderTransferOutcome.GIVE_UP;
        }

        DocumentFile directory = DocumentFile.fromTreeUri(context, Uri.parse(uriString));
        if (directory == null || !directory.canWrite()) {
            notifyFolderError(context);
            return FolderTransferOutcome.GIVE_UP;
        }

        String artist = child.getArtist() != null ? child.getArtist() : "";
        String title = child.getTitle() != null ? child.getTitle() : fallbackName;
        String album = child.getAlbum() != null ? child.getAlbum() : "";
        String baseName = artist.isEmpty() ? title : artist + " - " + title;
        if (!album.isEmpty()) baseName += " (" + album + ")";
        if (baseName.isEmpty()) {
            baseName = fallbackName != null ? fallbackName : "download";
        }
        String metadataKey = normalizeForComparison(baseName);

        Uri mediaUri = mediaItem != null && mediaItem.requestMetadata != null
                ? mediaItem.requestMetadata.mediaUri
                : null;
        if (mediaUri == null) {
            ExternalDownloadMetadataStore.remove(metadataKey);
            return FolderTransferOutcome.GIVE_UP;
        }

        String scheme = mediaUri.getScheme() != null ? mediaUri.getScheme().toLowerCase(Locale.ROOT) : "";
        // A song with a file of its own (a row from before) reads locally, which trying again does not change.
        boolean remoteSource = scheme.equals("http") || scheme.equals("https");

        // The address comes from the session's client, which during a switch of server, or right after an edit,
        // is not yet the one of the saved server: nothing is sent until it is (ADR-004 004-5).
        if (remoteSource && !isOfSavedEntry(serverId, mediaUri)) {
            Log.w(TAG, "Not transferring song " + child.getId() + ": not known to be the saved server's, will retry");
            return FolderTransferOutcome.RETRY;
        }

        HttpURLConnection connection = null;
        // The answer of a remote song, after the check of its first bytes (they are still to be read from it).
        PushbackInputStream remoteStream = null;
        DocumentFile sourceDocument = null;
        File sourceFile = null;
        long remoteLength = -1;
        String mimeType = null;
        DocumentFile targetFile = null;
        // Until the server has answered, a failure is the server's (no answer), not the folder's.
        boolean serverAnswered = false;
        long requestStart = android.os.SystemClock.elapsedRealtime();

        try {
            if (scheme.equals("http") || scheme.equals("https")) {
                // Adds the server's custom headers and follows only the redirects that MediaRedirects allows.
                connection = ServerHeaders.openConnectionForActiveServer(mediaUri.toString(), c -> {
                    c.setConnectTimeout(CONNECT_TIMEOUT_MS);
                    c.setReadTimeout(READ_TIMEOUT_MS);
                    c.setRequestProperty("Accept-Encoding", "identity");
                });
                connection.connect();

                int responseCode = connection.getResponseCode();
                serverAnswered = true;
                // A 3xx is a redirect that was not followed: there is no song, and asking again gets the same.
                FolderTransferOutcome failure = responseCode / 100 == 3
                        ? FolderTransferOutcome.GIVE_UP : FolderTransferOutcomes.forHttpStatus(responseCode);
                if (failure != null) {
                    Log.w(TAG, "HTTP " + responseCode + " for " + child.getId());
                    ServerLog.recordHttpStatus(connection.getURL().toString(), responseCode, connection.getResponseMessage(),
                            android.os.SystemClock.elapsedRealtime() - requestStart);
                    ExternalDownloadMetadataStore.remove(metadataKey);
                    return failure;
                }

                mimeType = connection.getContentType();
                remoteLength = connection.getContentLengthLong();

                // Servers answer a missing song or a refused request with HTTP 200 and a Subsonic error
                // (F-03). Judged here, before anything is created or compared in the folder: such an
                // answer is never saved as the song nor recorded as a download. A refusal that asking
                // again will not change ends the song (the worker's failure, counted as failed in the
                // batch notification); a passing fault (a server error, an empty or text answer) is retried.
                remoteStream = new PushbackInputStream(connection.getInputStream(), MediaAnswerCheck.HEAD_SIZE);
                MediaAnswerCheck.Refusal refusal = MediaAnswerCheck.refusalOf(mimeType, remoteStream);
                if (refusal != null) {
                    Log.w(TAG, refusal.getMessage() + " for " + child.getId());
                    ExternalDownloadMetadataStore.remove(metadataKey);
                    return refusal.isFinal() ? FolderTransferOutcome.GIVE_UP : FolderTransferOutcome.RETRY;
                }
            } else if (scheme.equals("content")) {
                sourceDocument = DocumentFile.fromSingleUri(context, mediaUri);
                mimeType = context.getContentResolver().getType(mediaUri);
                if (sourceDocument != null) {
                    remoteLength = sourceDocument.length();
                }
            } else if (scheme.equals("file")) {
                String path = mediaUri.getPath();
                if (path != null) {
                    sourceFile = new File(path);
                    if (sourceFile.exists()) {
                        remoteLength = sourceFile.length();
                    }
                }
                String ext = MimeTypeMap.getFileExtensionFromUrl(mediaUri.toString());
                if (ext != null && !ext.isEmpty()) {
                    mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                }
            } else {
                ExternalDownloadMetadataStore.remove(metadataKey);
                return FolderTransferOutcome.GIVE_UP;
            }

            if (mimeType == null || mimeType.isEmpty()) {
                mimeType = "application/octet-stream";
            }

            String extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType);
            if ((extension == null || extension.isEmpty()) && sourceDocument != null && sourceDocument.getName() != null) {
                String name = sourceDocument.getName();
                int dot = name.lastIndexOf('.');
                if (dot >= 0 && dot < name.length() - 1) {
                    extension = name.substring(dot + 1);
                }
            }
            if ((extension == null || extension.isEmpty()) && sourceFile != null) {
                String name = sourceFile.getName();
                int dot = name.lastIndexOf('.');
                if (dot >= 0 && dot < name.length() - 1) {
                    extension = name.substring(dot + 1);
                }
            }
            if (extension == null || extension.isEmpty()) {
                String suffix = child.getSuffix();
                if (suffix != null && !suffix.isEmpty()) {
                    extension = suffix;
                } else {
                    extension = "bin";
                }
            }

            String sanitized = sanitizeFileName(baseName);
            if (sanitized.isEmpty()) sanitized = sanitizeFileName(fallbackName);
            if (sanitized.isEmpty()) sanitized = "download";
            String fileName = sanitized + "." + extension;

            DocumentFile existingFile = findFile(directory, fileName);
            Long recordedSize = ExternalDownloadMetadataStore.getSize(metadataKey);
            if (existingFile != null && existingFile.exists()) {
                long localLength = existingFile.length();
                boolean matches = false;
                if (remoteLength > 0 && localLength == remoteLength) {
                    matches = true;
                } else if (remoteLength <= 0 && recordedSize != null && localLength == recordedSize) {
                    matches = true;
                }
                if (matches) {
                    ExternalDownloadMetadataStore.recordSize(metadataKey, localLength);
                    recordDownload(serverId, child, existingFile.getUri(), playlistId, playlistName);
                    ExternalAudioReader.refreshCacheAsync();
                    // Already exists: a quiet skip for the progress, not an error.
                    return FolderTransferOutcome.ALREADY_PRESENT;
                } else {
                    existingFile.delete();
                    ExternalDownloadMetadataStore.remove(metadataKey);
                }
            }

            targetFile = directory.createFile(mimeType, fileName);
            if (targetFile == null) {
                ExternalDownloadMetadataStore.remove(metadataKey);
                return FolderTransferOutcome.GIVE_UP;
            }

            Uri targetUri = targetFile.getUri();
            try (InputStream in = remoteStream != null ? remoteStream : openInputStream(context, mediaUri, scheme, connection, sourceFile);
                 OutputStream out = context.getContentResolver().openOutputStream(targetUri)) {
                if (out == null) {
                    targetFile.delete();
                    ExternalDownloadMetadataStore.remove(metadataKey);
                    return FolderTransferOutcome.GIVE_UP;
                }

                byte[] buffer = new byte[BUFFER_SIZE];
                int len;
                long total = 0;
                long lastProgressMs = 0;
                while ((len = in.read(buffer)) != -1) {
                    if (stopped.getAsBoolean()) {
                        targetFile.delete();
                        ExternalDownloadMetadataStore.remove(metadataKey);
                        return FolderTransferOutcome.STOPPED;
                    }
                    out.write(buffer, 0, len);
                    total += len;
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastProgressMs > 500) {
                        DownloadProgressState.getInstance().reportBytesProgress(context, total);
                        lastProgressMs = now;
                    }
                }
                out.flush();

                // An empty answer, or one that ended short: the connection broke or the server hiccuped.
                if (total <= 0 || (remoteLength > 0 && total != remoteLength)) {
                    targetFile.delete();
                    ExternalDownloadMetadataStore.remove(metadataKey);
                    return FolderTransferOutcome.RETRY;
                }

                // Cancelled while it finished ("Delete saved items"): nothing may be recorded after the delete.
                if (stopped.getAsBoolean()) {
                    targetFile.delete();
                    ExternalDownloadMetadataStore.remove(metadataKey);
                    return FolderTransferOutcome.STOPPED;
                }

                ExternalDownloadMetadataStore.recordSize(metadataKey, total);
                recordDownload(serverId, child, targetUri, playlistId, playlistName);
                ExternalAudioReader.refreshCacheAsync();
                return FolderTransferOutcome.SAVED;
            }
        } catch (Exception e) {
            Log.w(TAG, "Transfer of " + child.getId() + " failed", e);
            if (remoteSource && !serverAnswered) {
                ServerLog.recordFailure(mediaUri.toString(), e, android.os.SystemClock.elapsedRealtime() - requestStart);
            }
            if (targetFile != null) {
                targetFile.delete();
            }
            ExternalDownloadMetadataStore.remove(metadataKey);
            return FolderTransferOutcomes.forFailure(e, remoteSource);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * Shown only when the user hasn't set a download folder at all — this is a one-off
     * actionable notification that remains separate from the progress flow because the
     * user needs to take action in Settings before anything else can proceed.
     */
    private static void notifyUnavailable(Context context) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        Intent settingsIntent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.getPackageName(), null));
        PendingIntent openSettings = PendingIntent.getActivity(context, 0, settingsIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, DownloadUtil.DOWNLOAD_NOTIFICATION_CHANNEL_ID)
                .setContentTitle(context.getString(R.string.download_folder_missing_notification_title))
                .setContentText(context.getString(R.string.download_folder_missing_notification_text))
                .setSmallIcon(R.drawable.ic_stat_cithara)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setSilent(true)
                .setContentIntent(openSettings)
                .setAutoCancel(true);

        manager.notify(NO_FOLDER_NOTIFICATION_ID, builder.build());
    }

    /**
     * Shown only when the download folder exists but is not writable — separate from the
     * progress flow since it indicates a setup problem the user must resolve.
     */
    private static void notifyFolderError(Context context) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, DownloadUtil.DOWNLOAD_NOTIFICATION_CHANNEL_ID)
                .setContentTitle(context.getString(R.string.download_folder_error_notification_title))
                .setContentText(context.getString(R.string.download_folder_error_notification_text))
                .setSmallIcon(R.drawable.ic_stat_cithara)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setSilent(true)
                .setAutoCancel(true);
        manager.notify(FOLDER_ERROR_NOTIFICATION_ID, builder.build());
    }

    private static void recordDownload(String serverId, Child child, Uri fileUri, String playlistId, String playlistName) {
        if (child == null) return;

        Download download = new Download(child, serverId);
        MusicUtil.applyTranscodedDownloadMetadata(download);
        download.setDownloadState(1);
        download.setPlaylistId(playlistId);
        download.setPlaylistName(playlistName);

        if (fileUri != null) {
            download.setDownloadUri(fileUri.toString());
        }

        new DownloadRepository().insert(download);
    }   

    private static InputStream openInputStream(Context context,
                                               Uri mediaUri,
                                               String scheme,
                                               HttpURLConnection connection,
                                               File sourceFile) throws IOException {
        switch (scheme) {
            case "http":
            case "https":
                if (connection == null) {
                    throw new IOException("Connection not initialized");
                }
                return connection.getInputStream();
            case "content":
                InputStream contentStream = context.getContentResolver().openInputStream(mediaUri);
                if (contentStream == null) {
                    throw new IOException("Cannot open content stream");
                }
                return contentStream;
            case "file":
                if (sourceFile == null || !sourceFile.exists()) {
                    throw new IOException("Missing source file");
                }
                return new FileInputStream(sourceFile);
            default:
                throw new IOException("Unsupported scheme " + scheme);
        }
    }
}
