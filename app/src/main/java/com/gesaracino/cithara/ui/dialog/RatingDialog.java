package com.gesaracino.cithara.ui.dialog;

import android.app.Dialog;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkGraph;
import com.gesaracino.cithara.databinding.DialogRatingBinding;
import com.gesaracino.cithara.library.LibraryGraph;
import com.gesaracino.cithara.library.favorites.PlaybackSongRefresh;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.viewmodel.RatingViewModel;
import com.gesaracino.cithara.library.rating.RatingState;
import com.gesaracino.cithara.library.rating.RatingItemType;
import com.gesaracino.cithara.library.rating.RatingTarget;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.ArtistID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.rating.RatingPresentation;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** The Rate dialog shows only what the rating stream emits (Room's effective rating). */
public class RatingDialog extends DialogFragment {
    private static final String TAG = "RatingDialog";

    private DialogRatingBinding bind;
    private RatingViewModel ratingViewModel;
    private RatingTarget ratingTarget;
    private RatingItemType ratingType;
    private String ratingId;
    private RatingState currentRatingState;
    /** The item's own rating, shown only while Room has no row for it. */
    private Integer fallbackRating;
    private boolean ratingEditing;
    private boolean refreshAsked;
    private LiveData<RatingState> scopedRatingSource;
    private Observer<RatingState> scopedRatingObserver;

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        bind = DialogRatingBinding.inflate(getLayoutInflater());
        ratingViewModel = new ViewModelProvider(requireActivity()).get(RatingViewModel.class);

        return new MaterialAlertDialogBuilder(getActivity())
                .setView(bind.getRoot())
                .setTitle(R.string.rating_dialog_title)
                .setNegativeButton(R.string.rating_dialog_negative_button, (dialog, id) -> dialog.cancel())
                .setPositiveButton(R.string.rating_dialog_positive_button, (dialog, id) -> submitRating())
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();

        setElementInfo();
        setRating();
        refreshWhenOnline();
    }

    @Override
    public void onDestroyView() {
        unobserveRatingSources();
        ratingEditing = false;
        currentRatingState = null;
        refreshAsked = false;
        super.onDestroyView();
        bind = null;
    }

    private void setElementInfo() {
        Child song = requireArguments().getParcelable(Constants.TRACK_OBJECT);
        AlbumID3 album = requireArguments().getParcelable(Constants.ALBUM_OBJECT);
        ArtistID3 artist = requireArguments().getParcelable(Constants.ARTIST_OBJECT);
        if (song != null) {
            ratingType = RatingItemType.SONG;
            ratingId = song.getId();
            fallbackRating = song.getUserRating();
        } else if (album != null) {
            ratingType = RatingItemType.ALBUM;
            ratingId = album.getId();
            fallbackRating = album.getUserRating();
        } else if (artist != null) {
            ratingType = RatingItemType.ARTIST;
            ratingId = artist.getId();
        }
        ratingTarget = ratingViewModel.captureRatingTarget();
    }

    private void setRating() {
        unobserveRatingSources();
        if (ratingTarget != null && ratingType != null && ratingId != null) {
            scopedRatingSource = ratingViewModel.observeRating(ratingTarget, ratingType, ratingId);
            scopedRatingObserver = state -> {
                currentRatingState = java.util.Objects.equals(ratingTarget, ratingViewModel.captureRatingTarget()) ? state : null;
                renderDialogRating();
            };
            scopedRatingSource.observe(this, scopedRatingObserver);
        }
        bind.ratingBar.setOnRatingBarChangeListener((bar, value, fromUser) -> { if (fromUser) ratingEditing = true; });
        renderDialogRating();
    }

    /**
     * Online, ask once for a fresh server value, which is saved into Room and reaches the dialog through
     * the stream. Offline nothing is asked. Artists have no rating source.
     */
    private void refreshWhenOnline() {
        if (refreshAsked || ratingTarget == null || ratingId == null) return;
        if (!java.util.Objects.equals(ratingTarget, ratingViewModel.captureRatingTarget())) return;
        refreshAsked = true;
        if (NetworkGraph.getOfflineMode().current()) return;
        if (ratingType == RatingItemType.ALBUM) {
            LibraryGraph.getAlbumRepository().refreshAlbumForcedAsync(ratingId, outcome -> { });
        } else if (ratingType == RatingItemType.SONG) {
            PlaybackSongRefresh.refreshRating(ratingId);
        }
    }

    private void unobserveRatingSources() {
        if (scopedRatingSource != null && scopedRatingObserver != null) scopedRatingSource.removeObserver(scopedRatingObserver);
        scopedRatingSource = null;
        scopedRatingObserver = null;
    }

    private void renderDialogRating() {
        if (bind == null) return;
        if (ratingEditing) return;
        boolean sameGeneration = java.util.Objects.equals(ratingTarget, ratingViewModel.captureRatingTarget());
        var display = RatingPresentation.resolve(currentRatingState, sameGeneration ? fallbackRating : null);
        bind.ratingBar.setRating(display.getStars());
        bind.ratingStatus.setText(display.getLabel());
        bind.ratingStatus.setVisibility(display.getPending() ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    private void submitRating() {
        if (ratingType == null || ratingId == null) return;
        ratingEditing = false;
        ratingViewModel.rate(ratingTarget, ratingType, ratingId,
                (int) bind.ratingBar.getRating(), saved -> {
                    if (!saved && bind != null && java.util.Objects.equals(ratingTarget, ratingViewModel.captureRatingTarget())) renderDialogRating();
                });
    }
}
