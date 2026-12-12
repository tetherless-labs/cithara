package com.gesaracino.cithara.navigation;

import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.navigation.NavController;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetBehavior;

public class NavigationController {

    NavigationHelper helper;

    public NavigationController(@NonNull NavigationHelper helper) {
        this.helper = helper;
    }

    public void syncWithBottomSheetBehavior(BottomSheetBehavior<View> bottomSheetBehavior,
                                            NavController navController) {
        helper.syncWithBottomSheetBehavior(bottomSheetBehavior, navController);

    }

    public void setNavbarVisibility(boolean visibility) {
        helper.setBottomNavigationBarVisibility(visibility);
    }

    public void setDrawerLock(boolean visibility) {
        helper.setNavigationDrawerLock(visibility);
    }

    public boolean isNavigationDrawerLocked() {
        return helper.isNavigationDrawerLocked();
    }

    public void toggleDrawerLockOnOrientation(AppCompatActivity activity) {
        helper.toggleNavigationDrawerLockOnOrientationChange(activity);
    }

    public void setSystemBarsVisibility(AppCompatActivity activity, boolean visibility) {
        helper.setSystemBarsVisibility(activity, visibility);
    }

    public void setHamburgerMenuForLandscape(AppCompatActivity activity, MaterialToolbar toolbar) {
        helper.sethamburgerMenuIconOnToolbar(activity, toolbar);
    }

    /** The screen the navigation shows now, or null. */
    @Nullable
    public Fragment getVisibleFragment() {
        return helper.getVisibleFragment();
    }

    @NonNull
    public NavController getNavController() {
        return helper.getNavController();
    }
}