package com.gesaracino.cithara.navigation;

import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.Nullable;

import com.google.android.material.appbar.AppBarLayout;

/**
 * What tapping the tab that is already selected does: from a screen deeper than the tab's first
 * screen it goes back to the first screen, and on the first screen it scrolls to the top.
 */
public final class TabReselect {
    public enum Action {
        POP_TO_TAB_ROOT,
        SCROLL_TO_TOP
    }

    private TabReselect() {
    }

    public static Action decide(int currentDestinationId, int tabDestinationId) {
        return currentDestinationId == tabDestinationId ? Action.SCROLL_TO_TOP : Action.POP_TO_TAB_ROOT;
    }

    /** Shows the toolbar again when scrolling down had hidden it, so the top of the screen is the top. */
    public static void expandAppBar(@Nullable View root) {
        AppBarLayout appBar = findAppBar(root);
        if (appBar != null) appBar.setExpanded(true, true);
    }

    @Nullable
    private static AppBarLayout findAppBar(@Nullable View view) {
        if (view instanceof AppBarLayout) return (AppBarLayout) view;
        if (!(view instanceof ViewGroup)) return null;

        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            AppBarLayout found = findAppBar(group.getChildAt(i));
            if (found != null) return found;
        }
        return null;
    }
}
