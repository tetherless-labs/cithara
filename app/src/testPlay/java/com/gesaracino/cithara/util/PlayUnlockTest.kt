package com.gesaracino.cithara.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayUnlockTest {
    private class FakeStore(
        override var confirmed: Boolean = false,
        override var firstEmptyAt: Long = 0L,
    ) : UnlockStore

    private fun purchase(kind: PurchaseKind, product: String = PRODUCT, acknowledged: Boolean = true, token: String = "t") =
        UnlockPurchase(listOf(product), kind, acknowledged, token)

    private fun apply(store: UnlockStore, purchases: List<UnlockPurchase>, now: Long = T0) =
        applyPurchasesToCache(store, PRODUCT, purchases, now)

    @Test
    fun aPurchasedProductConfirmsTheCache() {
        val store = FakeStore()
        val result = apply(store, listOf(purchase(PurchaseKind.PURCHASED)))
        assertTrue(store.confirmed)
        assertEquals(PurchaseKind.PURCHASED, result.kind)
    }

    @Test
    fun aPendingPurchaseDoesNotUnlock() {
        val store = FakeStore()
        val result = apply(store, listOf(purchase(PurchaseKind.PENDING)))
        assertFalse(store.confirmed)
        assertEquals(PurchaseKind.PENDING, result.kind)
    }

    @Test
    fun aPendingAnswerNeitherConfirmsNorCountsAsEmpty() {
        val store = FakeStore(confirmed = true)
        apply(store, listOf(purchase(PurchaseKind.PENDING)), T0)
        assertTrue("a pending answer keeps the cache", store.confirmed)
        assertEquals("and starts no clock", 0L, store.firstEmptyAt)

        // A pending answer between two empty ones does not make the second one count early or late.
        apply(store, emptyList(), T0)
        apply(store, listOf(purchase(PurchaseKind.PENDING)), T0 + DAY)
        assertTrue(store.confirmed)
        assertEquals(T0, store.firstEmptyAt)
        apply(store, emptyList(), T0 + DAY)
        assertFalse(store.confirmed)
    }

    @Test
    fun oneEmptyAnswerDoesNotClearTheCacheButStartsTheClock() {
        val store = FakeStore(confirmed = true)
        val result = apply(store, emptyList(), T0)
        assertTrue(store.confirmed)
        assertEquals(T0, store.firstEmptyAt)
        assertNull(result.kind)
        assertNull(result.purchase)
    }

    @Test
    fun twoEmptyAnswersWithinADayDoNotClearTheCache() {
        val store = FakeStore(confirmed = true)
        apply(store, emptyList(), T0)
        apply(store, emptyList(), T0 + DAY - 1)
        assertTrue(store.confirmed)
        assertEquals("the first answer stays the start of the clock", T0, store.firstEmptyAt)
    }

    @Test
    fun twoEmptyAnswersADayApartClearTheCache() {
        val store = FakeStore(confirmed = true)
        apply(store, emptyList(), T0)
        apply(store, emptyList(), T0 + DAY)
        assertFalse(store.confirmed)
        assertEquals("the clock is reset", 0L, store.firstEmptyAt)
    }

    @Test
    fun aPurchasedAnswerResetsTheCounter() {
        val store = FakeStore(confirmed = true)
        apply(store, emptyList(), T0)
        apply(store, listOf(purchase(PurchaseKind.PURCHASED)), T0 + DAY / 2)
        assertEquals(0L, store.firstEmptyAt)
        // An empty answer a day after the first no longer clears: it is the first of a new count.
        apply(store, emptyList(), T0 + 2 * DAY)
        assertTrue(store.confirmed)
        assertEquals(T0 + 2 * DAY, store.firstEmptyAt)
    }

    @Test
    fun aClockThatWentBackStartsTheCountAgain() {
        val store = FakeStore(confirmed = true, firstEmptyAt = T0 + 10 * DAY)
        apply(store, emptyList(), T0)
        assertTrue(store.confirmed)
        assertEquals(T0, store.firstEmptyAt)
    }

    @Test
    fun anEmptyAnswerWithNothingConfirmedLeavesNoClock() {
        val store = FakeStore(confirmed = false, firstEmptyAt = T0)
        apply(store, emptyList(), T0 + 5 * DAY)
        assertFalse(store.confirmed)
        assertEquals(0L, store.firstEmptyAt)
    }

    @Test
    fun anOwnedPurchaseRestoresTheClearedCache() {
        // ITEM_ALREADY_OWNED: the purchase list says PURCHASED, and applying it restores the unlock.
        val store = FakeStore(confirmed = false)
        val result = apply(store, listOf(purchase(PurchaseKind.PURCHASED, acknowledged = false)))
        assertTrue(store.confirmed)
        assertEquals(PurchaseKind.PURCHASED, result.kind)
    }

    @Test
    fun anotherProductIsIgnoredLikeAnEmptyAnswer() {
        val store = FakeStore(confirmed = true)
        apply(store, listOf(purchase(PurchaseKind.PURCHASED, product = "other")), T0)
        assertTrue(store.confirmed)
        apply(store, listOf(purchase(PurchaseKind.PURCHASED, product = "other")), T0 + DAY)
        assertFalse(store.confirmed)
    }

    @Test
    fun anUnknownStateDoesNotUnlock() {
        val store = FakeStore()
        apply(store, listOf(purchase(PurchaseKind.OTHER)))
        assertFalse(store.confirmed)
    }

    @Test
    fun aPurchasedItemWinsOverAPendingOne() {
        val store = FakeStore()
        val result = apply(
            store,
            listOf(purchase(PurchaseKind.PENDING, token = "p"), purchase(PurchaseKind.PURCHASED, acknowledged = false, token = "ok")),
        )
        assertTrue(store.confirmed)
        assertEquals("ok", result.purchase?.token)
        assertFalse(result.purchase!!.acknowledged)
    }

    @Test
    fun theCachedConfirmationAndTheTrialDecideTheState() {
        // The provider's inputs, as it passes them: cache and trial expiry in the play flavour.
        assertSame(AccessState.Unlocked, decideAccess(true, unlockConfirmed = true, trialExpired = true))
        assertSame(AccessState.Locked, decideAccess(true, unlockConfirmed = false, trialExpired = true))
        assertSame(AccessState.Unlocked, decideAccess(false, unlockConfirmed = false, trialExpired = true))
    }

    private companion object {
        const val PRODUCT = "unlock"
        const val T0 = 1_000_000_000L
        const val DAY = EMPTY_ANSWER_GRACE_MS
    }
}
