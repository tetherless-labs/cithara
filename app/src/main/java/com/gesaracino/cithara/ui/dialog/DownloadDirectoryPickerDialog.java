package com.gesaracino.cithara.ui.dialog;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.util.ExternalAudioReader;
import com.gesaracino.cithara.util.Preferences;

public class DownloadDirectoryPickerDialog extends DialogFragment {

    private ActivityResultLauncher<Intent> folderPickerLauncher;

    @NonNull
    @Override
    public android.app.Dialog onCreateDialog(Bundle savedInstanceState) {
        // Register launcher *before* button triggers
        folderPickerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == android.app.Activity.RESULT_OK) {
                    Intent data = result.getData();
                    if (data != null) {
                        Uri uri = data.getData();
                        if (uri != null) {
                            requireContext().getContentResolver().takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            );

                            Preferences.setDownloadDirectoryUri(uri.toString());
                            ExternalAudioReader.refreshCache();

                            ActionFeedback.show(requireActivity(), getString(R.string.download_directory_picker_set_toast, uri.toString()));
                        }
                    }
                }
            }
        );

        return new MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.download_directory_picker_title)
            .setMessage(R.string.download_directory_picker_message)
            .setPositiveButton(R.string.download_directory_picker_choose, (dialog, which) -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                intent.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                              | Intent.FLAG_GRANT_READ_URI_PERMISSION
                              | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                folderPickerLauncher.launch(intent);
            })
            .setNegativeButton(android.R.string.cancel, null)
            .create();
    }
}
