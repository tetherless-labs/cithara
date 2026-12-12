package com.gesaracino.cithara.library.sync

import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SyncSchedulePolicyTest {
    @Test
    fun offIsNullWhateverTheOtherSwitchesSay() {
        for (unmetered in listOf(false, true)) {
            for (dataSaving in listOf(false, true)) {
                assertNull("unmetered=$unmetered dataSaving=$dataSaving", networkTypeFor(false, unmetered, dataSaving))
            }
        }
    }

    @Test
    fun onWithNoRestrictionIsConnected() {
        assertEquals(NetworkType.CONNECTED, networkTypeFor(true, unmeteredOnly = false, dataSaving = false))
    }

    @Test
    fun onWithWifiOnlyIsUnmetered() {
        assertEquals(NetworkType.UNMETERED, networkTypeFor(true, unmeteredOnly = true, dataSaving = false))
    }

    @Test
    fun onWithDataSavingIsUnmetered() {
        assertEquals(NetworkType.UNMETERED, networkTypeFor(true, unmeteredOnly = false, dataSaving = true))
    }

    @Test
    fun onWithBothIsUnmetered() {
        assertEquals(NetworkType.UNMETERED, networkTypeFor(true, unmeteredOnly = true, dataSaving = true))
    }
}
