package com.gesaracino.cithara.ui.adapter;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.widget.Filter;
import android.widget.Filterable;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.databinding.ItemHomeCataloguePodcastChannelBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.library.podcast.PodcastOverlay;
import com.gesaracino.cithara.subsonic.models.PodcastChannel;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MusicUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class PodcastChannelCatalogueAdapter extends RecyclerView.Adapter<PodcastChannelCatalogueAdapter.ViewHolder> implements Filterable, StandardViewTypeAdapter {
    private final ClickCallback click;
    private final Filter filtering = new Filter() {
        @Override
        protected FilterResults performFiltering(CharSequence constraint) {
            List<PodcastChannel> filteredList = new ArrayList<>();

            if (constraint == null || constraint.length() == 0) {
                filteredList.addAll(podcastChannelsFull);
            } else {
                String filterPattern = constraint.toString().toLowerCase().trim();

                for (PodcastChannel item : podcastChannelsFull) {
                    if (item.getTitle().toLowerCase().contains(filterPattern)) {
                        filteredList.add(item);
                    }
                }
            }

            FilterResults results = new FilterResults();
            results.values = filteredList;

            return results;
        }

        @Override
        protected void publishResults(CharSequence constraint, FilterResults results) {
            podcastChannels.clear();
            if (results.count > 0) podcastChannels.addAll((List) results.values);
            notifyDataSetChanged();
        }
    };

    private List<PodcastChannel> podcastChannels;
    private List<PodcastChannel> podcastChannelsFull;

    public PodcastChannelCatalogueAdapter(ClickCallback click) {
        this.click = click;
        this.podcastChannels = Collections.emptyList();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemHomeCataloguePodcastChannelBinding view = ItemHomeCataloguePodcastChannelBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(ViewHolder holder, int position) {
        PodcastChannel podcastChannel = podcastChannels.get(position);

        holder.item.podcastChannelTitleLabel.setText(titleOf(holder.itemView.getContext(), podcastChannel));

        CustomGlideRequest.Builder
                .from(holder.itemView.getContext(), podcastChannel.getCoverArtId(), CustomGlideRequest.ResourceType.Podcast)
                .build()
                .into(holder.item.podcastChannelCatalogueCoverImageView);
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

    public PodcastChannel getItem(int position) {
        return podcastChannels.get(position);
    }

    public void setItems(List<PodcastChannel> podcastChannels) {
        this.podcastChannels = podcastChannels;
        this.podcastChannelsFull = new ArrayList<>(podcastChannels);
        notifyDataSetChanged();
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public Filter getFilter() {
        return filtering;
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemHomeCataloguePodcastChannelBinding item;

        ViewHolder(ItemHomeCataloguePodcastChannelBinding item) {
            super(item.getRoot());

            this.item = item;

            itemView.setOnClickListener(v -> onClick());
            itemView.setOnLongClickListener(v -> onLongClick());
            item.podcastChannelCardMoreButton.setOnClickListener(v -> onLongClick());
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
