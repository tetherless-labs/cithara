package com.gesaracino.cithara.navigation;

import android.content.Context;
import android.os.Parcelable;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.coordinatorlayout.widget.CoordinatorLayout;

import com.google.android.material.bottomsheet.BottomSheetBehavior;

/**
 * Behavior of the player bottom sheet (mini player and full player).
 * <p>
 * A downward swipe on the mini player used to hide the sheet, and hiding it stops playback and
 * deletes the queue. The user must not be able to reach {@link #STATE_HIDDEN} by dragging, flinging
 * or the TalkBack dismiss action. Material blocks all three when the sheet is not hideable, so the
 * sheet is non-hideable ({@code behavior_hideable="false"} in the layouts) and is made hideable
 * only while it is hidden: {@link #setState(int)} with {@link #STATE_HIDDEN} turns hideable on
 * first, and any other state turns it off again once the sheet is out of the hidden state.
 * This uses only public Material API. Dragging the expanded player down still collapses it to the
 * mini player.
 */
public class PlayerSheetBehavior<V extends View> extends BottomSheetBehavior<V> {

    private final BottomSheetCallback hideableSync = new BottomSheetCallback() {
        @Override
        public void onStateChanged(@NonNull View bottomSheet, int newState) {
            syncHideable();
        }

        @Override
        public void onSlide(@NonNull View bottomSheet, float slideOffset) {}
    };

    public PlayerSheetBehavior() {
        super();
        addBottomSheetCallback(hideableSync);
    }

    public PlayerSheetBehavior(@NonNull Context context, @NonNull AttributeSet attrs) {
        super(context, attrs);
        addBottomSheetCallback(hideableSync);
    }

    @Override
    public void setState(int state) {
        if (state == STATE_HIDDEN) {
            setHideable(true);
            super.setState(state);
        } else {
            super.setState(state);
            syncHideable();
        }
    }

    /**
     * The saved state is not guaranteed to carry the hideable flag, and a hidden sheet that is not
     * hideable is laid out on screen instead of below it.
     */
    @Override
    public void onRestoreInstanceState(@NonNull CoordinatorLayout parent, @NonNull V child, @NonNull Parcelable state) {
        super.onRestoreInstanceState(parent, child, state);
        if (getState() == STATE_HIDDEN) {
            setHideable(true);
        }
    }

    /**
     * Turns hideable off once the sheet rests (or is dragged) outside the hidden state. It is left
     * untouched while settling and while hidden, so a hide animation or a pending layout of a
     * hidden sheet is never disturbed.
     */
    private void syncHideable() {
        int state = getState();
        if (state == STATE_COLLAPSED || state == STATE_EXPANDED
                || state == STATE_HALF_EXPANDED || state == STATE_DRAGGING) {
            setHideable(false);
        }
    }
}
