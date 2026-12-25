package com.gesaracino.cithara.repository;

import android.database.sqlite.SQLiteConstraintException;
import android.util.Log;

import androidx.lifecycle.LiveData;

import com.gesaracino.cithara.database.AppDatabase;
import com.gesaracino.cithara.database.dao.ServerDao;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.LibraryRuntime;
import com.gesaracino.cithara.library.server.ServerIdentity;
import com.gesaracino.cithara.model.Server;
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore;
import com.gesaracino.cithara.App;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.Preferences;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public class ServerRepository {
    private static final String TAG = "QueueRepository";
    private static final Object SERVER_MUTATIONS = new Object();

    // One thread for every save, delete and lookup: a lookup submitted after a save runs after it (FIFO), so the
    // server list that signs in after "Save and sign in" reads the saved row, never a stale one. Daemon, so it
    // never keeps the process alive.
    static final java.util.concurrent.ExecutorService WRITES = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "server-writes");
        thread.setDaemon(true);
        return thread;
    });

    private final ServerDao serverDao =AppDatabase.getInstance().serverDao();

    public LiveData<List<Server>> getLiveServer() {
        return serverDao.getAll();
    }

    /**
     * Reads one saved server off the main thread and hands it to [onFound], or null when there is none.
     * It waits for a save that is still running (the form writes on its own thread), so it sees the saved row.
     */
    public void findById(String serverId, Consumer<Server> onFound) {
        findById(serverDao, serverId, onFound);
    }

    static void findById(ServerDao dao, String serverId, Consumer<Server> onFound) {
        WRITES.execute(() -> {
            Server found;
            synchronized (SERVER_MUTATIONS) {
                found = dao.getById(serverId);
            }
            onFound.accept(found);
        });
    }

    /**
     * The saved entry of this server, or null when there is none. Read on a thread of its own and waited for, as the
     * download table is read, so it can be asked from any thread.
     */
    @androidx.annotation.Nullable
    public Server getSavedEntry(String serverId) {
        Server[] found = new Server[1];
        RuntimeException[] failed = new RuntimeException[1];
        Thread read = new Thread(() -> {
            try {
                found[0] = serverDao.getById(serverId);
            } catch (RuntimeException e) {
                failed[0] = e;
            }
        });
        read.start();
        try {
            read.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Server not read", e);
        }
        if (failed[0] != null) throw failed[0];
        return found[0];
    }

    /**
     * Reads every saved server off the main thread, after the saves already asked for, and hands them to
     * [onRead], or null when they cannot be read.
     */
    public void findAll(Consumer<List<Server>> onRead) {
        WRITES.execute(() -> {
            List<Server> all = null;
            try {
                synchronized (SERVER_MUTATIONS) {
                    all = serverDao.getAllSync();
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "Servers not read: " + e.getClass().getSimpleName());
            }
            onRead.accept(all);
        });
    }

    /** Runs {@code action} on the writer thread, after the saves already asked for. */
    public static void afterSaves(Runnable action) {
        WRITES.execute(action);
    }

    public void insert(Server server) {
        WRITES.execute(new InsertThreadSafe(serverDao, server));
    }

    public void update(Server server) {
        update(server, null);
    }

    /** [redirectOrigin]: the origin a write was redirected to when the edit was opened to fix it, or null. */
    public void update(Server server, @androidx.annotation.Nullable String redirectOrigin) {
        update(server, redirectOrigin, false, false);
    }

    /**
     * [sameLibraryConfirmed]: the person said the new address is the same library, so it is kept (never with another
     * user name). [plainHttpAllowed]: the person agreed to the address becoming {@code http}, so the waiting downloads
     * may follow there.
     */
    public void update(Server server, @androidx.annotation.Nullable String redirectOrigin,
                       boolean sameLibraryConfirmed, boolean plainHttpAllowed) {
        WRITES.execute(new UpdateThreadSafe(serverDao, server, redirectOrigin, sameLibraryConfirmed, plainHttpAllowed));
    }

    public void delete(Server server) {
        WRITES.execute(new DeleteThreadSafe(serverDao, server));
    }

    // A sign-in found that the server refuses the token method and accepts the password: keeps it
    // in the row's low_security column, as the "Legacy sign-in" switch of the form does.
    public void rememberPasswordMethod(String serverId) {
        Thread thread = new Thread(new RememberPasswordMethodThreadSafe(serverDao, serverId));
        thread.start();
    }

    private static class InsertThreadSafe implements Runnable {
        private final ServerDao serverDao;
        private final Server server;

        public InsertThreadSafe(ServerDao serverDao, Server server) {
            this.serverDao = serverDao;
            this.server = server;
        }

        @Override
        public void run() {
            synchronized (SERVER_MUTATIONS) {
                try {
                    serverDao.insertNew(server);
                } catch (SQLiteConstraintException e) {
                    // A random UUID collision is practically impossible; never overwrite an existing row.
                    Log.w(TAG, "Server not inserted, id already exists: " + server.getServerId());
                }
            }
        }
    }

    public static class UpdateThreadSafe implements Runnable {
        private final ServerDao serverDao;
        private final Server server;
        private final String redirectOrigin;
        private final boolean sameLibraryConfirmed;
        private final boolean plainHttpAllowed;

        public UpdateThreadSafe(ServerDao serverDao, Server server) {
            this(serverDao, server, null, false, false);
        }

        public UpdateThreadSafe(ServerDao serverDao, Server server, String redirectOrigin,
                                boolean sameLibraryConfirmed, boolean plainHttpAllowed) {
            this.serverDao = serverDao;
            this.server = server;
            this.redirectOrigin = redirectOrigin;
            this.sameLibraryConfirmed = sameLibraryConfirmed;
            this.plainHttpAllowed = plainHttpAllowed;
        }

        @Override
        public void run() {
            synchronized (SERVER_MUTATIONS) {
                Server old = serverDao.getById(server.getServerId());
                if (old == null) return;
                if (ServerIdentity.keepsLibrary(old, server, redirectOrigin, sameLibraryConfirmed)) {
                    // The library stays, so do its saved resume positions: their identity follows the new address.
                    String oldFingerprint = ServerIdentity.fingerprint(old);
                    String newFingerprint = ServerIdentity.fingerprint(server);
                    Preferences.keepResumePointsAcrossEdit(server.getServerId(), oldFingerprint, newFingerprint);
                    try {
                        serverDao.update(server);
                    } catch (RuntimeException e) {
                        Preferences.keepResumePointsAcrossEdit(server.getServerId(), newFingerprint, oldFingerprint);
                        throw e;
                    }
                    // The edit that fixed a redirect, or moved the library: the changes it promised to send go out now.
                    if (redirectOrigin != null || sameLibraryConfirmed) LibraryRuntime.deliverNow();
                } else {
                    boolean[] resumeGate = {false};
                    try {
                        LibraryGraph.mutateServerAndPurge(server.getServerId(), () -> {
                            Preferences.beginResumeServerChange(server.getServerId(), ServerIdentity.fingerprint(old));
                            resumeGate[0] = true;
                            boolean changed = AppDatabase.getInstance().serverMutationDao().updateAndInvalidate(server);
                            // Another library from here on: what was learnt from the old one goes with it, while
                            // the fence still refuses every answer asked for before.
                            if (changed) new ServerProfileStore().remove(server.getServerId());
                            return changed;
                        });
                    } finally {
                        if (resumeGate[0]) {
                            Server current = serverDao.getById(server.getServerId());
                            Preferences.finishResumeServerChange(server.getServerId(),
                                    current == null ? null : ServerIdentity.fingerprint(current));
                        }
                    }
                }
                // The waiting downloads follow the saved entry. Here, and from the rows: the session may not have
                // been updated yet, and the edited server may not be the signed-in one.
                try {
                    DownloadUtil.followServerEdit(App.getContext(), old, server, redirectOrigin,
                            sameLibraryConfirmed, plainHttpAllowed);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Downloads not refreshed after the save: " + e.getClass().getSimpleName());
                }
            }
        }
    }

    public static class RememberPasswordMethodThreadSafe implements Runnable {
        private final ServerDao serverDao;
        private final String serverId;

        public RememberPasswordMethodThreadSafe(ServerDao serverDao, String serverId) {
            this.serverDao = serverDao;
            this.serverId = serverId;
        }

        @Override
        public void run() {
            // Update only this flag: a stale sign-in result cannot restore an old library identity.
            serverDao.enablePasswordMethod(serverId);
        }
    }

    public static class DeleteThreadSafe implements Runnable {
        private final ServerDao serverDao;
        private final Server server;
        private final Supplier<ServerProfileStore> profiles;
        private final Consumer<String> cachePurge;
        // Removes every download of the server; only deleting a server does this, never an address or user change.
        private final Consumer<String> downloadPurge;
        private final boolean productionMutation;

        public DeleteThreadSafe(ServerDao serverDao, Server server) {
            this(serverDao, server, ServerProfileStore::new, LibraryGraph::purgeServerCacheAsync,
                    id -> DownloadUtil.removeServerDownloads(App.getContext(), id), true);
        }

        // The two suppliers let a JVM test run this without the app, the database or the library graph.
        public DeleteThreadSafe(ServerDao serverDao, Server server,
                                Supplier<ServerProfileStore> profiles, Consumer<String> cachePurge) {
            this(serverDao, server, profiles, cachePurge, id -> { }, false);
        }

        public DeleteThreadSafe(ServerDao serverDao, Server server,
                                Supplier<ServerProfileStore> profiles, Consumer<String> cachePurge,
                                Consumer<String> downloadPurge) {
            this(serverDao, server, profiles, cachePurge, downloadPurge, false);
        }

        private DeleteThreadSafe(ServerDao serverDao, Server server,
                                 Supplier<ServerProfileStore> profiles, Consumer<String> cachePurge,
                                 Consumer<String> downloadPurge, boolean productionMutation) {
            this.serverDao = serverDao;
            this.server = server;
            this.productionMutation = productionMutation;
            this.profiles = profiles;
            this.cachePurge = cachePurge;
            this.downloadPurge = downloadPurge;
        }

        @Override
        public void run() {
            synchronized (SERVER_MUTATIONS) {
                if (productionMutation) {
                    boolean[] resumeGate = {false};
                    try {
                        LibraryGraph.mutateServerAndPurge(server.getServerId(), () -> {
                            Server old = serverDao.getById(server.getServerId());
                            if (old != null) {
                                Preferences.beginResumeServerChange(server.getServerId(), ServerIdentity.fingerprint(old));
                                resumeGate[0] = true;
                            }
                            AppDatabase.getInstance().serverMutationDao().deleteAndInvalidate(server);
                            return true;
                        });
                    } finally {
                        if (resumeGate[0]) {
                            Server current = serverDao.getById(server.getServerId());
                            Preferences.finishResumeServerChange(server.getServerId(),
                                    current == null ? null : ServerIdentity.fingerprint(current));
                        }
                    }
                } else {
                    serverDao.delete(server);
                    cachePurge.accept(server.getServerId());
                }
                // Reached only when the server row was deleted (a failure throws above).
                downloadPurge.accept(server.getServerId());
                // The profile is never reused for another server.
                profiles.get().remove(server.getServerId());
            }
        }
    }
}
