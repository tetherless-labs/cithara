package com.gesaracino.cithara.repository;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Transformations;

import com.gesaracino.cithara.database.AppDatabase;
import com.gesaracino.cithara.database.dao.DownloadDao;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.model.Download;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Downloads are per server. The reads that take a song id (and the lists) answer for the active
 * server, read on the calling thread, and give nothing while no server is active; the overloads
 * that take a server answer for that one. A write names the server it is for: an insert takes it
 * from the row, the others from their argument. Only {@link #deleteAll()},
 * {@link #getAllDownloadsOfEveryServer()} and {@link #getFailedDownloads()} span servers.
 */
public class DownloadRepository {
    private static final ExecutorService DOWNLOAD_WRITE_EXECUTOR = Executors.newSingleThreadExecutor();

    private final DownloadDao downloadDao;
    private final Supplier<String> activeServer;

    public DownloadRepository() {
        this(AppDatabase.getInstance().downloadDao(), ActiveServer::current);
    }

    /** For tests: the DAO and the way the active server is read. */
    DownloadRepository(DownloadDao downloadDao, Supplier<String> activeServer) {
        this.downloadDao = downloadDao;
        this.activeServer = activeServer;
    }

    /** The active server's id, or null while signed out. */
    @Nullable
    public String activeServer() {
        String id = activeServer.get();
        return id == null || id.isEmpty() ? null : id;
    }

    /** The active server's downloads; they follow a server switch. Empty while no server is active. */
    public LiveData<List<Download>> getLiveDownload() {
        return Transformations.switchMap(ActiveServer.serverIdLiveData(), id -> {
            if (id == null || id.isEmpty()) return new MutableLiveData<>(new ArrayList<>());
            return downloadDao.getAll(id);
        });
    }

    /** The active server's queued rows, not downloaded yet; they follow a server switch. Empty while no server is active. */
    public LiveData<List<Download>> getLiveWaiting() {
        return Transformations.switchMap(ActiveServer.serverIdLiveData(), id -> {
            if (id == null || id.isEmpty()) return new MutableLiveData<>(new ArrayList<>());
            return downloadDao.observeWaiting(id);
        });
    }

    /**
     * The rows of these songs on the active server, in any state, keyed by id: one thread for the
     * whole list rather than {@link #getDownload(String)}'s thread per song.
     */
    public Map<String, Download> getDownloads(List<String> ids) {
        String server = activeServer();
        return server == null ? new HashMap<>() : getDownloads(server, ids);
    }

    public Map<String, Download> getDownloads(@NonNull String serverId, List<String> ids) {
        Map<String, Download> rows = new HashMap<>();
        runAndWait(() -> {
            // SQLite before 3.32 (Android 10 and lower) refuses more than 999 bound arguments.
            for (int from = 0; from < ids.size(); from += 500) {
                for (Download row : downloadDao.getByIds(serverId, ids.subList(from, Math.min(from + 500, ids.size())))) {
                    rows.put(row.getId(), row);
                }
            }
            return null;
        });
        return rows;
    }

    /** The active server's completed downloads. */
    public List<Download> getAllDownloads() {
        String server = activeServer();
        return server == null ? new ArrayList<>() : getAllDownloads(server);
    }

    public List<Download> getAllDownloads(@NonNull String serverId) {
        List<Download> rows = runAndWait(() -> downloadDao.getAllSync(serverId));
        return rows != null ? rows : new ArrayList<>();
    }

    /** The active server's row of this song, in any state, or null. */
    public Download getDownload(String id) {
        String server = activeServer();
        return server == null ? null : getDownload(server, id);
    }

    public Download getDownload(@NonNull String serverId, String id) {
        return runAndWait(() -> downloadDao.getOne(serverId, id));
    }

    /** The completed rows of every server: "Delete saved items" is device-wide. */
    public List<Download> getAllDownloadsOfEveryServer() {
        List<Download> rows = runAndWait(downloadDao::getAllServersSync);
        return rows != null ? rows : new ArrayList<>();
    }

    /** Every row of this server, in any state (completed, queued, failed), for deleting the server. */
    public List<Download> getEveryDownload(@NonNull String serverId) {
        List<Download> rows = runAndWait(() -> downloadDao.getEveryRowSync(serverId));
        return rows != null ? rows : new ArrayList<>();
    }

    /** The failed rows of every server, for the cleanup of rows no download backs. */
    public List<Download> getFailedDownloads() {
        List<Download> rows = runAndWait(downloadDao::getFailedSync);
        return rows != null ? rows : new ArrayList<>();
    }

    private static <T> T runAndWait(Supplier<T> work) {
        Object[] result = new Object[1];
        Thread thread = new Thread(() -> result[0] = work.get());
        thread.start();

        try {
            thread.join();
        } catch (InterruptedException e) {
            e.printStackTrace();
        }

        @SuppressWarnings("unchecked") T value = (T) result[0];
        return value;
    }

    /** Written for the server the row carries. */
    public void insert(Download download) {
        DOWNLOAD_WRITE_EXECUTOR.execute(() -> downloadDao.insert(download));
    }

    public void insertAll(List<Download> downloads) {
        DOWNLOAD_WRITE_EXECUTOR.execute(() -> downloadDao.insertAll(downloads));
    }

    public void update(String serverId, String id) {
        DOWNLOAD_WRITE_EXECUTOR.execute(() -> downloadDao.update(serverId, id));
    }

    /** {@link #update(String, String)}, then {@code after} on the same writer thread, once the row is written. */
    public void update(String serverId, String id, Runnable after) {
        DOWNLOAD_WRITE_EXECUTOR.execute(() -> {
            downloadDao.update(serverId, id);
            after.run();
        });
    }

    /** Every server's rows: "Delete saved items" is device-wide. */
    public void deleteAll() {
        DOWNLOAD_WRITE_EXECUTOR.execute(downloadDao::deleteAll);
    }

    public void delete(String serverId, String id) {
        DOWNLOAD_WRITE_EXECUTOR.execute(() -> downloadDao.delete(serverId, id));
    }

    public void deleteFailed(String serverId, String id) {
        DOWNLOAD_WRITE_EXECUTOR.execute(() -> downloadDao.deleteFailed(serverId, id));
    }

    public void delete(String serverId, List<String> ids) {
        DOWNLOAD_WRITE_EXECUTOR.execute(() -> downloadDao.deleteByIds(serverId, ids));
    }
}
