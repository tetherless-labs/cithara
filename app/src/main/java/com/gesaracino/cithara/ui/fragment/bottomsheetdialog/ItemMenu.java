package com.gesaracino.cithara.ui.fragment.bottomsheetdialog;

import android.app.Activity;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.ui.itemmenu.ItemLink;
import com.gesaracino.cithara.util.AssetLinkUtil;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

/**
 * What the item menus (song, album, artist, playlist, downloads) do the same way: they all inflate
 * {@code view_item_menu_header}, so the header is filled here, and "Copy link" is wired here.
 */
final class ItemMenu {
    private static final String SUBTITLE_SEPARATOR = " · ";

    private ItemMenu() {
    }

    /** The cover of the header, for the sheet to load its image into. */
    @NonNull
    static ImageView cover(@NonNull View root) {
        return root.findViewById(R.id.item_menu_cover);
    }

    /**
     * Fills the title and the one-line subtitle of the header. An empty subtitle leaves the title alone,
     * and the heart only stays for what can be liked.
     */
    static void bindHeader(@NonNull View root, @Nullable CharSequence title, @Nullable CharSequence subtitle, boolean likeable) {
        TextView titleView = root.findViewById(R.id.item_menu_title);
        titleView.setText(title);

        TextView subtitleView = root.findViewById(R.id.item_menu_subtitle);
        boolean hasSubtitle = subtitle != null && subtitle.length() > 0;
        subtitleView.setText(hasSubtitle ? subtitle : null);
        subtitleView.setVisibility(hasSubtitle ? View.VISIBLE : View.GONE);

        root.findViewById(R.id.button_favorite).setVisibility(likeable ? View.VISIBLE : View.GONE);
    }

    /** The non-empty parts, with a middle dot between them: "Artist · Album". */
    @NonNull
    static String join(@Nullable String... parts) {
        StringBuilder builder = new StringBuilder();
        if (parts != null) {
            for (String part : parts) {
                if (part == null || part.trim().isEmpty()) continue;
                if (builder.length() > 0) builder.append(SUBTITLE_SEPARATOR);
                builder.append(part.trim());
            }
        }
        return builder.toString();
    }

    /**
     * "Copy link": puts the item's {@code cithara://asset/<type>/<id>} link on the clipboard and closes the
     * sheet. Android 13 and later confirm a copy on their own; before that the app says it did. With no id
     * there is no link, so the row goes away.
     */
    static void bindCopyLink(@NonNull BottomSheetDialogFragment sheet, @Nullable View row, @NonNull String type, @Nullable String id) {
        if (row == null) return;

        AssetLinkUtil.AssetLink link = AssetLinkUtil.buildAssetLink(type, id);
        if (link == null) {
            row.setVisibility(View.GONE);
            return;
        }

        row.setOnClickListener(v -> {
            Activity activity = sheet.getActivity();
            if (activity == null) return;

            ItemLink.copy(activity, type, id);
            sheet.dismiss();
        });
    }
}
