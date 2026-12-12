package com.gesaracino.cithara.ui.dialog;

import android.app.Dialog;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.graphics.Typeface;
import android.widget.RadioButton;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.fragment.app.DialogFragment;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.DialogDownloadStorageBinding;
import com.gesaracino.cithara.util.DownloadStorage;
import com.gesaracino.cithara.util.Preferences;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/**
 * Where downloads are kept: inside the app, or in a folder the user picks. Choosing one closes the
 * dialog and tells the screen that opened it, through a fragment result with the choice
 * ({@link DownloadStorage#INTERNAL} or {@link DownloadStorage#DIRECTORY}) under {@link #RESULT_CHOICE}.
 * The screen does the rest, since picking a folder needs the system folder picker.
 */
public class DownloadStorageDialog extends DialogFragment {
    public static final String REQUEST_KEY = "download_storage_dialog";
    public static final String RESULT_CHOICE = "choice";

    @NonNull
    @Override
    public Dialog onCreateDialog(Bundle savedInstanceState) {
        DialogDownloadStorageBinding bind = DialogDownloadStorageBinding.inflate(getLayoutInflater());

        int current = DownloadStorage.current(Preferences.getDownloadDirectoryUri());
        setOption(bind.downloadStorageInternal, R.string.download_storage_internal_dialog_negative_button,
                R.string.download_storage_internal_explanation, current == DownloadStorage.INTERNAL, DownloadStorage.INTERNAL);
        setOption(bind.downloadStorageDirectory, R.string.download_storage_directory_dialog_neutral_button,
                R.string.download_storage_directory_explanation, current == DownloadStorage.DIRECTORY, DownloadStorage.DIRECTORY);

        return new MaterialAlertDialogBuilder(requireContext())
                .setView(bind.getRoot())
                .setTitle(R.string.download_storage_dialog_title)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
    }

    // A click, not a change of the checked one: choosing the folder option again is how the folder
    // is changed.
    private void setOption(RadioButton button, @StringRes int title, @StringRes int explanation, boolean checked, int choice) {
        button.setText(option(title, explanation));
        button.setChecked(checked);
        button.setOnClickListener(v -> {
            Bundle result = new Bundle();
            result.putInt(RESULT_CHOICE, choice);
            getParentFragmentManager().setFragmentResult(REQUEST_KEY, result);
            dismiss();
        });
    }

    /** The name of the option, and under it its explanation, smaller and in the secondary colour. */
    private CharSequence option(@StringRes int title, @StringRes int explanation) {
        SpannableStringBuilder text = new SpannableStringBuilder(getString(title));
        text.setSpan(new StyleSpan(Typeface.BOLD), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.append('\n');
        int from = text.length();
        text.append(getString(explanation));
        text.setSpan(new RelativeSizeSpan(0.875f), from, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new ForegroundColorSpan(MaterialColors.getColor(requireContext(),
                com.google.android.material.R.attr.colorOnSurfaceVariant, 0)), from, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
    }
}
