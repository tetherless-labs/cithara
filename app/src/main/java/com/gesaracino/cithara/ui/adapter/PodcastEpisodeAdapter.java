package com.gesaracino.cithara.ui.adapter;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.ItemHomePodcastEpisodeBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.subsonic.models.PodcastEpisode;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MusicUtil;

import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

public class PodcastEpisodeAdapter extends RecyclerView.Adapter<PodcastEpisodeAdapter.ViewHolder> {
    private final ClickCallback click;

    private List<PodcastEpisode> podcastEpisodes;
    private List<PodcastEpisode> podcastEpisodesFull;
    /** What the list shows: the downloaded episodes (what a new list starts with) or all of them. */
    private String filter = Constants.PODCAST_FILTER_BY_DOWNLOAD;

    public PodcastEpisodeAdapter(ClickCallback click) {
        this.click = click;
        this.podcastEpisodes = Collections.emptyList();
        this.podcastEpisodesFull = Collections.emptyList();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemHomePodcastEpisodeBinding view = ItemHomePodcastEpisodeBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(ViewHolder holder, int position) {
        PodcastEpisode podcastEpisode = podcastEpisodes.get(position);
        SimpleDateFormat simpleDateFormat = new SimpleDateFormat("MMM d");

        Context context = holder.itemView.getContext();

        Date publishedDate = podcastEpisode.getPublishDate();
        String dateStr = (publishedDate != null)
                ? simpleDateFormat.format(publishedDate)
                : context.getString(R.string.podcast_release_no_date);

        Integer duration = podcastEpisode.getDuration();
        String durationStr = (duration != null)
                ? MusicUtil.getReadablePodcastDurationString(duration)
                : context.getString(R.string.podcast_release_unknown_duration);

        String releasesAndDurationLabel = context.getString(
                R.string.podcast_release_date_duration_formatter,
                dateStr,
                durationStr
        );

        holder.item.podcastTitleLabel.setText(podcastEpisode.getTitle());
        holder.item.podcastSubtitleLabel.setText(podcastEpisode.getArtist());
        holder.item.podcastReleasesAndDurationLabel.setText(releasesAndDurationLabel);
        holder.item.podcastDescriptionText.setText(MusicUtil.getReadableString(podcastEpisode.getDescription()));

        CustomGlideRequest.Builder
                .from(holder.itemView.getContext(), podcastEpisode.getCoverArtId(), CustomGlideRequest.ResourceType.Podcast)
                .build()
                .into(holder.item.podcastCoverImageView);

        boolean completed = isCompleted(podcastEpisode);
        holder.item.podcastPlayButton.setEnabled(completed);
        holder.item.podcastMoreButton.setVisibility(completed ? View.VISIBLE : View.GONE);
        holder.item.podcastDownloadRequestButton.setVisibility(completed ? View.GONE : View.VISIBLE);
    }

    /** An episode without a status (the server sent none) counts as not downloaded. */
    private static boolean isCompleted(PodcastEpisode podcastEpisode) {
        return "completed".equals(podcastEpisode.getStatus());
    }

    @Override
    public int getItemCount() {
        return podcastEpisodes != null ? podcastEpisodes.size() : 0;
    }

    public void setItems(List<PodcastEpisode> podcastEpisodes) {
        // A new list is shown filtered to what is downloaded, whatever was chosen before.
        this.filter = Constants.PODCAST_FILTER_BY_DOWNLOAD;
        if (podcastEpisodes == null) {
            this.podcastEpisodesFull = Collections.emptyList();
            this.podcastEpisodes = Collections.emptyList();
        } else {
            this.podcastEpisodesFull = podcastEpisodes.stream()
                    .filter(Objects::nonNull)
                    .collect(Collectors.toList());
            this.podcastEpisodes = podcastEpisodesFull.stream()
                    .filter(podcastEpisode -> Objects.equals(podcastEpisode.getStatus(), "completed"))
                    .collect(Collectors.toList());
        }
        notifyDataSetChanged();
    }

    @Override
    public int getItemViewType(int position) {
        return 0;
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemHomePodcastEpisodeBinding item;

        ViewHolder(ItemHomePodcastEpisodeBinding item) {
            super(item.getRoot());

            this.item = item;

            itemView.setOnClickListener(v -> onClick());
            itemView.setOnLongClickListener(v -> openMore());

            item.podcastPlayButton.setOnClickListener(v -> onClick());
            item.podcastMoreButton.setOnClickListener(v -> openMore());
            item.podcastDownloadRequestButton.setOnClickListener(v -> requestDownload());
        }

        public void onClick() {
            PodcastEpisode podcastEpisode = podcastEpisodes.get(getBindingAdapterPosition());

            if (isCompleted(podcastEpisode)) {
                Bundle bundle = new Bundle();
                bundle.putParcelable(Constants.PODCAST_OBJECT, podcastEpisodes.get(getBindingAdapterPosition()));

                click.onPodcastEpisodeClick(bundle);
            }
        }

        private boolean openMore() {
            PodcastEpisode podcastEpisode = podcastEpisodes.get(getBindingAdapterPosition());

            if (isCompleted(podcastEpisode)) {
                Bundle bundle = new Bundle();
                bundle.putParcelable(Constants.PODCAST_OBJECT, podcastEpisodes.get(getBindingAdapterPosition()));

                click.onPodcastEpisodeLongClick(bundle);

                return true;
            }

            return false;
        }

        public void requestDownload() {
            PodcastEpisode podcastEpisode = podcastEpisodes.get(getBindingAdapterPosition());

            if (!isCompleted(podcastEpisode)) {
                Bundle bundle = new Bundle();
                bundle.putParcelable(Constants.PODCAST_OBJECT, podcastEpisodes.get(getBindingAdapterPosition()));

                click.onPodcastEpisodeAltClick(bundle);
            }
        }
    }

    /** The filter in force: {@link Constants#PODCAST_FILTER_BY_DOWNLOAD} or {@link Constants#PODCAST_FILTER_BY_ALL}. */
    public String getFilter() {
        return filter;
    }

    public void sort(String order) {
        if (podcastEpisodesFull == null) {
            podcastEpisodesFull = Collections.emptyList();
        }

        switch (order) {
            case Constants.PODCAST_FILTER_BY_DOWNLOAD:
                filter = order;
                podcastEpisodes = podcastEpisodesFull.stream()
                        .filter(podcastEpisode -> podcastEpisode != null && Objects.equals(podcastEpisode.getStatus(), "completed"))
                        .collect(Collectors.toList());
                break;
            case Constants.PODCAST_FILTER_BY_ALL:
                filter = order;
                podcastEpisodes = podcastEpisodesFull;
                break;
        }

        if (podcastEpisodes == null) {
            podcastEpisodes = Collections.emptyList();
        }

        notifyDataSetChanged();
    }
}