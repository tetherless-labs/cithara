package com.gesaracino.cithara.navigation;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.OneShotPreDrawListener;
import androidx.fragment.app.FragmentManager;

import com.gesaracino.cithara.ui.fragment.PlayerBottomSheetFragment;
import com.gesaracino.cithara.viewmodel.MainViewModel;
import com.google.android.material.bottomsheet.BottomSheetBehavior;

public class BottomSheetHelper {

    BottomSheetBehavior<View> bottomSheetBehavior;
    View bottomSheetView;
    FragmentManager fragmentManager; // Of the entire activity
    PlayerBottomSheetFragment playerBottomSheetFragment;
    // Tracks whether an expansion is being driven programmatically (e.g. from notification intent),
    // preventing premature collapse from async initialization timers until user explicitly collapses.
    private boolean isTargetExpanded = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable pendingStateRunnable;

    public void setState(int state) {
        if (state == BottomSheetBehavior.STATE_EXPANDED) {
            expand();
            return;
        } else if (state == BottomSheetBehavior.STATE_COLLAPSED || state == BottomSheetBehavior.STATE_HIDDEN) {
            isTargetExpanded = false;
        }
        bottomSheetBehavior.setState(state);
    }

    public void expand() {
        isTargetExpanded = true;
        if (pendingStateRunnable != null) {
            handler.removeCallbacks(pendingStateRunnable);
            pendingStateRunnable = null;
        }
        animate(1.0f);
        bottomSheetBehavior.setState(BottomSheetBehavior.STATE_EXPANDED);
    }

    /** Key of the saved instance state that says the full player was open when the activity was destroyed. */
    public static final String STATE_PLAYER_EXPANDED = "player_sheet_expanded";

    /**
     * Whether the full player is open, for {@link #saveState(Bundle)}. A sheet that is settling
     * counts only while it is heading for expanded (the flag), so a collapse in flight is not kept.
     */
    public boolean isOpenForSave() {
        int state = bottomSheetBehavior.getState();
        return state == BottomSheetBehavior.STATE_EXPANDED
                || (state == BottomSheetBehavior.STATE_SETTLING && isTargetExpanded);
    }

    /** Remembers whether the player is open, to put it back after a rotation, a dark mode or a font size change. */
    public void saveState(@NonNull Bundle outState) {
        outState.putBoolean(STATE_PLAYER_EXPANDED, isOpenForSave());
    }

    /** True if {@code savedState} was saved with the full player open. A collapsed or hidden player stays so. */
    public static boolean wasExpanded(@Nullable Bundle savedState) {
        return savedState != null && savedState.getBoolean(STATE_PLAYER_EXPANDED, false);
    }

    /**
     * Opens the player again in the sheet of a recreated activity. Called before the sheet is laid
     * out, the behavior only records the state, so the sheet appears open on its first frame, without
     * moving; the flag keeps {@link #checkAfterStateChanged} from collapsing it to the mini player.
     */
    public void restoreExpanded() {
        isTargetExpanded = true;
        if (pendingStateRunnable != null) {
            handler.removeCallbacks(pendingStateRunnable);
            pendingStateRunnable = null;
        }
        bottomSheetBehavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        // The behavior reports nothing for a state it was given before its first layout. So once the
        // sheet is laid out, and before its first frame, the callbacks are told the state it really
        // has: whatever the screen does around the sheet follows the sheet, never what was asked of it.
        OneShotPreDrawListener.add(bottomSheetView, this::reportActualState);
    }

    private void reportActualState() {
        int actual = bottomSheetBehavior.getState();
        if (actual != BottomSheetBehavior.STATE_EXPANDED && actual != BottomSheetBehavior.STATE_SETTLING) {
            // Something else moved the sheet in the meantime: the player is not open, do not claim it is.
            isTargetExpanded = false;
        }
        if (actual == BottomSheetBehavior.STATE_EXPANDED || actual == BottomSheetBehavior.STATE_COLLAPSED) {
            for (BottomSheetBehavior.BottomSheetCallback callback : new ArrayList<>(addedCallbacks)) {
                callback.onStateChanged(bottomSheetView, actual);
            }
        }
    }

    public boolean isExpanded() {
        return isTargetExpanded
                || bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED
                || bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_SETTLING;
    }

    public BottomSheetHelper(@NonNull BottomSheetBehavior<View> bottomSheetBehavior,
                             @NonNull View bottomSheetView,
                             @NonNull FragmentManager fragmentManager) {
        this.bottomSheetBehavior = bottomSheetBehavior;
        this.bottomSheetView = bottomSheetView;
        this.fragmentManager = fragmentManager;
        this.playerBottomSheetFragment = new PlayerBottomSheetFragment();
        this.bottomSheetBehavior.addBottomSheetCallback(targetExpandedCallback);
    }

