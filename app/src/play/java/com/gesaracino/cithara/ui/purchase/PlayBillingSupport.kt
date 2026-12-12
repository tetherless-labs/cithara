package com.gesaracino.cithara.ui.purchase

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.gesaracino.cithara.BuildConfig
import com.gesaracino.cithara.util.PrefsUnlockStore
import com.gesaracino.cithara.util.PurchaseKind
import com.gesaracino.cithara.util.applyPurchasesToCache
import com.gesaracino.cithara.util.toUnlockPurchase

/** What the About page and the unlock dialog both do with Google Play, written once. */
internal object PlayBillingSupport {
    fun newClient(context: Context, listener: PurchasesUpdatedListener): BillingClient {
        val pending = PendingPurchasesParams.newBuilder().enableOneTimeProducts().build()
        return BillingClient.newBuilder(context.applicationContext)
            .setListener(listener)
            .enablePendingPurchases(pending)
            .enableAutoServiceReconnection()
            .build()
    }

    /** The unlock product's details, or null when Play does not answer or does not know the product. */
    fun queryUnlockDetails(client: BillingClient, onResult: (ProductDetails?) -> Unit) {
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(BuildConfig.PLAY_UNLOCK_PRODUCT_ID)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
        client.queryProductDetailsAsync(params) { result, detailsResult ->
            onResult(
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    detailsResult.productDetailsList.firstOrNull()
                } else {
                    null
                },
            )
        }
    }

    /** Opens Google Play's purchase sheet. Call on the main thread. */
    fun launchFlow(client: BillingClient, activity: Activity, details: ProductDetails): BillingResult {
        val detailParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
            .build()
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(detailParams))
            .build()
        return client.launchBillingFlow(activity, params)
    }

    /**
     * Stores the purchase answer in the cache that decides whether playback is allowed, and
     * acknowledges a new purchase. [onAckFailed] runs if Play refuses the acknowledgement. [onDone]
     * runs once everything that needs the connection is finished (after the acknowledgement, if
     * there is one), so a caller that owns the connection knows when it may end it.
     */
    fun applyAndAcknowledge(
        context: Context,
        client: BillingClient?,
        purchases: List<Purchase>,
        onAckFailed: () -> Unit,
        onDone: (PurchaseKind?) -> Unit = {},
    ): PurchaseKind? {
        val result = applyPurchasesToCache(
            PrefsUnlockStore.of(context),
            BuildConfig.PLAY_UNLOCK_PRODUCT_ID,
            purchases.map { it.toUnlockPurchase() },
            System.currentTimeMillis(),
        )
        val purchase = purchases.firstOrNull { it.purchaseToken == result.purchase?.token }
        if (result.kind == PurchaseKind.PURCHASED && purchase != null && !purchase.isAcknowledged && client != null) {
            val params = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(purchase.purchaseToken)
                .build()
            client.acknowledgePurchase(params) { ack ->
                if (ack.responseCode != BillingClient.BillingResponseCode.OK) onAckFailed()
                onDone(result.kind)
            }
        } else {
            onDone(result.kind)
        }
        return result.kind
    }

    /**
     * Asks Play for the purchases and applies them to the cache, as the About page does: how an
     * unlock that Play says is already owned is restored. [onDone] gets null when Play did not
     * answer OK (the cache is then left as it is), else what the answer said about the product.
     */
    fun queryAndApply(
        context: Context,
        client: BillingClient,
        onAckFailed: () -> Unit,
        onDone: (PurchaseKind?, answered: Boolean) -> Unit,
    ) {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        client.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                onDone(null, false)
                return@queryPurchasesAsync
            }
            applyAndAcknowledge(context, client, purchases, onAckFailed) { kind -> onDone(kind, true) }
        }
    }

    fun openStoreListing(activity: Activity) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${BuildConfig.APPLICATION_ID}"))
        try {
            activity.startActivity(market)
        } catch (_: ActivityNotFoundException) {
            activity.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=${BuildConfig.APPLICATION_ID}"),
                ),
            )
        }
    }
}
