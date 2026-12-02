package com.bhavishyadalal.pippo.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.SimpleCache
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates explicit user cache eviction with the actual player-cache data source.
 * Each open owns its default Media3 cache key until close. No lock is held for the
 * lifetime of a stream; deletion checks and open admission share a bounded stripe.
 * Service-internal rendition invalidation retains its existing separate policy.
 */
@UnstableApi
internal object PlaybackCacheAccess {
    private val stripes = Array(64) { Any() }
    private val active = ConcurrentHashMap<String, Int>()

    private fun stripe(key: String): Any = stripes[(key.hashCode() and Int.MAX_VALUE) % stripes.size]

    private fun acquire(key: String) {
        synchronized(stripe(key)) {
            active[key] = (active[key] ?: 0) + 1
        }
    }

    private fun release(key: String) {
        synchronized(stripe(key)) {
            val count = active[key] ?: return
            if (count <= 1) active.remove(key)
            else active[key] = count - 1
        }
    }

    // Caller is on IO. Hold the stripe only while deleting a single idle resource,
    // so a new open cannot slip between the active check and removeResource.
    fun removeIfIdle(cache: SimpleCache, key: String): Boolean = synchronized(stripe(key)) {
        if ((active[key] ?: 0) > 0) return@synchronized false
        cache.removeResource(key)
        true
    }

    fun wrap(source: DataSource): DataSource = object : DataSource by source {
        // A DataSource instance is opened/closed by its owning loader, not shared
        // between concurrent requests. The global registry itself is thread safe.
        private var ownedKey: String? = null

        override fun open(dataSpec: DataSpec): Long {
            check(ownedKey == null) { "Cache data source already open" }
            val key = dataSpec.key ?: dataSpec.uri.toString()
            acquire(key)
            ownedKey = key
            return try {
                source.open(dataSpec)
            } catch (failure: Throwable) {
                try {
                    close()
                } catch (cleanup: Throwable) {
                    if (cleanup !== failure) failure.addSuppressed(cleanup)
                }
                throw failure
            }
        }

        override fun close() {
            val key = ownedKey ?: return
            try {
                source.close()
            } finally {
                ownedKey = null
                release(key)
            }
        }
    }
}
