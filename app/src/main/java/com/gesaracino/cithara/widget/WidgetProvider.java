package com.gesaracino.cithara.widget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.widget.RemoteViews;

import com.gesaracino.cithara.R;

import android.app.TaskStackBuilder;

import com.gesaracino.cithara.ui.activity.MainActivity;

import android.util.Log;

import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.util.Constants;

public class WidgetProvider extends AppWidgetProvider {
    private static final String TAG = "TempoWidget";
    public static final String ACT_PLAY_PAUSE = "tempo.widget.PLAY_PAUSE";
    public static final String ACT_NEXT = "tempo.widget.NEXT";
    public static final String ACT_PREV = "tempo.widget.PREV";
    public static final String ACT_TOGGLE_SHUFFLE = "tempo.widget.SHUFFLE";
    public static final String ACT_CYCLE_REPEAT = "tempo.widget.REPEAT";

    @Override
    public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) {
        WidgetUpdateManager.refreshPresence(ctx);
        for (int id : ids) {
            WidgetUpdateManager.pushPlaceholder(ctx, mgr, id);
        }
    }

    @Override
    public void onDeleted(Context context, int[] appWidgetIds) {
        super.onDeleted(context, appWidgetIds);
        // The last widget going away stops the service's per-second tick at once.
        WidgetUpdateManager.refreshPresence(context);
    }

    @Override
    public void onDisabled(Context context) {
        super.onDisabled(context);
        WidgetUpdateManager.refreshPresence(context);
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        super.onReceive(ctx, intent);
        String a = intent.getAction();
        Log.d(TAG, "onReceive action=" + a);
        if (ACT_PLAY_PAUSE.equals(a) || ACT_NEXT.equals(a) || ACT_PREV.equals(a)
                || ACT_TOGGLE_SHUFFLE.equals(a) || ACT_CYCLE_REPEAT.equals(a)) {
            WidgetActions.dispatchToMediaSession(ctx, a);
        } else if (AppWidgetManager.ACTION_APPWIDGET_UPDATE.equals(a)) {
            WidgetUpdateManager.refreshFromController(ctx);
        }
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager, int appWidgetId, android.os.Bundle newOptions) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions);
        WidgetUpdateManager.refreshPresence(context);
        WidgetUpdateManager.pushPlaceholder(context, appWidgetManager, appWidgetId);
        WidgetUpdateManager.refreshFromController(context);
    }

    public static void attachIntents(Context ctx, RemoteViews rv) {
        attachIntents(ctx, rv, 0, null, null, null);
    }

    public static void attachIntents(Context ctx, RemoteViews rv, int requestCodeBase) {
        attachIntents(ctx, rv, requestCodeBase, null, null, null);
    }

    public static void attachIntents(Context ctx, RemoteViews rv, int requestCodeBase,
                                     String songLink,
                                     String albumLink,
                                     String artistLink) {
        PendingIntent playPause = PendingIntent.getBroadcast(
                ctx,
                requestCodeBase + 0,
                new Intent(ctx, WidgetProvider4x1.class).setAction(ACT_PLAY_PAUSE),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        PendingIntent next = PendingIntent.getBroadcast(
                ctx,
                requestCodeBase + 1,
                new Intent(ctx, WidgetProvider4x1.class).setAction(ACT_NEXT),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        PendingIntent prev = PendingIntent.getBroadcast(
                ctx,
                requestCodeBase + 2,
                new Intent(ctx, WidgetProvider4x1.class).setAction(ACT_PREV),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        PendingIntent shuffle = PendingIntent.getBroadcast(
                ctx,
                requestCodeBase + 3,
                new Intent(ctx, WidgetProvider4x1.class).setAction(ACT_TOGGLE_SHUFFLE),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        PendingIntent repeat = PendingIntent.getBroadcast(
                ctx,
                requestCodeBase + 4,
                new Intent(ctx, WidgetProvider4x1.class).setAction(ACT_CYCLE_REPEAT),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );

        rv.setOnClickPendingIntent(R.id.btn_play_pause, playPause);
        rv.setOnClickPendingIntent(R.id.btn_next, next);
        rv.setOnClickPendingIntent(R.id.btn_prev, prev);
        rv.setOnClickPendingIntent(R.id.btn_shuffle, shuffle);
        rv.setOnClickPendingIntent(R.id.btn_repeat, repeat);

        PendingIntent launch = buildMainActivityPendingIntent(ctx, requestCodeBase + 10, null);
        rv.setOnClickPendingIntent(R.id.root, launch);

        PendingIntent artistPending = buildMainActivityPendingIntent(ctx, requestCodeBase + 21, artistLink);
        PendingIntent albumPending = buildMainActivityPendingIntent(ctx, requestCodeBase + 22, albumLink);

        // The widget shows the song that is playing, so its cover and title open the full player
        // (not the song's menu). Without a song there is nothing to open the player on.
        PendingIntent nowPlaying = TextUtils.isEmpty(songLink) ? null : buildNowPlayingPendingIntent(ctx, requestCodeBase + 20);

        PendingIntent fallback = launch;
        rv.setOnClickPendingIntent(R.id.album_art, nowPlaying != null ? nowPlaying : fallback);
        rv.setOnClickPendingIntent(R.id.title, nowPlaying != null ? nowPlaying : fallback);
        rv.setOnClickPendingIntent(R.id.subtitle,
                artistPending != null ? artistPending : (nowPlaying != null ? nowPlaying : fallback));
        rv.setOnClickPendingIntent(R.id.album, albumPending != null ? albumPending : fallback);
    }

    /**
     * The intent the media notification also uses to open the app with the full player expanded
     * ({@code MainActivity} turns {@link Constants#ACTION_OPEN_NOW_PLAYING} into the expanded player).
     */
    @VisibleForTesting
    @OptIn(markerClass = UnstableApi.class)
    static Intent buildNowPlayingIntent(Context ctx) {
        Intent intent = new Intent(ctx, MainActivity.class).setAction(Constants.ACTION_OPEN_NOW_PLAYING);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return intent;
    }

    private static PendingIntent buildNowPlayingPendingIntent(Context ctx, int requestCode) {
        TaskStackBuilder stackBuilder = TaskStackBuilder.create(ctx);
        stackBuilder.addNextIntentWithParentStack(buildNowPlayingIntent(ctx));
        return stackBuilder.getPendingIntent(requestCode, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static PendingIntent buildMainActivityPendingIntent(Context ctx, int requestCode, @Nullable String link) {
        Intent intent;
        if (!TextUtils.isEmpty(link)) {
            intent = new Intent(Intent.ACTION_VIEW, Uri.parse(link), ctx, MainActivity.class);
        } else {
            intent = new Intent(ctx, MainActivity.class);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        TaskStackBuilder stackBuilder = TaskStackBuilder.create(ctx);
        stackBuilder.addNextIntentWithParentStack(intent);
        return stackBuilder.getPendingIntent(requestCode, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
