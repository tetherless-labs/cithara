package com.gesaracino.cithara.util;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;

import com.gesaracino.cithara.R;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The shortcuts a launcher shows when the app icon is long-pressed.
 *
 * To add one, write a method that builds its {@link ShortcutInfoCompat} and add it to the list in
 * {@link #build}; the order of that list is the order the launcher shows. Every shortcut needs an
 * id of its own that stays the same between versions, because a shortcut the user put on the home
 * screen is found again by its id.
 */
public final class AppShortcuts {
    private static final String TAG = "AppShortcuts";

    /**
     * Ids of shortcuts the app no longer offers. A user may have put one on the home screen: it is
     * disabled, and the launcher shows the message when it is tapped. Never reuse one of these ids.
     */
    @VisibleForTesting
    static final List<String> RETIRED_IDS = Collections.singletonList("login_activity_shortcut");

    private static final ExecutorService executor = Executors.newSingleThreadExecutor();

    private AppShortcuts() {
    }

    /**
     * Hands the launcher the current list. It runs on one background thread for every publish, so
     * two publishes never race and the last one wins.
     */
    public static void publish(@NonNull Context context) {
        Context appContext = context.getApplicationContext();
        executor.execute(() -> {
            try {
                ShortcutManagerCompat.setDynamicShortcuts(appContext, build(appContext));
                ShortcutManagerCompat.disableShortcuts(appContext, RETIRED_IDS,
                        appContext.getString(R.string.shortcut_introduction_removed));
            } catch (Exception e) {
                Log.w(TAG, "Could not publish the shortcuts", e);
            }
        });
    }

    /** The shortcuts to show now. None for the moment: the introduction they once opened is gone. */
    @VisibleForTesting
    @NonNull
    static List<ShortcutInfoCompat> build(@NonNull Context context) {
        return new ArrayList<>();
    }
}
