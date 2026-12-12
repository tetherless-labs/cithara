package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ChildrenPagingTest {
    private val items = (0 until 10).toList()

    @Test fun firstPage() {
        assertEquals(listOf(0, 1, 2, 3), ChildrenPaging.slice(items, 0, 4))
    }

    @Test fun middlePage() {
        assertEquals(listOf(4, 5, 6, 7), ChildrenPaging.slice(items, 1, 4))
    }

    @Test fun lastPageIsShorter() {
        assertEquals(listOf(8, 9), ChildrenPaging.slice(items, 2, 4))
    }

    @Test fun pageExactlyAtTheEndIsEmpty() {
        assertEquals(emptyList<Int>(), ChildrenPaging.slice(items, 5, 2))
    }

    @Test fun pageBeyondTheEndIsEmpty() {
        assertEquals(emptyList<Int>(), ChildrenPaging.slice(items, 7, 4))
    }

    @Test fun hugePageNumberDoesNotOverflow() {
        assertEquals(emptyList<Int>(), ChildrenPaging.slice(items, Int.MAX_VALUE, 1000))
    }

    @Test fun pageBiggerThanTheListReturnsEverything() {
        assertEquals(items, ChildrenPaging.slice(items, 0, 100))
    }

    @Test fun legacyMaxPageSizeReturnsTheWholeList() {
        assertSame(items, ChildrenPaging.slice(items, 0, Int.MAX_VALUE))
        assertSame(items, ChildrenPaging.slice(items, 3, Int.MAX_VALUE))
    }

    @Test fun nonPositivePageSizeReturnsTheWholeList() {
        assertSame(items, ChildrenPaging.slice(items, 0, 0))
        assertSame(items, ChildrenPaging.slice(items, 0, -1))
    }

    @Test fun negativePageReturnsTheWholeList() {
        assertSame(items, ChildrenPaging.slice(items, -1, 4))
    }

    @Test fun emptyListStaysEmpty() {
        assertEquals(emptyList<Int>(), ChildrenPaging.slice(emptyList<Int>(), 0, 4))
        assertEquals(emptyList<Int>(), ChildrenPaging.slice(emptyList<Int>(), 2, 4))
    }
}
