package com.gesaracino.cithara.ui.fragment;

import android.content.ComponentName;
import android.os.Bundle;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.core.graphics.ColorUtils;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.InnerFragmentPlayerLyricsBinding;
import com.gesaracino.cithara.service.MediaService;
import com.gesaracino.cithara.subsonic.lyrics.ChosenLyrics;
import com.gesaracino.cithara.subsonic.lyrics.LyricLine;
import com.gesaracino.cithara.subsonic.lyrics.LyricsChoice;
import com.gesaracino.cithara.ui.playback.LyricsScreenPolicy;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.RepeatingTick;
import com.gesaracino.cithara.viewmodel.LyricsState;
import com.gesaracino.cithara.viewmodel.PlayerBottomSheetViewModel;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.common.util.concurrent.MoreExecutors;

import java.util.List;


@OptIn(markerClass = UnstableApi.class)
public class PlayerLyricsFragment extends Fragment {
    private static final String TAG = "PlayerLyricsFragment";

    private InnerFragmentPlayerLyricsBinding bind;
    private PlayerBottomSheetViewModel playerBottomSheetViewModel;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private MediaBrowser mediaBrowser;
    // The 250 ms follow of the synced lyrics: one loop per view, only while resumed, synced and playing.
    private RepeatingTick syncTick;
    private final Player.Listener playerListener = new Player.Listener() {
        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            localPlaying = isPlaying;
            applyPlaybackPolicy();
            // A pause leaves the screen on the line where the song stopped.
            if (!isPlaying) showCurrentLine();
        }

