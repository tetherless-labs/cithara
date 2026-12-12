package com.gesaracino.cithara.ui.itemmenu;

import android.app.Activity;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.gesaracino.cithara.R;
import com.gesaracino.cithara.ui.feedback.ActionFeedback;
import com.gesaracino.cithara.util.AssetLinkUtil;

/** "Copy link" of an item menu, in the bottom sheet of the item and in the overflow menu of its page. */
public final class ItemLink {
    private ItemLink() {
    }

    /**
     * Puts the item's {@code cithara://asset/<type>/<id>} link on the clipboard. Android 13 and later
     * confirm a copy on their own; before that the app says it did.
     *
     * @return false when the item has no id, so there is no link to copy
     */
    public static boolean copy(@Nullable Activity activity, @NonNull String type, @Nullable String id) {
        AssetLinkUtil.AssetLink link = AssetLinkUtil.buildAssetLink(type, id);
        if (link == null) return false;
        if (activity == null) return true;

        AssetLinkUtil.copyToClipboard(activity, link);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            ActionFeedback.show(activity, activity.getString(R.string.item_menu_link_copied));
        }
        return true;
    }
}
