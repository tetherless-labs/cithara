package com.gesaracino.cithara.ui.fragment.bottomsheetdialog;

import android.content.ComponentName;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.models.PodcastEpisode;
import com.gesaracino.cithara.ui.activity.MainActivity;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.ExternalAudioReader;
import com.gesaracino.cithara.util.LockedPrompt;
import com.gesaracino.cithara.util.MappingUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.viewmodel.PodcastEpisodeBottomSheetViewModel;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.Collections;

@UnstableApi
public class PodcastEpisodeBottomSheetDialog extends BottomSheetDialogFragment implements View.OnClickListener {
    private PodcastEpisodeBottomSheetViewModel podcastEpisodeBottomSheetViewModel;
    private PodcastEpisode podcastEpisode;

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private View downloadButton;
    private View removeButton;

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View view = inflater.inflate(R.layout.bottom_sheet_podcast_episode_dialog, container, false);

        Bundle args = getArguments();
        if (args == null || (podcastEpisode = args.getParcelable(Constants.PODCAST_OBJECT)) == null) {
            dismissAllowingStateLoss();
            return view;
        }

        podcastEpisodeBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(PodcastEpisodeBottomSheetViewModel.class);
        podcastEpisodeBottomSheetViewModel.setPodcastEpisode(podcastEpisode);

        init(view);

        return view;
    }

    @Override
    public void onStart() {
        super.onStart();
        if (podcastEpisode != null) {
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
        ImageView coverPodcast = view.findViewById(R.id.podcast_cover_image_view);

        CustomGlideRequest.Builder
                .from(requireContext(), podcastEpisodeBottomSheetViewModel.getPodcastEpisode().getCoverArtId(), CustomGlideRequest.ResourceType.Podcast)
                .build()
                .into(coverPodcast);

        TextView titlePodcast = view.findViewById(R.id.podcast_title_text_view);
        titlePodcast.setText(podcastEpisodeBottomSheetViewModel.getPodcastEpisode().getTitle());

        TextView playNext = view.findViewById(R.id.play_next_text_view);
        playNext.setOnClickListener(v -> {
            // TODO
            // MediaManager.enqueue(mediaBrowserListenableFuture, podcast, true);
            ((MainActivity) requireActivity()).setBottomSheetInPeek(true);
            dismissBottomSheet();
        });

        TextView addToQueue = view.findViewById(R.id.add_to_queue_text_view);
        addToQueue.setOnClickListener(v -> {
            // TODO
            // MediaManager.enqueue(mediaBrowserListenableFuture, podcast, false);
            ((MainActivity) requireActivity()).setBottomSheetInPeek(true);
            dismissBottomSheet();
        });

        downloadButton = view.findViewById(R.id.download_text_view);
        downloadButton.setOnClickListener(v -> {
            Child child = MappingUtil.episodeToChild(podcastEpisode);
            if (child == null) {
                return;
            }
            if (LockedPrompt.downloadBlocked()) {
                dismissBottomSheet();
                return;
            }
            DownloadUtil.download(requireContext(), Collections.singletonList(child), null, null);
            MainActivity activity = (MainActivity) requireActivity();
            dismissBottomSheet();
            ActionFeedback.downloading(activity, 1);
        });

        removeButton = view.findViewById(R.id.remove_text_view);
        removeButton.setOnClickListener(v -> {
            Child child = MappingUtil.episodeToChild(podcastEpisode);
            if (child != null) {
                DownloadUtil.removeDownloads(requireContext(), Collections.singletonList(child));
            }
            dismissBottomSheet();
        });

        initDownloadUI();

        TextView delete = view.findViewById(R.id.delete_text_view);
        delete.setOnClickListener(v -> {
            podcastEpisodeBottomSheetViewModel.deletePodcastEpisode(requireActivity());
            dismissBottomSheet();
        });

        TextView goToChannel = view.findViewById(R.id.go_to_channel_text_view);
        goToChannel.setOnClickListener(v -> {
            ActionFeedback.show(requireActivity(), R.string.podcast_episode_open_channel_toast);
            dismissBottomSheet();
        });
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (podcastEpisode != null) {
            MappingUtil.observeExternalAudioRefresh(getViewLifecycleOwner(), this::initDownloadUI);
        }
    }

    @Override
    public void onClick(View v) {
        dismissBottomSheet();
    }

    private void dismissBottomSheet() {
        dismiss();
    }

    private void initDownloadUI() {
        if (downloadButton == null || removeButton == null || podcastEpisode == null) {
            return;
        }

        Child child = MappingUtil.episodeToChild(podcastEpisode);
        if (child == null || !"completed".equals(podcastEpisode.getStatus())) {
            downloadButton.setVisibility(View.GONE);
            removeButton.setVisibility(View.GONE);
            return;
        }

        boolean downloaded = Preferences.getDownloadDirectoryUri() == null
                ? DownloadUtil.getDownloadTracker(requireContext()).isDownloaded(child.getId())
                : ExternalAudioReader.getUri(podcastEpisode) != null;
        downloadButton.setVisibility(downloaded ? View.GONE : View.VISIBLE);
        removeButton.setVisibility(downloaded ? View.VISIBLE : View.GONE);
    }

    private void initializeMediaBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseMediaBrowser() {
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }
}