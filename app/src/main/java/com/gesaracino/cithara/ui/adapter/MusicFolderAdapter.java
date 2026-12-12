package com.gesaracino.cithara.ui.adapter;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.media3.common.util.UnstableApi;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.databinding.ItemLibraryMusicFolderBinding;
import com.gesaracino.cithara.glide.CustomGlideRequest;
import com.gesaracino.cithara.interfaces.ClickCallback;
import com.gesaracino.cithara.subsonic.models.MusicFolder;
import com.gesaracino.cithara.util.Constants;

import java.util.Collections;
import java.util.List;

@UnstableApi
public class MusicFolderAdapter extends RecyclerView.Adapter<MusicFolderAdapter.ViewHolder> {
    private final ClickCallback click;

    private List<MusicFolder> musicFolders;

    public MusicFolderAdapter(ClickCallback click) {
        this.click = click;
        this.musicFolders = Collections.emptyList();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemLibraryMusicFolderBinding view = ItemLibraryMusicFolderBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(ViewHolder holder, int position) {
        MusicFolder musicFolder = musicFolders.get(position);

        holder.item.musicFolderTitleTextView.setText(musicFolder.getName());

        // A music folder has no cover art id (the server gives an id and a name), so no request is
        // made: a null id shows the placeholder of the type (MEDIA-008).
        CustomGlideRequest.Builder
                .from(holder.itemView.getContext(), null, CustomGlideRequest.ResourceType.Folder)
                .build()
                .into(holder.item.musicFolderCoverImageView);
    }

    @Override
    public int getItemCount() {
        return musicFolders.size();
    }

    public void setItems(List<MusicFolder> musicFolders) {
        this.musicFolders = musicFolders;
        notifyDataSetChanged();
    }

    public MusicFolder getItem(int position) {
        return musicFolders.get(position);
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemLibraryMusicFolderBinding item;

        ViewHolder(ItemLibraryMusicFolderBinding item) {
            super(item.getRoot());

            this.item = item;

            itemView.setOnClickListener(v -> onClick());

            item.musicFolderMoreButton.setOnClickListener(v -> onClick());
        }

        public void onClick() {
            Bundle bundle = new Bundle();
            bundle.putParcelable(Constants.MUSIC_FOLDER_OBJECT, musicFolders.get(getBindingAdapterPosition()));
            click.onMusicFolderClick(bundle);
        }
    }
}
