package com.gesaracino.cithara.ui.fragment.pager;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.fragment.app.Fragment;
import androidx.media3.common.util.UnstableApi;
import androidx.viewpager2.adapter.FragmentStateAdapter;

import com.gesaracino.cithara.ui.fragment.PlayerCoverFragment;

/**
 * The pager of the player's cover. It has a single page, the cover: the lyrics are a sheet over the
 * player now, not a second page.
 */
@OptIn(markerClass = UnstableApi.class)
public class PlayerControllerHorizontalPager extends FragmentStateAdapter {

    public PlayerControllerHorizontalPager(@NonNull Fragment fragment) {
        super(fragment);
    }

    @NonNull
    @Override
    public Fragment createFragment(int position) {
        return new PlayerCoverFragment();
    }

    @Override
    public int getItemCount() {
        return 1;
    }
}
