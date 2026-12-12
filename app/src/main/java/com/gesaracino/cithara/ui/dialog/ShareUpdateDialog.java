package com.gesaracino.cithara.ui.dialog;

import androidx.appcompat.app.AlertDialog;
import android.app.Dialog;
import android.os.Bundle;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.ViewModelProvider;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.databinding.DialogShareUpdateBinding;
import com.gesaracino.cithara.subsonic.models.Share;
import com.gesaracino.cithara.util.UIUtil;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import androidx.fragment.app.FragmentActivity;
import com.gesaracino.cithara.viewmodel.HomeViewModel;
import com.gesaracino.cithara.viewmodel.ShareBottomSheetViewModel;
import com.google.android.material.datepicker.CalendarConstraints;
import com.google.android.material.datepicker.DateValidatorPointForward;
import com.google.android.material.datepicker.MaterialDatePicker;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Date;
import java.util.Objects;

public class ShareUpdateDialog extends DialogFragment {
    private DialogShareUpdateBinding bind;
    private HomeViewModel homeViewModel;
    private ShareBottomSheetViewModel shareBottomSheetViewModel;

    private MaterialDatePicker<Long> datePicker;

    private String descriptionTextView;
    private String expirationTextView;
    @Nullable
    private Long expiration;

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        homeViewModel = new ViewModelProvider(requireActivity()).get(HomeViewModel.class);

        shareBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(ShareBottomSheetViewModel.class);

        bind = DialogShareUpdateBinding.inflate(getLayoutInflater());

        return new MaterialAlertDialogBuilder(requireContext())
                .setView(bind.getRoot())
                .setTitle(R.string.share_update_dialog_title)
                .setPositiveButton(R.string.share_update_dialog_positive_button, (dialog, id) -> {
                })
                .setNegativeButton(R.string.share_update_dialog_negative_button, (dialog, id) -> dialog.cancel())
                .create();
    }

    @Override
    public void onStart() {
        super.onStart();

        setShareInfo();
        setShareCalendar();
        setButtonAction();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        bind = null;
    }

    private void setShareInfo() {
        if (shareBottomSheetViewModel.getShare() != null) {
            bind.shareDescriptionTextView.setText(shareBottomSheetViewModel.getShare().getDescription());
            // bind.shareExpirationTextView.setText(shareBottomSheetViewModel.getShare().getExpires());
        }
    }

    /** When the share expires, in milliseconds; null for a share that never expires (the server sends no date). */
    @Nullable
    static Long expirationMillisOf(Share share) {
        return share != null && share.getExpires() != null ? share.getExpires().getTime() : null;
    }

    private void setShareCalendar() {
        expiration = expirationMillisOf(shareBottomSheetViewModel.getShare());

        // Without a date the field stays empty: validateInput asks for one, as it does for any empty field.
        bind.shareExpirationTextView.setText(expiration != null ? UIUtil.getReadableDate(new Date(expiration)) : "");

        bind.shareExpirationTextView.setFocusable(false);
        bind.shareExpirationTextView.setOnLongClickListener(null);

        bind.shareExpirationTextView.setOnClickListener(view -> {
            CalendarConstraints constraints = new CalendarConstraints.Builder()
                    .setValidator(DateValidatorPointForward.now())
                    .build();

            MaterialDatePicker.Builder<Long> pickerBuilder = MaterialDatePicker.Builder.datePicker()
                    .setCalendarConstraints(constraints);
            if (expiration != null) {
                pickerBuilder.setSelection(expiration);
            }
            datePicker = pickerBuilder.build();

            datePicker.addOnPositiveButtonClickListener(selection -> {
                expiration = selection;
                bind.shareExpirationTextView.setText(UIUtil.getReadableDate(new Date(selection)));
            });

            datePicker.show(requireActivity().getSupportFragmentManager(), null);
        });
    }

    private void setButtonAction() {
        ((AlertDialog) Objects.requireNonNull(getDialog())).getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (validateInput()) {
                updateShare();
            }
        });
    }

    private boolean validateInput() {
        descriptionTextView = Objects.requireNonNull(bind.shareDescriptionTextView.getText()).toString().trim();
        expirationTextView = Objects.requireNonNull(bind.shareExpirationTextView.getText()).toString().trim();

        if (TextUtils.isEmpty(descriptionTextView)) {
            bind.shareDescriptionTextView.setError(getString(R.string.error_required));
            return false;
        }

        if (TextUtils.isEmpty(expirationTextView)) {
            bind.shareExpirationTextView.setError(getString(R.string.error_required));
            return false;
        }

        return true;
    }

    private void updateShare() {
        FragmentActivity activity = requireActivity();
        String serverId = ActiveServer.current();
        AlertDialog dialog = (AlertDialog) requireDialog();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        shareBottomSheetViewModel.updateShare(descriptionTextView, expiration, success -> {
            if (activity.isFinishing() || activity.isDestroyed() || !java.util.Objects.equals(serverId, ActiveServer.current())) return;
            if (success) {
                ActionFeedback.show(activity, com.gesaracino.cithara.ui.feedback.OfflineNotice.queuedMessage(R.string.share_update_pending));
                if (isAdded()) dismissAllowingStateLoss();
            } else {
                ActionFeedback.show(activity, R.string.share_update_failure);
                if (isAdded() && getDialog() != null && bind != null) {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    bind.shareDescriptionTextView.setError(getString(R.string.share_update_failure));
                }
            }
        });
    }
}
