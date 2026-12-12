package com.gesaracino.cithara.ui.settings

import android.content.Context
import androidx.preference.Preference
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.StreamingCacheStorage
import java.util.function.BooleanSupplier

/**
 * The "Streaming cache storage" row of Settings > Streaming & data, next to the cache size. It is
 * always shown. Without a card (or while a stored External has lost its card) it says Internal and
 * that a microSD card would let you move the cache, and a tap says the same instead of opening the
 * Internal / External dialog. With a card it behaves as it always did.
 */
object StreamingCacheStorageRow {
    const val KEY = "streaming_cache_storage"

    @JvmStatic
    fun summary(context: Context, stored: Int, hasCard: Boolean): CharSequence {
        val internal = context.getString(R.string.download_storage_internal_dialog_negative_button)
        return when {
            !hasCard -> internal + "\n" + context.getString(R.string.settings_streaming_cache_storage_no_card)
            StreamingCacheStorage.effective(stored, true) == StreamingCacheStorage.EXTERNAL ->
                context.getString(R.string.download_storage_external_dialog_positive_button)
            else -> internal
        }
    }

    /** Shows the row (never hidden) with the summary that goes with the stored choice and the card. */
    @JvmStatic
    fun refresh(preference: Preference, stored: Int, hasCard: Boolean) {
        preference.isVisible = true
        preference.summary = summary(preference.context, stored, hasCard)
    }

    /**
     * A tap opens the dialog with a card and calls [explain] without one. The card is read at the
     * tap, so a card put in or taken out while the page is open is the one that counts.
     */
    @JvmStatic
    fun bind(preference: Preference, hasCard: BooleanSupplier, openDialog: Runnable, explain: Runnable) {
        preference.setOnPreferenceClickListener {
            if (hasCard.asBoolean) openDialog.run() else explain.run()
            true
        }
    }
}
