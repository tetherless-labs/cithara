package com.gesaracino.cithara.ui.components;

import android.content.Context;
import android.util.AttributeSet;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gesaracino.cithara.R;

/** A quick action of an item menu: a tonal tile with the icon above a short label. */
public class ItemMenuTile extends ItemMenuItem {
    public ItemMenuTile(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs, R.layout.view_item_menu_tile_content);
    }
}
