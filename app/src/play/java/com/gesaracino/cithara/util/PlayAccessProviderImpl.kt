package com.gesaracino.cithara.util

import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.QueryPurchasesParams
import com.gesaracino.cithara.BuildConfig
import com.gesaracino.cithara.ui.purchase.PlayTrialStatus

/**
 * Play edition access. [state] answers from the cached purchase and the first install time, so it is
 * immediate and works offline. [refresh] connects to Play once per process to keep the cache fresh.
 * Loaded by reflection from [AppAccess]; [Keep] stops R8 from removing it.
 */
@Keep
class PlayAccessProviderImpl : PlayAccessProvider {
    @Volatile
    private var refreshed = false

    override fun state(context: Context): AccessState {
        val confirmed = PrefsUnlockStore.of(context).confirmed
        val firstInstall = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
        }.getOrNull()
        // The install time cannot be read: do not lock anybody on a guess.
        val trial = firstInstall?.let { PlayTrialStatus.at(System.currentTimeMillis(), it) }
            ?: PlayTrialStatus(expired = false)
        return decideAccess(
            isPlayFlavour = true,
            unlockConfirmed = confirmed,
            trialExpired = trial.expired,
            trialDaysLeft = trial.days,
            trialHoursLeft = trial.hours,
        )
    }

    override fun refresh(context: Context) {
        if (refreshed) return
        refreshed = true
        runCatching {
            val app = context.applicationContext
            val pending = PendingPurchasesParams.newBuilder().enableOneTimeProducts().build()
            val client = BillingClient.newBuilder(app)
                .setListener { _, _ -> }
                .enablePendingPurchases(pending)
                .build()
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                        client.endConnection()
                        return
                    }
                    queryAndApply(app, client)
                }

                // Nothing to do: the cache stays as it is and the next start asks again.
                override fun onBillingServiceDisconnected() = Unit
            })
        }.onFailure { Log.w(TAG, "Billing refresh unavailable", it) }
    }

    private fun queryAndApply(context: Context, client: BillingClient) {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        client.queryPurchasesAsync(params) { result, purchases ->
            runCatching {
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    val outcome = applyPurchasesToCache(
                        PrefsUnlockStore.of(context),
                        BuildConfig.PLAY_UNLOCK_PRODUCT_ID,
                        purchases.map { it.toUnlockPurchase() },
                        System.currentTimeMillis(),
                    )
                    val toAcknowledge = outcome.purchase
                    if (outcome.kind == PurchaseKind.PURCHASED && toAcknowledge != null && !toAcknowledge.acknowledged) {
                        val ack = AcknowledgePurchaseParams.newBuilder()
                            .setPurchaseToken(toAcknowledge.token)
                            .build()
                        client.acknowledgePurchase(ack) { client.endConnection() }
                        return@runCatching
                    }
                }
                client.endConnection()
            }.onFailure {
                Log.w(TAG, "Billing refresh failed", it)
                runCatching { client.endConnection() }
            }
        }
    }

    private companion object {
        const val TAG = "PlayAccess"
    }
}
