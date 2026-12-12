package com.gesaracino.cithara.ui.purchase

import androidx.annotation.Keep
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryPurchasesParams
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.feedback.ActionFeedback
import com.gesaracino.cithara.util.AccessState
import com.gesaracino.cithara.util.AppAccess
import com.gesaracino.cithara.util.PurchaseKind

/** Google Play purchase state for the Play flavor's About page. */
@Keep
class PlayBillingPurchaseDelegate : PlayPurchaseDelegate, PurchasesUpdatedListener {
    private var fragment: PreferenceFragmentCompat? = null
    private var statusPreference: Preference? = null
    private var actionPreference: Preference? = null
    private var billingClient: BillingClient? = null
    private var productDetails: ProductDetails? = null
    private var pending = false
    private var connecting = false

    private val unlocked get() = AppAccess.state() == AccessState.Unlocked

    override fun bind(fragment: PreferenceFragmentCompat) {
        this.fragment = fragment
        statusPreference = fragment.findPreference(STATUS_KEY)
        actionPreference = fragment.findPreference(ACTION_KEY)
        actionPreference?.setOnPreferenceClickListener {
            if (unlocked) {
                fragment.activity?.let { PlayBillingSupport.openStoreListing(it) }
            } else {
                launchPurchase()
            }
            true
        }

        billingClient = PlayBillingSupport.newClient(fragment.requireContext(), this)
        // Always show the locally available state immediately. Some devices (and
        // sideloaded builds) do not have a responsive Play Store service, so the About
        // page must not remain stuck on a billing progress message.
        showStatusAndUnavailableAction()
        connect()
    }

    override fun refresh() {
        val client = billingClient ?: return
        if (client.isReady) queryStore() else connect()
    }

    override fun close() {
        billingClient?.endConnection()
        billingClient = null
        fragment = null
        statusPreference = null
        actionPreference = null
        productDetails = null
        connecting = false
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> applyPurchases(purchases.orEmpty())
            // Already bought: restore it from the purchase list instead of calling it an error.
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> queryPurchases()
            BillingClient.BillingResponseCode.USER_CANCELED -> Unit
            else -> fragment?.activity?.let { ActionFeedback.show(it, R.string.settings_play_purchase_error) }
        }
    }

    private fun connect() {
        val client = billingClient ?: return
        if (connecting || client.isReady) {
            if (client.isReady) queryStore()
            return
        }
        connecting = true
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                connecting = false
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    queryStore()
                } else {
                    showStatusAndUnavailableAction()
                }
            }

            override fun onBillingServiceDisconnected() {
                connecting = false
                showStatusAndUnavailableAction()
            }
        })
    }

    private fun queryStore() {
        queryPurchases()
        queryProductDetails()
    }

    private fun queryPurchases() {
        val client = billingClient ?: return
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        client.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                applyPurchases(purchases)
            } else {
                showStatusAndUnavailableAction()
            }
        }
    }

    private fun queryProductDetails() {
        val client = billingClient ?: return
        PlayBillingSupport.queryUnlockDetails(client) { details ->
            productDetails = details
            updateAction()
        }
    }

    private fun applyPurchases(purchases: List<Purchase>) {
        // The same rule the app start uses: this is what keeps playback unlocked (or locks it again).
        val context = fragment?.context?.applicationContext ?: App.getContext()
        val kind = PlayBillingSupport.applyAndAcknowledge(context, billingClient, purchases, onAckFailed = {
            fragment?.activity?.let { ActionFeedback.show(it, R.string.settings_play_purchase_error) }
        })
        pending = kind == PurchaseKind.PENDING
        showStatus()
        updateAction()
    }

    private fun launchPurchase() {
        val activity = fragment?.activity ?: return
        val details = productDetails
        val client = billingClient
        if (details == null || client?.isReady != true) {
            PlayBillingSupport.openStoreListing(activity)
            return
        }
        val result = PlayBillingSupport.launchFlow(client, activity, details)
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> Unit
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> queryPurchases()
            else -> ActionFeedback.show(activity, R.string.settings_play_purchase_error)
        }
    }

    /** One of four lines, chosen from the same state that locks playback. */
    private fun showStatus() {
        val host = fragment ?: return
        statusPreference?.summary = when (statusLine(AppAccess.state(), pending)) {
            PlayStatusLine.UNLOCKED -> host.getString(R.string.settings_play_status_unlocked)
            PlayStatusLine.PENDING -> host.getString(R.string.settings_play_purchase_pending)
            PlayStatusLine.LOCKED -> host.getString(R.string.settings_play_status_locked)
            PlayStatusLine.TRIAL -> {
                val state = AppAccess.state() as? AccessState.Trial
                host.getString(R.string.settings_play_status_trial, remainingText(host, state))
            }
        }
    }

    private fun remainingText(host: PreferenceFragmentCompat, trial: AccessState.Trial?): String {
        val days = trial?.daysLeft ?: 0
        val hours = trial?.hoursLeft ?: 0
        if (days == 0 && hours == 0) return host.getString(R.string.settings_play_trial_less_than_hour)
        val parts = buildList {
            if (days > 0) add(host.resources.getQuantityString(R.plurals.settings_play_trial_days, days, days))
            if (hours > 0) add(host.resources.getQuantityString(R.plurals.settings_play_trial_hours, hours, hours))
        }
        return parts.joinToString(" ")
    }

    private fun showStatusAndUnavailableAction() {
        showStatus()
        actionPreference?.apply {
            isEnabled = true
            setTitle(if (unlocked) R.string.settings_play_purchase_manage_title else R.string.settings_play_purchase_action_title)
            setSummary(
                if (unlocked) R.string.settings_play_purchase_manage_summary
                else R.string.settings_play_purchase_unavailable,
            )
        }
    }

    private fun updateAction() {
        val host = fragment ?: return
        actionPreference?.apply {
            isEnabled = true
            if (unlocked) {
                setTitle(R.string.settings_play_purchase_manage_title)
                setSummary(R.string.settings_play_purchase_manage_summary)
            } else {
                setTitle(R.string.settings_play_purchase_action_title)
                val price = productDetails?.oneTimePurchaseOfferDetails?.formattedPrice
                summary = if (price == null) {
                    host.getString(R.string.settings_play_purchase_unavailable)
                } else {
                    host.getString(R.string.settings_play_purchase_action_price, price)
                }
            }
        }
    }

    private companion object {
        const val STATUS_KEY = "play_purchase_status"
        const val ACTION_KEY = "play_purchase_action"
    }
}
