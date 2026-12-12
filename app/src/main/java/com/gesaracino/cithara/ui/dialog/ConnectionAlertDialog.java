package com.gesaracino.cithara.ui.dialog;

import android.app.Dialog;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentManager;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.core.network.NetworkSnapshot;
import com.gesaracino.cithara.core.network.NetworkTransport;
import com.gesaracino.cithara.databinding.DialogConnectionAlertBinding;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * The notice at launch for "Mobile data notice": the phone is on mobile data, so
 * streaming will use it. It blocks nothing and has one button.
 */
public class ConnectionAlertDialog extends DialogFragment {
    public static final String TAG = "ConnectionAlertDialog";

    /**
     * Shows the notice when {@code askBeforeStreaming} (the setting) is on and the default network in the
     * connectivity {@code snapshot} is cellular. Shown under {@link #TAG}, once: a notice already in the
     * manager (restored after a recreation) is the one that stays, and a recreation of an activity
     * that already showed it ({@code firstStart} false) shows nothing new.
     */
    public static void showIfNeeded(@NonNull FragmentManager fragmentManager, boolean askBeforeStreaming,
                                    @Nullable NetworkSnapshot snapshot, boolean firstStart) {
        if (!shouldShow(askBeforeStreaming, snapshot, firstStart)) {
            return;
        }
        if (fragmentManager.isStateSaved() || fragmentManager.findFragmentByTag(TAG) != null) {
            return;
        }
        new ConnectionAlertDialog().show(fragmentManager, TAG);
    }

    /**
     * The decision of {@link #showIfNeeded}: the setting is on, this is the first start of the activity and the
     * default network is cellular (an Ethernet or VPN-only network does not use mobile data).
     */
    public static boolean shouldShow(boolean askBeforeStreaming, @Nullable NetworkSnapshot snapshot, boolean firstStart) {
        return askBeforeStreaming && firstStart && snapshot != null && snapshot.getTransport() == NetworkTransport.CELLULAR;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        DialogConnectionAlertBinding bind = DialogConnectionAlertBinding.inflate(getLayoutInflater());

        return new MaterialAlertDialogBuilder(requireActivity())
                .setView(bind.getRoot())
                .setPositiveButton(R.string.connection_alert_dialog_positive_button, (dialog, id) -> dialog.dismiss())
                .create();
    }
}
