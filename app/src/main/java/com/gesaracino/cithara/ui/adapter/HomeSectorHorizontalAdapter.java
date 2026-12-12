package com.gesaracino.cithara.ui.adapter;

import android.annotation.SuppressLint;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.databinding.ItemHorizontalHomeSectorBinding;
import com.gesaracino.cithara.model.HomeSector;

import java.util.Collections;
import java.util.List;

public class HomeSectorHorizontalAdapter extends RecyclerView.Adapter<HomeSectorHorizontalAdapter.ViewHolder> {
    /** Asked to start dragging a row, from the touch on its handle. */
    public interface DragStarter {
        void startDrag(@NonNull RecyclerView.ViewHolder holder);
    }

    private List<HomeSector> sectors;
    private DragStarter dragStarter;

    public HomeSectorHorizontalAdapter() {
        this.sectors = Collections.emptyList();
    }

    public void setDragStarter(@Nullable DragStarter dragStarter) {
        this.dragStarter = dragStarter;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemHorizontalHomeSectorBinding view = ItemHorizontalHomeSectorBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(ViewHolder holder, int position) {
        HomeSector sector = sectors.get(position);

        holder.item.homeSectorTitleCheckBox.setText(com.gesaracino.cithara.model.HomeSectorTitles.title(holder.item.getRoot().getContext(), sector));
        holder.item.homeSectorTitleCheckBox.setChecked(sector.isVisible());
    }

    @Override
    public int getItemCount() {
        return sectors.size();
    }

    public List<HomeSector> getItems() {
        return this.sectors;
    }

    public void setItems(List<HomeSector> sectors) {
        this.sectors = sectors;
        notifyDataSetChanged();
    }

    public HomeSector getItem(int id) {
        return sectors.get(id);
    }

    /** Moves a row one step, for the accessibility actions. False when it is already at that end. */
    public boolean move(int position, int offset) {
        int target = position + offset;
        if (position < 0 || target < 0 || position >= sectors.size() || target >= sectors.size()) return false;
        Collections.swap(sectors, position, target);
        notifyItemMoved(position, target);
        return true;
    }

    public class ViewHolder extends RecyclerView.ViewHolder {
        ItemHorizontalHomeSectorBinding item;

        @SuppressLint("ClickableViewAccessibility")
        ViewHolder(ItemHorizontalHomeSectorBinding item) {
            super(item.getRoot());

            this.item = item;

            this.item.homeSectorTitleCheckBox.setOnCheckedChangeListener((buttonView, isChecked) -> onCheck(isChecked));

            // A finger on the handle drags the row at once; a long press on the row still does too.
            this.item.homeSectorRearrangerImageView.setOnTouchListener((v, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN && dragStarter != null) {
                    dragStarter.startDrag(this);
                }
                return false;
            });

            ViewCompat.addAccessibilityAction(item.getRoot(),
                    item.getRoot().getContext().getString(R.string.home_rearrangement_move_up),
                    (view, arguments) -> move(getBindingAdapterPosition(), -1));
            ViewCompat.addAccessibilityAction(item.getRoot(),
                    item.getRoot().getContext().getString(R.string.home_rearrangement_move_down),
                    (view, arguments) -> move(getBindingAdapterPosition(), 1));
        }

        private void onCheck(boolean isChecked) {
            int position = getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION) return;
            sectors.get(position).setVisible(isChecked);
        }
    }
}
