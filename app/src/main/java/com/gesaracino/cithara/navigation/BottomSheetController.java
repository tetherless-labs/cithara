package com.gesaracino.cithara.navigation;

import android.os.Bundle;

import androidx.annotation.NonNull;

import com.gesaracino.cithara.viewmodel.MainViewModel;
import com.google.android.material.bottomsheet.BottomSheetBehavior;

public class BottomSheetController {

    BottomSheetHelper helper;

    public BottomSheetController(@NonNull BottomSheetHelper bottomSheetPlayerHelper) {
        this.helper = bottomSheetPlayerHelper;
    }

    public void expand() {
        helper.expand();
    }

    public boolean isExpanded() {
        return helper.isExpanded();
    }

    public void saveState(@NonNull Bundle outState) {
        helper.saveState(outState);
    }

    public void restoreExpanded() {
        helper.restoreExpanded();
    }

    public void hide() {
        helper.setState(BottomSheetBehavior.STATE_HIDDEN);
    }

    public void setStateInPeek(boolean isVisible) {
        helper.setStateInPeek(isVisible);
    }

    public void setVisibility(boolean visibility) {
        helper.setVisibility(visibility);
    }

    public void addCallback(BottomSheetBehavior.BottomSheetCallback callback) {
        helper.addCallback(callback);
    }

    public void release() {
        helper.release();
    }

    public void replaceFragment(int playerBottomSheet) {
        helper.replaceFragment(playerBottomSheet);
    }

    public void checkAfterStateChanged(MainViewModel mainViewModel, java.util.function.BooleanSupplier conflictEntry) {
        helper.checkAfterStateChanged(mainViewModel, conflictEntry);
    }

    public void collapseDelayed() {
        helper.collapseDelayed();
    }

    public void setDraggable(Boolean isDraggable) {
        helper.setDraggable(isDraggable);
    }

    public int getState() {
        return helper.getState();
    }

    public void animate(float slideOffset) {
        helper.animate(slideOffset);
    }

    public void setPeekHeight(int peekHeight, float displayDensity) {
        helper.setPeekHeight(peekHeight, displayDensity);
    }

    /** As above, plus {@code extraPx} pixels, for the system bar the sheet extends under. */
    public void setPeekHeight(int peekHeight, float displayDensity, int extraPx) {
        helper.setPeekHeight(peekHeight, displayDensity, extraPx);
    }
}
