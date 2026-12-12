package com.gesaracino.cithara.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalAudioReaderReconcileTest {

    @Test
    fun aFileWithTheRecordedSizeIsIndexed() {
        val r = ExternalAudioReader.reconcile(mapOf("a" to 10L), mapOf("a" to 10L))
        assertEquals(setOf("a"), r.keysToIndex)
        assertTrue(r.keysToRemove.isEmpty())
    }

    @Test
    fun aRecordWhoseFileIsMissingIsRemoved() {
        val r = ExternalAudioReader.reconcile(mapOf("a" to 10L), emptyMap())
        assertTrue(r.keysToIndex.isEmpty())
        assertEquals(setOf("a"), r.keysToRemove)
    }

    @Test
    fun aRecordWhoseFileHasAnotherSizeIsRemoved() {
        val r = ExternalAudioReader.reconcile(mapOf("a" to 10L), mapOf("a" to 7L))
        assertTrue(r.keysToIndex.isEmpty())
        assertEquals(setOf("a"), r.keysToRemove)
    }

    @Test
    fun aListedFileWithoutARecordIsNeitherIndexedNorRemoved() {
        val r = ExternalAudioReader.reconcile(mapOf("a" to 10L), mapOf("a" to 10L, "b" to 5L))
        assertEquals(setOf("a"), r.keysToIndex)
        assertTrue(r.keysToRemove.isEmpty())
    }

    @Test
    fun withNothingVerifiedOnlyTheSnapshotKeysAreRemoved() {
        val r = ExternalAudioReader.reconcile(
            mapOf("a" to 10L, "b" to 20L),
            mapOf("a" to 1L, "c" to 5L)
        )
        assertTrue(r.keysToIndex.isEmpty())
        assertEquals(setOf("a", "b"), r.keysToRemove)
    }
}
