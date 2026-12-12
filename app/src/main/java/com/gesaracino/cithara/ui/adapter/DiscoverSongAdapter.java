package com.gesaracino.cithara.ui.adapter;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateDecelerateInterpolator;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.databinding.ItemHomeDiscoverSongBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.subsonic.models.Child;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MotionPreference;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.TileSizeManager;

import java.util.Collections;
import java.util.List;

public class DiscoverSongAdapter extends RecyclerView.Adapter<DiscoverSongAdapter.ViewHolder> {
    private final ClickCallback click;

    private List<Child> songs;

    private int widthPx = 800;
    private int heightPx = 400;

    public DiscoverSongAdapter(ClickCallback click) {
        this.click = click;
        this.songs = Collections.emptyList();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemHomeDiscoverSongBinding view = ItemHomeDiscoverSongBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);

        TileSizeManager.getInstance().calculateDiscoverSize(parent.getContext());
        widthPx  = TileSizeManager.getInstance().getDiscoverWidthPx(parent.getContext());;
        heightPx = TileSizeManager.getInstance().getDiscoverHeightPx(parent.getContext());;

        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(ViewHolder holder, int position) {
        ViewGroup.LayoutParams lp = holder.item.discoverSongCoverImageView.getLayoutParams();
        lp.width = widthPx;
        lp.height = heightPx;
        holder.item.discoverSongCoverImageView.setLayoutParams(lp);

        Child song = songs.get(position);

        holder.item.titleDiscoverSongLabel.setText(song.getTitle());
        holder.item.albumDiscoverSongLabel.setText(song.getAlbum());

        CustomGlideRequest.Builder
                .from(holder.itemView.getContext(), song.getCoverArtId(), CustomGlideRequest.ResourceType.Song)
                .build()
                .into(holder.item.discoverSongCoverImageView);
    }

    @Override
    public void onViewAttachedToWindow(@NonNull ViewHolder holder) {
        super.onViewAttachedToWindow(holder);
        startAnimation(holder);
    }

    @Override
    public void onViewDetachedFromWindow(@NonNull ViewHolder holder) {
        super.onViewDetachedFromWindow(holder);
        // #777: cancel the long (20s) scale animation when the row leaves the window.
        // A running ViewPropertyAnimator is referenced by the global AnimationHandler,
        // which would otherwise retain this ImageView — and, via View.mContext, the
        // whole destroyed MainActivity and its cover-art bitmaps — until the app OOMs.
        holder.item.discoverSongCoverImageView.animate().cancel();
    }

    @Override
    public int getItemCount() {
        return songs.size();
    }

    public void setItems(List<Child> songs) {
        this.songs = songs;
        notifyDataSetChanged();
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemHomeDiscoverSongBinding item;

        ViewHolder(ItemHomeDiscoverSongBinding item) {
            super(item.getRoot());

            this.item = item;

            itemView.setOnClickListener(v -> onClick());

            itemView.setOnLongClickListener(v -> {
                onLongClick();
                return true;
            });

            item.discoverSongMoreButton.setOnClickListener(v -> onLongClick());
        }

        public void onClick() {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.TRACK_OBJECT, songs.get(getBindingAdapterPosition()));
            bundle.putBoolean(Constants.MEDIA_MIX, true);

            click.onMediaClick(bundle);
        }

        private boolean onLongClick() {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.TRACK_OBJECT, songs.get(getBindingAdapterPosition()));
            click.onMediaLongClick(bundle);
            return true;
        }
    }

    private void startAnimation(ViewHolder holder) {
        // Reduced motion: leave the cover still (and reset a zoom left by a recycled row).
        if (!MotionPreference.animationsEnabled(holder.itemView.getContext())) {
            holder.item.discoverSongCoverImageView.setScaleX(1f);
            holder.item.discoverSongCoverImageView.setScaleY(1f);
            return;
        }

        holder.item.discoverSongCoverImageView.animate()
                .setDuration(20000)
                .setStartDelay(10)
                .setInterpolator(new AccelerateDecelerateInterpolator())
                .scaleX(1.4f)
                .scaleY(1.4f)
                .start();
    }
}