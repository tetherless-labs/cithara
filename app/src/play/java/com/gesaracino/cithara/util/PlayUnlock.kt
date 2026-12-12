package com.gesaracino.cithara.util

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import com.android.billingclient.api.Purchase

/** Where the confirmed purchase is remembered, so the answer works offline and without Play. */
internal interface UnlockStore {
    var confirmed: Boolean

    /** When Play first answered OK without the product while the cache was confirmed; 0 when it has not. */
    var firstEmptyAt: Long
}

/**
 * The cached confirmation lives under an internal key of the default preferences. It is not declared
 * in global_preferences.xml, so settings backups neither export nor import it.
 */
internal class PrefsUnlockStore(private val prefs: SharedPreferences) : UnlockStore {
    override var confirmed: Boolean
        get() = prefs.getBoolean(KEY, false)
        set(value) = prefs.edit().putBoolean(KEY, value).apply()

    override var firstEmptyAt: Long
        get() = prefs.getLong(FIRST_EMPTY_KEY, 0L)
        set(value) = prefs.edit().putLong(FIRST_EMPTY_KEY, value).apply()

    companion object {
        const val KEY = "play_unlock_confirmed"
        const val FIRST_EMPTY_KEY = "play_unlock_first_empty_at"

        fun of(context: Context) =
            PrefsUnlockStore(PreferenceManager.getDefaultSharedPreferences(context.applicationContext))
    }
}

internal enum class PurchaseKind { PURCHASED, PENDING, OTHER }

/** The part of a Play purchase the unlock decision needs. */
internal data class UnlockPurchase(
    val products: List<String>,
    val kind: PurchaseKind,
    val acknowledged: Boolean,
    val token: String,
)

internal fun Purchase.toUnlockPurchase() = UnlockPurchase(
    products = products,
    kind = when (purchaseState) {
        Purchase.PurchaseState.PURCHASED -> PurchaseKind.PURCHASED
        Purchase.PurchaseState.PENDING -> PurchaseKind.PENDING
        else -> PurchaseKind.OTHER
    },
    acknowledged = isAcknowledged,
    token = purchaseToken,
)

/** What a purchase list says about the unlock product; [purchase] is the one it is based on. */
internal data class UnlockResult(val kind: PurchaseKind?, val purchase: UnlockPurchase?)

/** How long an empty answer must be known before a second one may clear the cache. */
internal const val EMPTY_ANSWER_GRACE_MS = 24L * 60 * 60 * 1000

/**
 * Applies a purchase list that Google Play answered OK to. A PURCHASED unlock product confirms the
 * cache and resets the empty-answer clock. A PENDING one neither confirms nor counts as an empty
 * answer. An OK answer without the product (another Play account, a Play cache glitch, a race right
 * after a purchase) is not proof of a refund, so it clears the cache only when it is the second one,
 * at least [EMPTY_ANSWER_GRACE_MS] after the first. Call it only for an OK answer: when billing is
 * unavailable or errors the cache must stay as it is, so a paying user is not locked while offline.
 * [now] is the clock in milliseconds, passed in so the rule is testable.
 */
internal fun applyPurchasesToCache(
    store: UnlockStore,
    productId: String,
    purchases: List<UnlockPurchase>,
    now: Long,
): UnlockResult {
    val ours = purchases.filter { productId in it.products }
    val purchase = ours.firstOrNull { it.kind == PurchaseKind.PURCHASED } ?: ours.firstOrNull()
    when (purchase?.kind) {
        PurchaseKind.PURCHASED -> {
            if (!store.confirmed) store.confirmed = true
            if (store.firstEmptyAt != 0L) store.firstEmptyAt = 0L
        }
        PurchaseKind.PENDING -> Unit
        else -> if (store.confirmed) {
            val first = store.firstEmptyAt
            when {
                first <= 0L || first > now -> store.firstEmptyAt = now
                now - first >= EMPTY_ANSWER_GRACE_MS -> {
                    store.confirmed = false
                    store.firstEmptyAt = 0L
                }
            }
        } else if (store.firstEmptyAt != 0L) {
            store.firstEmptyAt = 0L
        }
    }
    return UnlockResult(purchase?.kind, purchase)
}
