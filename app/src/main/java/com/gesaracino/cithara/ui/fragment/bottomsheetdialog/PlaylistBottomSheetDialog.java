package com.gesaracino.cithara.ui.fragment.bottomsheetdialog;

import android.content.ComponentName;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.PlaylistWithSongs;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.util.AssetLinkUtil;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MusicUtil;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.common.util.concurrent.ListenableFuture;

@UnstableApi
public class PlaylistBottomSheetDialog extends BottomSheetDialogFragment implements View.OnClickListener {
    private PlaylistWithSongs playlist;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private static final String TAG = "PlaylistBottomSheetDialog";

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.bottom_sheet_playlist_dialog, container, false);

        Bundle args = getArguments();
        if (args == null || (playlist = args.getParcelable(Constants.PLAYLIST_OBJECT)) == null) {
            dismissAllowingStateLoss();
            return view;
        }

        init(view);

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
    }

    @Override
    public void onStart() {
        super.onStart();
        if (playlist != null) {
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

    private void init(View view) {
        CustomGlideRequest.Builder
                .from(view.getContext(), playlist.getCoverArtId(), CustomGlideRequest.ResourceType.Playlist)
                .build()
                .into(ItemMenu.cover(view));

        ItemMenu.bindHeader(view,
                playlist.getName(),
                view.getContext().getResources().getQuantityString(R.plurals.playlist_counted_tracks_plural, playlist.getSongCount(), playlist.getSongCount(), MusicUtil.getReadableDurationString(playlist.getDuration(), false)),
                false);

        // The "all songs" result of a search is built on the device and is not on the server, so it has no link.
        boolean isOnServer = !"allsongs".equals(playlist.getId());
        ItemMenu.bindCopyLink(this, view.findViewById(R.id.copy_link_text_view), AssetLinkUtil.TYPE_PLAYLIST, isOnServer ? playlist.getId() : null);

        View playNext = view.findViewById(R.id.play_next_text_view);
        playNext.setOnClickListener(v -> {
            MainActivity activity = (MainActivity) requireActivity();
            MediaManager.enqueue(mediaBrowserListenableFuture, playlist.getEntries(), true);
            activity.setBottomSheetInPeek(true);
            dismissBottomSheet();
            ActionFeedback.queued(activity, playlist.getEntries() == null ? 0 : playlist.getEntries().size(), true);
        });

        View addToQueue = view.findViewById(R.id.add_to_queue_text_view);
        addToQueue.setOnClickListener(v -> {
            MainActivity activity = (MainActivity) requireActivity();
            MediaManager.enqueue(mediaBrowserListenableFuture, playlist.getEntries(), false);
            activity.setBottomSheetInPeek(true);
            dismissBottomSheet();
            ActionFeedback.queued(activity, playlist.getEntries() == null ? 0 : playlist.getEntries().size(), false);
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
