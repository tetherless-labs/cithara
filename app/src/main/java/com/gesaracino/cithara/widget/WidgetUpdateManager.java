package com.gesaracino.cithara.widget;

import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.widget.RemoteViews;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.bumptech.glide.request.target.CustomTarget;
import com.bumptech.glide.request.transition.Transition;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.R;

import androidx.media3.common.C;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.util.AppLocale;
import com.gesaracino.cithara.util.AssetLinkUtil;
import com.gesaracino.cithara.util.MusicUtil;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;

/**
 * Keeps the home screen widgets up to date. Everything here runs on the main thread.
 *
 * <p>A full update (cover, texts, buttons) is sent on every state change, through {@link #pushFull},
 * which also records the layout each widget was drawn with. The per-second clock is a partial
 * update ({@link #tick}) that only changes the times and the progress, and only for a widget this
 * process has drawn in full: a partial update to a widget with nothing cached would become the
 * whole widget, without texts or click intents.
 */
public final class WidgetUpdateManager {

    private static final String TAG = "TempoWidget";
    private static final int WIDGET_SAFE_ART_SIZE = 512;

    /** Told when the first widget is placed or the last one removed. */
    public interface WidgetsListener {
        void onWidgetsChanged(boolean hasWidgets);
    }

    /** Where the cover comes from; Glide, except in tests. */
    interface CoverLoader {
        void load(Context ctx, String coverArtId, int size, CustomTarget<Bitmap> target);
    }

    /** Where the widget manager comes from; the system's, except in tests. */
    interface ManagerSource {
        AppWidgetManager get(Context ctx);
    }

    /** The layout each widget was last drawn in full with, by widget id. */
    private static final Map<Integer, Integer> drawnLayouts = new LinkedHashMap<>();
    /** Null until the ids were read once. */
    private static Boolean knownHasWidgets = null;
    private static WidgetsListener widgetsListener = null;
    private static int generation = 0;
    private static ManagerSource managerSource = AppWidgetManager::getInstance;

    private WidgetUpdateManager() {
    }

    /** The service hears here when the first widget is placed or the last one removed. */
    public static void setWidgetsListener(@Nullable WidgetsListener listener) {
        widgetsListener = listener;
    }

    /** Whether any widget is placed: the last answer, read from the system only when not known yet. */
    public static boolean hasWidgets(Context ctx) {
        if (knownHasWidgets == null) {
            refreshPresence(ctx);
        }
        return Boolean.TRUE.equals(knownHasWidgets);
    }

    /**
     * Reads the placed widgets from the system, forgets the ones that are gone and tells the
     * listener when "has widgets" changed.
     */
    public static int[] refreshPresence(Context ctx) {
        Context appCtx = ctx.getApplicationContext();
        return readIds(appCtx, managerSource.get(appCtx));
    }

    private static int[] readIds(Context appCtx, AppWidgetManager mgr) {
        int[] ids = mgr.getAppWidgetIds(new ComponentName(appCtx, WidgetProvider4x1.class));
        if (ids == null) ids = new int[0];
        for (Iterator<Integer> it = drawnLayouts.keySet().iterator(); it.hasNext(); ) {
            int drawn = it.next();
            boolean stillThere = false;
            for (int id : ids) {
                if (id == drawn) {
                    stillThere = true;
                    break;
                }
            }
            if (!stillThere) it.remove();
        }
        boolean had = Boolean.TRUE.equals(knownHasWidgets);
        boolean has = ids.length > 0;
        knownHasWidgets = has;
        if (had != has && widgetsListener != null) {
            widgetsListener.onWidgetsChanged(has);
        }
        return ids;
    }

    /**
     * The one place a widget is drawn in full. Records the layout, which the tick needs to build
     * a partial update the system can merge into this one.
     */
    static void pushFull(AppWidgetManager mgr, int appWidgetId, RemoteViews rv) {
        mgr.updateAppWidget(appWidgetId, rv);
        drawnLayouts.put(appWidgetId, rv.getLayoutId());
    }

    /** The placeholder the provider draws when the system asks, before the real state arrives. */
    static void pushPlaceholder(Context ctx, AppWidgetManager mgr, int appWidgetId) {
        RemoteViews rv = chooseBuild(ctx, appWidgetId);
        WidgetProvider.attachIntents(ctx, rv, appWidgetId, null, null, null);
        pushFull(mgr, appWidgetId, rv);
    }

