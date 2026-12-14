package com.gesaracino.cithara.ui.adapter;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Filter;
import android.widget.Filterable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.content.res.ResourcesCompat;
import androidx.lifecycle.LifecycleOwner;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.recyclerview.widget.AsyncListDiffer;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.ItemHorizontalTrackBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.lan.LanRemoteSession;
import com.gesaracino.cithara.library.rating.SongRatingProjection;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.subsonic.models.DiscTitle;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.DownloadUtil;
import com.gesaracino.cithara.util.ExternalAudioReader;
import com.gesaracino.cithara.util.MappingUtil;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.FavoriteRegistry;
import com.gesaracino.cithara.util.UnavailableOfflineRows;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;

@UnstableApi
public class SongHorizontalAdapter extends RecyclerView.Adapter<SongHorizontalAdapter.ViewHolder> implements Filterable, StandardViewTypeAdapter {
    private static final String PAYLOAD_RATING = "payload_rating";

    private final ClickCallback click;
    // The phone's own song ratings (SongRatingProjection); empty until the first delivery.
    private Map<String, Integer> songRatings = Collections.emptyMap();
    private final boolean showCoverArt;
    private final boolean showAlbum;
    private AlbumID3 album;

    private List<Child> songsFull;
    private int totalDiscs;
    private final AsyncListDiffer<Child> differ = new AsyncListDiffer<>(this, new DiffUtil.ItemCallback<Child>() {
        @Override
        public boolean areItemsTheSame(@NonNull Child oldItem, @NonNull Child newItem) {
            return Objects.equals(oldItem.getId(), newItem.getId());
        }

        @Override
        public boolean areContentsTheSame(@NonNull Child oldItem, @NonNull Child newItem) {
            return Objects.equals(oldItem, newItem);
        }
    });

    private String currentFilter;
    private String currentSortOrder;

    private String currentPlayingId;
    private boolean isPlaying;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    // OUX-3.03: the ids whose rows are dimmed (offline only) and, once enabled, what works them out.
    private Set<String> unavailableOffline = Collections.emptySet();
    @Nullable
    private UnavailableOfflineRows offlineRows;

    private final Filter filtering = new Filter() {
        @Override
        protected FilterResults performFiltering(CharSequence constraint) {
            List<Child> filteredList = new ArrayList<>();

            if (constraint == null || constraint.length() == 0) {
                currentFilter = "";
                filteredList.addAll(songsFull);
            } else {
                String filterPattern = constraint.toString().toLowerCase().trim();
                currentFilter = filterPattern;

                for (Child item : songsFull) {
                    if (item.getTitle().toLowerCase().contains(filterPattern)) {
                        filteredList.add(item);
                    }
                }
            }

            applySort(filteredList, currentSortOrder);

            FilterResults results = new FilterResults();
            results.values = filteredList;

            return results;
        }

        @Override
        protected void publishResults(CharSequence constraint, FilterResults results) {
            List<Child> newSongs = (List<Child>) results.values;
            // The playing song's rows may have moved: they are found again in the list just committed.
            differ.submitList(newSongs, () -> {
                for (int pos : positionsOf(currentIds(), currentPlayingId)) {
                    notifyItemChanged(pos, "payload_playback");
                }
            });
        }
    };

    public SongHorizontalAdapter(LifecycleOwner lifecycleOwner, ClickCallback click, boolean showCoverArt, boolean showAlbum, AlbumID3 album) {
        this.click = click;
        this.showCoverArt = showCoverArt;
        this.showAlbum = showAlbum;
        this.songsFull = Collections.emptyList();
        this.currentFilter = "";
        this.album = album;
        setHasStableIds(false);

        if (lifecycleOwner != null) {
            MappingUtil.observeExternalAudioRefresh(lifecycleOwner, this::handleExternalAudioRefresh);
            if (Preferences.showItemRating()) {
                SongRatingProjection.observe().observe(lifecycleOwner, this::setSongRatings);
            }
        }
    }

