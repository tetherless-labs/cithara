package com.gesaracino.cithara.ui.section;

import android.view.View;

import androidx.annotation.NonNull;
import androidx.appcompat.widget.Toolbar;

import java.util.function.Consumer;

/**
 * The name of an album or a playlist is shown once at a time: as the big title under the cover, and in
 * the top bar only after the big title has scrolled under the bar (the usual collapsing behaviour).
 *
 * The page tells it the name ({@link #setName}) and how far its header has scrolled up
 * ({@link #setScrolled}, in pixels); the bar's title is empty until the big title is out of sight.
 */
public final class ScrolledPageTitle {
    private final Toolbar toolbar;
    private final View bigTitle;
    private CharSequence name = "";
    private int scrolled;
    private boolean nameInBar;
    private Consumer<Boolean> onNameInBarChanged;

    public ScrolledPageTitle(@NonNull Toolbar toolbar, @NonNull View bigTitle) {
        this.toolbar = toolbar;
        this.bigTitle = bigTitle;
        // The big title can change height (a longer name, the details opening): look again.
        bigTitle.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (bottom != oldBottom) refresh();
        });
        toolbar.setTitle("");
    }

    /**
     * Told when the name enters the bar (true) and when it leaves it (false). The bar starts without
     * the name, so nothing is reported until the first change. The page uses it to move the
     * connection chip (TopBarStatusChip): this class is the one place that decides it.
     */
    public void setOnNameInBarChanged(Consumer<Boolean> listener) {
        this.onNameInBarChanged = listener;
    }

    public void setName(CharSequence name) {
        this.name = name == null ? "" : name;
        if (nameInBar) toolbar.setTitle(this.name);
        refresh();
    }

    /** How far the header has scrolled up, in pixels (0 at the top of the page). */
    public void setScrolled(int scrolled) {
        this.scrolled = scrolled;
        refresh();
    }

    private void refresh() {
        boolean show = isUnderBar(bigTitle.getBottom(), scrolled, bigTitle.getHeight() > 0);
        if (show == nameInBar) return;
        nameInBar = show;
        toolbar.setTitle(show ? name : "");
        if (onNameInBarChanged != null) onNameInBarChanged.accept(show);
    }

    /**
     * True when the big title, whose bottom edge is {@code titleBottom} px from the top of the header,
     * has scrolled completely above the bar. A title that is not laid out yet is still in view.
     */
    public static boolean isUnderBar(int titleBottom, int scrolled, boolean laidOut) {
        return laidOut && titleBottom - scrolled <= 0;
    }
}