    public static void updateFromState(Context ctx,
                                       String title,
                                       String artist,
                                       String album,
                                       String coverArtId,
                                       boolean playing,
                                       boolean shuffleEnabled,
                                       int repeatMode,
                                       long positionMs,
                                       long durationMs,
                                       String songLink,
                                       String albumLink,
                                       String artistLink) {
        final Context appCtx = ctx.getApplicationContext();
        // No widget placed: no cover request and no call to the widget service.
        int[] ids = readIds(appCtx, managerSource.get(appCtx));
        if (ids.length == 0) return;

        // Placeholder texts in the chosen language; the application context ignores it on Android 7-12.
        final Context text = AppLocale.INSTANCE.localized(appCtx);
        final String t = TextUtils.isEmpty(title) ? text.getString(R.string.widget_not_playing) : title;
        final String a = TextUtils.isEmpty(artist) ? text.getString(R.string.widget_placeholder_subtitle) : artist;
        final String alb = !TextUtils.isEmpty(album) ? album : "";
        final boolean p = playing;
        final boolean sh = shuffleEnabled;
        final int rep = repeatMode;
        final TimingInfo timing = createTimingInfo(positionMs, durationMs);
        final String songLinkFinal = songLink;
        final String albumLinkFinal = albumLink;
        final String artistLinkFinal = artistLink;
        // A cover that comes back after a newer full update is stale: that update has its own.
        final int mine = ++generation;

        if (!TextUtils.isEmpty(coverArtId)) {
            coverLoader.load(
                    appCtx,
                    coverArtId,
                    WIDGET_SAFE_ART_SIZE,
                    new CustomTarget<Bitmap>(WIDGET_SAFE_ART_SIZE, WIDGET_SAFE_ART_SIZE) {
                        @Override
                        public void onResourceReady(@NonNull Bitmap resource, Transition<? super Bitmap> transition) {
                            if (mine != generation) return;
                            pushToAll(appCtx, t, a, alb, resource, p, timing, sh, rep,
                                    songLinkFinal, albumLinkFinal, artistLinkFinal);
                        }

                        @Override
                        public void onLoadFailed(@Nullable Drawable errorDrawable) {
                            // Data saving mode answers from the cache only, so this is common:
                            // the texts and buttons still show, with the placeholder art.
                            if (mine != generation) return;
                            pushToAll(appCtx, t, a, alb, null, p, timing, sh, rep,
                                    songLinkFinal, albumLinkFinal, artistLinkFinal);
                        }

                        @Override
                        public void onLoadCleared(Drawable placeholder) {
                            if (mine != generation) return;
                            pushToAll(appCtx, t, a, alb, null, p, timing, sh, rep,
                                    songLinkFinal, albumLinkFinal, artistLinkFinal);
                        }
                    }
            );
        } else {
            pushToAll(appCtx, t, a, alb, null, p, timing, sh, rep,
                    songLinkFinal, albumLinkFinal, artistLinkFinal);
        }
    }

    private static void pushToAll(Context appCtx,
                                  String title,
                                  String artist,
                                  String album,
                                  @Nullable Bitmap art,
                                  boolean playing,
                                  TimingInfo timing,
                                  boolean shuffleEnabled,
                                  int repeatMode,
                                  String songLink,
                                  String albumLink,
                                  String artistLink) {
        AppWidgetManager mgr = managerSource.get(appCtx);
        // Read again: widgets may have come or gone while the cover loaded.
        for (int id : readIds(appCtx, mgr)) {
            RemoteViews rv = choosePopulate(appCtx, title, artist, album, art, playing,
                    timing.elapsedText, timing.totalText, timing.progress, shuffleEnabled, repeatMode, id);
            WidgetProvider.attachIntents(appCtx, rv, id, songLink, albumLink, artistLink);
            pushFull(mgr, id, rv);
        }
    }

