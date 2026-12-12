package com.gesaracino.cithara.ui.components;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.LayoutRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.widget.ImageViewCompat;
import android.content.res.ColorStateList;

import com.gesaracino.cithara.R;

/**
 * One action of an item menu: an icon and a label. {@link ItemMenuRow} lays them side by side and
 * {@link ItemMenuTile} stacks them in a tonal tile. In XML: {@code app:itemMenuIcon}, {@code android:text},
 * and {@code app:itemMenuColor} for a destructive action. The look comes from the {@code ItemMenuRow} and
 * {@code ItemMenuTile} styles, which the layout sets with {@code style=}.
 */
public abstract class ItemMenuItem extends LinearLayout {
    private final ImageView icon;
    private final TextView label;

    ItemMenuItem(@NonNull Context context, @Nullable AttributeSet attrs, @LayoutRes int content) {
        super(context, attrs);
        LayoutInflater.from(context).inflate(content, this, true);
        icon = findViewById(R.id.item_menu_item_icon);
        label = findViewById(R.id.item_menu_item_label);

        TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.ItemMenuItem);
        try {
            int iconRes = a.getResourceId(R.styleable.ItemMenuItem_itemMenuIcon, 0);
            if (iconRes != 0) {
                Drawable drawable = AppCompatResources.getDrawable(context, iconRes);
                icon.setImageDrawable(drawable);
            }
            label.setText(a.getText(R.styleable.ItemMenuItem_android_text));
            if (a.hasValue(R.styleable.ItemMenuItem_itemMenuColor)) {
                int color = a.getColor(R.styleable.ItemMenuItem_itemMenuColor, 0);
                ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(color));
                label.setTextColor(color);
            }
        } finally {
            a.recycle();
        }
    }

    /** The text under or after the icon. */
    public void setLabel(@Nullable CharSequence text) {
        label.setText(text);
    }
}
