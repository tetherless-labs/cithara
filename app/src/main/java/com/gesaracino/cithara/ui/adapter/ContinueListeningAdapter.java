package com.gesaracino.cithara.ui.adapter;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.ItemHomeContinueListeningBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.library.server.ActiveServer;
import com.gesaracino.cithara.repository.AlbumRepository;
import com.gesaracino.cithara.service.MediaManager;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.ui.feedback.OfflineNotice;
import com.gesaracino.cithara.ui.offline.ServerWaitText;
import com.gesaracino.cithara.util.Delayer;
import com.gesaracino.cithara.util.OfflinePlayability;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.ResumeStart;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public class ContinueListeningAdapter extends RecyclerView.Adapter<ContinueListeningAdapter.ViewHolder> {
    // The offline playability check reads Room and the caches: never on the main thread.
    private static final ExecutorService OFFLINE_CHECK = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Delayer MAIN_DELAYER = (millis, task) -> MAIN.postDelayed(task, millis);

    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private List<Preferences.ResumePoint> items = Collections.emptyList();

    public ContinueListeningAdapter(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture) {
        this.mediaBrowserListenableFuture = mediaBrowserListenableFuture;
    }

    /** The MediaBrowser future may not exist yet at construction; refresh it once available. */
    public void setMediaBrowserFuture(ListenableFuture<MediaBrowser> future) {
        this.mediaBrowserListenableFuture = future;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemHomeContinueListeningBinding binding =
                ItemHomeContinueListeningBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        holder.bind(items.get(position));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    public void setItems(List<Preferences.ResumePoint> resumePoints) {
        this.items = resumePoints;
        notifyDataSetChanged();
    }

    class ViewHolder extends RecyclerView.ViewHolder {
        private final ItemHomeContinueListeningBinding binding;

        ViewHolder(ItemHomeContinueListeningBinding binding) {
            super(binding.getRoot());
            this.binding = binding;

            itemView.setOnClickListener(v -> {
                int pos = getBindingAdapterPosition();
                if (pos < 0 || pos >= items.size()) return;
                resume(items.get(pos));
            });
        }

        void bind(Preferences.ResumePoint resumePoint) {
            binding.continueListeningTitleLabel.setText(resumePoint.getTitle());
            binding.continueListeningAlbumLabel.setText(resumePoint.getAlbum());
            // The position is shown as a bar; screen readers hear it as text, after the title and album
            // that the description replaces.
            StringBuilder description = new StringBuilder();
            for (String part : new String[]{resumePoint.getTitle(), resumePoint.getAlbum()}) {
                if (part != null && !part.isEmpty()) description.append(part).append(", ");
            }
            description.append(itemView.getContext().getString(R.string.home_continue_listening_resume_at, formatPosition(resumePoint.getPosition())));
            itemView.setContentDescription(description);
            long duration = resumePoint.getDurationMs();
            if (duration > 0) {
                long progress = Math.min(Math.max(resumePoint.getPosition(), 0L), duration) * binding.continueListeningProgress.getMax() / duration;
                binding.continueListeningProgress.setProgressCompat((int) progress, false);
                binding.continueListeningProgress.setVisibility(View.VISIBLE);
            } else {
                binding.continueListeningProgress.setVisibility(View.GONE);
            }

            // Artwork via the same CustomGlideRequest path the album/artist adapters use
            // (resolves coverArtId to a server getCoverArt URL), else the placeholder.
            if (resumePoint.getCoverArtId() != null) {
                CustomGlideRequest.Builder
                        .from(itemView.getContext(), resumePoint.getCoverArtId(), CustomGlideRequest.ResourceType.Album)
                        .build()
                        .into(binding.continueListeningCoverImageView);
            } else {
                binding.continueListeningCoverImageView.setImageResource(R.drawable.ic_placeholder_album);
            }
        }

        private void resume(Preferences.ResumePoint resumePoint) {
            if (mediaBrowserListenableFuture == null) return;
            String albumId = resumePoint.getAlbumId();
            Context context = itemView.getContext();
            AlbumRepository albums = new AlbumRepository();
            // Progress at once, then playback or a message within ResumeStart.SERVER_WAIT_MILLIS, also
            // when the app does not yet know the server is not answering (OUX-3.03). The album request
            // keeps the normal timeouts: a slow server is waited for, not given up on. Resume the track,
            // then keep going through the rest of the album/book (DSub-style).
            new ResumeStart(
                    MAIN_DELAYER,
                    () -> ActionFeedback.show(activityOf(context), R.string.section_loading),
                    (onTracks, onGone, onSaved, onFailed) -> albums.getAlbumTracksOrGone(albumId, onTracks, onGone, onSaved, onFailed),
                    (onTracks, onNone) -> albums.getSavedAlbumTracks(albumId, onTracks, onNone),
                    (onTracks, onSong, onNone) -> albums.getSavedAlbumTracks(albumId,
                            saved -> loadPlayable(context, resumePoint, saved, onTracks, onSong, onNone),
                            () -> loadPlayable(context, resumePoint, Collections.emptyList(), onTracks, onSong, onNone)),
                    tracks -> startAlbum(tracks, resumePoint),
                    () -> playSingle(resumePoint),
                    () -> playSingleOffline(resumePoint),
                    () -> ServerWaitText.load(context, text -> ActionFeedback.show(activityOf(context), text)),
                    resumePoint.getId(),
                    MediaManager::nextQueueGeneration,
                    MediaManager::queueGeneration,
                    OfflineNotice::isOffline
            ).start(albumId != null, OfflineNotice.isOffline());
        }

        /**
         * What plays from the phone: the saved tracks that do, else the card's song if it does, else none.
         * The check reads Room and the caches, so it runs off the main thread; the answer comes back on it.
         */
        @OptIn(markerClass = UnstableApi.class)
        private void loadPlayable(Context context, Preferences.ResumePoint resumePoint, List<Child> saved,
                                  Consumer<List<Child>> onTracks, Runnable onSong, Runnable onNone) {
            OFFLINE_CHECK.execute(() -> {
                List<Child> playable = new ArrayList<>();
                boolean songPlayable = false;
                try {
                    String serverId = ActiveServer.current();
                    if (serverId != null) {
                        OfflinePlayability check = OfflinePlayability.create(context);
                        Set<String> ids = saved.isEmpty() ? Collections.emptySet() : check.playableOffline(serverId, saved);
                        for (Child track : saved) if (ids.contains(track.getId())) playable.add(track);
                        if (playable.isEmpty()) {
                            Child child = new Child(resumePoint.getId());
                            child.setTitle(resumePoint.getTitle());
                            child.setAlbum(resumePoint.getAlbum());
                            child.setArtist(resumePoint.getArtist());
                            songPlayable = check.isPlayableOffline(serverId, resumePoint.getId(), child);
                        }
                    }
                } catch (RuntimeException e) {
                    playable.clear();
                    songPlayable = false;
                }
                final boolean song = songPlayable;
                itemView.post(() -> {
                    if (!playable.isEmpty()) onTracks.accept(playable);
                    else if (song) onSong.run();
                    else onNone.run();
                });
            });
        }

        private void startAlbum(List<Child> tracks, Preferences.ResumePoint resumePoint) {
            int index = 0;
            long position = 0;
            for (int i = 0; i < tracks.size(); i++) {
                if (resumePoint.getId().equals(tracks.get(i).getId())) {
                    index = i;
                    position = resumePoint.getPosition();
                    tracks.get(i).setType(resumePoint.getType());
                    break;
                }
            }
            MediaManager.startQueue(mediaBrowserListenableFuture, tracks, index, position);
        }

        /** The track alone, when it can play with no server; the offline message otherwise. */
        @OptIn(markerClass = UnstableApi.class)
        private void playSingleOffline(Preferences.ResumePoint resumePoint) {
            final Context context = itemView.getContext();
            OFFLINE_CHECK.execute(() -> {
                boolean playable;
                try {
                    String serverId = ActiveServer.current();
                    Child child = new Child(resumePoint.getId());
                    child.setTitle(resumePoint.getTitle());
                    child.setAlbum(resumePoint.getAlbum());
                    child.setArtist(resumePoint.getArtist());
                    playable = serverId != null
                            && OfflinePlayability.create(context).isPlayableOffline(serverId, resumePoint.getId(), child);
                } catch (RuntimeException e) {
                    playable = false;
                }
                final boolean canPlay = playable;
                itemView.post(() -> {
                    if (canPlay) {
                        playSingle(resumePoint);
                    } else {
                        ActionFeedback.show(activityOf(context), R.string.action_needs_server_offline);
                    }
                });
            });
        }

        @Nullable
        private Activity activityOf(Context context) {
            while (context instanceof ContextWrapper) {
                if (context instanceof Activity) return (Activity) context;
                context = ((ContextWrapper) context).getBaseContext();
            }
            return null;
        }

        private void playSingle(Preferences.ResumePoint resumePoint) {
            // A minimal Child with just the id is enough to stream; pass the saved position
            // explicitly so only an explicit resume seeks, never a normal queue start.
            Child child = new Child(resumePoint.getId());
            child.setTitle(resumePoint.getTitle());
            child.setAlbum(resumePoint.getAlbum());
            child.setArtist(resumePoint.getArtist());
            child.setAlbumId(resumePoint.getAlbumId());
            child.setCoverArtId(resumePoint.getCoverArtId());
            child.setType(resumePoint.getType());
            MediaManager.startQueue(mediaBrowserListenableFuture, Collections.singletonList(child), 0, resumePoint.getPosition());
        }
    }

    private static String formatPosition(long ms) {
        long total = ms / 1000;
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        if (h > 0) return String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(java.util.Locale.US, "%d:%02d", m, s);
    }
}
