package com.gesaracino.cithara.ui.fragment;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.ViewModelProvider;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.BottomSheetPlayerLyricsBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.viewmodel.PlayerBottomSheetViewModel;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

/**
 * The lyrics of the playing song, in a sheet over the player. It only frames them: the lyrics themselves,
 * with their sync, tap and download features, are {@link PlayerLyricsFragment}, hosted here as a child.
 * The sheet belongs to the activity, so it survives a rotation by being restored like any dialog.
 */
public class PlayerLyricsSheetFragment extends BottomSheetDialogFragment {
    public static final String TAG = "PlayerLyricsSheet";

    /** The part of the screen height the sheet opens at, which leaves the top of the player visible. */
    private static final float HEIGHT_FRACTION = 0.86f;

    private BottomSheetPlayerLyricsBinding bind;

    /** Opens the sheet, unless it is already open or the activity is saving its state. */
    public static void show(@NonNull FragmentManager fragmentManager) {
        if (fragmentManager.isStateSaved() || fragmentManager.findFragmentByTag(TAG) != null) return;
        new PlayerLyricsSheetFragment().show(fragmentManager, TAG);
    }

    /** Closes the sheet if it is open. */
    public static void dismissIfShown(@NonNull FragmentManager fragmentManager) {
        androidx.fragment.app.Fragment sheet = fragmentManager.findFragmentByTag(TAG);
        if (sheet instanceof PlayerLyricsSheetFragment) {
            ((PlayerLyricsSheetFragment) sheet).dismissAllowingStateLoss();
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        bind = BottomSheetPlayerLyricsBinding.inflate(inflater, container, false);
        return bind.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        if (getChildFragmentManager().findFragmentById(R.id.player_lyrics_container) == null) {
            getChildFragmentManager().beginTransaction()
                    .replace(R.id.player_lyrics_container, new PlayerLyricsFragment())
                    .commit();
        }

        PlayerBottomSheetViewModel viewModel = new ViewModelProvider(requireActivity()).get(PlayerBottomSheetViewModel.class);
        viewModel.getLiveMedia().observe(getViewLifecycleOwner(), this::bindSong);
    }

    private void bindSong(@Nullable Child song) {
        if (bind == null) return;
        bind.playerLyricsTitle.setText(song != null ? song.getTitle() : "");
        bind.playerLyricsArtist.setText(song != null ? song.getArtist() : "");
        CustomGlideRequest.Builder
                .fromPlayer(requireContext(), song != null ? song.getCoverArtId() : null, CustomGlideRequest.ResourceType.Song)
                .build()
                .into(bind.playerLyricsCover);
    }

    @Override
    public void onStart() {
        super.onStart();
        if (bind != null) {
            // The sheet is as tall as it opens at, and the lyrics scroll inside it.
            int height = (int) (getResources().getDisplayMetrics().heightPixels * HEIGHT_FRACTION);
            bind.playerLyricsSheetRoot.setMinimumHeight(height);
        }
        if (getDialog() instanceof BottomSheetDialog) {
            BottomSheetBehavior<?> behavior = ((BottomSheetDialog) getDialog()).getBehavior();
            behavior.setSkipCollapsed(true);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }
}
