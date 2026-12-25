package com.gesaracino.cithara.ui.adapter;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.ItemHorizontalShareBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.subsonic.models.Share;
import com.gesaracino.cithara.util.Constants;
import com.gesaracino.cithara.util.MusicUtil;
import com.gesaracino.cithara.util.UIUtil;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.HashSet;

public class ShareHorizontalAdapter extends RecyclerView.Adapter<ShareHorizontalAdapter.ViewHolder> {
    private final ClickCallback click;

    private List<Share> shares;
    private boolean pendingReady;
    private boolean editsReady;
    private Set<String> pending = Collections.emptySet();
    private Set<String> hidden = Collections.emptySet();
    private List<Share> source = Collections.emptyList();
    private java.util.Map<String, com.gesaracino.cithara.library.shares.PendingShareEdit> edits = Collections.emptyMap();

    public ShareHorizontalAdapter(ClickCallback click) {
        this.click = click;
        this.shares = Collections.emptyList();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemHorizontalShareBinding view = ItemHorizontalShareBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(ViewHolder holder, int position) {
        Share share = shares.get(position);

        com.gesaracino.cithara.library.shares.PendingShareEdit edit = edits.get(share.getId());
        Share displayed = com.gesaracino.cithara.library.shares.ShareRevocationBridge.project(share, edit);
        holder.item.shareTitleTextView.setText(displayed.getDescription());
        holder.item.shareSubtitleTextView.setText(pending.contains(share.getId()) ? holder.itemView.getContext().getString(R.string.share_revoke_pending) : edit != null && !"confirmed".equals(edit.getState()) && !"confirmed-partial".equals(edit.getState()) ? holder.itemView.getContext().getString(com.gesaracino.cithara.library.shares.ShareRevocationBridge.statusText(edit)) : holder.itemView.getContext().getString(R.string.share_subtitle_item, UIUtil.getReadableDate(displayed.getExpires())));

        if (share.getEntries() != null && !share.getEntries().isEmpty()) CustomGlideRequest.Builder
                .from(holder.itemView.getContext(), share.getEntries().get(0).getCoverArtId(), CustomGlideRequest.ResourceType.Album)
                .build()
                .into(holder.item.shareCoverImageView);
    }

    @Override
    public int getItemCount() {
        return shares.size();
    }

    public void setItems(List<Share> shares) {
        this.source = shares;
        rebuild();
    }

    public void setPending(List<com.gesaracino.cithara.library.shares.PendingRevocation> rows) {
        Set<String> ids = new HashSet<>();
        Set<String> omitted = new HashSet<>();
        for (com.gesaracino.cithara.library.shares.PendingRevocation row : rows) {
            if ("confirmed".equals(row.getState())) omitted.add(row.getId()); else ids.add(row.getId());
        }
        pending = ids;
        hidden = omitted;
        pendingReady = true;
        rebuild();
    }

    public void setPendingEdits(List<com.gesaracino.cithara.library.shares.PendingShareEdit> rows) {
        java.util.Map<String, com.gesaracino.cithara.library.shares.PendingShareEdit> next = new java.util.HashMap<>();
        if (rows != null) for (com.gesaracino.cithara.library.shares.PendingShareEdit row : rows) next.put(row.getId(), row);
        edits = next;
        editsReady = rows != null;
        rebuild();
    }

    public void setPendingUnavailable() {
        pendingReady = false;
        shares = Collections.emptyList();
        notifyDataSetChanged();
    }

    private void rebuild() {
        List<Share> visible = new java.util.ArrayList<>();
        if (!pendingReady || !editsReady) { shares = visible; notifyDataSetChanged(); return; }
        for (Share share : source) if (!hidden.contains(share.getId()) &&
                (edits.get(share.getId()) == null || !"absent".equals(edits.get(share.getId()).getState()))) visible.add(share);
        shares = visible;
        notifyDataSetChanged();
    }

    public Share getItem(int id) {
        return shares.get(id);
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemHorizontalShareBinding item;

        ViewHolder(ItemHorizontalShareBinding item) {
            super(item.getRoot());

            this.item = item;

            itemView.setOnClickListener(v -> onClick());
            itemView.setOnLongClickListener(v -> onLongClick());

            item.shareButton.setOnClickListener(v -> onLongClick());
        }

        private void onClick() {
            if (!pendingReady || getBindingAdapterPosition() == RecyclerView.NO_POSITION || pending.contains(shares.get(getBindingAdapterPosition()).getId())) return;
            Bundle bundle = new Bundle();
            Share share = shares.get(getBindingAdapterPosition());
            bundle.putParcelable(Constants.SHARE_OBJECT, com.gesaracino.cithara.library.shares.ShareRevocationBridge.project(share, edits.get(share.getId())));

            click.onShareClick(bundle);
        }

        private boolean onLongClick() {
            if (!pendingReady || getBindingAdapterPosition() == RecyclerView.NO_POSITION || pending.contains(shares.get(getBindingAdapterPosition()).getId())) return true;
            Bundle bundle = new Bundle();
            Share share = shares.get(getBindingAdapterPosition());
            bundle.putParcelable(Constants.SHARE_OBJECT, com.gesaracino.cithara.library.shares.ShareRevocationBridge.project(share, edits.get(share.getId())));
            // The dialog shows the waiting edit; the edit it saves has to know the server's value.
            bundle.putParcelable(Constants.SHARE_LISTED_VALUE, com.gesaracino.cithara.library.shares.ShareRevocationBridge.listedValue(share));

            click.onShareLongClick(bundle);

            return true;
        }
    }
}
