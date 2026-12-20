package com.gesaracino.cithara.ui.adapter;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.databinding.ItemHorizontalPodcastChannelBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.library.podcast.PodcastOverlay;
import com.gesaracino.cithara.subsonic.models.PodcastChannel;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MusicUtil;

import java.util.Collections;
import java.util.List;

public class PodcastChannelHorizontalAdapter extends RecyclerView.Adapter<PodcastChannelHorizontalAdapter.ViewHolder> {
    private final ClickCallback click;

    private List<PodcastChannel> podcastChannels;

    public PodcastChannelHorizontalAdapter(ClickCallback click) {
        this.click = click;
        this.podcastChannels = Collections.emptyList();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemHorizontalPodcastChannelBinding view = ItemHorizontalPodcastChannelBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(ViewHolder holder, int position) {
        PodcastChannel podcastChannel = podcastChannels.get(position);

        holder.item.podcastChannelTitleTextView.setText(titleOf(holder.itemView.getContext(), podcastChannel));
        holder.item.podcastChannelDescriptionTextView.setText(MusicUtil.getReadableString(podcastChannel.getDescription()));

        CustomGlideRequest.Builder
                .from(holder.itemView.getContext(), podcastChannel.getCoverArtId(), CustomGlideRequest.ResourceType.Podcast)
                .build()
                .into(holder.item.podcastChannelCoverImageView);
    }

    private static String titleOf(android.content.Context context, PodcastChannel channel) {
        return PodcastOverlay.isPending(channel)
                ? context.getString(com.gesaracino.cithara.R.string.podcast_channel_pending_title, channel.getTitle())
                : channel.getTitle();
    }

    @Override
    public int getItemCount() {
        return podcastChannels.size();
    }

    public void setItems(List<PodcastChannel> podcastChannels) {
        this.podcastChannels = podcastChannels;
        notifyDataSetChanged();
    }

    public PodcastChannel getItem(int id) {
        return podcastChannels.get(id);
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemHorizontalPodcastChannelBinding item;

        ViewHolder(ItemHorizontalPodcastChannelBinding item) {
            super(item.getRoot());

            this.item = item;

            itemView.setOnClickListener(v -> onClick());
            itemView.setOnLongClickListener(v -> onLongClick());

            item.podcastChannelMoreButton.setOnClickListener(v -> onLongClick());
        }

        private void onClick() {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.PODCAST_CHANNEL_OBJECT, podcastChannels.get(getBindingAdapterPosition()));

            PodcastOverlay.openIfSettled(podcastChannels.get(getBindingAdapterPosition()), () -> click.onPodcastChannelClick(bundle));
        }

        private boolean onLongClick() {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.PODCAST_CHANNEL_OBJECT, podcastChannels.get(getBindingAdapterPosition()));

            // A queued addition has no server channel to open a menu for.
            PodcastOverlay.openIfSettled(podcastChannels.get(getBindingAdapterPosition()), () -> click.onPodcastChannelLongClick(bundle));

            return true;
        }
    }
}
