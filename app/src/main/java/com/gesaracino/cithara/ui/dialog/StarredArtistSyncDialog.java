package com.gesaracino.cithara.ui.dialog;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.widget.Button;

import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.fragment.app.DialogFragment;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.DialogStarredArtistSyncBinding;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.StarredSync;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** As {@link StarredSyncDialog}, for "Sync starred artists"; the answer comes under {@link #REQUEST_KEY}. */
@OptIn(markerClass = UnstableApi.class)
public class StarredArtistSyncDialog extends DialogFragment {
    public static final String REQUEST_KEY = "starred_artist_sync_dialog";

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        DialogStarredArtistSyncBinding bind = DialogStarredArtistSyncBinding.inflate(getLayoutInflater());

        return new MaterialAlertDialogBuilder(getActivity())
                .setView(bind.getRoot())
                .setTitle(R.string.starred_artist_sync_dialog_title)
                .setPositiveButton(R.string.starred_sync_dialog_positive_button, null)
                // Cancel takes the neutral slot, the leftmost one, so it sits before both ways to go on.
                .setNeutralButton(R.string.starred_sync_dialog_negative_button, null)
                .setNegativeButton(R.string.starred_sync_dialog_neutral_button, null)
                .create();
    }

    @Override
    public void onResume() {
        super.onResume();
        setButtonAction(requireContext());
    }

    // Back and a tap outside end up here, and so does the Cancel button (it calls cancel()).
    @Override
    public void onCancel(@NonNull DialogInterface dialog) {
        super.onCancel(dialog);
        Preferences.setStarredArtistsSyncEnabled(false);
        getParentFragmentManager().setFragmentResult(REQUEST_KEY, new Bundle());
    }

    private void setButtonAction(Context context) {
        androidx.appcompat.app.AlertDialog dialog = (androidx.appcompat.app.AlertDialog) getDialog();

        if (dialog != null) {
            Button positiveButton = dialog.getButton(Dialog.BUTTON_POSITIVE);
            positiveButton.setOnClickListener(v -> {
                if (com.gesaracino.cithara.util.LockedPrompt.downloadBlocked()) return;
                StarredSync.syncArtists(context);
                dialog.dismiss();
            });

            Button continueButton = dialog.getButton(Dialog.BUTTON_NEGATIVE);
            continueButton.setOnClickListener(v -> {
                Preferences.setStarredArtistsSyncEnabled(true);
                dialog.dismiss();
            });

            Button cancelButton = dialog.getButton(Dialog.BUTTON_NEUTRAL);
            cancelButton.setOnClickListener(v -> dialog.cancel());
        }
    }
}
