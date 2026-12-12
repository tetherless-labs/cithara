package com.gesaracino.cithara.ui.purchase

import androidx.preference.PreferenceFragmentCompat
import com.gesaracino.cithara.BuildConfig

/**
 * The Play-only purchase UI behind a source-set boundary. Main, Full and Libre never reference
 * BillingClient; the Play implementation is loaded only in that flavor.
 */
interface PlayPurchaseDelegate {
    fun bind(fragment: PreferenceFragmentCompat)
    fun refresh()
    fun close()

    companion object {
        private const val IMPLEMENTATION =
            "com.gesaracino.cithara.ui.purchase.PlayBillingPurchaseDelegate"

        @JvmStatic
        fun create(): PlayPurchaseDelegate? {
            if (BuildConfig.FLAVOR != "play") return null
            return runCatching {
                Class.forName(IMPLEMENTATION).getDeclaredConstructor().newInstance() as PlayPurchaseDelegate
            }.getOrNull()
        }
    }
}
