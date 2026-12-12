package com.gesaracino.cithara.ui.purchase

import android.app.Activity
import androidx.annotation.Keep
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.feedback.ActionFeedback
import com.gesaracino.cithara.util.PurchaseKind
import java.lang.ref.WeakReference

/**
 * Starts the purchase from the unlock dialog: connect to Google Play, open the purchase sheet, store
 * the answer. Without a working Play billing service it opens the store listing instead. The result
 * lands in the cache that [com.gesaracino.cithara.util.AppAccess] reads, so playback unlocks with no restart.
 * Loaded by reflection from [PlayPurchaseLauncher]; [Keep] stops R8 from removing it.
 */
@Keep
class PlayBillingPurchaseLauncher : PlayPurchaseLauncher {
    private var client: BillingClient? = null

    /**
     * One connection per tap, and every path out of it ends the connection: a failed setup, an unknown
     * product, a refused sheet, a cancelled or finished purchase, a restore, a vanished activity. A
     * connection per tap is cheap (the unlock is bought once), and one per dialog would need a
     * lifetime of its own, since this launcher outlives the dialog's activity.
     */
    override fun launch(activity: Activity) {
        val ref = WeakReference(activity)
        val app = activity.applicationContext
        client?.endConnection()
        client = null
        var billing: BillingClient? = null
        var ended = false
        fun finish() {
            if (ended) return
            ended = true
            billing?.endConnection()
            if (client === billing) client = null
        }
        fun showError() {
            ref.get()?.let { ActionFeedback.show(it, R.string.settings_play_purchase_error) }
        }
        fun showKind(kind: PurchaseKind?) {
            val host = ref.get() ?: return
            when (kind) {
                PurchaseKind.PURCHASED -> ActionFeedback.show(host, R.string.settings_play_status_unlocked)
                PurchaseKind.PENDING -> ActionFeedback.show(host, R.string.settings_play_purchase_pending)
                else -> Unit
            }
        }
        // Play says the unlock is already owned (bought before, or on another device): restore it from
        // the purchase list, as the About page does, instead of calling that an error.
        fun restore() {
            val b = billing ?: return finish()
            PlayBillingSupport.queryAndApply(app, b, ::showError) { kind, answered ->
                if (!answered || kind == null) showError() else showKind(kind)
                finish()
            }
        }
        val listener = PurchasesUpdatedListener { result: BillingResult, purchases: MutableList<Purchase>? ->
            when (result.responseCode) {
                BillingClient.BillingResponseCode.OK -> {
                    val kind = PlayBillingSupport.applyAndAcknowledge(
                        app, billing, purchases.orEmpty(), ::showError,
                    ) { finish() }
                    showKind(kind)
                }
                BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> restore()
                BillingClient.BillingResponseCode.USER_CANCELED -> finish()
                else -> {
                    showError()
                    finish()
                }
            }
        }
        val created = PlayBillingSupport.newClient(app, listener)
        billing = created
        client = created
        created.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                    onMain(ref, ::finish) { PlayBillingSupport.openStoreListing(it) }
                    finish()
                    return
                }
                PlayBillingSupport.queryUnlockDetails(created) { details ->
                    onMain(ref, ::finish) { host ->
                        if (details == null) {
                            PlayBillingSupport.openStoreListing(host)
                            finish()
                        } else {
                            val code = PlayBillingSupport.launchFlow(created, host, details).responseCode
                            when (code) {
                                // The sheet is open: the listener ends the connection when it answers.
                                BillingClient.BillingResponseCode.OK -> Unit
                                BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> restore()
                                else -> {
                                    ActionFeedback.show(host, R.string.settings_play_purchase_error)
                                    finish()
                                }
                            }
                        }
                    }
                }
            }

            // Play reconnects on its own and the purchase sheet is a separate screen, so a drop here
            // must not end the flow: the listener still gets the answer.
            override fun onBillingServiceDisconnected() = Unit
        })
    }

    /**
     * Billing answers on its own threads; the purchase sheet and the store intent need the main one.
     * [onGone] runs when the activity is gone, so the caller can still end its connection.
     */
    private fun onMain(ref: WeakReference<Activity>, onGone: () -> Unit, block: (Activity) -> Unit) {
        val host = ref.get()
        if (host == null || host.isFinishing || host.isDestroyed) {
            onGone()
            return
        }
        host.runOnUiThread { block(host) }
    }
}
