package com.gesaracino.cithara.ui.adapter;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.databinding.ItemAlbumCarouselBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.subsonic.models.AlbumID3;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.Preferences;
import com.gesaracino.cithara.util.TileSizeManager;

import java.util.Collections;
import java.util.List;

public class AlbumCarouselAdapter extends RecyclerView.Adapter<AlbumCarouselAdapter.ViewHolder> {
    private final ClickCallback click;
    private List<AlbumID3> albums;
    private boolean showArtist;
    private int sizePx = 400;

    public AlbumCarouselAdapter(ClickCallback click, boolean showArtist) {
        this.click = click;
        this.albums = Collections.emptyList();
        this.showArtist = showArtist;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemAlbumCarouselBinding view = ItemAlbumCarouselBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        TileSizeManager.getInstance().calculateTileSize(parent.getContext());
        sizePx = TileSizeManager.getInstance().getTileSizePx(parent.getContext());
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {

        ViewGroup.LayoutParams lp = holder.item.albumCoverImageView.getLayoutParams();
        lp.width = sizePx;
        lp.height = sizePx;
        holder.item.albumCoverImageView.setLayoutParams(lp);

        AlbumID3 album = albums.get(position);

        // The year is shown only when "Show album year" is on and the album has one.
        boolean showYear = Preferences.getAlbumYearVisible() && album.getYear() > 0;

        if (showArtist) {
            // Appears On: the album's artist is the second line.
            String albumName = showYear ? album.getName() + " (" + album.getYear() + ")" : album.getName();
            holder.item.albumNameLabel.setText(albumName);
            holder.item.artistNameLabel.setText(album.getArtist());
            holder.item.artistNameLabel.setVisibility(View.VISIBLE);
        } else {
            // The artist's own albums: the year is the second line, nothing when hidden or unknown.
            holder.item.albumNameLabel.setText(album.getName());
            holder.item.artistNameLabel.setText(showYear ? String.valueOf(album.getYear()) : "");
            holder.item.artistNameLabel.setVisibility(showYear ? View.VISIBLE : View.GONE);
        }

        CustomGlideRequest.Builder
                .from(holder.itemView.getContext(), album.getCoverArtId(), CustomGlideRequest.ResourceType.Album)
                .build()
                .into(holder.item.albumCoverImageView);
    }

    @Override
    public int getItemCount() {
        return albums.size();
    }

    public void setItems(List<AlbumID3> albums) {
        this.albums = albums;
        notifyDataSetChanged();
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemAlbumCarouselBinding item;

        ViewHolder(ItemAlbumCarouselBinding item) {
            super(item.getRoot());
            this.item = item;

            itemView.setOnClickListener(v -> {
                Bundle bundle = new Bundle();
                bundle.putParcelable(Constants.ALBUM_OBJECT, albums.get(getBindingAdapterPosition()).strippedForNav());
                click.onAlbumClick(bundle);
            });

            itemView.setOnLongClickListener(v -> onLongClick());
            item.albumCardMoreButton.setOnClickListener(v -> onLongClick());
        }

        private boolean onLongClick() {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.ALBUM_OBJECT, albums.get(getBindingAdapterPosition()).strippedForNav());
            click.onAlbumLongClick(bundle);
            return true;
        }
    }
}