    private final BottomSheetBehavior.BottomSheetCallback targetExpandedCallback =
            new BottomSheetBehavior.BottomSheetCallback() {
                @Override
                public void onStateChanged(@NonNull View bottomSheet, int newState) {
                    if (newState == BottomSheetBehavior.STATE_COLLAPSED || newState == BottomSheetBehavior.STATE_HIDDEN) {
                        isTargetExpanded = false;
                    }
                }

                @Override
                public void onSlide(@NonNull View bottomSheet, float slideOffset) {}
            };

    private final List<BottomSheetBehavior.BottomSheetCallback> addedCallbacks = new ArrayList<>();

    public void addCallback(BottomSheetBehavior.BottomSheetCallback callback) {
        addedCallbacks.add(callback);
        bottomSheetBehavior.addBottomSheetCallback(callback);
    }

    /**
     * Detaches everything this helper registered on the behavior and cancels its pending
     * delayed state changes. The behavior can outlive the activity that owns it while a
     * settling animation finishes, and must not call back into a destroyed activity.
     */
    public void release() {
        bottomSheetBehavior.removeBottomSheetCallback(targetExpandedCallback);
        for (BottomSheetBehavior.BottomSheetCallback callback : addedCallbacks) {
            bottomSheetBehavior.removeBottomSheetCallback(callback);
        }
        addedCallbacks.clear();
        if (pendingStateRunnable != null) {
            handler.removeCallbacks(pendingStateRunnable);
            pendingStateRunnable = null;
        }
    }

    public void setStateInPeek(boolean isVisible) {
        if (isVisible || com.gesaracino.cithara.lan.LanRemoteSession.isActive()) {
            bottomSheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
        } else {
            bottomSheetBehavior.setState(BottomSheetBehavior.STATE_HIDDEN);
        }
    }

    public void setVisibility(boolean visibility) {
        if (visibility) {
            bottomSheetView.setVisibility(View.VISIBLE);
        } else {
            bottomSheetView.setVisibility(View.GONE);
        }
    }

    public void replaceFragment(int playerBottomSheet) {
        fragmentManager
                .beginTransaction()
                .replace(
                        playerBottomSheet,
                        playerBottomSheetFragment,
                        "PlayerBottomSheet")
                .commit();
    }

    public void checkAfterStateChanged(MainViewModel mainViewModel) {
        checkAfterStateChanged(mainViewModel, () -> false);
    }

    public void checkAfterStateChanged(MainViewModel mainViewModel, java.util.function.BooleanSupplier conflictEntry) {
        if (isExpanded()) return;
        if (pendingStateRunnable != null) {
            handler.removeCallbacks(pendingStateRunnable);
        }
        pendingStateRunnable = () -> {
            pendingStateRunnable = null;
            setStateInPeek(mainViewModel.isQueueLoaded() || conflictEntry.getAsBoolean());
        };
        handler.postDelayed(pendingStateRunnable, 100);
    }

    public void collapseDelayed() {
        if (pendingStateRunnable != null) {
            handler.removeCallbacks(pendingStateRunnable);
        }
        pendingStateRunnable = () -> {
            pendingStateRunnable = null;
            bottomSheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
        };
        handler.postDelayed(pendingStateRunnable, 100);
    }

    public void setDraggable(Boolean isDraggable) {
        bottomSheetBehavior.setDraggable((isDraggable));
    }

    public int getState() {
        return bottomSheetBehavior.getState();
    }

    public void animate(float slideOffset) {
        if (playerBottomSheetFragment != null) {
            View playerHeader = playerBottomSheetFragment.getPlayerHeader();
            if (playerHeader != null) {
                float condensedSlideOffset = Math.max(0.0f, Math.min(0.2f, slideOffset - 0.2f)) / 0.2f;
                playerHeader.setAlpha(1 - condensedSlideOffset);
                playerHeader.setVisibility(condensedSlideOffset > 0.99 ? View.GONE : View.VISIBLE);
            }
        }
    }

    public void setPeekHeight(int peekHeight, float displayDensity) {
        setPeekHeight(peekHeight, displayDensity, 0);
    }

    public void setPeekHeight(int peekHeight, float displayDensity, int extraPx) {
        int newPeekPx = (int) (peekHeight * displayDensity) + extraPx;
        bottomSheetBehavior.setGestureInsetBottomIgnored(false);
        bottomSheetBehavior.setPeekHeight(newPeekPx);
    }
}
