package com.gesaracino.cithara.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.model.RecentSearch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** REM-002: "Sort by name" lists recent searches A to Z ignoring case; chronological stays newest first. */
@RunWith(AndroidJUnit4::class)
class RecentSearchSortTest {
    private lateinit var db: AppDatabase

    @Before
    fun open() {
        db = TestDatabases.inMemory(ApplicationProvider.getApplicationContext<Context>())
        val dao = db.recentSearchDao()
        dao.insert(RecentSearch("cream", 100L))
        dao.insert(RecentSearch("Beatles", 300L))
        dao.insert(RecentSearch("abba", 200L))
    }

    @After
    fun close() {
        db.close()
    }

    @Test
    fun getAlpha_isAscendingAndIgnoresCase() {
        assertEquals(listOf("abba", "Beatles", "cream"), db.recentSearchDao().alpha)
    }

    @Test
    fun getRecent_isNewestFirst() {
        assertEquals(listOf("Beatles", "abba", "cream"), db.recentSearchDao().recent)
    }
}
