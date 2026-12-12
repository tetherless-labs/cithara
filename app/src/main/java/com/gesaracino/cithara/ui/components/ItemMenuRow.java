package com.gesaracino.cithara.ui.components;

import android.content.Context;
import android.util.AttributeSet;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gesaracino.cithara.R;

/** An icon row of an item menu: a 24 dp icon and the label, at least 52 dp high. */
public class ItemMenuRow extends ItemMenuItem {
    public ItemMenuRow(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs, R.layout.view_item_menu_row_content);
    }
}
