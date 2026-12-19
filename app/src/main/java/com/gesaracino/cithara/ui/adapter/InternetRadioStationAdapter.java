package com.gesaracino.cithara.ui.adapter;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.media3.common.util.UnstableApi;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.signature.ObjectKey;
import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.ItemHomeInternetRadioStationBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.subsonic.models.InternetRadioStation;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.RadioCoverArtDownloader;

import java.io.File;
import java.util.Collections;
import java.util.List;

@UnstableApi
public class InternetRadioStationAdapter extends RecyclerView.Adapter<InternetRadioStationAdapter.ViewHolder> {
    private final ClickCallback click;

    private List<InternetRadioStation> internetRadioStations;

    private final java.util.function.Consumer<InternetRadioStation> onDiscardConflict;
    private final java.util.function.Consumer<InternetRadioStation> onKeepOnDevice;

    public InternetRadioStationAdapter(ClickCallback click) {
        this(click, null);
    }

    public InternetRadioStationAdapter(ClickCallback click, java.util.function.Consumer<InternetRadioStation> onDiscardConflict) {
        this(click, onDiscardConflict, null);
    }

    /**
     * @param onDiscardConflict called with the station whose card's Discard was tapped; null for no action.
     * @param onKeepOnDevice called with the new station whose card's Keep on this device was tapped; null for no action.
     */
    public InternetRadioStationAdapter(ClickCallback click, java.util.function.Consumer<InternetRadioStation> onDiscardConflict,
                                       java.util.function.Consumer<InternetRadioStation> onKeepOnDevice) {
        this.click = click;
        this.onDiscardConflict = onDiscardConflict;
        this.onKeepOnDevice = onKeepOnDevice;
        this.internetRadioStations = Collections.emptyList();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemHomeInternetRadioStationBinding view = ItemHomeInternetRadioStationBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(ViewHolder holder, int position) {
        InternetRadioStation internetRadioStation = internetRadioStations.get(position);

        holder.item.internetRadioStationTitleTextView.setText(internetRadioStation.getName());
        String pending = internetRadioStation.getPendingState();
        RadioPendingPresentation presentation = RadioPendingPresentations.of(
                pending, internetRadioStation.getPendingReason(), internetRadioStation.getPendingAction(),
                internetRadioStation.getPendingSent());
        holder.item.internetRadioStationConflictCard.setVisibility(android.view.View.GONE);
        if (presentation.getStatus() == null) {
            holder.item.internetRadioStationSubtitleTextView.setText(internetRadioStation.getStreamUrl());
        } else {
            String stream = internetRadioStation.getStreamUrl() == null ? "" : internetRadioStation.getStreamUrl();
            holder.item.internetRadioStationSubtitleTextView.setText(holder.itemView.getContext().getString(
                    R.string.radio_pending_subtitle, stream, holder.itemView.getContext().getString(presentation.getStatus())));
        }
        RadioCard card = presentation.getCard();
        if (card != null) {
            // Discard drops the saved or refused change: the station then shows the server's version.
            com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action discard = onDiscardConflict == null ? null :
                    new com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(
                            holder.itemView.getContext().getString(card.getDiscardLabel()),
                            () -> onDiscardConflict.accept(internetRadioStation));
            // Keep on this device turns a new station that the server never created into a station of the device.
            com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action keep = !card.getKeepOnDevice() || onKeepOnDevice == null ? null :
                    new com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(
                            holder.itemView.getContext().getString(R.string.radio_keep_on_device),
                            () -> onKeepOnDevice.accept(internetRadioStation));
            holder.item.internetRadioStationConflictCard.bind(
                    holder.itemView.getContext().getString(card.getTitle()),
                    holder.itemView.getContext().getString(card.getMessage()),
                    discard, keep, null);
        }

        if (internetRadioStation.getId() != null && internetRadioStation.getId().startsWith("local_")) {
            holder.item.internetRadioStationLocalBadge.setVisibility(android.view.View.VISIBLE);
        } else {
            holder.item.internetRadioStationLocalBadge.setVisibility(android.view.View.GONE);
        }

        loadCoverArt(holder, internetRadioStation);
    }

    private void loadCoverArt(ViewHolder holder, InternetRadioStation station) {
        if (station.getId() != null) {
            File localCover = RadioCoverArtDownloader.getLocalCoverFile(station.getId());
            if (localCover.exists()) {
                Glide.with(holder.itemView.getContext())
                        .load(localCover)
                        .apply(CustomGlideRequest.createRequestOptions(holder.itemView.getContext(), station.getId(), CustomGlideRequest.ResourceType.Radio))
                        // Cache-bust by file mtime so an edited cover (same path) refreshes.
                        .signature(new ObjectKey(localCover.lastModified()))
                        .transition(com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions.withCrossFade())
                        .into(holder.item.internetRadioStationCoverImageView);
                return;
            }
        }

        if (station.getCoverArt() != null && !station.getCoverArt().isEmpty()) {
            CustomGlideRequest.Builder
                    .from(holder.itemView.getContext(), station.getCoverArt(), CustomGlideRequest.ResourceType.Radio)
                    .build()
                    .into(holder.item.internetRadioStationCoverImageView);
            return;
        }

        String homePageUrl = station.getHomePageUrl();
        if (homePageUrl != null && !homePageUrl.isEmpty() && MusicUtil.isImageUrl(homePageUrl)) {
            Glide.with(holder.itemView.getContext())
                    .load(homePageUrl)
                    .apply(CustomGlideRequest.createRequestOptions(holder.itemView.getContext(), homePageUrl, CustomGlideRequest.ResourceType.Radio))
                    .transition(com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions.withCrossFade())
                    .into(holder.item.internetRadioStationCoverImageView);
            return;
        }

        Glide.with(holder.itemView.getContext())
                .load((String) null)
                .apply(CustomGlideRequest.createRequestOptions(holder.itemView.getContext(), null, CustomGlideRequest.ResourceType.Radio))
                .into(holder.item.internetRadioStationCoverImageView);
    }

    @Override
    public int getItemCount() {
        return internetRadioStations.size();
    }

    public void setItems(List<InternetRadioStation> internetRadioStations) {
        this.internetRadioStations = internetRadioStations;
        notifyDataSetChanged();
    }

    public InternetRadioStation getItem(int position) {
        return internetRadioStations.get(position);
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemHomeInternetRadioStationBinding item;

        ViewHolder(ItemHomeInternetRadioStationBinding item) {
            super(item.getRoot());

            this.item = item;

            itemView.setOnClickListener(v -> onClick());
            itemView.setOnLongClickListener(v -> onLongClick());

            item.internetRadioStationMoreButton.setOnClickListener(v -> onLongClick());
        }

        public void onClick() {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.INTERNET_RADIO_STATION_OBJECT, internetRadioStations.get(getBindingAdapterPosition()));

            click.onInternetRadioStationClick(bundle);
        }

        private boolean onLongClick() {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.INTERNET_RADIO_STATION_OBJECT, internetRadioStations.get(getBindingAdapterPosition()));

            click.onInternetRadioStationLongClick(bundle);

            return true;
        }
    }
}
