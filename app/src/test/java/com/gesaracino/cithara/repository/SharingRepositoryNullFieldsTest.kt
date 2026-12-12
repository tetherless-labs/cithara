package com.gesaracino.cithara.repository

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Share
import com.gesaracino.cithara.subsonic.models.Shares
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * LIB-003 (F-17, SUB-SHARE-001): a createShare answer whose share list is empty (or missing) is "no
 * share", never an exception.
 */
class SharingRepositoryNullFieldsTest {
    private fun answer(list: List<Share>?) = ApiResponse().apply {
        subsonicResponse.shares = Shares().apply { shares = list }
    }

    @Test
    fun anEmptyShareListIsNoShareAndDoesNotThrow() {
        assertNull(SharingRepository.firstShareOf(answer(emptyList())))
    }

    @Test
    fun aMissingShareListIsNoShare() {
        assertNull(SharingRepository.firstShareOf(answer(null)))
        assertNull(SharingRepository.firstShareOf(ApiResponse()))
        assertNull(SharingRepository.firstShareOf(null))
    }

    @Test
    fun theFirstShareOfTheListIsTheOne() {
        val share = Share(id = "s1")
        assertSame(share, SharingRepository.firstShareOf(answer(listOf(share))))
    }
}