    /** The phone's own song ratings changed: rebind only the rating views of the rows. */
    void setSongRatings(@Nullable Map<String, Integer> ratings) {
        Map<String, Integer> next = ratings != null ? ratings : Collections.emptyMap();
        if (songRatings.equals(next)) return;
        songRatings = next;
        if (getItemCount() > 0) notifyItemRangeChanged(0, getItemCount(), PAYLOAD_RATING);
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemHorizontalTrackBinding view = ItemHorizontalTrackBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && payloads.contains(PAYLOAD_RATING)) {
            bindRating(holder, differ.getCurrentList().get(position));
            if (payloads.contains("payload_playback")) {
                bindPlaybackState(holder, differ.getCurrentList().get(position));
            }
        } else if (!payloads.isEmpty() && payloads.contains("payload_playback")) {
            bindPlaybackState(holder, differ.getCurrentList().get(position));
        } else {
            super.onBindViewHolder(holder, position, payloads);
        }
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Child song = differ.getCurrentList().get(position);

        holder.item.searchResultSongTitleTextView.setText(song.getTitle());

        String duration = MusicUtil.getReadableDurationString(song.getDuration(), false);
        String quality = MusicUtil.getReadableAudioQualityString(song);
        if (!showAlbum && album != null && !AlbumTrackRows.showArtist(song.getArtist(), album.getArtist())) {
            // On the album's own page the album artist is already in the header: just the length.
            holder.item.searchResultSongSubtitleTextView.setText(quality.isEmpty() ? duration : duration + "  " + quality);
        } else {
            holder.item.searchResultSongSubtitleTextView.setText(
                    holder.itemView.getContext().getString(
                            R.string.song_subtitle_formatter,
                            this.showAlbum ?
                                    song.getAlbum() :
                                    song.getArtist(),
                            duration,
                            quality
                    )
            );
        }

        holder.item.trackNumberTextView.setText(MusicUtil.getReadableTrackNumber(holder.itemView.getContext(), song.getTrack()));

        if (Preferences.getDownloadDirectoryUri() == null) {
            if (DownloadUtil.getDownloadTracker(holder.itemView.getContext()).isDownloaded(song.getId())) {
                holder.item.searchResultDownloadIndicatorImageView.setVisibility(View.VISIBLE);
            } else {
                holder.item.searchResultDownloadIndicatorImageView.setVisibility(View.GONE);
            }
        } else {
            if (ExternalAudioReader.getUri(song) != null) {
                holder.item.searchResultDownloadIndicatorImageView.setVisibility(View.VISIBLE);
            } else {
                holder.item.searchResultDownloadIndicatorImageView.setVisibility(View.GONE);
            }
        }

        if (showCoverArt) CustomGlideRequest.Builder
                .from(holder.itemView.getContext(), song.getCoverArtId(), CustomGlideRequest.ResourceType.Song)
                .build()
                .into(holder.item.songCoverImageView);

        holder.item.trackNumberTextView.setVisibility(showCoverArt ? View.INVISIBLE : View.VISIBLE);
        holder.item.songCoverImageView.setVisibility(showCoverArt ? View.VISIBLE : View.INVISIBLE);

        // A disc header only means something when the album has more than one disc.
        if (!showCoverArt && AlbumTrackRows.showDiscHeader(differ.getCurrentList(), position, totalDiscs)) {
            holder.item.discTitleTextView.setText(holder.itemView.getContext().getString(R.string.disc_titleless, differ.getCurrentList().get(position).getDiscNumber().toString()));
            holder.item.differentDiskDividerSector.setVisibility(View.VISIBLE);
            holder.item.discTitleTextView.setVisibility(View.VISIBLE);
            holder.item.differentDiskDivider.setVisibility(View.VISIBLE);

            if (album != null && album.getDiscTitles() != null) {
                Optional<DiscTitle> discTitle = album.getDiscTitles().stream().filter(title -> Objects.equals(title.getDisc(), differ.getCurrentList().get(position).getDiscNumber())).findFirst();

                if (discTitle.isPresent() && discTitle.get().getDisc() != null && discTitle.get().getTitle() != null && !discTitle.get().getTitle().isEmpty()) {
                    holder.item.discTitleTextView.setText(holder.itemView.getContext().getString(R.string.disc_titlefull, discTitle.get().getDisc().toString() , discTitle.get().getTitle()));
                }
            }
        } else {
            holder.item.differentDiskDividerSector.setVisibility(View.GONE);
        }

