package com.gesaracino.cithara.repository;

import androidx.annotation.NonNull;

import com.gesaracino.cithara.App;
import com.gesaracino.cithara.database.AppDatabase;
import com.gesaracino.cithara.database.dao.FavoriteDao;
import com.gesaracino.cithara.interfaces.StarCallback;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.favorites.FavoriteSender;
import com.gesaracino.cithara.library.favorites.StarOutcomeCallback;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.model.Favorite;
import com.gesaracino.cithara.subsonic.base.ApiResponse;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome;
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier;
import com.gesaracino.cithara.util.FavoriteRegistry;
import com.gesaracino.cithara.subsonic.models.ResponseStatus;

import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

public class FavoriteRepository implements FavoriteSender {
    private final FavoriteDao favoriteDao = AppDatabase.getInstance().favoriteDao();
    private final Runnable onAccepted;

    /**
     * For the screens. A star or unstar the server accepted refreshes the saved starred data, which
     * Home's starred sections and the starred lists read: until then they would show the starred
     * items of the last fetch, which counts as fresh for an hour.
     */
    public FavoriteRepository() {
        this(FavoriteRepository::refreshSavedStarred);
    }

    /**
     * {@code onAccepted} runs after the server accepted a star or unstar. The outbox passes a no-op: it
     * refreshes the starred data once, after the whole flush.
     */
    public FavoriteRepository(@NonNull Runnable onAccepted) {
        this.onAccepted = onAccepted;
    }

    /** Brings the saved starred data up to date after a change the server accepted. */
    public static void refreshSavedStarred() {
        LibraryGraph.getStarredRepository().refreshAfterFlush();
    }

    // Exactly one of the three ids is set on any call, so the caller's intent is recorded against
    // whichever one that is, under the kind that id belongs to.
    private static FavoriteRegistry.Record remember(String id, String albumId, String artistId, boolean isStarred) {
        FavoriteRegistry.Record song = FavoriteRegistry.set(FavoriteRegistry.Kind.SONG, id, isStarred);
        FavoriteRegistry.Record album = FavoriteRegistry.set(FavoriteRegistry.Kind.ALBUM, albumId, isStarred);
        FavoriteRegistry.Record artist = FavoriteRegistry.set(FavoriteRegistry.Kind.ARTIST, artistId, isStarred);
        return song != null ? song : album != null ? album : artist;
    }

    // A non 2xx lands here too, since a proxy's 401 or 429 is answered by trying again later, not by
    // dropping the decision.
    private static void retryOrWithdraw(FavoriteRegistry.Record record, StarCallback starCallback) {
        if (FavoriteRegistry.isCurrent(record)) starCallback.onError();
        else FavoriteRegistry.withdraw(record);
    }

    // Subsonic reports a refusal as a 200 whose body says failed, so the status line alone cannot
    // tell a stored star from a rejected one.
    private static boolean serverRefused(Response<ApiResponse> response) {
        return response.body() != null
                && response.body().getSubsonicResponse() != null
                && ResponseStatus.FAILED.equals(response.body().getSubsonicResponse().getStatus());
    }

    // Timestamps are the queue table's key, so two rows in one millisecond would silently drop the
    // second.
    private static long lastQueuedAt;

    /**
     * The answer to a star or unstar: accepted ({@code onAccepted} runs, then the callback),
     * refused by the server, or not delivered (retried later or withdrawn). The hook runs only on
     * acceptance.
     */
    static void deliver(Response<ApiResponse> response, FavoriteRegistry.Record record, StarCallback starCallback, Runnable onAccepted) {
        if (starCallback instanceof StarOutcomeCallback) {
            deliverOutcome(ApiOutcomeClassifier.Companion.getDEFAULT().classify(response), record, (StarOutcomeCallback) starCallback, onAccepted);
            return;
        }
        if (response.isSuccessful() && !serverRefused(response)) {
            FavoriteRegistry.accept(record);
            onAccepted.run();
            starCallback.onSuccess();
        } else if (serverRefused(response)) {
            FavoriteRegistry.strike(record);
            starCallback.onRefused();
        } else {
            retryOrWithdraw(record, starCallback);
        }
    }

    /**
     * A request that got no answer. A callback that takes the meaning of the answer
     * ({@link StarOutcomeCallback}, the outbox) is told the outcome; the others retry or withdraw.
     */
    static void deliverFailure(Throwable t, FavoriteRegistry.Record record, StarCallback starCallback, Runnable onAccepted) {
        if (starCallback instanceof StarOutcomeCallback) {
            deliverOutcome(ApiOutcomeClassifier.Companion.getDEFAULT().classify(t), record, (StarOutcomeCallback) starCallback, onAccepted);
        } else {
            retryOrWithdraw(record, starCallback);
        }
    }

    // The outbox decides on the meaning of the answer (SYNC-001, FavoriteOutcomePolicy): accepted
    // and gone (error 70) are final, and anything else leaves the like queued. The callback is
    // always told, also when the decision was superseded meanwhile, so a pass never waits for it.
    private static void deliverOutcome(ApiOutcome outcome, FavoriteRegistry.Record record, StarOutcomeCallback callback, Runnable onAccepted) {
        if (outcome instanceof ApiOutcome.Ok) {
            FavoriteRegistry.accept(record);
            onAccepted.run();
        } else if (outcome instanceof ApiOutcome.NotFound) {
            FavoriteRegistry.strike(record);
        } else if (!FavoriteRegistry.isCurrent(record)) {
            FavoriteRegistry.withdraw(record);
        }
        callback.onOutcome(outcome);
    }

    @Override
    public void star(String id, String albumId, String artistId, StarCallback callback) {
        enqueue(id, albumId, artistId, true, saved -> { if (!saved) callback.onError(); });
    }

    @Override
    public void unstar(String id, String albumId, String artistId, StarCallback callback) {
        enqueue(id, albumId, artistId, false, saved -> { if (!saved) callback.onError(); });
    }

    /** Persist the intent before scheduling delivery; this callback reports local persistence only. */
    public void enqueue(String id, String albumId, String artistId, boolean toStar, java.util.function.Consumer<Boolean> callback) {
        com.gesaracino.cithara.library.favorites.FavoriteIntentBridge.enqueue(id, albumId, artistId, toStar, callback);
    }

    public void enqueueWithStatus(String id, String albumId, String artistId, boolean toStar,
                                  java.util.function.Consumer<com.gesaracino.cithara.library.favorites.FavoriteSaveResult> callback) {
        com.gesaracino.cithara.library.favorites.FavoriteIntentBridge.enqueueWithStatus(id, albumId, artistId, toStar, callback);
    }

    public void starLater(String id, String albumId, String artistId, boolean toStar) {
        enqueue(id, albumId, artistId, toStar, null);
    }

    public void delete(Favorite favorite) {
        DeleteThreadSafe delete = new DeleteThreadSafe(favoriteDao, favorite);
        Thread thread = new Thread(delete);
        thread.start();
    }

    private static class DeleteThreadSafe implements Runnable {
        private final FavoriteDao favoriteDao;
        private final Favorite favorite;

        public DeleteThreadSafe(FavoriteDao favoriteDao, Favorite favorite) {
            this.favoriteDao = favoriteDao;
            this.favorite = favorite;
        }

        @Override
        public void run() {
            favoriteDao.delete(favorite);
        }
    }
}
