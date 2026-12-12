package com.gesaracino.cithara.ui.fragment.bottomsheetdialog;

import android.content.ComponentName;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.Nullable;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.components.ItemMenuItem;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.MusicUtil;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.Collections;
import java.util.List;
import java.util.Random;

@UnstableApi
public class DownloadedBottomSheetDialog extends BottomSheetDialogFragment implements View.OnClickListener {
    private List<Child> songs;
    private String groupTitle;
    private String groupSubtitle;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.bottom_sheet_downloaded_dialog, container, false);

        Bundle args = getArguments();
        if (args == null || (songs = args.getParcelableArrayList(Constants.DOWNLOAD_GROUP)) == null) {
            dismissAllowingStateLoss();
            return view;
        }
        groupTitle = args.getString(Constants.DOWNLOAD_GROUP_TITLE);
        groupSubtitle = args.getString(Constants.DOWNLOAD_GROUP_SUBTITLE);

        initUI(view);
        init(view);

        return view;
    }

    @Override
    public void onStart() {
        super.onStart();
        if (songs != null) {
            initializeMediaBrowser();
        }
    }

    @Override
    public void onStop() {
        if (mediaBrowserListenableFuture != null) {
            releaseMediaBrowser();
        }
        super.onStop();
    }

    private void initUI(View view) {
        View playRandom = view.findViewById(R.id.play_random_text_view);
        playRandom.setVisibility(songs.size() > 1 ? View.VISIBLE : View.GONE);

        ItemMenuItem remove = view.findViewById(R.id.remove_all_text_view);
        remove.setLabel(songs.size() > 1 ? getText(R.string.downloaded_bottom_sheet_remove_all) : getText(R.string.downloaded_bottom_sheet_remove));
    }

    private void init(View view) {
        CustomGlideRequest.Builder.from(requireContext(), songs.get(new Random().nextInt(songs.size())).getCoverArtId(), CustomGlideRequest.ResourceType.Unknown).build().into(ItemMenu.cover(view));

        // A group of downloads cannot be liked, so the header has no heart here.
        ItemMenu.bindHeader(view, this.groupTitle, this.groupSubtitle, false);

        View playRandom = view.findViewById(R.id.play_random_text_view);
        playRandom.setOnClickListener(v -> {
            // The minimum star rating applies to a shuffle (Play does not). If every song is filtered
            // out nothing starts and the queue is left alone. A copy: the group's own list stays as it is.
            List<Child> shuffled = MusicUtil.ratingFiltered(songs);
            if (shuffled.isEmpty()) return;
            Collections.shuffle(shuffled);

            MediaManager.startQueue(mediaBrowserListenableFuture, shuffled, 0);
            ((MainActivity) requireActivity()).setBottomSheetInPeek(true);

            dismissBottomSheet();
        });

        View playNext = view.findViewById(R.id.play_next_text_view);
        playNext.setOnClickListener(v -> {
            MainActivity activity = (MainActivity) requireActivity();
            MediaManager.enqueue(mediaBrowserListenableFuture, songs, true);
            activity.setBottomSheetInPeek(true);

            dismissBottomSheet();
            ActionFeedback.queued(activity, songs.size(), true);
        });

        View addToQueue = view.findViewById(R.id.add_to_queue_text_view);
        addToQueue.setOnClickListener(v -> {
            MainActivity activity = (MainActivity) requireActivity();
            MediaManager.enqueue(mediaBrowserListenableFuture, songs, false);
            activity.setBottomSheetInPeek(true);

            dismissBottomSheet();
            ActionFeedback.queued(activity, songs.size(), false);
        });

        View removeAll = view.findViewById(R.id.remove_all_text_view);
        removeAll.setOnClickListener(v -> {
            DownloadUtil.removeDownloads(requireContext(), songs);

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

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }
}