    /**
     * The per-second clock: a partial update with the times and the progress, only for the widgets
     * this process has drawn in full. No call to the widget service when there are none.
     */
    public static void tick(Context ctx, long positionMs, long durationMs) {
        if (drawnLayouts.isEmpty()) return;
        final Context appCtx = ctx.getApplicationContext();
        final TimingInfo timing = createTimingInfo(positionMs, durationMs);
        AppWidgetManager mgr = managerSource.get(appCtx);
        for (Map.Entry<Integer, Integer> drawn : drawnLayouts.entrySet()) {
            RemoteViews rv = WidgetViewsFactory.progressOnly(appCtx, drawn.getValue(),
                    timing.elapsedText, timing.totalText, timing.progress);
            try {
                mgr.partiallyUpdateAppWidget(drawn.getKey(), rv);
            } catch (RuntimeException e) {
                Log.w(TAG, "Widget tick failed", e);
            }
        }
    }

    public static void refreshFromController(Context ctx) {
        final Context appCtx = ctx.getApplicationContext();
        SessionToken token = new SessionToken(appCtx, new ComponentName(appCtx, MediaService.class));
        ListenableFuture<MediaController> future = new MediaController.Builder(appCtx, token).buildAsync();
        future.addListener(() -> {
            try {
                if (!future.isDone()) return;
                MediaController c = future.get();
                androidx.media3.common.MediaItem mi = c.getCurrentMediaItem();
                String title = null, artist = null, album = null, coverId = null;
                String songLink = null, albumLink = null, artistLink = null;
                if (mi != null && mi.mediaMetadata != null) {
                    if (mi.mediaMetadata.title != null) title = mi.mediaMetadata.title.toString();
                    if (mi.mediaMetadata.artist != null)
                        artist = mi.mediaMetadata.artist.toString();
                    if (mi.mediaMetadata.albumTitle != null)
                        album = mi.mediaMetadata.albumTitle.toString();
                    if (mi.mediaMetadata.extras != null) {
                        Bundle extras = mi.mediaMetadata.extras;
                        if (title == null) title = mi.mediaMetadata.extras.getString("title");
                        if (artist == null) artist = mi.mediaMetadata.extras.getString("artist");
                        if (album == null) album = mi.mediaMetadata.extras.getString("album");
                        coverId = extras.getString("coverArtId");

                        songLink = extras.getString("assetLinkSong");
                        if (songLink == null) {
                            songLink = AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_SONG, extras.getString("id"));
                        }

                        albumLink = extras.getString("assetLinkAlbum");
                        if (albumLink == null) {
                            albumLink = AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_ALBUM, extras.getString("albumId"));
                        }

                        artistLink = extras.getString("assetLinkArtist");
                        if (artistLink == null) {
                            artistLink = AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_ARTIST, extras.getString("artistId"));
                        }
                    }
                }
                long position = c.getCurrentPosition();
                long duration = c.getDuration();
                if (position == C.TIME_UNSET) position = 0;
                if (duration == C.TIME_UNSET) duration = 0;
                updateFromState(appCtx,
                        title != null ? title : AppLocale.INSTANCE.localized(appCtx).getString(R.string.widget_not_playing),
                        artist != null ? artist : AppLocale.INSTANCE.localized(appCtx).getString(R.string.widget_placeholder_subtitle),
                        album,
                        coverId,
                        c.isPlaying(),
                        c.getShuffleModeEnabled(),
                        c.getRepeatMode(),
                        position,
                        duration,
                        songLink,
                        albumLink,
                        artistLink);
                c.release();
            } catch (ExecutionException | InterruptedException ignored) {
            }
        }, MoreExecutors.directExecutor());
    }

    private static TimingInfo createTimingInfo(long positionMs, long durationMs) {
        long safePosition = Math.max(0L, positionMs);
        long safeDuration = durationMs > 0 ? durationMs : 0L;
        if (safeDuration > 0 && safePosition > safeDuration) {
            safePosition = safeDuration;
        }

        String elapsed = (safeDuration > 0 || safePosition > 0)
                ? MusicUtil.getReadableDurationString(safePosition, true)
                : null;
        String total = safeDuration > 0
                ? MusicUtil.getReadableDurationString(safeDuration, true)
                : null;

        int progress = 0;
        if (safeDuration > 0) {
            long scaled = safePosition * WidgetViewsFactory.PROGRESS_MAX;
            long progressLong = scaled / safeDuration;
            if (progressLong < 0) {
                progress = 0;
            } else if (progressLong > WidgetViewsFactory.PROGRESS_MAX) {
                progress = WidgetViewsFactory.PROGRESS_MAX;
            } else {
                progress = (int) progressLong;
            }
        }

        return new TimingInfo(elapsed, total, progress);
    }

    public static RemoteViews chooseBuild(Context ctx, int appWidgetId) {
        LayoutSize size = resolveLayoutSize(ctx, appWidgetId);
        switch (size) {
            case MEDIUM:
                return WidgetViewsFactory.buildMedium(ctx);
            case LARGE:
                return WidgetViewsFactory.buildLarge(ctx);
            case EXPANDED:
                return WidgetViewsFactory.buildExpanded(ctx);
            case COMPACT:
            default:
                return WidgetViewsFactory.buildCompact(ctx);
        }
    }

    private static RemoteViews choosePopulate(Context ctx,
                                              String title,
                                              String artist,
                                              String album,
                                              Bitmap art,
                                              boolean playing,
                                              String elapsedText,
                                              String totalText,
                                              int progress,
                                              boolean shuffleEnabled,
                                              int repeatMode,
                                              int appWidgetId) {
        LayoutSize size = resolveLayoutSize(ctx, appWidgetId);
        switch (size) {
            case MEDIUM:
                return WidgetViewsFactory.populateMedium(ctx, title, artist, album, art, playing,
                        elapsedText, totalText, progress, shuffleEnabled, repeatMode);
            case LARGE:
                return WidgetViewsFactory.populateLarge(ctx, title, artist, album, art, playing,
                        elapsedText, totalText, progress, shuffleEnabled, repeatMode);
            case EXPANDED:
                return WidgetViewsFactory.populateExpanded(ctx, title, artist, album, art, playing,
                        elapsedText, totalText, progress, shuffleEnabled, repeatMode);
            case COMPACT:
            default:
                return WidgetViewsFactory.populateCompact(ctx, title, artist, album, art, playing,
                        elapsedText, totalText, progress, shuffleEnabled, repeatMode);
        }
    }

    private static LayoutSize resolveLayoutSize(Context ctx, int appWidgetId) {
        AppWidgetManager mgr = managerSource.get(ctx);
        android.os.Bundle opts = mgr.getAppWidgetOptions(appWidgetId);
        int minH = opts != null ? opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) : 0;
        int expandedThreshold = ctx.getResources().getInteger(R.integer.widget_expanded_min_height_dp);
        int largeThreshold = ctx.getResources().getInteger(R.integer.widget_large_min_height_dp);
        int mediumThreshold = ctx.getResources().getInteger(R.integer.widget_medium_min_height_dp);
        if (minH >= expandedThreshold) return LayoutSize.EXPANDED;
        if (minH >= largeThreshold) return LayoutSize.LARGE;
        if (minH >= mediumThreshold) return LayoutSize.MEDIUM;
        return LayoutSize.COMPACT;
    }

    private enum LayoutSize {
        COMPACT,
        MEDIUM,
        LARGE,
        EXPANDED
    }

    private static final class TimingInfo {
        final String elapsedText;
        final String totalText;
        final int progress;

        TimingInfo(String elapsedText, String totalText, int progress) {
            this.elapsedText = elapsedText;
            this.totalText = totalText;
            this.progress = progress;
        }
    }

    private static CoverLoader coverLoader = WidgetUpdateManager::loadFromGlide;

    private static void loadFromGlide(Context c, String coverArtId, int size, CustomTarget<Bitmap> target) {
        CustomGlideRequest.loadAlbumArtBitmap(c, coverArtId, size, target);
    }

    @VisibleForTesting
    static void setCoverLoaderForTest(CoverLoader loader) {
        coverLoader = loader;
    }

    @VisibleForTesting
    static void setManagerSourceForTest(ManagerSource source) {
        managerSource = source;
    }

    /** Forgets everything this process knew, and puts the real Glide loader and widget manager back. */
    @VisibleForTesting
    static void resetForTest() {
        drawnLayouts.clear();
        knownHasWidgets = null;
        widgetsListener = null;
        generation = 0;
        managerSource = AppWidgetManager::getInstance;
        coverLoader = WidgetUpdateManager::loadFromGlide;
    }

}
