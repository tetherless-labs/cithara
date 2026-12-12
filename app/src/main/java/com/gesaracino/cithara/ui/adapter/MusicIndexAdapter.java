package com.gesaracino.cithara.ui.adapter;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.media3.common.util.UnstableApi;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.databinding.ItemLibraryMusicIndexBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.helper.recyclerview.FastScrollbar;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.subsonic.models.Artist;
import com.gesaracino.cithara.util.Constants;

import java.util.Collections;
import java.util.List;

@UnstableApi
public class MusicIndexAdapter extends RecyclerView.Adapter<MusicIndexAdapter.ViewHolder> implements FastScrollbar.BubbleTextGetter {
    private final ClickCallback click;

    private List<Artist> artists;

    public MusicIndexAdapter(ClickCallback click) {
        this.click = click;
        this.artists = Collections.emptyList();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemLibraryMusicIndexBinding view = ItemLibraryMusicIndexBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(ViewHolder holder, int position) {
        Artist artist = artists.get(position);

        holder.item.musicIndexTitleTextView.setText(artist.getName());

        // An index row has no cover art id (the server's index gives a name, not a coverArt value),
        // so no request is made: a null id shows the placeholder of the type (MEDIA-008).
        CustomGlideRequest.Builder
                .from(holder.itemView.getContext(), null, CustomGlideRequest.ResourceType.Directory)
                .build()
                .into(holder.item.musicIndexCoverImageView);
    }

    @Override
    public int getItemCount() {
        return artists.size();
    }

    public void setItems(List<Artist> artists) {
        this.artists = artists;
        notifyDataSetChanged();
    }

    @Override
    public String getTextToShowInBubble(int pos) {
        if (artists == null || artists.isEmpty()) return null;

        // An artist without a name has no letter: the bubble shows nothing.
        String name = artists.get(pos).getName();
        return name != null && !name.isEmpty() ? Character.toString(name.toUpperCase().charAt(0)) : null;
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemLibraryMusicIndexBinding item;

        ViewHolder(ItemLibraryMusicIndexBinding item) {
            super(item.getRoot());

            this.item = item;

            itemView.setOnClickListener(v -> onClick());
            item.musicIndexMoreButton.setOnClickListener(v -> onClick());
            item.musicIndexPlayButton.setOnClickListener(v -> onPlayClick());
        }

        public void onClick() {
            Bundle bundle = new Bundle();
            bundle.putString(Constants.MUSIC_DIRECTORY_ID, artists.get(getBindingAdapterPosition()).getId());
            click.onMusicIndexClick(bundle);
        }

        public void onPlayClick() {
            Bundle bundle = new Bundle();
            bundle.putString(Constants.MUSIC_DIRECTORY_ID, artists.get(getBindingAdapterPosition()).getId());
            click.onMusicIndexPlay(bundle);
        }
    }
}
