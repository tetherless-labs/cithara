package com.gesaracino.cithara.service;

import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;

import com.gesaracino.cithara.library.server.SignedInAccount;
import com.gesaracino.cithara.util.Constants;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * The queue as it was just before the user started something that replaces it: its songs, the one
 * that was current, where it was in it and whether it was playing. It is what "Undo" puts back.
 * Only queues of songs are kept: a radio station or a podcast episode is not a queue to go back to.
 */
public final class QueueSnapshot {
    @NonNull
    public final List<MediaItem> items;
    public final int index;
    public final long positionMs;
    public final boolean playWhenReady;
    /** The account in use when the queue was kept. */
    @Nullable
    final SignedInAccount account = SignedInAccount.Companion.current();

    QueueSnapshot(@NonNull List<MediaItem> items, int index, long positionMs, boolean playWhenReady) {
        this.items = Collections.unmodifiableList(items);
        this.index = index;
        this.positionMs = positionMs;
        this.playWhenReady = playWhenReady;
    }

    /**
     * The snapshot to take before {@code incoming} replaces what {@code player} holds, or null when
     * there is nothing to give back: the queue is empty, it is the same songs in the same order
     * (starting an album that is already the queue), or it is not a queue of songs.
     */
    @Nullable
    public static QueueSnapshot captureBeforeReplacing(@NonNull Player player, @NonNull List<MediaItem> incoming) {
        int count = player.getMediaItemCount();
        if (count == 0) return null;

        List<MediaItem> current = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            MediaItem item = player.getMediaItemAt(i);
            if (!isSong(item)) return null;
            current.add(item);
        }
        if (sameSongs(current, incoming)) return null;

        int index = player.getCurrentMediaItemIndex();
        if (index == C.INDEX_UNSET || index < 0 || index >= count) index = 0;
        long position = Math.max(0L, player.getCurrentPosition());
        return new QueueSnapshot(current, index, position, player.getPlayWhenReady());
    }

    /**
     * What a replacement of the queue is announced as. {@link #NONE}: nothing (the queue was empty, or
     * the new one is the same items). {@link #plain}: the queue was replaced but there is nothing to go
     * back to, because it held a radio station or a podcast episode. {@link #withUndo}: a queue of songs
     * was replaced, and {@link #undo} is what "Undo" puts back.
     */
    public static final class Replacement {
        public static final Replacement NONE = new Replacement(false, null);
        private static final Replacement PLAIN = new Replacement(true, null);

        private final boolean announced;
        @Nullable
        private final QueueSnapshot undo;

        private Replacement(boolean announced, @Nullable QueueSnapshot undo) {
            this.announced = announced;
            this.undo = undo;
        }

        @NonNull
        public static Replacement plain() {
            return PLAIN;
        }

        @NonNull
        public static Replacement withUndo(@NonNull QueueSnapshot undo) {
            return new Replacement(true, undo);
        }

        /** Whether the user is told the queue was replaced. */
        public boolean isAnnounced() {
            return announced;
        }

        /** The queue to put back, or null when there is nothing to undo. */
        @Nullable
        public QueueSnapshot getUndo() {
            return undo;
        }
    }

    /**
     * How the replacement of what {@code player} holds by {@code incoming} is announced, decided before
     * the queue changes. A queue of songs that is not empty and differs from the new one: "Queue
     * replaced" with Undo. A queue that holds a radio station or a podcast episode and differs from the
     * new one: "Queue replaced" without Undo. An empty queue, or the same items in the same order
     * (tapping the station that is already playing): nothing.
     */
    @NonNull
    public static Replacement decideReplacement(@NonNull Player player, @NonNull List<MediaItem> incoming) {
        int count = player.getMediaItemCount();
        if (count == 0) return Replacement.NONE;

        QueueSnapshot snapshot = captureBeforeReplacing(player, incoming);
        if (snapshot != null) return Replacement.withUndo(snapshot);

        // No snapshot: the same songs, or something that is not a queue of songs.
        List<MediaItem> current = new ArrayList<>(count);
        boolean onlySongs = true;
        for (int i = 0; i < count; i++) {
            MediaItem item = player.getMediaItemAt(i);
            if (!isSong(item)) onlySongs = false;
            current.add(item);
        }
        if (onlySongs || sameSongs(current, incoming)) return Replacement.NONE;
        return Replacement.plain();
    }

    /** The same songs, in the same order. */
    static boolean sameSongs(@NonNull List<MediaItem> a, @NonNull List<MediaItem> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!Objects.equals(a.get(i).mediaId, b.get(i).mediaId)) return false;
        }
        return true;
    }

    private static boolean isSong(@NonNull MediaItem item) {
        Bundle extras = item.mediaMetadata.extras;
        return extras == null || Constants.MEDIA_TYPE_MUSIC.equals(extras.getString("type", Constants.MEDIA_TYPE_MUSIC));
    }
}
