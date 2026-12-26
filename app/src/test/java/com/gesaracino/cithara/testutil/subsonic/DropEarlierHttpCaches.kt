package com.gesaracino.cithara.testutil.subsonic

import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin

/**
 * Drops the HTTP cache objects of earlier tests when Robolectric sets up the next one. Each test has a new application
 * with a cache directory of its own, while the companion that holds the caches lives as long as the test JVM: without
 * this, every test that builds an API client would leave its cache, and the open journal file, behind.
 *
 * Robolectric finds it through `META-INF/services`, for every Robolectric test.
 */
class DropEarlierHttpCaches : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() = HttpCacheOwner.forget()
}
