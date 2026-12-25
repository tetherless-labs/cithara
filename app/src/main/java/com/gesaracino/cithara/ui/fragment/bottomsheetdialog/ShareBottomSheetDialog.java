package com.gesaracino.cithara.ui.fragment.bottomsheetdialog;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.subsonic.models.Share;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.dialog.ShareUpdateDialog;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.UIUtil;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import androidx.fragment.app.FragmentActivity;
import com.gesaracino.cithara.viewmodel.HomeViewModel;
import com.gesaracino.cithara.viewmodel.ShareBottomSheetViewModel;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

import java.util.List;

@UnstableApi
public class ShareBottomSheetDialog extends BottomSheetDialogFragment implements View.OnClickListener {

    private HomeViewModel homeViewModel;
    private ShareBottomSheetViewModel shareBottomSheetViewModel;
    private Share share;

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.bottom_sheet_share_dialog, container, false);

        Bundle args = getArguments();
        if (args == null || (share = args.getParcelable(Constants.SHARE_OBJECT)) == null) {
            dismissAllowingStateLoss();
            return view;
        }

        homeViewModel = new ViewModelProvider(requireActivity()).get(HomeViewModel.class);
        shareBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(ShareBottomSheetViewModel.class);
        shareBottomSheetViewModel.setShare(share, args.getParcelable(Constants.SHARE_LISTED_VALUE));

        init(view);

        return view;
    }

    private void init(View view) {
        ImageView shareCover = view.findViewById(R.id.share_cover_image_view);

        String coverArtId = null;
        List<Child> entries = shareBottomSheetViewModel.getShare().getEntries();

        if (entries != null && !entries.isEmpty()) {
            coverArtId = entries.get(0).getCoverArtId();
        }

        CustomGlideRequest.Builder
                .from(requireContext(), coverArtId, CustomGlideRequest.ResourceType.Unknown)
                .build()
                .into(shareCover);

        TextView shareTitle = view.findViewById(R.id.share_title_text_view);
        shareTitle.setText(shareBottomSheetViewModel.getShare().getDescription());

        TextView shareSubtitle = view.findViewById(R.id.share_subtitle_text_view);
        shareSubtitle.setText(requireContext().getString(R.string.share_subtitle_item, UIUtil.getReadableDate(share.getExpires())));

        TextView copyLink = view.findViewById(R.id.copy_link_text_view);
        copyLink.setOnClickListener(v -> {
            ClipboardManager clipboardManager = (ClipboardManager) requireActivity().getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clipData = ClipData.newPlainText(getString(R.string.app_name), shareBottomSheetViewModel.getShare().getUrl());
            clipboardManager.setPrimaryClip(clipData);
            dismissBottomSheet();
        });

        TextView updateShare = view.findViewById(R.id.update_share_preferences_text_view);
        updateShare.setOnClickListener(v -> {
            showUpdateShareDialog();
            dismissBottomSheet();
        });

        TextView deleteShare = view.findViewById(R.id.delete_share_text_view);
        deleteShare.setOnClickListener(v -> {
            deleteShare();
            dismissBottomSheet();
        });
    }

    @Override
    public void onClick(View v) {
        dismissBottomSheet();
    }

    private void dismissBottomSheet() {
        dismiss();
    }

    private void showUpdateShareDialog() {
        ShareUpdateDialog dialog = new ShareUpdateDialog();
        dialog.show(requireActivity().getSupportFragmentManager(), null);
    }

    private void deleteShare() {
        FragmentActivity activity = requireActivity();
        String serverId = ActiveServer.current();
        shareBottomSheetViewModel.deleteShare(success -> {
            if (activity.isFinishing() || activity.isDestroyed() || !java.util.Objects.equals(serverId, ActiveServer.current())) return;
            ActionFeedback.show(activity, success ? com.gesaracino.cithara.ui.feedback.OfflineNotice.queuedMessage(R.string.share_revoke_pending) : R.string.share_revoke_failure);
        });
    }
}
