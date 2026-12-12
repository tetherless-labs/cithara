package com.gesaracino.cithara.ui.purchase

import android.app.Activity
import com.gesaracino.cithara.BuildConfig

/**
 * Starts the one-time purchase from any screen, not only the About page. Play only, behind the same
 * source-set boundary as [PlayPurchaseDelegate]: main never links BillingClient.
 */
interface PlayPurchaseLauncher {
    fun launch(activity: Activity)

    companion object {
        private const val IMPLEMENTATION =
            "com.gesaracino.cithara.ui.purchase.PlayBillingPurchaseLauncher"

        @JvmStatic
        fun create(): PlayPurchaseLauncher? = load(BuildConfig.FLAVOR, IMPLEMENTATION)

        internal fun load(flavor: String, className: String): PlayPurchaseLauncher? {
            if (flavor != "play") return null
            return runCatching {
                Class.forName(className).getDeclaredConstructor().newInstance() as PlayPurchaseLauncher
            }.getOrNull()
        }
    }
}