        @Override
        public void onPositionDiscontinuity(@NonNull Player.PositionInfo oldPosition, @NonNull Player.PositionInfo newPosition, int reason) {
            // A seek while paused: the tick is not running, so show the new line once.
            showCurrentLine();
        }
    };
    private boolean resumed = false;
    private boolean localPlaying = false;
    private String currentLyrics;
    // The variant of the answer that is shown (synced first, then the device language, then the first).
    private ChosenLyrics currentChosen;
    private Integer lastLineIdx;
    private String currentDescription;
    private LyricsState currentLyricsState = LyricsState.PENDING;

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        bind = InnerFragmentPlayerLyricsBinding.inflate(inflater, container, false);
        View view = bind.getRoot();

        playerBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(PlayerBottomSheetViewModel.class);

        initOverlay();

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        syncTick = new RepeatingTick(250, () -> {
            if (bind != null) displaySyncedLyrics();
        });
        initPanelContent();
        observeDownloadState();
        // While a remote device plays, its state tells when to follow the line and when to stop.
        com.gesaracino.cithara.lan.LanRemoteSession.state().observe(getViewLifecycleOwner(), state -> {
            applyPlaybackPolicy();
            if (state.getActive() && !(syncTick != null && syncTick.isRunning())) showCurrentLine();
        });
    }

    @Override
    public void onStart() {
        super.onStart();
        initializeBrowser();
        bindMediaController();
    }

    @Override
    public void onResume() {
        super.onResume();
        resumed = true;
        applyPlaybackPolicy();
        showCurrentLine();
    }

    @Override
    public void onPause() {
        super.onPause();
        resumed = false;
        if (syncTick != null) syncTick.stop();
        if (!Preferences.isDisplayAlwaysOn()) {
            requireActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    @Override
    public void onStop() {
        releaseBrowser();
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (syncTick != null) syncTick.stop();
        syncTick = null;
        bind = null;
        currentLyrics = null;
        currentChosen = null;
        currentDescription = null;
        lastLineIdx = null;
    }

    private void initOverlay() {
        bind.syncLyricsTapButton.setOnClickListener(view -> {
            playerBottomSheetViewModel.changeSyncLyricsState();
        });

        bind.downloadLyricsButton.setOnClickListener(view -> {
            saveLyrics();
        });
    }

    private void saveLyrics() {
        boolean saved = playerBottomSheetViewModel.downloadCurrentLyrics();
        if (saved) {
            ActionFeedback.show(getActivity(), R.string.player_lyrics_download_success);
        } else {
            ActionFeedback.show(getActivity(), R.string.player_lyrics_download_failure, R.string.action_feedback_retry, () -> {
                if (isAdded()) saveLyrics();
            });
        }
    }

    private void initializeBrowser() {
        mediaBrowserListenableFuture = new MediaBrowser.Builder(requireContext(), new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
    }

    private void releaseBrowser() {
        if (mediaBrowser != null) {
            mediaBrowser.removeListener(playerListener);
            mediaBrowser = null;
        }
        localPlaying = false;
        if (syncTick != null) syncTick.stop();
        MediaBrowser.releaseFuture(mediaBrowserListenableFuture);
    }

    private void bindMediaController() {
        ListenableFuture<MediaBrowser> future = mediaBrowserListenableFuture;
        future.addListener(() -> {
            try {
                MediaBrowser browser = future.get();
                if (future != mediaBrowserListenableFuture) return;
                mediaBrowser = browser;
                browser.addListener(playerListener);
                localPlaying = browser.isPlaying();
                applyPlaybackPolicy();
                showCurrentLine();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, MoreExecutors.directExecutor());
    }

    private boolean isPlaying() {
        return com.gesaracino.cithara.lan.LanRemoteSession.isActive()
                ? com.gesaracino.cithara.lan.LanRemoteSession.current().getPlaying()
                : localPlaying;
    }

    private boolean isSynced() {
        return currentChosen != null && currentChosen.getSynced();
    }

    /** Starts or stops the 250 ms follow and the screen-on flag from what is on screen and what plays. */
    private void applyPlaybackPolicy() {
        if (bind == null || syncTick == null) return;
        boolean playing = isPlaying();
        if (LyricsScreenPolicy.shouldTick(resumed, playing, isSynced())) syncTick.start();
        else syncTick.stop();
        if (resumed && getActivity() != null) {
            if (LyricsScreenPolicy.keepScreenOn(true, playing, Preferences.isDisplayAlwaysOn())) {
                getActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                getActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        }
    }

    /** Highlights the current line once, for when the follow is not running (paused, a seek, new lyrics). */
    private void showCurrentLine() {
        if (bind != null && resumed && isSynced()) displaySyncedLyrics();
    }

    private void initPanelContent() {
        playerBottomSheetViewModel.getLiveLyrics().observe(getViewLifecycleOwner(), lyrics -> {
            currentLyrics = lyrics;
            updatePanelContent();
        });

        playerBottomSheetViewModel.getLiveLyricsList().observe(getViewLifecycleOwner(), lyricsList -> {
            currentChosen = LyricsChoice.choose(lyricsList);
            lastLineIdx = null;
            updatePanelContent();
            applyPlaybackPolicy();
            showCurrentLine();
        });

        playerBottomSheetViewModel.getLyricsState().observe(getViewLifecycleOwner(), state -> {
            currentLyricsState = state;
            updatePanelContent();
        });

        playerBottomSheetViewModel.getLiveDescription().observe(getViewLifecycleOwner(), description -> {
            currentDescription = description;
            updatePanelContent();
        });
    }

    private void observeDownloadState() {
        playerBottomSheetViewModel.getLyricsCachedState().observe(getViewLifecycleOwner(), cached -> {
            if (bind != null) {
                MaterialButton downloadButton = (MaterialButton) bind.downloadLyricsButton;
                if (cached != null && cached) {
                    downloadButton.setIconResource(R.drawable.ic_done);
                    downloadButton.setContentDescription(getString(R.string.player_lyrics_downloaded_content_description));
                } else {
                    downloadButton.setIconResource(R.drawable.ic_download);
                    downloadButton.setContentDescription(getString(R.string.player_lyrics_download_content_description));
                }
            }
        });
    }

    private void updatePanelContent() {
        if (bind == null) {
            return;
        }

        bind.nowPlayingSongLyricsSrollView.smoothScrollTo(0, 0);

        if (currentChosen != null) {
            setSyncLyrics(currentChosen);
            bind.nowPlayingSongLyricsTextView.setVisibility(View.VISIBLE);
            bind.emptyDescriptionImageView.setVisibility(View.GONE);
            bind.titleEmptyDescriptionLabel.setVisibility(View.GONE);
            bind.syncLyricsTapButton.setVisibility(View.VISIBLE);
            bind.downloadLyricsButton.setVisibility(View.VISIBLE);
            bind.downloadLyricsButton.setEnabled(true);
        } else if (hasText(currentLyrics)) {
            bind.nowPlayingSongLyricsTextView.setText(MusicUtil.getReadableLyrics(currentLyrics));
            bind.nowPlayingSongLyricsTextView.setVisibility(View.VISIBLE);
            bind.emptyDescriptionImageView.setVisibility(View.GONE);
            bind.titleEmptyDescriptionLabel.setVisibility(View.GONE);
            bind.syncLyricsTapButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setVisibility(View.VISIBLE);
            bind.downloadLyricsButton.setEnabled(true);
        } else if (hasText(currentDescription)) {
            bind.nowPlayingSongLyricsTextView.setText(MusicUtil.getReadableLyrics(currentDescription));
            bind.nowPlayingSongLyricsTextView.setVisibility(View.VISIBLE);
            bind.emptyDescriptionImageView.setVisibility(View.GONE);
            bind.titleEmptyDescriptionLabel.setVisibility(View.GONE);
            bind.syncLyricsTapButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setEnabled(false);
        } else {
            bind.nowPlayingSongLyricsTextView.setVisibility(View.GONE);
            bind.emptyDescriptionImageView.setVisibility(View.VISIBLE);
            // "No lyrics available" only for a real empty answer; waiting says nothing.
            if (currentLyricsState == LyricsState.OFFLINE_NOT_SAVED) {
                bind.titleEmptyDescriptionLabel.setText(R.string.lyrics_offline_not_saved);
            } else if (currentLyricsState == LyricsState.FAILED) {
                bind.titleEmptyDescriptionLabel.setText(R.string.lyrics_load_failed);
            } else {
                bind.titleEmptyDescriptionLabel.setText(R.string.description_empty_title);
            }
            bind.titleEmptyDescriptionLabel.setVisibility(
                    currentLyricsState == LyricsState.PENDING || currentLyricsState == LyricsState.LOADED ? View.GONE : View.VISIBLE);
            bind.syncLyricsTapButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setVisibility(View.GONE);
            bind.downloadLyricsButton.setEnabled(false);
        }
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private void setSyncLyrics(ChosenLyrics chosen) {
        StringBuilder lyricsBuilder = new StringBuilder();
        for (LyricLine line : chosen.getLines()) {
            lyricsBuilder.append(line.getText()).append("\n\n");
        }

        bind.nowPlayingSongLyricsTextView.setText(lyricsBuilder.toString());
    }

    private void displaySyncedLyrics() {
        ChosenLyrics chosen = currentChosen;
        long timestamp = com.gesaracino.cithara.lan.LanRemoteSession.isActive()
                ? com.gesaracino.cithara.lan.LanRemoteSession.current().positionAt(android.os.SystemClock.elapsedRealtime())
                : mediaBrowser != null ? mediaBrowser.getCurrentPosition() : 0;

        if (chosen != null) {
            List<LyricLine> lines = chosen.getLines();

            // The line current at the playback position; the variant's offset is already in each start.
            int curIdx = LyricsChoice.currentLineIndex(lines, timestamp);

            // Only update if the highlighted line has changed
            if (lastLineIdx != null && curIdx == lastLineIdx) {
                return;
            }
            lastLineIdx = curIdx;

            StringBuilder lyricsBuilder = new StringBuilder();
            for (LyricLine line : lines) {
                lyricsBuilder.append(line.getText()).append("\n\n");
            }
            String lyrics = lyricsBuilder.toString();
            Spannable spannableString = new SpannableString(lyrics);

            // The current line is in the accent color, the others are dimmed: both follow the theme.
            final int currentColor = MaterialColors.getColor(bind.nowPlayingSongLyricsTextView, androidx.appcompat.R.attr.colorPrimary);
            final int dimmedColor = ColorUtils.setAlphaComponent(
                    MaterialColors.getColor(bind.nowPlayingSongLyricsTextView, com.google.android.material.R.attr.colorOnSurface), 0x8C);

            // Make each line clickable for navigation and highlight the current one
            int offset = 0;
            int highlightStart = -1;
            for (int i = 0; i < lines.size(); ++i) {
                boolean highlight = i == curIdx;
                if (highlight) highlightStart = offset;

                int len = lines.get(i).getText().length() + 2;
                // A line without a start (a synced variant with a gap) has no place in the song to seek to.
                final Long lineStart = lines.get(i).getStartMs();
                spannableString.setSpan(new ClickableSpan() {
                    @Override
                    public void onClick(@NonNull View view) {
                        if (lineStart == null) return;
                        // Seeking to 1ms after the actual start prevents scrolling / highlighting artifacts
                        long target = Math.max(0, lineStart) + 1;
                        if (com.gesaracino.cithara.lan.LanRemoteSession.isActive()) com.gesaracino.cithara.lan.LanRemoteSession.command("seek", target);
                        else if (mediaBrowser != null) mediaBrowser.seekTo(target);
                    }

                    @Override
                    public void updateDrawState(@NonNull TextPaint ds) {
                        super.updateDrawState(ds);
                        ds.setUnderlineText(false);
                        ds.setColor(highlight ? currentColor : dimmedColor);
                    }
                }, offset, offset + len, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                offset += len;
            }

            bind.nowPlayingSongLyricsTextView.setMovementMethod(LinkMovementMethod.getInstance());
            bind.nowPlayingSongLyricsTextView.setText(spannableString);

            // Scroll to the highlighted line, but only if there is one
            if (highlightStart >= 0 && playerBottomSheetViewModel.getSyncLyricsState()) {
                bind.nowPlayingSongLyricsSrollView.smoothScrollTo(0, getScroll(highlightStart));
            }
        }
    }

    private int getScroll(int startIndex) {
        Layout layout = bind.nowPlayingSongLyricsTextView.getLayout();
        if (layout == null) return 0;

        int line = layout.getLineForOffset(startIndex);
        int lineTop = layout.getLineTop(line);
        int lineBottom = layout.getLineBottom(line);
        int lineCenter = (lineTop + lineBottom) / 2;

        int scrollViewHeight = bind.nowPlayingSongLyricsSrollView.getHeight();
        int scroll = lineCenter - scrollViewHeight / 2;

        return Math.max(scroll, 0);
    }
}