        bindRating(holder, song);
        bindPlaybackState(holder, song);
        applyOfflineAvailability(holder.itemView, song.getTitle(), unavailableOffline.contains(song.getId()));
    }

    /**
     * The rating (and favourite heart) of a row, when "Show item rating" is on. The rating comes from the phone's own
     * rating rows first (see {@link #resolveRating}), so a rating made here shows on every list at once.
     * Residual risk: a confirmed row can be older than a list freshly fetched from the server when the song was
     * rated on another device and this screen does not refresh rows; the row wins, as it already does in the
     * player and the queue.
     */
    void bindRating(@NonNull ViewHolder holder, @NonNull Child song) {
        if (!Preferences.showItemRating()) {
            holder.item.ratingIndicatorImageView.setVisibility(View.GONE);
            return;
        }
        boolean isStarred = FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, song.getId(), song.getStarred() != null);
        Integer rating = resolveRating(songRatings, song.getId(), song.getUserRating());
        boolean hasStars = rating != null;
        holder.item.ratingIndicatorImageView.setVisibility(isStarred || hasStars ? View.VISIBLE : View.GONE);

        holder.item.preferredIcon.setVisibility(isStarred ? View.VISIBLE : View.GONE);
        holder.item.ratingBarLayout.setVisibility(hasStars ? View.VISIBLE : View.GONE);

        if (hasStars) {
            android.content.Context context = holder.itemView.getContext();
            holder.item.oneStarIcon.setImageDrawable(AppCompatResources.getDrawable(context, rating >= 1 ? R.drawable.ic_star : R.drawable.ic_star_outlined));
            holder.item.twoStarIcon.setImageDrawable(AppCompatResources.getDrawable(context, rating >= 2 ? R.drawable.ic_star : R.drawable.ic_star_outlined));
            holder.item.threeStarIcon.setImageDrawable(AppCompatResources.getDrawable(context, rating >= 3 ? R.drawable.ic_star : R.drawable.ic_star_outlined));
            holder.item.fourStarIcon.setImageDrawable(AppCompatResources.getDrawable(context, rating >= 4 ? R.drawable.ic_star : R.drawable.ic_star_outlined));
            holder.item.fiveStarIcon.setImageDrawable(AppCompatResources.getDrawable(context, rating >= 5 ? R.drawable.ic_star : R.drawable.ic_star_outlined));
        }
    }

    /**
     * The stars to show for a song: the phone's confirmed-or-pending value when it is not null, otherwise the list's
     * own value. A null in the rows means either "never confirmed" (a first rating that was refused) or "the server
     * reported no rating" (recordServerRatings with a null userRating); in both cases the row falls back to the
     * list's value, which is what song rows showed before the overlay existed, so neither case is worse than before.
     * A 0 means "no stars" and does not fall back. Null result when no stars are shown: no rating, or 0.
     */
    @Nullable
    static Integer resolveRating(@NonNull Map<String, Integer> rows, @Nullable String songId, @Nullable Integer listRating) {
        Integer row = songId != null ? rows.get(songId) : null;
        Integer effective = row != null ? row : listRating;
        return effective != null && effective > 0 ? effective : null;
    }

    /**
     * OUX-3.03: a row whose song cannot play offline is dimmed and says so. The description keeps the title in front,
     * since it replaces what a screen reader would read from the row's children; the row stays focusable and
     * clickable (a tap starts the queue at the next song that can play). A rebound row that can play is restored,
     * as rows are reused.
     */
    static void applyOfflineAvailability(@NonNull View row, @Nullable String title, boolean unavailable) {
        if (!unavailable) {
            row.setAlpha(1f);
            row.setContentDescription(null);
            return;
        }
        android.content.Context context = row.getContext();
        row.setAlpha(ResourcesCompat.getFloat(context.getResources(), R.dimen.unavailable_offline_alpha));
        String text = context.getString(R.string.song_unavailable_offline);
        row.setContentDescription(title == null || title.isEmpty() ? text : title + ", " + text);
    }

    /** Dims the rows of the songs that cannot play offline. Called by the owner of the list (empty while online). */
    public void setUnavailableOffline(@NonNull Set<String> ids) {
        if (unavailableOffline.equals(ids)) return;
        unavailableOffline = ids;
        notifyDataSetChanged();
    }

    /**
     * Turns the dimming on for this list (the album page): the adapter then works out which songs cannot play
     * offline on its own, for every list it is given and whenever the app goes offline or back.
     */
    public void enableOfflineDimming(@NonNull LifecycleOwner lifecycleOwner) {
        offlineRows = UnavailableOfflineRows.create(lifecycleOwner, this::setUnavailableOffline);
        offlineRows.observeOfflineState();
        offlineRows.setSongs(songsFull);
    }

    private void handleExternalAudioRefresh() {
        if (Preferences.getDownloadDirectoryUri() != null) {
            notifyDataSetChanged();
        }
    }

    private void bindPlaybackState(@NonNull ViewHolder holder, @NonNull Child song) {
        boolean isCurrent = currentPlayingId != null && currentPlayingId.equals(song.getId());

        if (isCurrent) {
            holder.item.playPauseIcon.setVisibility(View.VISIBLE);
            if (isPlaying) {
                holder.item.playPauseIcon.setImageResource(R.drawable.ic_pause);
            } else {
                holder.item.playPauseIcon.setImageResource(R.drawable.ic_play);
            }
            if (!showCoverArt) {
                holder.item.trackNumberTextView.setVisibility(View.INVISIBLE);
            } else {
                holder.item.coverArtOverlay.setVisibility(View.VISIBLE);
            }
        } else {
            holder.item.playPauseIcon.setVisibility(View.INVISIBLE);
            if (!showCoverArt) {
                holder.item.trackNumberTextView.setVisibility(View.VISIBLE);
            } else {
                holder.item.coverArtOverlay.setVisibility(View.INVISIBLE);
            }
        }
    }

    @Override
    public int getItemCount() {
        return differ.getCurrentList().size();
    }

    @Override
    public void onViewRecycled(@NonNull ViewHolder holder) {
        super.onViewRecycled(holder);
        android.content.Context context = holder.itemView.getContext();
        // RecyclerView ends row animations while the activity is torn down and recycles the
        // views then; Glide.with() throws on a destroyed activity (its RequestManager already
        // cancelled the request in onDestroy, so there is nothing left to clear).
        if (isActivityDestroyed(context)) return;
        com.bumptech.glide.Glide.with(context).clear(holder.item.songCoverImageView);
    }

    /** True when the activity behind this context (through any ContextWrappers) is destroyed. */
    static boolean isActivityDestroyed(android.content.Context context) {
        while (context instanceof android.content.ContextWrapper) {
            if (context instanceof Activity) return ((Activity) context).isDestroyed();
            context = ((android.content.ContextWrapper) context).getBaseContext();
        }
        return false;
    }


    /**
     * A newer instance of the album this list belongs to (a refresh): the adapter, and with it the
     * scroll position, stays. Rows are rebound only when the disc titles they show changed.
     */
    public void setAlbum(AlbumID3 album) {
        List<String> before = discTitleTexts(this.album);
        this.album = album;
        if (!before.equals(discTitleTexts(album))) notifyDataSetChanged();
    }

    private static List<String> discTitleTexts(AlbumID3 album) {
        List<String> texts = new ArrayList<>();
        if (album == null || album.getDiscTitles() == null) return texts;
        for (DiscTitle title : album.getDiscTitles()) texts.add(title.getDisc() + ":" + title.getTitle());
        return texts;
    }

    public void setItems(List<Child> songs) {
        this.songsFull = songs != null ? songs : Collections.emptyList();
        this.totalDiscs = AlbumTrackRows.discCount(songsFull);
        filtering.filter(currentFilter);
        if (offlineRows != null) offlineRows.setSongs(songsFull);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    /**
     * The playing song and whether it plays. The rows of the song that played before and of the one that
     * plays now are rebound, both found in the list as it is now: positions remembered from an earlier
     * call can be stale (that call may have come before the list was loaded), and then the old song's
     * row kept its pause icon next to the new one's.
     */
    public void setPlaybackState(String mediaId, boolean playing) {
        String oldId = this.currentPlayingId;
        boolean oldPlaying = this.isPlaying;

        this.currentPlayingId = mediaId;
        this.isPlaying = playing;

        if (Objects.equals(oldId, mediaId) && oldPlaying == playing) return;

        for (int pos : playbackRowsToRebind(currentIds(), oldId, mediaId)) {
            notifyItemChanged(pos, "payload_playback");
        }
    }

    private List<String> currentIds() {
        List<Child> current = differ.getCurrentList();
        List<String> ids = new ArrayList<>(current.size());
        for (Child song : current) ids.add(song.getId());
        return ids;
    }

    /** The positions of {@code ids} that hold {@code id}; none for a null id. */
    static List<Integer> positionsOf(List<String> ids, @Nullable String id) {
        if (id == null) return Collections.emptyList();
        List<Integer> positions = new ArrayList<>();
        for (int i = 0; i < ids.size(); i++) {
            if (id.equals(ids.get(i))) positions.add(i);
        }
        return positions;
    }

    /**
     * The rows whose play/pause icon changes when the playing song goes from {@code oldId} to {@code newId}:
     * every row of either song in {@code ids} (a song can be in a list twice), in order, each once.
     */
    static List<Integer> playbackRowsToRebind(List<String> ids, @Nullable String oldId, @Nullable String newId) {
        java.util.TreeSet<Integer> rows = new java.util.TreeSet<>(positionsOf(ids, oldId));
        rows.addAll(positionsOf(ids, newId));
        return new ArrayList<>(rows);
    }

    @Override
    public Filter getFilter() {
        return filtering;
    }

    public Child getItem(int id) {
        return differ.getCurrentList().get(id);
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemHorizontalTrackBinding item;

        ViewHolder(ItemHorizontalTrackBinding item) {
            super(item.getRoot());

            this.item = item;

            itemView.setOnClickListener(v -> onClick());
            itemView.setOnLongClickListener(v -> onLongClick());

            item.searchResultSongMoreButton.setOnClickListener(v -> onLongClick());
        }

        public void onClick() {
            int pos = getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION) return;
            Child tappedSong = differ.getCurrentList().get(pos);

            Bundle bundle = new Bundle();
            bundle.putParcelableArrayList(Constants.TRACKS_OBJECT, new ArrayList<>(MusicUtil.limitPlayableMedia(differ.getCurrentList(), getBindingAdapterPosition())));
            bundle.putInt(Constants.ITEM_POSITION, MusicUtil.getPlayableMediaPosition(differ.getCurrentList(), getBindingAdapterPosition()));

            if (LanRemoteSession.isActive()) {
                // The local song ID can remain selected after taking control of
                // another phone. Never resume that paused local player here.
                if (tappedSong.getId().equals(LanRemoteSession.current().getMediaId())) {
                    LanRemoteSession.command(LanRemoteSession.current().getPlayWhenReady() ? "pause" : "play");
                } else {
                    click.onMediaClick(bundle);
                }
            } else if (tappedSong.getId().equals(currentPlayingId)) {
                Log.i("SongHorizontalAdapter", "Tapping on currently playing song, toggling playback");
                try{
                    MediaBrowser mediaBrowser = mediaBrowserListenableFuture.get();
                    Log.i("SongHorizontalAdapter", "MediaBrowser retrieved, isPlaying: " + isPlaying);
                    if (isPlaying) {
                        mediaBrowser.pause();
                    } else {
                        mediaBrowser.play();
                    }
                } catch (ExecutionException | InterruptedException e) {
                    Log.e("SongHorizontalAdapter", "Error getting MediaBrowser", e);
                }
            } else {
                click.onMediaClick(bundle);
            }
        }

        private boolean onLongClick() {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.TRACK_OBJECT, differ.getCurrentList().get(getBindingAdapterPosition()));
            bundle.putInt(Constants.ITEM_POSITION, getBindingAdapterPosition());

            click.onMediaLongClick(bundle);

            return true;
        }
    }

    public void sort(String order) {
        currentSortOrder = order;
        filtering.filter(currentFilter);
    }

    private static void applySort(List<Child> list, String order) {
        if (order == null) return;
        switch (order) {
            case Constants.MEDIA_BY_TITLE:
                list.sort(Comparator.comparing(Child::getTitle, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)));
                break;
            case Constants.MEDIA_MOST_RECENTLY_STARRED:
                list.sort(Comparator.comparing(Child::getStarred, Comparator.nullsLast(Comparator.reverseOrder())));
                break;
            case Constants.MEDIA_LEAST_RECENTLY_STARRED:
                list.sort(Comparator.comparing(Child::getStarred, Comparator.nullsLast(Comparator.naturalOrder())));
                break;
        }
    }

    public void setMediaBrowserListenableFuture(ListenableFuture<MediaBrowser> mediaBrowserListenableFuture) {
        this.mediaBrowserListenableFuture = mediaBrowserListenableFuture;
    }
}
