package com.gesaracino.cithara.library.favorites

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Invalidates a starred read that began before a local favourite transaction committed. */
internal object FavoriteMutationVersion {
    private val versions = ConcurrentHashMap<String, AtomicLong>()
    fun current(server: String): Long = versions[server]?.get() ?: 0L
    fun changed(server: String) { versions.computeIfAbsent(server) { AtomicLong() }.incrementAndGet() }
}
