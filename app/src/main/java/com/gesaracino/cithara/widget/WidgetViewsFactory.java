package com.gesaracino.cithara.widget;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import androidx.annotation.LayoutRes;
import androidx.media3.common.Player;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.util.AppLocale;

public final class WidgetViewsFactory {

    static final int PROGRESS_MAX = 1000;
    private static final float ALBUM_ART_CORNER_RADIUS_DP = 6f;

    private WidgetViewsFactory() {
    }

    public static RemoteViews buildCompact(Context ctx) {
        return build(ctx, R.layout.widget_layout_compact, false, false);
    }

    public static RemoteViews buildMedium(Context ctx) {
        return build(ctx, R.layout.widget_layout_medium, false, false);
    }

    public static RemoteViews buildLarge(Context ctx) {
        return build(ctx, R.layout.widget_layout_large_short, true, true);
    }

    public static RemoteViews buildExpanded(Context ctx) {
        return build(ctx, R.layout.widget_layout_large, true, true);
    }

    private static RemoteViews build(Context ctx,
                                     int layoutRes,
                                     boolean showAlbum,
                                     boolean showSecondaryControls) {
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), layoutRes);
        // Texts come from the chosen language: the application context ignores it on Android 7-12.
        Context text = AppLocale.INSTANCE.localized(ctx);
        rv.setTextViewText(R.id.title, text.getString(R.string.widget_not_playing));
        rv.setTextViewText(R.id.subtitle, text.getString(R.string.widget_placeholder_subtitle));
        rv.setTextViewText(R.id.album, "");
        rv.setViewVisibility(R.id.album, showAlbum ? View.INVISIBLE : View.GONE);
        rv.setTextViewText(R.id.time_elapsed, text.getString(R.string.widget_time_elapsed_placeholder));
        rv.setTextViewText(R.id.time_total, text.getString(R.string.widget_time_duration_placeholder));
        rv.setProgressBar(R.id.progress, PROGRESS_MAX, 0, false);
        rv.setImageViewResource(R.id.btn_play_pause, R.drawable.ic_play);
        rv.setImageViewResource(R.id.album_art, R.drawable.ic_toolbar_tempo);
        applySecondaryControlsDefaults(ctx, rv, showSecondaryControls);
        applyContentDescriptions(ctx, rv);
        return rv;
    }

    // The layouts' own contentDescription attributes are resolved by the launcher in the system
    // language; setting them here gives the chosen one (Android 7-12 ignore it for the application).
    private static void applyContentDescriptions(Context ctx, RemoteViews rv) {
        Context text = AppLocale.INSTANCE.localized(ctx);
        rv.setContentDescription(R.id.album_art, text.getString(R.string.widget_content_desc_album_art));
        rv.setContentDescription(R.id.btn_prev, text.getString(R.string.widget_content_desc_prev));
        rv.setContentDescription(R.id.btn_play_pause, text.getString(R.string.widget_content_desc_play_pause));
        rv.setContentDescription(R.id.btn_next, text.getString(R.string.widget_content_desc_next));
        rv.setContentDescription(R.id.btn_shuffle, text.getString(R.string.widget_content_desc_shuffle));
        rv.setContentDescription(R.id.btn_repeat, text.getString(R.string.widget_content_desc_repeat));
    }

    private static void applySecondaryControlsDefaults(Context ctx,
                                                       RemoteViews rv,
                                                       boolean show) {
        int visibility = show ? View.VISIBLE : View.GONE;
        rv.setViewVisibility(R.id.controls_secondary, visibility);
        rv.setViewVisibility(R.id.btn_shuffle, visibility);
        rv.setViewVisibility(R.id.btn_repeat, visibility);
        if (show) {
            rv.setImageViewResource(R.id.btn_shuffle, R.drawable.ic_shuffle);
            rv.setImageViewResource(R.id.btn_repeat, R.drawable.ic_repeat);
            WidgetToggleStyle.apply(ctx, rv, R.id.btn_shuffle, false);
            WidgetToggleStyle.apply(ctx, rv, R.id.btn_repeat, false);
        }
    }

    public static RemoteViews populateCompact(Context ctx,
                                              String title,
                                              String subtitle,
                                              String album,
                                              Bitmap art,
                                              boolean playing,
                                              String elapsedText,
                                              String totalText,
                                              int progress,
                                              boolean shuffleEnabled,
                                              int repeatMode) {
        return populateWithLayout(ctx, title, subtitle, album, art, playing, elapsedText, totalText,
                progress, R.layout.widget_layout_compact, false, false, shuffleEnabled, repeatMode);
    }

    public static RemoteViews populateMedium(Context ctx,
                                             String title,
                                             String subtitle,
                                             String album,
                                             Bitmap art,
                                             boolean playing,
                                             String elapsedText,
                                             String totalText,
                                             int progress,
                                             boolean shuffleEnabled,
                                             int repeatMode) {
        return populateWithLayout(ctx, title, subtitle, album, art, playing, elapsedText, totalText,
                progress, R.layout.widget_layout_medium, true, true, shuffleEnabled, repeatMode);
    }

    public static RemoteViews populateLarge(Context ctx,
                                            String title,
                                            String subtitle,
                                            String album,
                                            Bitmap art,
                                            boolean playing,
                                            String elapsedText,
                                            String totalText,
                                            int progress,
                                            boolean shuffleEnabled,
                                            int repeatMode) {
        return populateWithLayout(ctx, title, subtitle, album, art, playing, elapsedText, totalText,
                progress, R.layout.widget_layout_large_short, true, true, shuffleEnabled, repeatMode);
    }

    public static RemoteViews populateExpanded(Context ctx,
                                               String title,
                                               String subtitle,
                                               String album,
                                               Bitmap art,
                                               boolean playing,
                                               String elapsedText,
                                               String totalText,
                                               int progress,
                                               boolean shuffleEnabled,
                                               int repeatMode) {
        return populateWithLayout(ctx, title, subtitle, album, art, playing, elapsedText, totalText,
                progress, R.layout.widget_layout_large, true, true, shuffleEnabled, repeatMode);
    }

    private static RemoteViews populateWithLayout(Context ctx,
                                                  String title,
                                                  String subtitle,
                                                  String album,
                                                  Bitmap art,
                                                  boolean playing,
                                                  String elapsedText,
                                                  String totalText,
                                                  int progress,
                                                  int layoutRes,
                                                  boolean showAlbum,
                                                  boolean showSecondaryControls,
                                                  boolean shuffleEnabled,
                                                  int repeatMode) {
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), layoutRes);
        rv.setTextViewText(R.id.title, title);
        rv.setTextViewText(R.id.subtitle, subtitle);

        if (showAlbum && !TextUtils.isEmpty(album)) {
            rv.setTextViewText(R.id.album, album);
            rv.setViewVisibility(R.id.album, View.VISIBLE);
        } else {
            rv.setTextViewText(R.id.album, "");
            rv.setViewVisibility(R.id.album, View.GONE);
        }

        if (art != null) {
            Bitmap rounded = maybeRoundBitmap(ctx, art);
            rv.setImageViewBitmap(R.id.album_art, rounded != null ? rounded : art);
        } else {
            rv.setImageViewResource(R.id.album_art, R.drawable.ic_toolbar_tempo);
        }

        rv.setImageViewResource(R.id.btn_play_pause,
                playing ? R.drawable.ic_pause : R.drawable.ic_play);

        applyTiming(ctx, rv, elapsedText, totalText, progress);

        applySecondaryControls(ctx, rv, showSecondaryControls, shuffleEnabled, repeatMode);
        applyContentDescriptions(ctx, rv);

        return rv;
    }

    /**
     * Only the elapsed time, the total time and the progress of the given layout, for the
     * per-second tick. It makes exactly the calls of the full widget, so on the system's cached
     * copy they replace the cached actions; everything else (title, cover, buttons) stays.
     * Never send it to a widget that was not drawn in full with the same layout.
     */
    public static RemoteViews progressOnly(Context ctx,
                                           @LayoutRes int layoutRes,
                                           String elapsedText,
                                           String totalText,
                                           int progress) {
        RemoteViews rv = new RemoteViews(ctx.getPackageName(), layoutRes);
        applyTiming(ctx, rv, elapsedText, totalText, progress);
        return rv;
    }

    private static void applyTiming(Context ctx,
                                    RemoteViews rv,
                                    String elapsedText,
                                    String totalText,
                                    int progress) {
        String elapsed = !TextUtils.isEmpty(elapsedText)
                ? elapsedText
                : AppLocale.INSTANCE.localized(ctx).getString(R.string.widget_time_elapsed_placeholder);
        String total = !TextUtils.isEmpty(totalText)
                ? totalText
                : AppLocale.INSTANCE.localized(ctx).getString(R.string.widget_time_duration_placeholder);

        int safeProgress = progress;
        if (safeProgress < 0) safeProgress = 0;
        if (safeProgress > PROGRESS_MAX) safeProgress = PROGRESS_MAX;

        rv.setTextViewText(R.id.time_elapsed, elapsed);
        rv.setTextViewText(R.id.time_total, total);
        rv.setProgressBar(R.id.progress, PROGRESS_MAX, safeProgress, false);
    }

    private static Bitmap maybeRoundBitmap(Context ctx, Bitmap source) {
        if (source == null || source.isRecycled()) {
            return null;
        }

        try {
            int width = source.getWidth();
            int height = source.getHeight();
            if (width <= 0 || height <= 0) {
                return null;
            }

            Bitmap output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(output);

            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setShader(new BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));

            float radiusPx = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP,
                    ALBUM_ART_CORNER_RADIUS_DP,
                    ctx.getResources().getDisplayMetrics());
            float maxRadius = Math.min(width, height) / 2f;
            float safeRadius = Math.min(radiusPx, maxRadius);

            canvas.drawRoundRect(new RectF(0f, 0f, width, height), safeRadius, safeRadius, paint);
            return output;
        } catch (RuntimeException | OutOfMemoryError e) {
            android.util.Log.w("TempoWidget", "Failed to round album art", e);
            return null;
        }
    }

    private static void applySecondaryControls(Context ctx,
                                               RemoteViews rv,
                                               boolean show,
                                               boolean shuffleEnabled,
                                               int repeatMode) {
        if (!show) {
            rv.setViewVisibility(R.id.controls_secondary, View.GONE);
            rv.setViewVisibility(R.id.btn_shuffle, View.GONE);
            rv.setViewVisibility(R.id.btn_repeat, View.GONE);
            return;
        }

        rv.setViewVisibility(R.id.controls_secondary, View.VISIBLE);
        rv.setViewVisibility(R.id.btn_shuffle, View.VISIBLE);
        rv.setViewVisibility(R.id.btn_repeat, View.VISIBLE);
        rv.setImageViewResource(R.id.btn_shuffle, R.drawable.ic_shuffle);
        rv.setImageViewResource(R.id.btn_repeat,
                repeatMode == Player.REPEAT_MODE_ONE ? R.drawable.ic_repeat_one : R.drawable.ic_repeat);
        // On is a filled pill behind the icon, not only a different tint.
        WidgetToggleStyle.apply(ctx, rv, R.id.btn_shuffle, shuffleEnabled);
        WidgetToggleStyle.apply(ctx, rv, R.id.btn_repeat, repeatMode != Player.REPEAT_MODE_OFF);
    }
}
