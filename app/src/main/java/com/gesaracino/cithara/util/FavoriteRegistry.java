package com.gesaracino.cithara.util;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;

public final class FavoriteRegistry {
    public enum Kind {SONG, ALBUM, ARTIST}

    // One request's decision and the one before it. A refusal strikes its own record and, skipping
    // records already struck, the unaccepted records beneath it that carry the same decision, since
    // those are earlier attempts at the same decision. Any other failed request is withdrawn alone
    // unless the retry queue takes over its decision, and a decision handed to that queue strikes the
    // pending records above the newest accepted one that say the opposite. Resolve reads past struck
    // records. A record the server accepted is never struck, and accepting one lifts a strike it
    // took while its request was still open.
    public static final class Record {
        private final String key;
        private final boolean starred;
        private final Record previous;
        private boolean accepted;
        private boolean struck;

        private Record(String key, boolean starred, Record previous) {
            this.key = key;
            this.starred = starred;
            this.previous = previous;
        }
    }

    private static final Map<String, Record> records = new HashMap<>();
    private static final Map<String, Record> queued = new HashMap<>();
    private static final Map<String, Boolean> staleValues = new HashMap<>();
    private static long generation;
    private static final Set<Runnable> listeners = new HashSet<>();

    /** Listeners only post work; callbacks run under the registry lock. */
    public static synchronized void addListener(Runnable listener) { listeners.add(listener); }
    public static synchronized void removeListener(Runnable listener) { listeners.remove(listener); }

    public static final class Snapshot {
        private final long generation;
        private final Map<String, Record> records;
        private Snapshot(long generation, Map<String, Record> records) {
            this.generation = generation;
            this.records = records;
        }
    }

    public static synchronized Snapshot snapshot() {
        Map<String, Record> accepted = new HashMap<>();
        records.forEach((key, record) -> { if (record.accepted) accepted.put(key, record); });
        return new Snapshot(generation, accepted);
    }

    /**
     * Apply a fresh starred answer without displacing taps made during the request. A null set is a list that
     * was not whole: the hearts of its kind stay as they are.
     */
    public static synchronized void reconcile(Snapshot snapshot, Set<String> songs, Set<String> albums,
                                              Set<String> artists) {
        if (snapshot.generation != generation) return;
        Set<String> fresh = new HashSet<>();
        Set<String> followed = new HashSet<>();
        addKind(Kind.SONG, songs, fresh, followed);
        addKind(Kind.ALBUM, albums, fresh, followed);
        addKind(Kind.ARTIST, artists, fresh, followed);
        staleValues.replaceAll((key, value) -> followed.contains(kindOf(key)) ? fresh.contains(key) : value);
        snapshot.records.forEach((key, record) -> {
            if (followed.contains(kindOf(key)) && record.accepted && records.get(key) == record) {
                records.remove(key);
                staleValues.put(key, fresh.contains(key));
            }
        });
        changed();
    }

    private static void addKind(Kind kind, Set<String> ids, Set<String> fresh, Set<String> followed) {
        if (ids == null) return;
        followed.add(kind.name());
        for (String id : ids) fresh.add(key(kind, id));
    }

    private static String kindOf(String key) {
        return key.substring(0, key.indexOf(':'));
    }

    /** Use when the caller has a saved Room row. Only an unacknowledged tap overlays it. */
    public static synchronized boolean resolveSaved(Kind kind, String id, boolean savedStarred) {
        Record live = id != null ? surviving(records.get(key(kind, id))) : null;
        return live != null && !live.accepted ? live.starred : savedStarred;
    }

    /** Associate an outbox revision with the tap that created it. */
    public static synchronized void queued(String server, long timestamp, Record record) {
        if (record != null) queued.put(server + ":" + timestamp, record);
    }

    /** Drop a revision removed without being sent, or rolled back before commit. */
    public static synchronized void discardQueued(String server, long timestamp) {
        Record record = queued.remove(server + ":" + timestamp);
        withdraw(record);
    }

    /** Acknowledge only this revision; a newer tap remains untouched. */
    public static synchronized void acknowledge(String server, long timestamp, boolean accepted) {
        Record record = queued.remove(server + ":" + timestamp);
        if (record == null) return;
        if (accepted) accept(record); else strike(record);
    }


    // Set by the session callback so the notification heart follows a song star made anywhere in
    // the app. It runs on the caller's thread while the lock is held, so it must only post work.
    public static volatile Runnable onChange;

    private FavoriteRegistry() {
    }

    public static synchronized Record set(Kind kind, String id, boolean isStarred) {
        if (id == null) return null;
        String key = key(kind, id);
        Record record = new Record(key, isStarred, records.get(key));
        records.put(key, record);
        changed();
        return record;
    }

    public static synchronized boolean resolve(Kind kind, String id, boolean serverSaysStarred) {
        Record live = id != null ? surviving(records.get(key(kind, id))) : null;
        return live != null ? live.starred : serverSaysStarred;
    }

    /** For long-lived media objects whose embedded rating cannot refresh itself. */
    public static synchronized boolean resolveStale(Kind kind, String id, boolean fallback) {
        Record live = id != null ? surviving(records.get(key(kind, id))) : null;
        if (live != null) return live.starred;
        Boolean saved = id != null ? staleValues.get(key(kind, id)) : null;
        return saved != null ? saved : fallback;
    }

    public static synchronized boolean isCurrent(Record record) {
        return record != null && surviving(records.get(record.key)) == record;
    }

    /** True even after withdrawal, only while no later tap replaced this record. */
    public static synchronized boolean isLatest(Record record) {
        return record != null && records.get(record.key) == record;
    }

    public static synchronized void accept(Record record) {
        if (record == null) return;
        record.accepted = true;
        record.struck = false;
        changed();
    }

    public static synchronized void strike(Record record) {
        if (record == null) return;
        for (Record r = record; r != null; r = r.previous) {
            if (r.struck) continue;
            if (r.accepted || r.starred != record.starred) break;
            r.struck = true;
        }
        changed();
    }

    public static synchronized void withdraw(Record record) {
        if (record == null || record.accepted) return;
        record.struck = true;
        changed();
    }

    public static synchronized void supersede(Kind kind, String id, boolean isStarred) {
        if (id == null) return;
        for (Record r = records.get(key(kind, id)); r != null && !r.accepted; r = r.previous) {
            if (r.starred != isStarred) r.struck = true;
        }
        changed();
    }

    public static synchronized void clear() {
        records.clear();
        queued.clear();
        staleValues.clear();
        generation++;
        changed();
    }

    private static void changed() {
        Runnable listener = onChange;
        if (listener != null) listener.run();
        for (Runnable observer : new HashSet<>(listeners)) observer.run();
    }

    private static Record surviving(Record record) {
        while (record != null && record.struck) record = record.previous;
        return record;
    }

    private static String key(Kind kind, String id) {
        return kind.name() + ":" + id;
    }
}
